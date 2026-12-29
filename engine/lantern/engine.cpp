// Runs ElegooSlicer's engine for one plate, using Elegoo's own presets the same way the desktop app combines them.
#include "engine.h"
#include <atomic>
#include <mutex>
#include <algorithm>
#include <boost/log/core.hpp>
#include <nlohmann/json.hpp>
#include "libslic3r/libslic3r.h"
#include "libslic3r/Format/STL.hpp"
#include "libslic3r/GCode/GCodeProcessor.hpp"
#include "libslic3r/GCode/ThumbnailData.hpp"
#include "libslic3r/Model.hpp"
#include "libslic3r/Format/bbs_3mf.hpp"
#include <boost/nowide/fstream.hpp>
#include "libslic3r/Orient.hpp"
#include "libslic3r/FlushVolCalc.hpp"
#include "libslic3r/CustomGCode.hpp"
#include <boost/algorithm/string/predicate.hpp>
#include <unordered_map>
#include <array>
#include "libslic3r/Geometry.hpp"
#include "libslic3r/PresetBundle.hpp"
#include "libslic3r/Print.hpp"
#include "libslic3r/QuadricEdgeCollapse.hpp"
#include "libslic3r/TriangleMesh.hpp"
#include "libslic3r/Utils.hpp"
using namespace Slic3r;
using json = nlohmann::json;

static std::mutex g_job, g_print_lock;
static Print* g_print = nullptr;
static std::atomic<bool> g_cancel{false};
void lantern_cancel() { g_cancel = true; std::lock_guard<std::mutex> l(g_print_lock); if (g_print) g_print->cancel(); }

namespace {
struct Problem : std::runtime_error { using std::runtime_error::runtime_error; };
struct Registered {
    Registered(Print& p) { std::lock_guard<std::mutex> l(g_print_lock); g_print = &p; }
    ~Registered() { std::lock_guard<std::mutex> l(g_print_lock); g_print = nullptr; }
};
void stop_if_cancelled() { if (g_cancel) throw CanceledException(); }

// A small shaded picture of the plate, so the printer and Lantern can show a preview.
ThumbnailData render(const Model& model, unsigned w, unsigned h, const std::vector<std::string>& colors) {
    ThumbnailData t; t.set(w, h); std::fill(t.pixels.begin(), t.pixels.end(), 0);
    auto shade = [&](int tool) {
        const auto& c = colors[std::clamp(tool, 1, (int) colors.size()) - 1]; unsigned rgb = c.size() >= 7 ? (unsigned) std::strtoul(c.substr(1, 6).c_str(), nullptr, 16) : 0x9AA7B2u;
        // Black has no shading, so very dark filament is drawn as dark gray.
        const float l = (0.299f * (rgb >> 16 & 255) + 0.587f * (rgb >> 8 & 255) + 0.114f * (rgb & 255)) / 255, t = l < 0.36f ? (0.36f - l) / (1 - l) : 0;
        unsigned to = 0; for (int s : {16, 8, 0}) to |= (unsigned) ((rgb >> s & 255) * (1 - t) + 255 * t) << s;
        return to;
    };
    const Vec3f fwd = Vec3f(0.55f, 0.75f, -0.42f).normalized(), right = fwd.cross(Vec3f::UnitZ()).normalized(), up = right.cross(fwd), sun = Vec3f(-0.35f, -0.6f, 0.75f).normalized();
    indexed_triangle_set its; std::vector<unsigned> paint;
    for (auto* o : model.objects) for (auto* v : o->volumes) for (auto* i : o->instances) {
        indexed_triangle_set one = v->mesh().its; its_transform(one, i->get_matrix() * v->get_matrix()); its_merge(its, one); paint.resize(its.indices.size(), shade(v->extruder_id()));
    }
    const auto changes = model.get_curr_plate_custom_gcodes().gcodes;
    if (its.indices.empty()) return t;
    std::vector<Vec3f> v(its.vertices.size()); float x0 = 1e9, x1 = -1e9, y0 = 1e9, y1 = -1e9;
    for (size_t i = 0; i < v.size(); ++i) { const Vec3f& p = its.vertices[i]; v[i] = {p.dot(right), p.dot(up), p.dot(fwd)}; x0 = std::min(x0, v[i].x()); x1 = std::max(x1, v[i].x()); y0 = std::min(y0, v[i].y()); y1 = std::max(y1, v[i].y()); }
    const float s = 0.88f * std::min(w / std::max(x1 - x0, 1e-3f), h / std::max(y1 - y0, 1e-3f));
    for (auto& p : v) { p.x() = (p.x() - (x0 + x1) / 2) * s + w / 2.f; p.y() = (p.y() - (y0 + y1) / 2) * s + h / 2.f; }
    std::vector<float> z(w * h, 1e9f);
    for (size_t n1 = 0; n1 < its.indices.size(); ++n1) {
        const auto& f = its.indices[n1];
        const Vec3f &a = v[f[0]], &b = v[f[1]], &c = v[f[2]];
        const Vec3f n = (its.vertices[f[1]] - its.vertices[f[0]]).cross(its.vertices[f[2]] - its.vertices[f[0]]).normalized();
        if (n.dot(fwd) > 0.05f) continue;
        const float area = (b.x() - a.x()) * (c.y() - a.y()) - (c.x() - a.x()) * (b.y() - a.y()); if (std::fabs(area) < 1e-9f) continue;
        const float light = 0.38f + 0.62f * std::max(0.f, n.dot(sun));
        const int px0 = std::max(0, (int) std::floor(std::min({a.x(), b.x(), c.x()}))), px1 = std::min((int) w - 1, (int) std::ceil(std::max({a.x(), b.x(), c.x()})));
        const int py0 = std::max(0, (int) std::floor(std::min({a.y(), b.y(), c.y()}))), py1 = std::min((int) h - 1, (int) std::ceil(std::max({a.y(), b.y(), c.y()})));
        for (int y = py0; y <= py1; ++y) for (int x = px0; x <= px1; ++x) {
            const float px = x + .5f, py = y + .5f;
            const float u = ((b.x() - px) * (c.y() - py) - (c.x() - px) * (b.y() - py)) / area, q = ((c.x() - px) * (a.y() - py) - (a.x() - px) * (c.y() - py)) / area, r = 1 - u - q;
            if (u < 0 || q < 0 || r < 0) continue;
            const float d = u * a.z() + q * b.z() + r * c.z(); if (d >= z[y * w + x]) continue;
            z[y * w + x] = d; unsigned char* o = &t.pixels[4 * (y * w + x)]; unsigned rgb = paint[n1];
            if (!changes.empty()) { const float at = u * its.vertices[f[0]].z() + q * its.vertices[f[1]].z() + r * its.vertices[f[2]].z(); for (const auto& c : changes) if (at >= c.print_z) rgb = shade(c.extruder); }
            for (int k = 0; k < 3; ++k) o[k] = (unsigned char) std::clamp(((rgb >> (16 - 8 * k)) & 255) * light + 26, 0.f, 255.f);
            o[3] = 255;
        }
    }
    return t;
}
void need(bool ok, const std::string& what) { if (!ok) throw Problem(what); }
}

/** Whether a filament is one of Elegoo's own presets for this printer. Everything else comes from the library shared by all printers. */
static bool is_own(const std::string& resources, const std::string& name) {
    static std::string from; static std::set<std::string> own;
    if (from != resources) { own.clear(); json j; boost::nowide::ifstream(resources + "/profiles/Elegoo.json") >> j; for (const auto& f : j.at("filament_list")) own.insert(f.at("name").get<std::string>()); from = resources; }
    return own.count(name) > 0;
}
/** Elegoo's presets, joined with the shared library the way the desktop app does it. The library takes a moment to read, so only when it's needed. */
static void load_presets(PresetBundle& presets, const std::string& resources, bool library) {
    const auto read = [&](PresetBundle& to, const char* vendor) { to.load_vendor_configs_from_json(resources + "/profiles", vendor, PresetBundle::LoadSystem, ForwardCompatibilitySubstitutionRule::EnableSilent); };
    if (!library) { read(presets, "Elegoo"); return; }
    PresetBundle own; read(presets, PresetBundle::ORCA_FILAMENT_LIBRARY); read(own, "Elegoo");
    need(presets.merge_presets(std::move(own)).empty(), "Two presets have the same name.");
}

/* Job: resources, model, output, temp (folders and files); process, filament (preset names); color "#RRGGBB";
   overrides {engine option: text}; items [{model, matrix (9 numbers), offsets [[x, y], ...] for its copies, from the plate's middle}].
   More than one color: filaments [{preset, color}] replaces filament and color; an item has tool (1 = first filament), or parts [{model, tool}]
   that share its matrix; changes [{z, tool}] switch the whole print at a height; tower [x, y] is the prime tower's middle, from the plate's middle;
   flush is a percentage of the usual amount. */
std::string lantern_slice(const std::string& text, std::function<void(int, const std::string&)> progress) {
    std::unique_lock<std::mutex> one(g_job, std::try_to_lock);
    if (!one.owns_lock()) return R"({"ok":false,"error":"Another slice is already running."})";
    g_cancel = false;
    boost::log::core::get()->set_logging_enabled(false);
    json out;
    try {
        const json job = json::parse(text);
        progress(0, "Loading settings");
        set_resources_dir(job.at("resources")); set_data_dir(job.at("temp")); set_temporary_dir(job.at("temp"));
        const json filaments = job.contains("filaments") ? job["filaments"] : json::array({{{"preset", job.at("filament")}, {"color", job.value("color", "#9AA7B2")}}});
        PresetBundle presets; load_presets(presets, job.at("resources"), std::any_of(filaments.begin(), filaments.end(), [&](const json& f) { return !is_own(job.at("resources"), f.at("preset")); }));
        const std::string process = job.at("process");
        // Each quality preset belongs to one nozzle size, so it also says which printer profile to use.
        std::string printer; if (const auto* p = presets.prints.find_preset(process)) if (const auto* o = p->config.option<ConfigOptionStrings>("compatible_printers")) for (const auto& n : o->values) if (n.rfind("Elegoo Centauri Carbon 2 ", 0) == 0) { printer = n; break; }
        need(!printer.empty(), "Unknown quality preset: " + process);
        for (auto* list : std::initializer_list<PresetCollection*>{&presets.printers, &presets.prints, &presets.filaments}) for (size_t i = 0; i < list->size(); ++i) list->preset(i).is_visible = true;
        auto pick = [](PresetCollection& list, const std::string& name) { list.select_preset_by_name(name, true); return list.get_selected_preset_name() == name; };
        need(pick(presets.printers, printer), "The printer profile is missing.");
        need(pick(presets.prints, process), "Unknown quality preset: " + process);
        const size_t tools = filaments.size(); need(tools >= 1 && tools <= 4, "A print can use up to 4 colors.");
        std::vector<std::string> names, colors;
        for (const auto& f : filaments) { names.push_back(f.at("preset")); colors.push_back(f.value("color", "#9AA7B2")); }
        for (size_t i = tools; i-- > 0;) need(pick(presets.filaments, names[i]), "Unknown filament preset: " + names[i]); // the first one stays selected
        presets.filament_presets = names;
        presets.project_config.option<ConfigOptionStrings>("filament_colour", true)->values = colors;
        presets.project_config.set_key_value("curr_bed_type", new ConfigOptionEnum<BedType>(presets.printers.get_edited_preset().get_default_bed_type(&presets)));
        DynamicPrintConfig config = presets.full_config();
        ConfigSubstitutionContext strict(ForwardCompatibilitySubstitutionRule::Disable);
        const json overrides = job.value("overrides", json::object()); // a named copy: iterating a temporary would read freed memory
        std::map<std::string, std::string> wanted;
        for (auto& [key, value] : overrides.items()) {
            need(config.has(key), "Unknown setting: " + key);
            const auto& own = Preset::filament_options();
            if (tools > 1 && std::find(own.begin(), own.end(), key) != own.end()) {
                // A filament setting belongs to the first filament, and to any other slot holding the same kind.
                DynamicPrintConfig typed; typed.set_key_value(key, config.option(key)->clone()); typed.set_deserialize(key, value.get<std::string>(), strict);
                auto* v = dynamic_cast<ConfigOptionVectorBase*>(config.option(key)); need(v && v->size() == tools, "This setting can't be used with several colors: " + key);
                for (size_t i = 0; i < tools; ++i) if (names[i] == names[0]) v->set_at(typed.option(key), i, 0);
            } else config.set_deserialize(key, value.get<std::string>(), strict);
        }
        if (tools > 1) {
            need(config.opt_serialize("print_sequence") == "by layer", "Printing one model after another doesn't work with several colors.");
            // The same sums the desktop app does: what's left in the nozzle, plus what it takes to hide the old color behind the new one.
            auto rgb = [](const std::string& c) { need(c.size() >= 7 && c[0] == '#', "Bad color."); const long v = std::stol(c.substr(1, 6), nullptr, 16); return std::array<unsigned char, 3>{(unsigned char) (v >> 16), (unsigned char) (v >> 8), (unsigned char) v}; };
            const int left = (int) config.option<ConfigOptionFloatsNullable>("nozzle_volume")->get_at(0), data = config.option<ConfigOptionIntsNullable>("nozzle_flush_dataset")->get_at(0);
            std::vector<double> matrix(tools * tools, 0.);
            FlushVolCalculator sums(left, g_max_flush_volume, data);
            for (size_t a = 0; a < tools; ++a) for (size_t b = 0; b < tools; ++b) if (a != b) { const auto f = rgb(colors[a]), t = rgb(colors[b]); matrix[a * tools + b] = sums.calc_flush_vol(255, f[0], f[1], f[2], 255, t[0], t[1], t[2], printer); }
            config.option<ConfigOptionFloats>("flush_volumes_matrix", true)->values = matrix; out["flush"] = matrix;
            const double share = job.value("flush", 100.) / 100; need(share >= 0.5 && share <= 3, "Flushing must be from 50 to 300%.");
            config.option<ConfigOptionFloats>("flush_multiplier", true)->values = {share};
            config.set_deserialize("enable_prime_tower", "1", strict);
        }
        for (auto& [key, value] : overrides.items()) if (key != "enable_prime_tower" || tools == 1) wanted[key] = config.opt_serialize(key);
        // The printer's own limits, whatever was typed.
        for (const char* k : {"nozzle_temperature", "nozzle_temperature_initial_layer"}) for (int v : config.option<ConfigOptionInts>(k)->values) need(v >= 150 && v <= 320, "The nozzle temperature must be from 150 to 320 °C.");
        for (const char* k : {"textured_plate_temp", "textured_plate_temp_initial_layer"}) for (int v : config.option<ConfigOptionInts>(k)->values) need(v >= 0 && v <= 110, "The bed temperature must be from 0 to 110 °C.");
        config.normalize_fdm();
        stop_if_cancelled();

        progress(2, "Reading the model");
        Model model; std::vector<BoundingBoxf3> places; // where every copy of every model stands
        const json items = job.contains("items") ? job["items"] : json::array({job});
        need(!items.empty(), "There's nothing on the plate.");
        std::set<int> used;
        for (const json& item : items) {
        const json parts = item.contains("parts") ? item["parts"] : json::array({{{"model", item.at("model")}, {"tool", item.value("tool", 1)}}});
        // Rotation and size as one 3x3 matrix (row by row), exactly what the app shows on screen.
        const auto m = item.value("matrix", std::vector<double>{1, 0, 0, 0, 1, 0, 0, 0, 1});
        need(m.size() == 9, "Bad size or rotation.");
        Transform3d place = Transform3d::Identity();
        for (int r = 0; r < 3; ++r) for (int c = 0; c < 3; ++c) place(r, c) = m[r * 3 + c];
        const double det = place.linear().determinant();
        need(std::isfinite(det) && std::fabs(det) > 1e-9, "Bad size or rotation."); // negative means mirrored
        // Turned and sized for real, centered, standing on the plate: the slicer then sees one plain shape.
        {
            std::vector<TriangleMesh> meshes; std::vector<int> on; BoundingBoxf3 b;
            for (const auto& part : parts) {
                Model file = Model::read_from_file(part.at("model").get<std::string>(), nullptr, nullptr, LoadStrategy::AddDefaultInstances | LoadStrategy::LoadModel);
                TriangleMesh mesh; for (auto* o : file.objects) mesh.merge(o->mesh());
                need(!mesh.its.indices.empty(), "There's no printable shape in that file.");
                mesh.transform(place, true); b.merge(mesh.bounding_box());
                const int tool = part.value("tool", 1); need(tool >= 1 && tool <= (int) tools, "That color isn't loaded."); used.insert(tool);
                meshes.push_back(std::move(mesh)); on.push_back(tool);
            }
            BoundingBoxf3 stood; auto* o = model.add_object(); o->name = "model " + std::to_string(places.size() + 1);
            for (size_t n = 0; n < meshes.size(); ++n) {
                meshes[n].translate(Vec3f(-b.center().x(), -b.center().y(), -b.min.z())); stood.merge(meshes[n].bounding_box());
                auto* v = o->add_volume(std::move(meshes[n])); v->name = "part " + std::to_string(n + 1); v->config.set_key_value("extruder", new ConfigOptionInt(on[n]));
            }
            o->config.set_key_value("extruder", new ConfigOptionInt(on[0]));
            for (const auto& at : item.value("offsets", std::vector<std::vector<double>>{{0, 0}})) { need(at.size() == 2, "Bad layout."); const Vec3d to(128 + at[0], 128 + at[1], 0); o->add_instance()->set_offset(to); BoundingBoxf3 here = stood; here.translate(to); places.push_back(here); }
        }
        }
        need(!places.empty() && places.size() <= 100, "Bad layout.");
        for (size_t i = 0; i < places.size(); ++i) for (size_t j = 0; j < i; ++j)
            need(places[i].min.x() >= places[j].max.x() || places[j].min.x() >= places[i].max.x() || places[i].min.y() >= places[j].max.y() || places[j].min.y() >= places[i].max.y(), "Two models would overlap.");
        model.curr_plate_index = 0;
        const json changes = job.value("changes", json::array());
        if (!changes.empty()) {
            need(used.size() == 1, "Color changes at a height need every model to start in the same color.");
            CustomGCode::Info info; info.mode = CustomGCode::MultiAsSingle;
            for (const auto& c : changes) { const int tool = c.at("tool"); need(tool >= 1 && tool <= (int) tools, "That color isn't loaded."); used.insert(tool); info.gcodes.push_back({c.at("z").get<double>(), CustomGCode::ToolChange, tool, colors[tool - 1], ""}); }
            std::sort(info.gcodes.begin(), info.gcodes.end()); model.plates_custom_gcodes[0] = info;
        }
        const BoundingBoxf3 box = model.bounding_box_exact();
        const Vec3d size = box.size();
        out["size"] = {size.x(), size.y(), size.z()};
        need(size.x() <= 256 && size.y() <= 256 && size.z() <= 256, "That doesn't fit in the printer's 256 mm build space.");
        need(box.min.x() >= -0.01 && box.min.y() >= -0.01 && box.max.x() <= 256.01 && box.max.y() <= 256.01, "The models don't fit on the plate.");

        Print print; Registered running(print);
        print.set_status_callback([&](const PrintBase::SlicingStatus& s) { if (s.percent >= 0) progress(std::min(95, 5 + s.percent * 9 / 10), s.text); });
        if (tools > 1) {
            const auto at = job.at("tower").get<std::vector<double>>(); need(at.size() == 2, "Bad layout.");
            // The engine wants a corner and only knows the real size afterwards, so this is a first guess that's corrected below.
            const double w = config.opt_float("prime_tower_width");
            config.option<ConfigOptionFloats>("wipe_tower_x", true)->values = {128 + at[0] - w / 2}; config.option<ConfigOptionFloats>("wipe_tower_y", true)->values = {128 + at[1] - w / 2};
        }
        // The engine leaves these two unset and expects its desktop window to fill them in.
        print.set_plate_origin(Vec3d::Zero()); print.is_BBL_printer() = false;
        print.apply(model, config);
        StringObjectException warning; std::vector<std::string> notes;
        const auto bad = print.validate(&warning);
        need(bad.string.empty(), bad.string);
        if (!warning.string.empty()) notes.push_back(warning.string);
        print.process();
        stop_if_cancelled();
        if (print.has_wipe_tower()) {
            auto measure = [&] { BoundingBox t; for (const auto& p : print.first_layer_wipe_tower_corners()) t.merge(p); return BoundingBoxf(unscale(t.min), unscale(t.max)); };
            auto t = measure(); const Vec2d off = Vec2d(128 + job["tower"][0].get<double>(), 128 + job["tower"][1].get<double>()) - t.center();
            if (off.norm() > 0.5) {
                DynamicPrintConfig again = print.full_print_config();
                again.option<ConfigOptionFloats>("wipe_tower_x")->values[0] += off.x(); again.option<ConfigOptionFloats>("wipe_tower_y")->values[0] += off.y();
                print.apply(model, again); print.process(); stop_if_cancelled(); t = measure();
            }
            out["tower"] = {t.min.x(), t.min.y(), t.max.x(), t.max.y()};
            need(t.min.x() >= 0 && t.min.y() >= 0 && t.max.x() <= 256 && t.max.y() <= 256, "The tower for color changes doesn't fit on the plate. Use fewer or smaller models.");
            for (const auto& b : places) need(t.min.x() >= b.max.x() || t.max.x() <= b.min.x() || t.min.y() >= b.max.y() || t.max.y() <= b.min.y(), "The tower for color changes would touch a model. Use fewer or smaller models.");
        }
        progress(95, "Writing the print file");
        GCodeProcessorResult result;
        print.export_gcode(job.at("output"), &result, [&](const ThumbnailsParams& p) { ThumbnailsList l; for (const auto& s : p.sizes) l.push_back(render(model, (unsigned) s.x(), (unsigned) s.y(), colors)); return l; });
        stop_if_cancelled();
        // Last safety check on the finished file: the walls must be where the model is, and everything on the plate.
        std::vector<char> walls(places.size()); size_t last = 0; std::map<std::string, double> times;
        for (const auto& mv : result.moves) {
            if (mv.time[0] > 0) times[mv.type == EMoveType::Extrude ? ExtrusionEntity::role_to_string(mv.extrusion_role) : mv.type == EMoveType::Travel ? "Travel" : "Other"] += mv.time[0];
            if (mv.type != EMoveType::Extrude) continue;
            const Vec3f& p = mv.position;
            need(p.x() >= 0 && p.y() >= 0 && p.x() <= 256 && p.y() <= 256 && p.z() <= 257, "The sliced print would leave the build plate.");
            if (mv.extrusion_role != erExternalPerimeter) continue;
            auto in = [&](size_t i) { const auto& b = places[i]; return p.x() > b.min.x() - 1 && p.x() < b.max.x() + 1 && p.y() > b.min.y() - 1 && p.y() < b.max.y() + 1 && p.z() < b.max.z() + 1; };
            if (!in(last)) { size_t i = 0; while (i < places.size() && !in(i)) ++i; last = i < places.size() ? i : last; }
            walls[last] = 1;
            need(in(last), "The sliced print doesn't line up with the model.");
        }
        need(std::all_of(walls.begin(), walls.end(), [](char c) { return c; }), "The slicer left out one of the models.");
        // Never hand over a file that quietly ignored what was asked for.
        for (const auto& [key, value] : wanted) { const ConfigOption* b = print.full_print_config().option(key); need(b && b->serialize() == value, "The engine didn't accept the setting " + key + "."); }
        std::set<int> printed; for (const auto& mv : result.moves) if (mv.type == EMoveType::Extrude && mv.extrusion_role == erExternalPerimeter) printed.insert(mv.extruder_id + 1);
        need(std::includes(printed.begin(), printed.end(), used.begin(), used.end()), "A color would never be printed. Check the height of your color changes.");
        { const auto& st = result.print_statistics; out["changeSeconds"] = st.total_filament_load_time + st.total_filament_unload_time + st.total_tool_change_time; json g = json::array(); double sum = 0;
          for (size_t t = 0; t < tools; ++t) { const auto v = st.total_volumes_per_extruder.find(t); const double w = v == st.total_volumes_per_extruder.end() ? 0 : v->second / 1000 * config.option<ConfigOptionFloats>("filament_density")->get_at(t); g.push_back(w); sum += w; } out["used"] = g; }
        out["changes"] = result.print_statistics.total_filament_changes;
        { double g = 0; for (const auto& [t, v] : result.print_statistics.flush_per_filament) g += v / 1000 * config.option<ConfigOptionFloats>("filament_density")->get_at(t); out["flushed"] = g; }
        if (!print.get_conflict_string().empty()) notes.push_back(print.get_conflict_string());
        const auto& st = print.print_statistics();
        size_t layers = 0; for (auto* o : print.objects()) layers = std::max(layers, std::max(o->layer_count(), o->support_layers().size() ? o->layer_count() : 0));
        out["ok"] = true; out["layers"] = layers; out["grams"] = st.total_weight; out["meters"] = st.total_used_filament / 1000;
        out["seconds"] = (long) result.print_statistics.modes[0].time; out["supports"] = print.is_support_used(); out["notes"] = notes; out["times"] = times;
        progress(100, "Done");
    } catch (const CanceledException&) { out = {{"ok", false}, {"cancelled", true}}; }
    catch (const std::bad_alloc&) { out = {{"ok", false}, {"error", "The phone ran out of memory. Try a simpler model."}}; }
    catch (const std::exception& e) { out["ok"] = false; out["error"] = e.what(); }
    catch (...) { out["ok"] = false; out["error"] = "The slicer failed."; }
    return out.dump(-1, ' ', false, json::error_handler_t::replace);
}

/* Reads any supported model and writes one clean binary STL for the screen and the slicer.
   Shapes with far more detail than a 0.4 mm nozzle can print are thinned out, moving the surface by about 0.05 mm at most. */
namespace {
struct Described { json value; json merge_into(json base) const { base.update(value); return base; } };
/** Saves a model, whole and per color, and measures it. "inks" says which of the file's colors each part uses. */
Described describe_mesh(const std::map<int, TriangleMesh>& by, const std::vector<int>& order, const ConfigOptionStrings* colors, const std::string& path) {
    TriangleMesh mesh; json parts = json::array(), inks = json::array();
    for (const auto& [tool, m] : by) {
        mesh.merge(m); inks.push_back(std::find(order.begin(), order.end(), tool) - order.begin());
        if (by.size() > 1) {
            const std::string file = path + "." + std::to_string(parts.size() + 1) + ".stl"; TriangleMesh copy = m;
            need(store_stl(file.c_str(), &copy, true), "Couldn't save the model.");
            parts.push_back({{"file", file}, {"triangles", m.its.indices.size()}, {"color", colors && tool <= (int) colors->values.size() ? colors->values[tool - 1] : ""}});
        }
    }
    const auto& its = mesh.its; double overhang = 0; float low = 1e9f; for (const auto& v : its.vertices) low = std::min(low, v.z());
    for (const auto& f : its.indices) {
        const Vec3f &a = its.vertices[f[0]], &b = its.vertices[f[1]], &c = its.vertices[f[2]]; const Vec3f n = (b - a).cross(c - a); const float len = n.norm();
        if (len > 0 && n.z() / len < -0.77f && (a.z() + b.z() + c.z()) / 3 > low + 0.6f) overhang += len / 2;
    }
    TriangleMesh clean(its); need(store_stl(path.c_str(), &clean, true), "Couldn't save the model.");
    const auto size = clean.bounding_box().size();
    json r = {{"triangles", its.indices.size()}, {"overhang", overhang}, {"openEdges", its_num_open_edges(clean.its)}, {"size", {size.x(), size.y(), size.z()}}, {"inks", inks}};
    if (by.size() > 1) r["parts"] = parts;
    return {r};
}
/** Groups triangles that touch, then joins groups that share floor space (letters in a lid, a ring around a post), so only pieces lying apart come out separately. */
std::vector<std::map<int, TriangleMesh>> loose_pieces(const std::map<int, TriangleMesh>& by) {
    struct Hash { size_t operator()(const std::array<float, 3>& k) const { size_t h = 0; for (float f : k) h = h * 1000003u ^ std::hash<float>()(f); return h; } };
    std::unordered_map<std::array<float, 3>, int, Hash> ids; std::vector<int> up; std::vector<std::array<float, 4>> box;
    auto root = [&](int i) { while (up[i] != i) i = up[i] = up[up[i]]; return i; };
    std::map<int, std::vector<int>> at;
    for (const auto& [tool, m] : by) {
        auto& v = at[tool]; v.reserve(m.its.vertices.size());
        for (const auto& p : m.its.vertices) { const auto [it, fresh] = ids.try_emplace({p.x() + 0.f, p.y() + 0.f, p.z() + 0.f}, (int) up.size()); if (fresh) { up.push_back(it->second); box.push_back({p.x(), p.y(), p.x(), p.y()}); } v.push_back(it->second); }
        for (const auto& f : m.its.indices) for (int k : {1, 2}) { const int a = root(v[f[0]]), b = root(v[f[k]]); if (a != b) up[b] = a; }
    }
    stop_if_cancelled();
    std::vector<int> tops; for (int i = 0; i < (int) up.size(); ++i) { const int r = root(i); if (r == i) tops.push_back(i); }
    for (int i = 0; i < (int) up.size(); ++i) { const int r = root(i); auto& b = box[r]; const auto& c = box[i]; b = {std::min(b[0], c[0]), std::min(b[1], c[1]), std::max(b[2], c[2]), std::max(b[3], c[3])}; }
    if (tops.size() > 3000) return {};
    for (bool again = true; again;) {
        again = false;
        for (size_t i = 0; i < tops.size(); ++i) for (size_t j = i + 1; j < tops.size();) {
            auto &a = box[tops[i]], &b = box[tops[j]];
            if (a[0] < b[2] + .5f && b[0] < a[2] + .5f && a[1] < b[3] + .5f && b[1] < a[3] + .5f) {
                a = {std::min(a[0], b[0]), std::min(a[1], b[1]), std::max(a[2], b[2]), std::max(a[3], b[3])}; up[tops[j]] = tops[i]; tops.erase(tops.begin() + j); again = true;
            } else ++j;
        }
    }
    if (tops.size() < 2 || tops.size() > 20) return {};
    std::map<int, int> number; for (int t : tops) number.emplace(t, (int) number.size());
    std::vector<std::map<int, TriangleMesh>> out(tops.size());
    for (const auto& [tool, m] : by) {
        std::vector<indexed_triangle_set> part(tops.size()); std::vector<int> renamed(m.its.vertices.size(), -1); const auto& v = at[tool];
        for (const auto& f : m.its.indices) {
            auto& to = part[number.at(root(v[f[0]]))]; Vec3i32 g;
            for (int k = 0; k < 3; ++k) { int& n = renamed[f[k]]; if (n < 0) { n = (int) to.vertices.size(); to.vertices.push_back(m.its.vertices[f[k]]); } g[k] = n; }
            to.indices.push_back(g);
        }
        for (size_t n = 0; n < part.size(); ++n) if (!part[n].indices.empty()) out[n].emplace(tool, TriangleMesh(std::move(part[n])));
    }
    return out;
}
} // namespace

std::string lantern_prepare(const std::string& text, std::function<void(int, const std::string&)> progress) {
    std::unique_lock<std::mutex> one(g_job, std::try_to_lock);
    if (!one.owns_lock()) return R"({"ok":false,"error":"The slicer is busy."})";
    g_cancel = false; boost::log::core::get()->set_logging_enabled(false);
    json out = json::object();
    try {
        const json job = json::parse(text);
        progress(0, "Reading the model"); set_resources_dir(job.at("resources")); set_data_dir(job.at("temp")); set_temporary_dir(job.at("temp"));
        const std::string path = job.at("model"); Model model; DynamicPrintConfig project; bool bbl = false; PlateDataPtrs plates;
        if (boost::algorithm::iends_with(path, ".3mf")) {
            ConfigSubstitutionContext sub(ForwardCompatibilitySubstitutionRule::EnableSilent);
            try { model = Model::read_from_file(path, &project, &sub, LoadStrategy::AddDefaultInstances | LoadStrategy::LoadModel | LoadStrategy::LoadConfig, &plates, nullptr, &bbl); }
            catch (const std::exception&) { model = Model(); project.clear(); plates.clear(); }
        }
        if (model.objects.empty()) model = Model::read_from_file(path, nullptr, nullptr, LoadStrategy::AddDefaultInstances | LoadStrategy::LoadModel);
        // Which plate of the file each spot belongs to, so pieces can carry the plate's name ("With logo", "Without logo").
        std::vector<std::pair<BoundingBoxf3, int>> spots; json named = json::array();
        for (const auto* p : plates) {
            bool used = false;
            for (const auto& [id, at] : p->obj_inst_map) for (auto* o : model.objects) for (size_t i = 0; i < o->instances.size(); ++i)
                if (at.second > 0 && (int) o->instances[i]->loaded_id == at.second) { spots.emplace_back(o->instance_bounding_box(i), (int) named.size()); used = true; }
            if (used) named.push_back(p->plate_name);
        }
        release_PlateData_list(plates);
        // One mesh per filament the file asks for. Most files have just one.
        std::map<int, TriangleMesh> by; bool painted = false;
        for (auto* o : model.objects) for (auto* v : o->volumes) if (v->is_model_part()) {
            painted |= !v->mmu_segmentation_facets.empty();
            for (auto* i : o->instances) { TriangleMesh m = v->mesh(); m.transform(i->get_matrix() * v->get_matrix(), true); by[std::max(1, v->extruder_id())].merge(m); }
        }
        TriangleMesh mesh; for (const auto& [tool, m] : by) mesh.merge(m);
        need(!mesh.its.indices.empty(), "There's no printable shape in that file.");
        for (const auto& v : mesh.its.vertices) need(v.allFinite(), "That file is damaged.");
        stop_if_cancelled();
        const size_t before = mesh.its.indices.size(), limit = job.value("max_triangles", 500000);
        if (by.size() > 4) { by.clear(); by[1] = mesh; out["dropped"] = true; } // more colors than the Canvas holds
        if (before > limit * 12 / 10) {
            progress(30, "Simplifying the model"); mesh = TriangleMesh(); size_t done = 0;
            for (auto& [tool, m] : by) {
                auto& its = m.its; const size_t n = its.indices.size(); const uint32_t keep = (uint32_t) std::max<size_t>(100, limit * n / before);
                its_merge_vertices(its); its_remove_degenerate_faces(its);
                float error = 0.002f; // squared distance: stops before moving the surface about 0.05 mm
                its_quadric_edge_collapse(its, keep, &error, [] { stop_if_cancelled(); }, [&](int p) { progress(30 + (int) ((done + n * p / 100) * 60 / before), "Simplifying the model"); });
                done += n; mesh.merge(TriangleMesh(its));
            }
        }
        const auto* colors = project.option<ConfigOptionStrings>("filament_colour"); std::vector<int> order; for (const auto& [tool, m] : by) order.push_back(tool);
        out = describe_mesh(by, order, colors, job.at("output")).merge_into(out);
        // Files often hold several loose pieces, sometimes laid out for a bigger plate or for two. Each one can become a model of its own.
        const auto groups = loose_pieces(by);
        if (groups.size() >= 2 && groups.size() <= 20) {
            json pieces = json::array();
            for (const auto& g : groups) {
                json piece = describe_mesh(g, order, colors, job.at("output").get<std::string>() + ".g" + std::to_string(pieces.size() + 1) + ".stl").value;
                BoundingBoxf3 b; for (const auto& [tool, m] : g) b.merge(m.bounding_box()); const Vec3d c = b.center();
                for (const auto& [at, plate] : spots) if (c.x() >= at.min.x() && c.x() <= at.max.x() && c.y() >= at.min.y() && c.y() <= at.max.y()) { piece["plate"] = plate; break; }
                pieces.push_back(piece);
            }
            out["pieces"] = pieces; if (named.size() > 1) out["plates"] = named;
        }
        out["painted"] = painted; out["ok"] = true; out["original"] = before;
        progress(100, "Done");
    } catch (const CanceledException&) { out = {{"ok", false}, {"cancelled", true}}; }
    catch (const std::bad_alloc&) { out = {{"ok", false}, {"error", "The phone ran out of memory. Try a simpler model."}}; }
    catch (const std::exception& e) { out = {{"ok", false}, {"error", e.what()}}; }
    catch (...) { out = {{"ok", false}, {"error", "Couldn't read that model."}}; }
    return out.dump(-1, ' ', false, json::error_handler_t::replace);
}

/* Finds the way up that needs the least support, like the desktop's Auto Orient. Job: model (a clean STL), matrix. Result: matrix. */
std::string lantern_orient(const std::string& text, std::function<void(int, const std::string&)> progress) {
    std::unique_lock<std::mutex> one(g_job, std::try_to_lock);
    if (!one.owns_lock()) return R"({"ok":false,"error":"The slicer is busy."})";
    json out;
    try {
        const json job = json::parse(text); progress(10, "Finding the best way up");
        TriangleMesh mesh; need(mesh.ReadSTLFile(job.at("model").get<std::string>().c_str()), "Couldn't read the model.");
        const auto m = job.at("matrix").get<std::vector<double>>(); need(m.size() == 9, "Bad rotation.");
        Transform3d place = Transform3d::Identity(); for (int r = 0; r < 3; ++r) for (int c = 0; c < 3; ++c) place(r, c) = m[r * 3 + c];
        mesh.transform(place, true);
        orientation::OrientMeshs items(1); auto& item = items[0]; item.mesh = std::move(mesh);
        orientation::OrientParams params; params.min_volume = false; params.parallel = true;
        params.progressind = [](unsigned, std::string) {}; params.stopcondition = [] { return false; }; // called without checking
        orientation::orient(items, {}, params);
        const Eigen::Matrix3d r = item.rotation_matrix * place.linear();
        need(r.allFinite() && std::fabs(item.rotation_matrix.determinant() - 1) < 1e-3, "Couldn't find a better position.");
        std::vector<double> v; for (int i = 0; i < 9; ++i) v.push_back(r(i / 3, i % 3));
        out = {{"ok", true}, {"matrix", v}};
    } catch (const std::exception& e) { out = {{"ok", false}, {"error", e.what()}}; }
    catch (...) { out = {{"ok", false}, {"error", "Couldn't find a better position."}}; }
    return out.dump(-1, ' ', false, json::error_handler_t::replace);
}

#ifdef LANTERN_DESCRIBE
/* Development only: what the engine sees in a project file. */
std::string lantern_inspect(const std::string& text) {
    const json job = json::parse(text); set_resources_dir(job.at("resources")); set_data_dir(job.at("temp")); set_temporary_dir(job.at("temp"));
    DynamicPrintConfig c; ConfigSubstitutionContext sub(ForwardCompatibilitySubstitutionRule::EnableSilent); bool bbl = false;
    Model m = Model::read_from_file(job.at("model").get<std::string>(), &c, &sub, LoadStrategy::LoadModel | LoadStrategy::LoadConfig, nullptr, nullptr, &bbl);
    json out = {{"project", bbl}};
    for (auto* o : m.objects) { json v; for (auto* p : o->volumes) { auto b = p->mesh().transformed_bounding_box(o->instances[0]->get_matrix() * p->get_matrix()); v.push_back({{"name", p->name}, {"extruder", p->extruder_id()}, {"min", {b.min.x(), b.min.y(), b.min.z()}}, {"max", {b.max.x(), b.max.y(), b.max.z()}}}); } out["objects"].push_back({{"name", o->name}, {"parts", v}}); }
    return out.dump();
}
/* Desktop build step only: every setting's name, limits, choices and help, and what each preset sets it to. */
std::string lantern_describe(const std::string& text) {
    const json job = json::parse(text); json out;
    set_resources_dir(job.at("resources")); set_data_dir(job.at("temp")); set_temporary_dir(job.at("temp")); boost::log::core::get()->set_logging_enabled(false);
    PresetBundle presets; load_presets(presets, job.at("resources"), true);
    for (const auto& k : job.at("keys")) {
        const auto* d = print_config_def.get(k.get<std::string>()); if (!d) { fprintf(stderr, "no such setting %s\n", k.get<std::string>().c_str()); continue; }
        json j = {{"label", d->full_label.empty() ? d->label : d->full_label}, {"tip", d->tooltip}, {"unit", d->sidetext}, {"type", (int) d->type}, {"mode", (int) d->mode}};
        if (d->min > -1e30f) j["min"] = d->min; if (d->max < 1e30f) j["max"] = d->max;
        if (!d->enum_values.empty()) { j["values"] = d->enum_values; j["labels"] = d->enum_labels; }
        if (d->default_value) j["default"] = d->default_value->serialize();
        out["defs"][k.get<std::string>()] = j;
    }
    for (auto [list, name] : {std::pair<PresetCollection*, const char*>{&presets.prints, "process"}, {&presets.filaments, "filament"}}) for (size_t i = 0; i < list->size(); ++i) {
        auto& p = list->preset(i); for (const auto& k : job.at("keys")) if (auto* o = p.config.option(k.get<std::string>())) out[name][p.name][k.get<std::string>()] = o->serialize();
    }
    return out.dump(-1, ' ', false, json::error_handler_t::replace);
}
#endif
