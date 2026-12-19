import vm from 'node:vm';
import assert from 'node:assert/strict';

// Inert presentation surface only. No registered RAF/timer ever runs; autoTick is
// the only clock. Do not stub terrain, a control decision or any physics method.
class Element {
  constructor() {
    this.events = new Map(); this.style = {}; this.dataset = {}; this.value = '';
    this.classList = { add() {}, remove() {}, contains: () => false, toggle: (_k,v) => !!v };
  }
  addEventListener(kind, fn) { const list = this.events.get(kind) ?? []; list.push(fn); this.events.set(kind,list); }
  dispatchEvent(event) { for (const fn of this.events.get(event.type) ?? []) fn(event); }
  click() { assert(!this.disabled && this.events.has('click'), 'missing/disabled HTML button'); this.dispatchEvent({type:'click', target:this}); }
  setAttribute() {}
  getContext(kind) { assert.equal(kind, '2d'); return {setTransform() {}}; }
}
const excluded = new Set(['vendor/tf.min.js','vendor/tf-backend-webgpu.min.js','transformer_policy.js','deep_workbench.js']);
export function loadLab(html) {
  const elements = new Map();
  for (const [,attrs,id] of html.matchAll(/<\w+\b([^<>]*?\bid="([^"]+)"[^<>]*)>/g)) {
    const el = new Element(); el.hidden = /\bhidden\b/.test(attrs); elements.set(id,el);
  }
  const window = new Element();
  const document = {body:new Element(), getElementById:id => elements.get(id) ?? null, querySelectorAll:() => []};
  const ctx = vm.createContext(vm.constants?.DONT_CONTEXTIFY ?? {});
  Object.assign(ctx,{window,document,devicePixelRatio:1,innerWidth:800,innerHeight:600,Event,
    performance:{now:() => 1}, requestAnimationFrame:() => 1, setTimeout:() => 1, clearTimeout() {},
    IceBoatWorkbench:class { requestPause() {} refreshStats() {} }});
  for (const [,attrs,body] of html.matchAll(/<script\b([^>]*)>([\s\S]*?)<\/script\s*>/gi)) {
    const src = /\bsrc\s*=\s*["']([^"']+)["']/i.exec(attrs)?.[1];
    if (src) { assert(excluded.has(src), `unsupported external script: ${src}; refusing to silently skip it`); continue; }
    new vm.Script(body,{filename:`lab:${/\bid="([^"]+)"/.exec(attrs)?.[1] ?? 'app'}`}).runInContext(ctx);
  }
  const lab = ctx.iceBoatLab, physics = ctx.IceBoatPhysics26_2;
  assert(lab && physics && Object.isFrozen(lab) && Object.isFrozen(physics),'missing frozen production APIs');
  for (const k of ['importData','exportData','getView','getState','autoTick','step','sampleRoute','projectRoute','terrainAt','hullOnIce']) assert.equal(typeof lab[k],'function',`missing lab.${k}`);
  assert.equal(typeof physics.step,'function');
  return {lab,physics,start:() => elements.get('auto-run').click(), startPath:() => elements.get('route-calculate').click()};
}
