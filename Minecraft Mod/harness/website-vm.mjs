// A headless presentation surface for the release HTML. Only autoTick/step advance time;
// terrain, projection, the boat plant and guidance are all the unmodified inline scripts.
import vm from 'node:vm';
import assert from 'node:assert/strict';
class Element {
  constructor() {
    this.events = new Map(); this.style = {}; this.dataset = {}; this.value = '';
    this.classList = {add() {}, remove() {}, contains: () => false, toggle: (_key, value) => !!value};
  }
  addEventListener(kind, fn) { const handlers = this.events.get(kind) ?? []; handlers.push(fn); this.events.set(kind, handlers); }
  dispatchEvent(e) { for (const fn of this.events.get(e.type) ?? []) fn(e); }
  click() { assert(!this.disabled && this.events.has('click')); this.dispatchEvent({type:'click', target:this}); }
  setAttribute() {}
  getContext(kind) { assert.equal(kind, '2d'); return {setTransform() {}}; }
}
export function loadWebsite(html) {
  const elements = new Map();
  for (const [,attrs,id] of html.matchAll(/<\w+\b([^<>]*?\bid="([^"]+)"[^<>]*)>/g)) {
    const el = new Element(); el.hidden = /\bhidden\b/.test(attrs); elements.set(id, el);
  }
  const ctx = vm.createContext(vm.constants?.DONT_CONTEXTIFY ?? {});
  Object.assign(ctx, {window:new Element(), document:{body:new Element(), getElementById:id=>elements.get(id), querySelectorAll:()=>[]},
    devicePixelRatio:1, innerWidth:800, innerHeight:600, Event, performance:{now:()=>1}, requestAnimationFrame:()=>1, setTimeout:()=>1, clearTimeout(){}});
  for (const [,attrs,body] of html.matchAll(/<script\b([^>]*)>([\s\S]*?)<\/script\s*>/gi)) {
    assert(!/\bsrc\s*=/.test(attrs), 'expected the standalone release HTML; cannot skip an external script');
    new vm.Script(body, {filename:`Website:${/\bid="([^"]+)"/.exec(attrs)?.[1] ?? 'app'}`}).runInContext(ctx);
  }
  assert(ctx.iceBoatLab && ctx.IceBoatPhysics26_2);
  return {lab:ctx.iceBoatLab, start:()=>elements.get('auto-run').click()};
}
