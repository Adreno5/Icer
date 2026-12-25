import sys
from pathlib import Path
sys.path.insert(0, r'C:\Users\Adreno\.agents\skills\onetake\scripts')
from sfx_palette import Score, air, glass, wood, sub, bubble
out=Path(__file__).with_name('icer_autopilot.wav') if '__file__' in globals() else Path('cases/icer-autopilot-16s/icer_autopilot.wav')
s=Score(dur=16,T60=1.25)
# one room, sparse events aligned to the route's causal beats
s.place(glass(392,0.8,0.55),0.18,gain=0.22,pan=-0.25,send=0.55)
s.place(air(0.9,180,2400,1.2,0.52),1.35,gain=0.38,pan=-0.45,pan_to=0.2,send=0.45)
s.place(glass(523,0.75,0.5),2.08,gain=0.2,pan=0.3,send=0.5)
s.place(air(0.6,240,1800,1.1,0.45),4.15,gain=0.32,pan=-0.1,pan_to=0.5,send=0.4)
s.place(sub(58,0.85),5.0,gain=0.3,pan=0.0,send=0.5)
s.place(wood(210,0.12),7.05,gain=0.26,pan=-0.15,send=0.35)
s.place(bubble(620,0.3),8.25,gain=0.18,pan=0.35,send=0.3)
s.place(wood(190,0.1),9.62,gain=0.22,pan=-0.35,send=0.35)
s.place(glass(659,0.7,0.4),11.55,gain=0.22,pan=0.15,send=0.45)
s.place(sub(46,1.0),13.35,gain=0.42,pan=0.0,send=0.6)
s.place(air(0.75,500,1100,1.0,0.5),14.0,gain=0.18,pan=0.0,send=0.5)
s.write(str(out))
