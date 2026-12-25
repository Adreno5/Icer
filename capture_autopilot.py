"""Capture real per-tick controller decisions from index.html for the Manim film.

Runs the existing iceBoatLab API in headless Chromium; does not reimplement autoControl.
"""
import json
from pathlib import Path

from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parent
SOURCE = ROOT / 'oscillation_map.json'
OUTPUT = ROOT / 'autopilot_trajectory.json'

with sync_playwright() as p:
    browser = p.chromium.launch(headless=True)
    page = browser.new_page(viewport={'width': 1280, 'height': 720})
    page.set_default_timeout(180_000)
    page.goto((ROOT / 'index.html').as_uri())
    data = json.loads(SOURCE.read_text(encoding='utf-8'))
    page.evaluate('(data) => iceBoatLab.importData(data)', data)
    page.locator('#auto-run').click()
    result = page.evaluate('''(count) => {
      const lab = iceBoatLab;
      const frames = [];
      const capture = () => {
        const view = lab.getView();
        const state = lab.getState();
        const row = lab.exportData().sequence.at(-1);
        frames.push({state, projection: view.route.projection,
          target: view.route.p, progress: view.route.progress,
          demand: view.route.demand,
          debug: view.route.debug, keys: row ? {w:row.w,a:row.a,s:row.s,d:row.d} : {},
          playing: view.playing});
      };
      capture();
      for(let i=0;i<count && lab.getView().playing;i++) {
        lab.autoTick();
        capture();
      }
      const length = lab.getView().route.length;
      const route = [];
      for(let s=0;s<=length;s+=0.35) route.push(lab.sampleRoute(s));
      route.push(lab.sampleRoute(length));
      return {source: 'oscillation_map.json', frames, route, length};
    }''', 360)
    browser.close()

assert len(result['frames']) > 80, 'Need a real driven segment, not only a reset frame'
assert all('debug' in frame for frame in result['frames'])
OUTPUT.write_text(json.dumps(result, ensure_ascii=False, separators=(',', ':')), encoding='utf-8')
print(f"{OUTPUT}: {len(result['frames'])} ticks, route {result['length']:.1f} blocks")
for tick in (40, 80, 120, 180, 240, 300, 360):
    if tick < len(result['frames']):
        f = result['frames'][tick]
        print(f"t={tick} p={f['progress']:.1f} pos=({f['state']['x']:.1f},{f['state']['z']:.1f}) v={__import__('math').hypot(f['state']['vx'],f['state']['vz']):.2f} keys={f['keys']}")
