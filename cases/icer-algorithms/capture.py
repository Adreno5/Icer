"""Capture current Icer internals without replacing its controller or physics."""
import hashlib
import json
from pathlib import Path
from playwright.sync_api import sync_playwright

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent.parent
SOURCE = ROOT / 'oscillation_map.json'
DATA = json.loads(SOURCE.read_text(encoding='utf-8'))
DATA['information'] = {'enabled': True, 'layers': dict.fromkeys(
    ['direction', 'slip', 'velocity', 'clearance', 'thrust', 'cumulative', 'search',
     'rotation', 'projection', 'curvature', 'chord', 'contacts', 'acceleration', 'coast'], True)}

with sync_playwright() as pw:
    browser = pw.chromium.launch(headless=True)
    page = browser.new_page(viewport={'width': 1920, 'height': 1080})
    page.set_default_timeout(180_000)
    page.goto((ROOT / 'index.html').as_uri())
    result = page.evaluate('''data => {
      const lab = iceBoatLab;
      lab.importData(data);
      document.getElementById('rate').value = '';
      document.getElementById('auto-run').click();
      const frames = [];
      const take = () => {
        const state = lab.getState(), view = lab.getView();
        const solver = lab.getInformation().solver;
        const p = view.route.p;
        const chord = Array.from({length: 17}, (_, i) => {
          const x = state.x+(p.x-state.x)*i/16;
          const z = state.z+(p.z-state.z)*i/16;
          return {x,z,safe:lab.hullOnIce(x,z)};
        });
        let coastState = {...state};
        const coast = Array.from({length:24}, () => {
          coastState = IceBoatPhysics26_2.step(coastState,
            {w:false,a:false,s:false,d:false},lab.terrainAt);
          return {...coastState,safe:lab.hullOnIce(coastState.x,coastState.z)};
        });
        frames.push({state, route:view.route, solver, chord, coast,
          onIce:lab.hullOnIce(state.x,state.z), playing:view.playing});
      };
      take();
      while(lab.getView().playing && frames.length<3000) {lab.autoTick();take();}
      const length = lab.getView().route.length;
      const route=[];
      for(let s=0;s<length;s+=.3) route.push(lab.sampleRoute(s));
      route.push(lab.sampleRoute(length));
      return {frames,route,length,source:'oscillation_map.json',map:lab.exportData()};
    }''', DATA)
    page.screenshot(path=str(HERE / 'reference-workbench.png'))
    browser.close()

result['sourceSha256'] = hashlib.sha256((ROOT / 'index.html').read_bytes()).hexdigest()
result['summary'] = {'ticks': result['frames'][-1]['state']['tick'],
    'finished': not result['frames'][-1]['playing'],
    'offIceTicks': sum(not f['onIce'] for f in result['frames']),
    'maxError': max(f['route']['projection']['distance'] for f in result['frames'])}
assert result['summary']['finished'], 'Drive must finish, rather than showing a truncated trace'
assert result['summary']['offIceTicks'] == 0, 'This representative run must remain on ice'
assert all(f['solver'] and f['solver']['evaluations'] for f in result['frames'])
(HERE/'trace.json').write_text(json.dumps(result,ensure_ascii=False,separators=(',',':')),encoding='utf-8')
print(json.dumps(result['summary']), 'length', round(result['length'],2), flush=True)
ranked=sorted(result['frames'][10:-10],key=lambda f:
    abs(f['route']['debug']['yawError']) * min(1,abs(f['solver']['sideThrust'])/.025),reverse=True)
for f in ranked[::max(1,len(ranked)//12)][:12]:
    s=f['solver']
    print('tick',f['state']['tick'],'yawError',round(f['route']['debug']['yawError'],2),
        'side',round(s['sideThrust'],4),'W duty',round(s['duty'],3),'turn',s['turnThrust']['ticks'],
        'samples',len(s['turnThrust']['samples']), 'bestW',s['bestW'],flush=True)

