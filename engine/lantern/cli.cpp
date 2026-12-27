#include "engine.h"
#include <cstdio>
#include <fstream>
#include <iterator>
int main(int c, char** v) {
    std::ifstream f(v[1]); std::string job((std::istreambuf_iterator<char>(f)), {});
    const std::string mode = c > 2 ? v[2] : "slice";
    if (mode == "describe") { puts(lantern_describe(job).c_str()); return 0; }
    if (mode == "inspect") { puts(lantern_inspect(job).c_str()); return 0; }
    auto r = (mode == "prepare" ? lantern_prepare : mode == "orient" ? lantern_orient : lantern_slice)(job, [](int p, const std::string& m) { fprintf(stderr, "%3d%% %s\n", p, m.c_str()); });
    puts(r.c_str()); return r.find("\"ok\":true") == std::string::npos;
}
