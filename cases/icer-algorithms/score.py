"""An original synthetic score, authored from the composition's causal events."""
import json
import sys
from pathlib import Path
import numpy as np
from playwright.sync_api import sync_playwright

HERE=Path(__file__).resolve().parent
sys.path.insert(0,r'C:\Users\Adreno\.agents\skills\onetake\scripts')
from sfx_palette import Score,SR,air,glass,wood,sub,lp

with sync_playwright() as p:
    browser=p.chromium.launch(headless=True)
    page=browser.new_page()
    page.goto((HERE/'comp.html').as_uri())
    page.evaluate('window.__ready')
    events=page.evaluate('window.__events()')
    browser.close()
(HERE/'sound-events.json').write_text(json.dumps(events,indent=2),encoding='utf-8')
score=Score(dur=32,T60=.8)
for i,event in enumerate(events):
    kind=event['kind'];pan=(event['x']-960)/960*.45
    if kind=='air':
        sound=air(.62,180,2200,1.1,.45);gain=.33
    elif kind=='glass':
        sound=glass([392,523.25,587.33,659.25][i%4],.75,.38);gain=.19
    elif kind=='wood':
        sound=wood(180+i*3,.14);gain=.3
    else:
        sound=sub(52,.85);gain=.35
    score.place(sound,event['t'],gain= gain,pan=pan,send=.4)

# A restrained chord bed from original sine synthesis, not a downloaded track.
# It supports computation and the final accelerated drive; rests remain quiet.
def pad(dur,notes):
    t=np.arange(round(dur*SR))/SR
    envelope=np.minimum(t/.55,1)*np.minimum((dur-t)/.9,1)
    sig=np.zeros(len(t))
    for j,freq in enumerate(notes):
        sig+=((np.sin(2*np.pi*freq*t)+.16*np.sin(2*np.pi*freq*2*t))*
            (1+.09*np.sin(2*np.pi*(.19+j*.04)*t+j))/len(notes))
    return lp(sig*envelope,1200)

for start,dur,notes in [(6.65,3.2,[146.83,220,293.66]),
    (10.75,3.55,[146.83,196,293.66]),(15.2,2.1,[146.83,174.61,220]),
    (21,4.5,[146.83,220,349.23])]:
    score.place(pad(dur,notes),start,gain=.055,pan=0,send=.65)

score.write(str(HERE/'score.wav'),peak_db=-7.5)
(HERE/'audio-license.txt').write_text(
    'Audio is original, procedural synthesis created for this film. '
    'No downloaded music, recorded samples, or third-party copyrighted song is used.\n'
    'Synthesis helpers: Patrick / onetake, PolyForm Noncommercial 1.0.0.\n',encoding='utf-8')

