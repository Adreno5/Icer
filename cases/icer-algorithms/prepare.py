"""Bundle captured data and the selected visual look for a portable composition."""
import json
import shutil
from pathlib import Path

HERE = Path(__file__).resolve().parent
SKILL = Path(r'C:\Users\Adreno\.agents\skills\onetake')
data = json.loads((HERE/'trace.json').read_text(encoding='utf-8'))

def compact(value):
    if isinstance(value, float):
        return float(f'{value:.8g}')
    if isinstance(value, list):
        return [compact(x) for x in value]
    if isinstance(value, dict):
        return {key: compact(x) for key, x in value.items()}
    return value

film = {'frames': data['frames'], 'route': data['route'], 'tiles': data['map']['tiles'],
        'length': data['length'], 'summary': data['summary'], 'sourceSha256': data['sourceSha256']}
(HERE/'data.js').write_text('window.ICER_DATA='+json.dumps(compact(film),ensure_ascii=False,separators=(',',':'))+';\n',encoding='utf-8')
shutil.copyfile(SKILL/'lib/motion.js', HERE/'motion.js')
shutil.copyfile(SKILL/'looks/fonts/LICENSES.txt', HERE/'assets/Geist-LICENSES.txt')
look = {'name': 'ice-solver', 'from': 'IceBoatPhysicsLab / Icer control internals',
        'color': {'ground': '#06131e', 'deep': '#030b12', 'card': '#0b2232', 'line': '#254252',
                  'mute': '#92aebb', 'ink': '#edf6f9', 'accent': '#5dd7ee', 'accent2': '#f6c674'},
        'type': {'display': {'face': 'Geist', 'weight': 600, 'tracking': -.04},
                 'text': {'face': 'Geist', 'weight': 450, 'tracking': -.01},
                 'mono': {'face': 'Geist Mono', 'weight': 450, 'tracking': .02}}}
(HERE/'look.json').write_text(json.dumps(look,ensure_ascii=False,indent=2),encoding='utf-8')
print('Bundled', len(data['frames']), 'states,',len(data['map']['tiles']),'tiles')

