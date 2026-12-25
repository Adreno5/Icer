"""Check route, speed, actual-key and angular-velocity driving rewards."""
import json
import math
from pathlib import Path
from playwright.sync_api import sync_playwright
from controller_regression import CASES

ROOT = Path(__file__).resolve().parent

with sync_playwright() as pw:
    browser = pw.chromium.launch(headless=True)
    page = browser.new_page()
    errors = []
    page.on('pageerror', lambda error: errors.append(str(error)))
    page.goto((ROOT / 'index.html').as_uri())
    page.evaluate('''() => {
        const ready = IceBoatWorkbench.prototype.ready;
        IceBoatWorkbench.prototype.ready = function(...args) {
            globalThis.wb = this; return ready.apply(this, args);
        };
    }''')
    page.evaluate('data => iceBoatLab.importData(data)', CASES['long_straight'])
    page.locator('#deep-toggle').click()
    page.evaluate('iceBoatLab.deepLearning.ready()')
    terms = page.evaluate('''() => {
        const state = v => ({x: 0, z: 0, vx: v, vz: 0, omega: 0});
        const r = (v, next, distance = 0) => wb.drivingReward(state(v), state(next), {distance});
        const variants = [0, .5, 1, 1.5, 2, 3].map(d => r(.4, .44, d));
        const unrelated = wb.drivingReward(state(.4), state(.44),
            {distance: 0, curvature: 20, tx: -1, tz: 0});
        const spin = [0, 1, -1, 3, -3, 15, -15, 30, -30].map(omega => ({omega,
            ...wb.drivingReward({...state(.4),omega:999}, {...state(.44),omega}, {distance:0}, {w:true})}));
        const spinning = {x:0,z:0,vx:0,vz:0,yaw:-90,omega:15,tick:0};
        const turned = wb.environment.step(spinning, {w:true,a:true});
        const physicalSpin = wb.drivingReward(spinning, turned,
            wb.environment.nearestRoute(turned.x,turned.z), {w:true,a:true});
        const controls = IceBoatDeepLearning.ACTIONS.map(({label,keys}) => ({label,
            score:wb.drivingReward(state(.4),state(.44),{distance:0},keys).keyReward}));
        let along = {x: 0, z: 0, vx: 0, vz: 0, yaw: -90, omega: 0, tick: 0}, total = 0;
        for (let i = 0; i < 20; i++) {
            const next = wb.environment.step(along, {w: true});
            total += wb.drivingReward(along, next, wb.environment.nearestRoute(next.x, next.z), {w:true}).reward;
            along = next;
        }
        return {idle: r(0, 0), maintained: r(.4, .4), accelerated: r(.4, .44),
            fromRest: r(0, .04), slowed: r(.44, .4), saturated: r(3.4, 3.44),
            cycle: r(.4, .44).reward + r(.44, .4).reward,
            variants, unrelated, controls, spin, physicalSpin, physicalOmega:turned.omega, driving20: total};
    }''')
    assert terms['idle']['reward'] == terms['maintained']['reward'] == -.05, terms
    assert terms['accelerated']['reward'] > terms['fromRest']['reward'] > 0, terms
    assert terms['slowed']['reward'] < 0 and terms['saturated']['reward'] < terms['accelerated']['reward'], terms
    assert math.isclose(terms['cycle'], -.05, abs_tol=1e-12), terms
    assert [r['routePenalty'] for r in terms['variants']] == [0, .25, 1, 4.25, 12, 41], terms
    assert terms['variants'][4]['reward'] < 0, terms
    assert terms['unrelated'] == terms['accelerated'], terms
    assert terms['driving20'] > 0 > -20 * .05, terms
    assert {r['label']:r['score'] for r in terms['controls']} == {
        'W':.3,'A':0,'D':0,'S':-.3,'WA':.3,'WD':.3,'SA':-.3,'SD':-.3}, terms
    for row in terms['spin']:
        assert math.isclose(row['angularPenalty'], (row['omega'] / 15) ** 2, abs_tol=1e-12), row
        assert math.isclose(row['reward'], terms['accelerated']['reward'] + .3 - row['angularPenalty'], abs_tol=1e-12), row
    assert terms['spin'][1]['angularPenalty'] < .005 and terms['spin'][5]['reward'] < 0, terms
    assert math.isclose(terms['physicalSpin']['angularPenalty'], (terms['physicalOmega'] / 15) ** 2, abs_tol=1e-12), terms

    episodes = page.evaluate('''async () => {
        const env = wb.environment, start = wb.randomStart, decide = wb.policy.decideBatch;
        const make = (x = 0, z = 0, age = 0) => ({state: {x, z, vx: 0, vz: 0, yaw: -90, omega: 0, tick: age},
            progress: 0, previousAction: -1, history: [], age});
        wb.trainingRequested = true;
        wb.policy.decideBatch = async contexts => contexts.map(() => ({action: 0, keys: {}, value: 0,
            logProbability: Math.log(1 / 8)}));
        try {
            wb.randomStart = () => make(); wb.rolloutState = null;
            const idle = await wb.collectBatch(128), age = wb.rolloutState.episodes[0].age;
            wb.randomStart = () => make(0, 10); wb.rolloutState = null;
            const offIce = await wb.collectBatch(128), offAge = wb.rolloutState.episodes[0].age;
            wb.randomStart = () => make(0, 0, 649); wb.rolloutState = null;
            const timeout = await wb.collectBatch(2);
            wb.randomStart = () => ({...make(699.2), progress: 699.2}); wb.rolloutState = null;
            const finish = await wb.collectBatch(1);
            wb.randomStart = () => make(600); wb.rolloutState = null;
            const nearest = await wb.collectBatch(1);
            return {age, idle: idle.transitions.map(t => t.reward),
                idleTerminals: idle.transitions.filter(t => t.done).length,
                offAge, offTerminals: offIce.transitions.filter(t => t.done).length,
                timeout: {done: timeout.transitions[0].done, cut: timeout.transitions[0].trajectoryEnd,
                    value: timeout.transitions[0].nextValue, newContext: timeout.transitions[1].context.length},
                finish: {done: finish.transitions[0].done, reward: finish.transitions[0].reward},
                nearest: nearest.transitions[0].rewardTerms,
                exactSum: [...idle.transitions, ...offIce.transitions, ...timeout.transitions, ...finish.transitions]
                    .every(t => t.reward === t.rewardTerms.speedReward - t.rewardTerms.routePenalty
                        + t.rewardTerms.keyReward - t.rewardTerms.angularPenalty)};
        } finally {
            wb.environment = env; wb.randomStart = start; wb.policy.decideBatch = decide;
            wb.trainingRequested = false; wb.rolloutState = null;
        }
    }''')
    assert episodes['age'] == 128 and episodes['idle'] == [-.05] * 128 and episodes['idleTerminals'] == 0, episodes
    assert episodes['offAge'] == 128 and episodes['offTerminals'] == 0, episodes
    assert not episodes['timeout']['done'] and episodes['timeout']['cut'] and math.isfinite(episodes['timeout']['value']), episodes
    assert episodes['timeout']['newContext'] == 1, episodes
    assert episodes['finish']['done'] and math.isclose(episodes['finish']['reward'], -.05, abs_tol=1e-12), episodes
    assert episodes['nearest'] == {'reward': -.05, 'routePenalty': 0, 'speedReward': -.05, 'keyReward':0, 'angularPenalty':0}, episodes
    assert episodes['exactSum'] and not errors, (episodes, errors)
    print('ok: W/S bonuses, angular velocity divided by 15 squared, real physics and episode boundaries')
    print(json.dumps({'terms': terms, 'idle128': sum(episodes['idle']), 'timeout': episodes['timeout']}, ensure_ascii=False))
    browser.close()
