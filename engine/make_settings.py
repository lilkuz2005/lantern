"""Builds the app's settings list: ElegooSlicer's own pages and groups (read from Tab.cpp), plus names, limits, help and preset values from the engine.
usage: make_settings.py ElegooSlicer-folder resources-folder slicecli-command output.json"""
import json, re, subprocess, sys, tempfile
src, res, cli, dst = sys.argv[1:5]
tab = open(src + '/src/slic3r/GUI/Tab.cpp', errors='replace').read()
# Not offered: needs several filaments, runs scripts or raw G-code, names files, or has no effect on the CC2.
SKIP = re.compile(r'filament$|filament_id$|prime_|wipe_tower|flush_|timelapse|post_process|gcode|filename|notes|interlocking|mmu_|ooze|standby|single_extruder|small_area_infill_flow_compensation_model|exclude_object|reduce_infill_retraction|different_ext|rotate_template|not_for_body|preheat_|tower_interface|interface_shells')
FIL = [('Temperature', 'nozzle_temperature_initial_layer nozzle_temperature textured_plate_temp_initial_layer textured_plate_temp'),
       ('Flow', 'filament_flow_ratio enable_pressure_advance pressure_advance filament_max_volumetric_speed filament_shrink'),
       ('Cooling', 'close_fan_the_first_x_layers full_fan_speed_layer fan_min_speed fan_cooling_layer_time fan_max_speed slow_down_layer_time slow_down_for_layer_cooling slow_down_min_speed dont_slow_down_outer_wall enable_overhang_bridge_fan overhang_fan_threshold overhang_fan_speed additional_cooling_fan_speed'),
       ('Cost', 'filament_density filament_cost')]
pages = []
for l in re.search(r'^void TabPrint::build\(\).*?^}', tab, re.S | re.M)[0].split('\n'):
    if l.strip().startswith('//'): continue
    if m := re.search(r'add_options_page\(L\("([^"]+)', l): pages.append({'name': m[1], 'groups': []})
    elif m := re.search(r'new_optgroup\(L\("([^"]+)', l): pages[-1]['groups'].append({'name': m[1], 'keys': []})
    elif m := re.search(r'(?:append_single_option_line|get_option)\(\s*"([a-z_0-9]+)', l):
        if not SKIP.search(m[1]) and m[1] not in [k for p in pages for g in p['groups'] for k in g['keys']]: pages[-1]['groups'][-1]['keys'].append(m[1])
pages.append({'name': 'Filament', 'filament': True, 'groups': [{'name': n, 'keys': k.split()} for n, k in FIL]})
keys = [k for p in pages for g in p['groups'] for k in g['keys']]
tmp = tempfile.mkdtemp(); job = tmp + '/job.json'; json.dump({'resources': res, 'temp': tmp, 'keys': keys}, open(job, 'w'))
d = json.loads(subprocess.run(cli.split() + [job, 'describe'], capture_output=True, text=True, check=True).stdout.strip().split('\n')[-1])
CAP = {'nozzle_temperature': (150, 320), 'nozzle_temperature_initial_layer': (150, 320), 'textured_plate_temp': (0, 110), 'textured_plate_temp_initial_layer': (0, 110)}
NAME = {'textured_plate_temp': 'Bed', 'textured_plate_temp_initial_layer': 'Bed, first layer', 'nozzle_temperature': 'Nozzle', 'nozzle_temperature_initial_layer': 'Nozzle, first layer',
        'fan_min_speed': 'Lowest fan speed', 'fan_max_speed': 'Highest fan speed', 'fan_cooling_layer_time': 'Lowest fan speed when a layer takes', 'slow_down_layer_time': 'Highest fan speed when a layer takes',
        'close_fan_the_first_x_layers': 'Layers without cooling', 'overhang_1_4_speed': 'Overhang 10 to 25%', 'overhang_2_4_speed': 'Overhang 25 to 50%', 'overhang_3_4_speed': 'Overhang 50 to 75%', 'overhang_4_4_speed': 'Overhang 75 to 100%',
        'wall_loops': 'Walls', 'line_width': 'Default line width', 'enable_support': 'Supports', 'sparse_infill_density': 'Infill', 'sparse_infill_pattern': 'Infill pattern'}
NEEDS_PAINT = {'normal(manual)', 'tree(manual)', 'painted'}  # only make sense with painting, which the app doesn't have
TYPES = {1: 'number', 2: 'int', 3: 'text', 4: 'percent', 5: 'mixed', 8: 'bool', 9: 'choice'}
kept = {}
for k, v in d['defs'].items():
    t = TYPES.get(v['type'] & 0x3fff)
    if t is None or (t == 'text'): print('left out', k, v['type'], file=sys.stderr); continue
    if t == 'choice' and not v.get('values'): print('no choices', k, file=sys.stderr); continue
    v['type'] = t; v['tip'] = re.sub(r'\s+', ' ', v['tip']).strip().replace('OrcaSlicer', 'the slicer'); v['label'] = NAME.get(k, v['label'])
    if k in CAP: v['min'], v['max'] = CAP[k]
    if t == 'choice':
        both = [(a, b) for a, b in zip(v['values'], v['labels']) if a not in NEEDS_PAINT]; v['values'] = [a for a, _ in both]; v['labels'] = [b for _, b in both]
    v['unit'] = v['unit'].replace('℃', '°C').replace('money/kg', 'per kg')
    kept[k] = v
for p in pages:
    for g in p['groups']: g['keys'] = [k for k in g['keys'] if k in kept]
    p['groups'] = [g for g in p['groups'] if g['keys']]
pages = [p for p in pages if p['groups']]
def values(kind):
    return {n: {k: x for k, x in v.items() if k in kept and x != kept[k].get('default')} for n, v in d[kind].items() if not n.startswith('Default') and not n.endswith('@base')}
json.dump({'pages': pages, 'defs': kept, 'process': values('process'), 'filament': values('filament')}, open(dst, 'w'), separators=(',', ':'), ensure_ascii=False)
print(len(kept), 'settings on', [(p['name'], sum(len(g['keys']) for g in p['groups'])) for p in pages])
