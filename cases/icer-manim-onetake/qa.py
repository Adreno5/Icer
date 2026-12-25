"""Check physical replay, drawn numerical claims, and seek determinism."""
import hashlib
import json
import math
from pathlib import Path
from playwright.sync_api import sync_playwright
HERE=Path(__file__).resolve().parent
ROOT=HERE.parent.parent
data=json.loads((HERE/'trace.json').read_text(encoding='utf-8'))
assert hashlib.sha256((ROOT/'index.html').read_bytes()).hexdigest()==data['sourceSha256']
s=data['frames'][83]['solver']
assert len(s['evaluations'])==35
assert len(s['turnThrust']['samples'])==28
assert s['bestW']['cost']==min(x['cost'] for x in s['evaluations'])
assert math.isclose(sum(max(0,x['side']) for x in s['turnThrust']['samples']),s['turnThrust']['availableSide'],abs_tol=1e-12)
assert math.isclose(s['turnThrust']['requiredSide']/s['turnThrust']['availableSide'],s['turnThrust']['duty'],abs_tol=1e-12)
assert f"{s['turnThrust']['duty']*100:.1f}"=='85.4'
with sync_playwright() as p:
    br=p.chromium.launch(headless=True)
    pg=br.new_page(viewport={'width':1920,'height':1080})
    errors=[]
    pg.on('pageerror',lambda e:errors.append(str(e)))
    pg.goto((ROOT/'index.html').as_uri())
    replay=pg.evaluate('''data=>{
      iceBoatLab.importData(data.map);const exp=data.map;
      let state=exp.sequenceStart,phase=exp.sequenceStartPhase,tick=0;
      for(const row of exp.sequence)for(let i=0;i<row.units;i++){
        phase=(phase+1)%5;if(phase===0){
          state=IceBoatPhysics26_2.step(state,row,iceBoatLab.terrainAt);tick++;
          for(const key of ['tick','x','z','vx','vz','yaw','omega','friction'])
            if(state[key]!==data.frames[tick].state[key])throw Error('Replay mismatch '+tick+' '+key);
        }
      }return {ticks:tick,exact:true};
    }''',data)
    pg.goto((HERE/'comp.html').as_uri())
    pg.evaluate('window.__ready')
    hashes={}
    for t in [0,.7,2.3,3.8,6.7,8,10.8,13.8,16.9,18.7,22,25.7,27.5,29.5]:
        pg.evaluate('t=>window.__seek(t)',t)
        hashes[t]=hashlib.sha256(pg.screenshot()).hexdigest()
    for t in reversed(list(hashes)):
        pg.evaluate('t=>window.__seek(t)',t)
        assert hashlib.sha256(pg.screenshot()).hexdigest()==hashes[t],f'Non-deterministic frame {t}'
    for t in [i*.05 for i in range(601)]:
        track=pg.evaluate('t=>window.__track(t)',t)
        for name,box in track.items():
            for key in ['x','y','w','h','op']:
                assert math.isfinite(box[key]),('Non-finite geometry',t,name,key,box)
        b=track['boat']
        assert b['x']>=76 and b['y']>=245 and b['x']+b['w']<=1844 and b['y']+b['h']<=975,('Hull clipped',t,b)
    assert not errors,errors
    pg.evaluate('window.__seek(3.85)')
    pg.screenshot(path=str(HERE/'poster.png'))
    br.close()
report={'physicalReplay':replay,'seekDeterminism':{'frames':len(hashes),'exact':True},
        'framingSamples':601,'offIceTicks':data['summary']['offIceTicks'],
        'solver':{'candidates':35,'predictionTicks':28,'cumulativeDuty':s['turnThrust']['duty']},'pageErrors':errors}
(HERE/'qa.json').write_text(json.dumps(report,indent=2),encoding='utf-8')
print(json.dumps(report),flush=True)
