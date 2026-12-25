"""Verify frame determinism, physical replay, and solver numbers used in the film."""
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
assert len(s['evaluations'])==35 and len(s['searchRanges'])==30
assert len(s['turnThrust']['samples'])==28
assert s['bestW']['cost']==min(x['cost'] for x in s['evaluations'])
assert math.isclose(sum(max(0,x['side']) for x in s['turnThrust']['samples']),s['turnThrust']['availableSide'],abs_tol=1e-12)
assert math.isclose(s['turnThrust']['requiredSide']/s['turnThrust']['availableSide'],s['turnThrust']['duty'],abs_tol=1e-12)
assert all(x['safe'] for x in data['frames'][83]['chord'])
with sync_playwright() as pw:
    br=pw.chromium.launch(headless=True)
    pg=br.new_page(viewport={'width':1920,'height':1080})
    errors=[]
    pg.on('pageerror',lambda e:errors.append(str(e)))
    pg.goto((ROOT/'index.html').as_uri())
    replay=pg.evaluate('''data => {
      iceBoatLab.importData(data.map);
      const exp=data.map;let state=exp.sequenceStart,phase=exp.sequenceStartPhase,tick=0;
      for(const row of exp.sequence)for(let i=0;i<row.units;i++){
        phase=(phase+1)%5;
        if(phase===0){
          state=IceBoatPhysics26_2.step(state,row,iceBoatLab.terrainAt);tick++;
          const actual=data.frames[tick].state;
          for(const key of ['tick','x','z','vx','vz','yaw','omega','friction'])
            if(state[key]!==actual[key])throw Error('Physical replay mismatch '+tick+' '+key);
        }
      }
      return {ticks:tick,exact:true};
    }''',data)
    pg.goto((HERE/'comp.html').as_uri())
    pg.evaluate('window.__ready')
    hashes={}
    for t in [1,4.8,8.2,12.8,16.8,20,26.6,28.3,30]:
        pg.evaluate('t=>window.__seek(t)',t)
        hashes[t]=hashlib.sha256(pg.screenshot()).hexdigest()
    for t in reversed(list(hashes)):
        pg.evaluate('t=>window.__seek(t)',t)
        assert hashlib.sha256(pg.screenshot()).hexdigest()==hashes[t],f'Non-deterministic frame {t}'
    assert not errors,errors
    br.close()
report={'physicalReplay':replay,'seekDeterminism':{'frames':len(hashes),'exact':True},
    'solver':{'evaluations':35,'goldenIntervals':30,'predictedTicks':28,'bestCandidateVerified':True,
              'sideSumVerified':True,'WTurnDuty':s['turnThrust']['duty']},'pageErrors':errors}
(HERE/'qa.json').write_text(json.dumps(report,indent=2),encoding='utf-8')
print(json.dumps(report),flush=True)
