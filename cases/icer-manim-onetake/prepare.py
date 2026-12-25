"""Prepare real Icer telemetry, local fonts, and Manim-like mathematical artwork."""
import json
from pathlib import Path
import matplotlib
matplotlib.use('Agg')
import matplotlib.pyplot as plt

HERE = Path(__file__).resolve().parent
data = json.loads((HERE / 'trace.json').read_text(encoding='utf-8'))
film = {k: data[k] for k in ['frames', 'route', 'length', 'summary', 'sourceSha256']}
film['tiles'] = data['map']['tiles']
(HERE / 'data.js').write_text('window.ICER_DATA=' + json.dumps(film, ensure_ascii=False, separators=(',', ':')) + ';\n', encoding='utf-8')
look = {
    'name': 'icer-manim', 'from': 'User-selected one continuous boat, Manim animation style',
    'color': {'ground': '#111418', 'deep': '#0d1014', 'card': '#191e25', 'line': '#38424d',
              'mute': '#a6b1be', 'ink': '#f4f5f7', 'accent': '#69d4e3', 'accent2': '#ffd166'},
    'type': {'display': {'face': 'Geist', 'weight': 550, 'tracking': -.03},
             'text': {'face': 'Geist', 'weight': 450, 'tracking': -.01},
             'mono': {'face': 'Geist Mono', 'weight': 450, 'tracking': 0}}
}
(HERE / 'look.json').write_text(json.dumps(look, indent=2), encoding='utf-8')
plt.rcParams.update({'mathtext.fontset': 'stix', 'svg.fonttype': 'path'})
equations = {
    'velocity': r'$\mathbf{v}_{k+1}=F\mathbf{v}_k+u_k\mathbf{H}(\psi_{k+1})$',
    'side': r'$a_{\perp}=v_{\parallel}^{2}\kappa-\frac{K_p e}{\tau^{2}}-\frac{K_d v_{\perp}}{\tau}$',
    'duty': r'$d_W=\min\!\left(1,\frac{|a_{\perp}|\,n}{\sum_{i=1}^{n}\max(0,\Delta v_{\perp,i})}\right)$',
    'omega': r'$\omega_{k+1}=F\omega_k+D_k-A_k$',
    'projection': r'$Q=B(s^*)\quad s^*=\arg\min_s\Vert B(s)-X\Vert^{2}$',
}
for name, formula in equations.items():
    fig = plt.figure(figsize=(10, 1.4), dpi=150)
    fig.text(.02, .35, formula, fontsize=34, color='#f4f5f7')
    fig.savefig(HERE / 'assets' / (name + '.svg'), transparent=True, bbox_inches='tight', pad_inches=.02)
    plt.close(fig)
print('Prepared', len(data['frames']), 'real states and', len(equations), 'vector equations')
