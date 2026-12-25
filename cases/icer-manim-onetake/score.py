"""Original quiet mathematical motion score, driven by the composition events."""
import json
import sys
from pathlib import Path
import numpy as np
from playwright.sync_api import sync_playwright
HERE=Path(__file__).resolve().parent
sys.path.insert(0,r'C:\Users\Adreno\.agents\skills\onetake\scripts')
from sfx_palette import Score,SR,air,glass,wood,sub,lp

with sync_playwright() as p:
    br=p.chromium.launch(headless=True)
    pg=br.new_page()
    pg.goto((HERE/'comp.html').as_uri())
    pg.evaluate('window.__ready')
    events=pg.evaluate('window.__events()')
    br.close()
(HERE/'sound-events.json').write_text(json.dumps(events,indent=2),encoding='utf-8')
score=Score(dur=30,T60=.55)
for i,e in enumerate(events):
    pan=(e['x']-960)/960*.4
    if e['kind']=='air':sound,gain=air(.48,160,1800,1.2,.45),.23
    elif e['kind']=='glass':sound,gain=glass([293.66,440,523.25,587.33][i%4],.6,.35),.15
    elif e['kind']=='wood':sound,gain=wood(145+i*3,.11),.24
    else:sound,gain=sub(49,.65),.26
    score.place(sound,e['t'],gain=gain,pan=pan,send=.3)

def pad(dur,notes):
    t=np.arange(round(dur*SR))/SR
    envelope=np.minimum(t/.45,1)*np.minimum((dur-t)/.6,1)
    sig=sum(np.sin(2*np.pi*f*t)+.12*np.sin(2*np.pi*f*2*t) for f in notes)/len(notes)
    return lp(sig*envelope,1050)

for start,dur,notes in [(1.0,2.45,[146.83,220,293.66]),(9.05,1.95,[146.83,196,293.66]),
                        (12.2,1.8,[146.83,220,329.63]),(19.4,5.45,[146.83,220,349.23])]:
    score.place(pad(dur,notes),start,gain=.045,pan=0,send=.55)
score.write(str(HERE/'score.wav'),peak_db=-7.5)
(HERE/'audio-license.txt').write_text('Original procedural synthesis created for this video. No downloaded music or external samples.\nSynthesis helpers: Patrick / onetake, PolyForm Noncommercial 1.0.0.\n',encoding='utf-8')
