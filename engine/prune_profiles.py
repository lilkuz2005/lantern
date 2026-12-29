"""Copies Elegoo's official Centauri Carbon 2 presets for every nozzle, everything they inherit from, and the filament library ElegooSlicer
shares between printers, into one small folder. filaments.json tells the app what each filament is and which nozzles offer it."""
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
SIZES = ('0.2', '0.4', '0.6', '0.8'); N = {f'Elegoo Centauri Carbon 2 {z} nozzle': z for z in SIZES}
d['machine_model_list'] = [m for m in d['machine_model_list'] if m['name'] == 'Elegoo Centauri Carbon 2']
d['machine_list'] = closure(d['machine_list'], lambda n: n in N)
def usable(items):
    by = {i['name']: i['sub_path'] for i in items}
    def compat(n):
        while n in by:
            j = load(by[n])
            if 'compatible_printers' in j: return j['compatible_printers']
            n = j.get('inherits')
        return []
    return lambda n: load(by[n]).get('instantiation') == 'true' and bool(N.keys() & set(compat(n)))
d['process_list'] = closure(d['process_list'], usable(d['process_list']))
d['filament_list'] = closure(d['filament_list'], usable(d['filament_list']))
shutil.rmtree(dst, ignore_errors=True); os.makedirs(dst + '/profiles')
json.dump(d, open(dst + '/profiles/Elegoo.json', 'w'))
for k in ('machine_model_list', 'machine_list', 'process_list', 'filament_list'):
    for i in d[k]:
        o = dst + '/profiles/Elegoo/' + i['sub_path']; os.makedirs(os.path.dirname(o), exist_ok=True); shutil.copy(V + i['sub_path'], o)
shutil.copytree(R + 'info', dst + '/info')
for k in ('process_list', 'filament_list'): print(k, len(d[k]), [i['name'] for i in d[k] if '@' in i['name']])

# The shared library. Presets for one brand's printer and Elegoo's untuned copies are left out, like the desktop app hides them.
L = R + 'profiles/OrcaFilamentLibrary'; lib = json.load(open(L + '.json'))
def flat(by, base):
    files = {i['name']: json.load(open(base + '/' + i['sub_path'])) for i in by}
    def full(n):
        j = files[n]; return {**(full(j['inherits']) if j.get('inherits') in files else {}), **j}
    return {n: full(n) for n in files if files[n].get('instantiation') == 'true'}
own = flat(d['filament_list'], V); shared = flat(lib['filament_list'], L); short = lambda n: n.split(' @')[0]; index = []
for n, j in own.items(): index.append({'name': n, 'type': j['filament_type'][0], 'nozzles': [z for k, z in N.items() if k in j['compatible_printers']]})
for n, j in shared.items():
    if j.get('compatible_printers') or n.startswith('Elegoo '): continue
    taken = {z for i in index if short(i['name']) == short(n) for z in i['nozzles']}
    if left := [z for z in SIZES if z not in taken]: index.append({'name': n, 'type': j['filament_type'][0], 'nozzles': left})
names = {i['name'] for i in index}; items = lib['filament_list']; by = {i['name']: i for i in items}; keep = set()
for n in names & set(by):
    while n and n not in keep: keep.add(n); n = json.load(open(L + '/' + by[n]['sub_path'])).get('inherits')
lib['filament_list'] = [i for i in items if i['name'] in keep]
json.dump(lib, open(dst + '/profiles/OrcaFilamentLibrary.json', 'w'))
for i in lib['filament_list']:
    o = dst + '/profiles/OrcaFilamentLibrary/' + i['sub_path']; os.makedirs(os.path.dirname(o), exist_ok=True); json.dump(json.load(open(L + '/' + i['sub_path'])), open(o, 'w'), separators=(',', ':'), ensure_ascii=False)
json.dump(index, open(dst + '/filaments.json', 'w'), separators=(',', ':'), ensure_ascii=False)
print(len(index), 'filaments, per nozzle', {z: sum(z in i['nozzles'] for i in index) for z in SIZES})

# How much to flush between two colors, exactly as the desktop app works it out.
shutil.copytree(R + 'flush', dst + '/flush', dirs_exist_ok=True)
shutil.copytree(V + 'flush', dst + '/profiles/Elegoo/flush', dirs_exist_ok=True)
