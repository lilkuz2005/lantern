"""Copies Elegoo's official Centauri Carbon 2 (0.4 mm nozzle) presets, and everything they inherit from, into one small folder."""
import json, os, shutil, sys
src, dst = sys.argv[1:3]
R = src + '/resources/'
d = json.load(open(R + 'profiles/Elegoo.json')); V = R + 'profiles/Elegoo/'
load = lambda p: json.load(open(V + p))
def closure(items, want):
    by = {i['name']: i['sub_path'] for i in items}; keep = set(); todo = [n for n in by if want(n)]
    while todo:
        n = todo.pop()
        if n in keep: continue
        if n not in by: print('missing parent', n); continue
        keep.add(n); j = load(by[n]); todo += [x for x in [j.get('inherits')] if x]; todo += [x for x in j.get('include', [])]
    return [i for i in items if i['name'] in keep]
N = 'Elegoo Centauri Carbon 2 0.4 nozzle'
d['machine_model_list'] = [m for m in d['machine_model_list'] if m['name'] == 'Elegoo Centauri Carbon 2']
d['machine_list'] = closure(d['machine_list'], lambda n: n == N)
def usable(items):
    by = {i['name']: i['sub_path'] for i in items}
    def compat(n):
        while n in by:
            j = load(by[n])
            if 'compatible_printers' in j: return j['compatible_printers']
            n = j.get('inherits')
        return []
    return lambda n: load(by[n]).get('instantiation') == 'true' and N in compat(n)
d['process_list'] = closure(d['process_list'], usable(d['process_list']))
d['filament_list'] = closure(d['filament_list'], usable(d['filament_list']))
shutil.rmtree(dst, ignore_errors=True); os.makedirs(dst + '/profiles')
json.dump(d, open(dst + '/profiles/Elegoo.json', 'w'))
for k in ('machine_model_list', 'machine_list', 'process_list', 'filament_list'):
    for i in d[k]:
        o = dst + '/profiles/Elegoo/' + i['sub_path']; os.makedirs(os.path.dirname(o), exist_ok=True); shutil.copy(V + i['sub_path'], o)
shutil.copytree(R + 'info', dst + '/info')
for k in ('process_list', 'filament_list'): print(k, len(d[k]), [i['name'] for i in d[k] if '@' in i['name']])

# How much to flush between two colors, exactly as the desktop app works it out.
import shutil as _sh
_sh.copytree('../ref/ElegooSlicer/resources/flush', 'res/flush', dirs_exist_ok=True)
_sh.copytree('../ref/ElegooSlicer/resources/profiles/Elegoo/flush', 'res/profiles/Elegoo/flush', dirs_exist_ok=True)
