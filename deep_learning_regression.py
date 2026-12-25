"""Behavioral checks for the 100 Tick TF.js Transformer workbench."""
from pathlib import Path
import json
import math
import sys
from playwright.sync_api import sync_playwright
from controller_regression import CASES

ROOT = Path(__file__).resolve().parent


def main():
    gpu = '--gpu' in sys.argv
    with sync_playwright() as pw:
        browser = pw.chromium.launch(channel='msedge' if gpu else None, headless=True,
            args=['--enable-gpu', '--use-gl=angle', '--use-angle=d3d11'] if gpu else [])
        page = browser.new_page(viewport={'width': 1500, 'height': 1000})
        errors = []
        page.on('pageerror', lambda e: errors.append(str(e)))
        page.goto((ROOT / 'index.html').as_uri())
        page.evaluate('''() => {
            const original = IceBoatWorkbench.prototype.ready;
            IceBoatWorkbench.prototype.ready = function(...args) {
                globalThis.wb = this; return original.apply(this, args);
            };
            localStorage.setItem('ice-boat-rl-policy-v13-history-motion', '{"version":13}');
        }''')
        page.evaluate('data => iceBoatLab.importData(data)', CASES['long_straight'])
        page.locator('#deep-toggle').click()
        page.evaluate('iceBoatLab.deepLearning.ready()')
        assert page.locator('#deep-panel').is_visible()
        assert page.locator('button[data-tool="route"]').is_visible()
        assert page.evaluate('iceBoatLab.getView().route.p === null')
        assert page.evaluate('iceBoatLab.deepLearning.getTraining().contextTicks') == 100
        assert page.evaluate('iceBoatLab.deepLearning.getDecision().token.length') == 61
        assert page.locator('#deep-update-batch-size').input_value() == '128'
        assert page.locator('#deep-preview-mode').input_value() == 'sample'
        assert page.evaluate('JSON.parse(localStorage.getItem("ice-boat-rl-policy-v13-history-motion")).version') == 13
        if gpu:
            assert page.evaluate('tf.getBackend()') in ('webgpu', 'webgl')
        initial = page.evaluate('wb.export()')
        assert initial['version'] == 16 and initial['contextTicks'] == 100
        assert initial['blocks'] == 2 and initial['heads'] == 4 and initial['modelWidth'] == 48
        assert sum(len(w['values']) for w in initial['weights']) == 44457
        assert initial['actions'] == ['W', 'A', 'D', 'S', 'WA', 'WD', 'SA', 'SD']
        assert page.locator('#deep-actions .deep-action').count() == 8

        # D is positive yaw, right-side velocity, ray angle and curvature.
        # Test headings independently; checking just one orientation can hide
        # a sign mistake in a world-to-boat rotation.
        directions = page.evaluate('''() => {
            const environment=wb.environment,rows=[];
            try {
                for(const yaw of [0,90,180,-90]) {
                    const angle=yaw*Math.PI/180,bx=-Math.sin(angle),bz=Math.cos(angle),rx=-bz,rz=bx;
                    const rays=[],sampler={rayDistance:(x,z,dx,dz)=>{rays.push([dx,dz]);return 8+dx*2+dz}};
                    wb.environment={...environment,project:()=>({x:0,z:0,tx:bx,tz:bz,s:5,distance:1,curvature:.02}),
                        halfWidth:()=>5,friction:()=>.989,length:()=>100};
                    const state={x:rx,z:rz,vx:rx*.3,vz:rz*.3,yaw,omega:2,tick:0};
                    const observed=wb.observe(state,5,5,sampler),f=observed.features;
                    const d=environment.step({...state,vx:0,vz:0,omega:0},{w:true,d:true});
                    const a=environment.step({...state,vx:0,vz:0,omega:0},{w:true,a:true});
                    const released=environment.step({...state,vx:0,vz:0},{a:true});
                    rows.push({rayError:Math.hypot(rays[9][0]-rx,rays[9][1]-rz)+Math.hypot(rays[27][0]+rx,rays[27][1]+rz),
                        fanError:Math.hypot(rays[40][0]-(rx*Math.cos(40*Math.PI/180)-rz*Math.sin(40*Math.PI/180)),
                            rays[40][1]-(rz*Math.cos(40*Math.PI/180)+rx*Math.sin(40*Math.PI/180))),
                        signs:[f[37],f[39],f[40],f[44],f[45],f[52]],room:f[46]<f[47],
                        d:d.omega,a:a.omega,dSide:d.vx*rx+d.vz*rz,aSide:a.vx*rx+a.vz*rz,
                        countersteer:released.omega>0&&released.omega<state.omega});
                }
            }finally{wb.environment=environment}
            return rows;
        }''')
        for row in directions:
            assert row['rayError'] < 1e-12 and row['fanError'] < 1e-12, row
            assert all(x > 0 for x in row['signs']) and row['room'], row
            assert row['d'] == 1 and row['a'] == -1, row
            assert row['dSide'] > 0 and row['aSide'] < 0 and row['countersteer'], row

        # Legacy models discard the no-key column, preserve the other logits,
        # and v14 additionally converts the ray direction convention.
        migration = page.evaluate('''data => {
            const context=Array.from({length:11},(_,t)=>Array.from({length:61},(_,i)=>Math.sin(t*.13+i*.37)));
            const permutation=i=>i<36?(36-i)%36:i>=53&&i<=57?110-i:i;
            const old=wb.policy.fastDecide(context),rows=[];
            for(const version of [14,15]) {
                const legacy=structuredClone(data);legacy.version=version;legacy.actions.unshift('—');
                if(version===14)legacy.observationSchema='causal-100tick-state-controls-v8';
                for(const weight of legacy.weights) {
                    if(weight.name==='actions/bias'){weight.shape=[9];weight.values.unshift(1000)}
                    if(weight.name==='actions/kernel') {
                        const values=[];
                        for(let row=0;row<48;row++)values.push(123,...weight.values.slice(row*8,row*8+8));
                        weight.shape=[48,9];weight.values=values;
                    }
                }
                const result=wb.policy.import(legacy);
                const converted=wb.policy.fastDecide(version===14?context.map(row=>row.map((_,i)=>row[permutation(i)])):context);
                rows.push({migrated:result.migrated,actions:result.actionsMigrated,version:wb.policy.export().version,
                    error:Math.max(Math.abs(old.value-converted.value),...old.probabilities.map((x,i)=>Math.abs(x-converted.probabilities[i])))});
            }
            wb.policy.import(data);
            return rows;
        }''', initial)
        assert all(row['migrated'] and row['actions'] and row['version'] == 16 and row['error'] < 1e-5 for row in migration), migration

        result = page.evaluate('''async () => {
            const p = wb.policy, token = wb.decision.token;
            const contexts = [1,7,100].map(n => Array.from({length:n}, (_,i) =>
                token.map((x,j) => x + Math.sin(i*.19+j*.43)*.08)));
            p.rolloutBackend = 'gpu';
            const batch = await p.decideBatch(contexts, () => .5);
            const parity = Math.max(...batch.map((r,i) => {
                const cpu = p.fastDecide(contexts[i]);
                return Math.max(Math.abs(r.value-cpu.value), ...r.probabilities.map((x,j)=>Math.abs(x-cpu.probabilities[j])));
            }));
            const packed = p.pack([contexts[1]]), inspected = p.forward(packed.tokens, packed.mask, true);
            let future=0,padding=0,normalization=0;
            for (const attention of inspected.attentions) {
                const values = await attention.data();
                for(let h=0;h<4;h++)for(let q=0;q<100;q++){
                    let sum=0;
                    for(let k=0;k<100;k++){
                        const value=values[h*10000+q*100+k];
                        if(k>q)future=Math.max(future,Math.abs(value));
                        if(q<93||k<93)padding=Math.max(padding,Math.abs(value));
                        sum+=value;
                    }
                    if(q>=93)normalization=Math.max(normalization,Math.abs(sum-1));
                }
            }
            const changed = contexts[1].map(t=>t.slice());
            changed[6] = changed[6].map((x,j)=>x+Math.cos(j)*3);
            const packedChanged = p.pack([changed]), altered=p.forward(packedChanged.tokens,packedChanged.mask,true);
            let prefixLeak=0;
            for(let b=0;b<2;b++){
                const a=await inspected.attentions[b].data(),c=await altered.attentions[b].data();
                for(let h=0;h<4;h++)for(let q=93;q<99;q++)for(let k=93;k<100;k++)
                    prefixLeak=Math.max(prefixLeak,Math.abs(a[h*10000+q*100+k]-c[h*10000+q*100+k]));
            }
            const first = contexts[1].map(t=>t.slice()), second=first.map(t=>t.slice());
            second[0]=second[0].map((x,j)=>x+Math.cos(j)*4);
            const a=p.fastDecide(first),b=p.fastDecide(second);
            const historicalEffect=Math.max(...a.probabilities.map((x,i)=>Math.abs(x-b.probabilities[i])));
            tf.dispose(inspected);tf.dispose(altered);
            packed.tokens.dispose();packed.mask.dispose();packedChanged.tokens.dispose();packedChanged.mask.dispose();
            return {parity,future,padding,normalization,prefixLeak,historicalEffect};
        }''')
        assert result['parity'] < 1e-4, result
        assert result['future'] == 0 and result['padding'] == 0, result
        assert result['normalization'] < 1e-5 and result['prefixLeak'] < 1e-6, result
        assert result['historicalEffect'] > 1e-5, result

        # Finite differences verify that attention training has actual gradients.
        gradient = page.evaluate('''async () => {
            const p=wb.policy,token=wb.decision.token;
            const context=Array.from({length:8},(_,i)=>token.map((x,j)=>x+Math.sin(i+j)*.1));
            const packed=p.pack([context]),variable=p.parameters.get('block_1/qkv/kernel');
            const original=Array.from(await variable.data());
            const cost=()=>tf.tidy(()=>tf.mean(tf.mul(p.forward(packed.tokens,packed.mask).logits,
                tf.tensor1d([1,-2,3,-1,2,-3,2,1]))));
            const r=tf.tidy(()=>tf.variableGrads(cost,[variable]));
            const gradients=Array.from(await r.grads[variable.name].data());
            const index=gradients.reduce((best,x,i)=>Math.abs(x)>Math.abs(gradients[best])?i:best,0);
            const epsilon=.001,shifted=async delta=>{
                const values=original.slice();values[index]+=delta;
                tf.tidy(()=>variable.assign(tf.tensor(values,variable.shape)));
                const value=cost();try{return (await value.data())[0]}finally{value.dispose()}
            };
            const plus=await shifted(epsilon),minus=await shifted(-epsilon);
            tf.tidy(()=>variable.assign(tf.tensor(original,variable.shape)));
            tf.dispose(r);packed.tokens.dispose();packed.mask.dispose();
            return {analytic:gradients[index],numeric:(plus-minus)/(2*epsilon)};
        }''')
        assert abs(gradient['analytic']-gradient['numeric']) < .0005+.015*abs(gradient['analytic']), gradient

        independent = page.evaluate('''async () => {
            const p=wb.policy,packed=p.pack([[wb.decision.token]]);
            const before=await Promise.all(p.actorVariables.map(async v=>Array.from(await v.data())));
            const criticBefore=await Promise.all(p.criticVariables.map(async v=>Array.from(await v.data())));
            const optimizer=tf.train.sgd(.01);
            tf.tidy(()=>optimizer.minimize(()=>tf.mean(tf.square(tf.sub(p.forward(packed.tokens,packed.mask).value,1))),false,p.criticVariables));
            const after=await Promise.all(p.actorVariables.map(async v=>Array.from(await v.data())));
            const criticAfter=await Promise.all(p.criticVariables.map(async v=>Array.from(await v.data())));
            optimizer.dispose();packed.tokens.dispose();packed.mask.dispose();await p.syncWeightsAsync();
            return {actor:before.every((row,i)=>row.every((x,j)=>x===after[i][j])),
                critic:criticBefore.some((row,i)=>row.some((x,j)=>x!==criticAfter[i][j]))};
        }''')
        assert independent == {'actor': True, 'critic': True}, independent

        persistence = page.evaluate('''async () => {
            const start=wb.randomStart,decideBatch=wb.policy.decideBatch;
            wb.rolloutState=null;wb.trainingRequested=true;
            wb.randomStart=()=>({state:{x:0,z:0,vx:0,vz:0,yaw:-90,omega:0,tick:0},progress:0,previousAction:-1,history:[],age:0});
            wb.policy.decideBatch=async rows=>rows.map(context=>{
                const r=wb.policy.fastDecide(context,false,()=>.5,false);
                return {...r,action:0,keys:{w:true,a:false,s:false,d:false},logProbability:Math.log(r.probabilities[0])};
            });
            try {
                const one=await wb.collectBatch(64),age=wb.rolloutState.episodes[0].age;
                const two=await wb.collectBatch(64),episode=wb.rolloutState.episodes[0];
                return {ages:[age,episode.age],first:one.transitions[0].context.length,
                    second:two.transitions[0].context.length,last:two.transitions.at(-1).context.length,
                    stored:episode.history.length,lastControl:episode.history.at(-1).slice(51,53),
                    firstRetainedProgress:episode.history[0][49]};
            } finally {wb.randomStart=start;wb.policy.decideBatch=decideBatch;wb.trainingRequested=false;wb.rolloutState=null}
        }''')
        assert persistence['ages'] == [64,128], persistence
        assert [persistence['first'],persistence['second'],persistence['last'],persistence['stored']] == [1,65,100,99]
        assert persistence['lastControl'] == [1,0] and persistence['firstRetainedProgress'] > 0

        preview = page.evaluate('''() => {
            const p=wb.environment.routeAt(0),state={x:p.x,z:p.z,vx:0,vz:0,yaw:-90,omega:0,tick:0};
            wb.resetPreviewHistory();const initial=wb.decide(state,0,-1).token.slice(51,53);
            state.tick=1;wb.decide(state,0,4);
            state.tick=2;const result=wb.decide(state,0,5);
            wb.decide(state,0,5);
            const length=wb.previewHistory.length,previous=wb.previewHistory.at(-1).slice(51,53);
            state.tick=0;wb.decide(state,0,-1);
            return {length,previous,current:result.token.slice(51,53),initial,context:result.contextLength,reset:wb.previewHistory.length};
        }''')
        assert preview == {'length':2,'previous':[1,-1],'current':[1,1],'initial':[0,0],'context':3,'reset':0}, preview
        forced = page.evaluate('''async () => {
            const token=wb.decision.token,contexts=Array.from({length:32},(_,i)=>[token.map((x,j)=>x+Math.sin(i+j)*.02)]);
            const cpu=contexts.flatMap(row=>[wb.policy.fastDecide(row,false),wb.policy.fastDecide(row,true,()=>.5)]);
            const batch=await wb.policy.decideBatch(contexts,()=>.5);
            return [...cpu,...batch].every(r=>r.probabilities.length===8 && Object.values(r.keys).some(Boolean)
                && r.label!=='—' && Math.abs(r.probabilities.reduce((a,b)=>a+b,0)-1)<1e-6
                && Math.abs(r.logProbability-Math.log(r.probabilities[r.action]))<1e-6);
        }''')
        assert forced

        gae = page.evaluate('wb.policy.estimateAdvantages([{reward:20,value:.5,nextValue:2,trajectoryEnd:true,done:false},{reward:2000,value:1,done:true}])')
        assert math.isclose(gae['returns'][0],2.99,abs_tol=1e-9) and gae['returns'][1] == 100
        page.locator('#deep-learning-rate').fill('.02')
        page.locator('#deep-batch-size').fill('8192')
        page.locator('#deep-update-batch-size').fill('1024')
        config = page.evaluate('wb.normalizeTrainingInputs()')
        assert config == {'learningRate':.02,'batchSize':8192,'updateBatchSize':1024}
        page.locator('#deep-ray-range').fill('512')
        assert page.evaluate('wb.rayRange()') == 512
        page.locator('#deep-ray-range').fill('64')

        before = page.evaluate('wb.export()')
        page.locator('#deep-learning-rate').fill('.00025')
        page.locator('#deep-batch-size').fill('64')
        page.locator('#deep-update-batch-size').fill('16')
        page.locator('#deep-train').click()
        page.wait_for_function('wb.policy.updates >= 1', timeout=120_000)
        page.evaluate('iceBoatLab.deepLearning.pause()')
        after = page.evaluate('wb.export()')
        assert after['steps'] >= 64
        assert any(a['values'] != b['values'] for a,b in zip(before['weights'],after['weights']))
        assert all(math.isfinite(x) for w in after['weights'] for x in w['values'])
        assert not page.locator('#deep-update-batch-size').is_disabled()
        assert page.evaluate('wb.policy.diagnostics.optimizerSteps') > 0
        assert page.evaluate('wb.policy.diagnostics.updateBatchSize') == 16
        assert page.evaluate('wb.policy.diagnostics.trainedSamples === wb.policy.diagnostics.collectedSamples')

        # Splitting a rollout must produce the same one-step update as using
        # the whole batch, including an uneven final chunk. KL cannot leave a
        # biased prefix untrained, and pausing cannot commit that prefix.
        accumulation = page.evaluate('''async () => {
            const a=new IceBoatDeepLearning.IceBoatPolicy(),b=new IceBoatDeepLearning.IceBoatPolicy();
            const token=wb.decision.token,rows=Array.from({length:17},(_,i)=>{
                const context=Array.from({length:7},(_,t)=>token.map((x,j)=>x+.07*Math.sin(i*.7+t*.23+j*.19)));
                const r=a.fastDecide(context,false,()=>.5,false),action=i%IceBoatDeepLearning.ACTIONS.length;
                return {context,action,logProbability:Math.log(r.probabilities[action]),value:r.value,reward:Math.sin(i*.81)*3,done:true};
            });
            const captures=[];let initialError=0;
            for(const [name,e] of a.mirror){const other=b.mirror.get(name).values;for(let i=0;i<e.values.length;i++)initialError=Math.max(initialError,Math.abs(e.values[i]-other[i]));}
            try {
                for(const [p,size] of [[a,17],[b,5]]) {
                    let complete=false;
                    p.setLearningRate(.0001);const apply=p.optimizer.applyGradients.bind(p.optimizer),captured=[];captures.push(captured);
                    p.optimizer.applyGradients=grads=>{for(const v of [...p.actorVariables,...p.criticVariables])captured.push(tf.keep(grads[v.name].clone()));return apply(grads)};
                    await p.update(rows,0,()=>.4,{learningRate:.0001,updateBatchSize:size,
                        onProgress:r=>{if(r.samples===r.total)complete=true},shouldStop:()=>complete});
                }
                let gradientError=0,gradientNorm=0,differenceNorm=0,gradientWorst=null;const groupErrors={actor:{difference:0,norm:0},critic:{difference:0,norm:0}};
                for(let j=0;j<captures[0].length;j++) {
                    const x=await captures[0][j].data(),y=await captures[1][j].data();
                    const variable=[...a.actorVariables,...a.criticVariables][j],group=groupErrors[j<a.actorVariables.length?'actor':'critic'];
                    for(let i=0;i<x.length;i++){const d=Math.abs(x[i]-y[i]);if(d>gradientError){gradientError=d;gradientWorst={name:variable.name,index:i,a:x[i],b:y[i]}}
                        gradientNorm+=x[i]**2;differenceNorm+=(x[i]-y[i])**2;group.norm+=x[i]**2;group.difference+=(x[i]-y[i])**2;}
                }
                captures.flat().forEach(t=>t.dispose());captures.length=0;
                let error=0,worst=null;
                for(const [name,e] of a.mirror){const other=b.mirror.get(name).values;
                    for(let i=0;i<e.values.length;i++){const d=Math.abs(e.values[i]-other[i]);if(d>error){error=d;worst={name,index:i,a:e.values[i],b:other[i]};}}}
                const baseline=JSON.stringify(a.export()),tensors=tf.memory().numTensors;let paused=false;
                await a.update(rows,0,()=>.4,{learningRate:.0001,updateBatchSize:5,
                    onProgress:()=>{paused=true},shouldStop:()=>paused});
                const after=a.export();after.steps=JSON.parse(baseline).steps;
                return {error,worst,initialError,gradientError,gradientWorst,groupErrors,gradientRelative:Math.sqrt(differenceNorm/gradientNorm),batches:b.diagnostics.gradientBatches,trained:b.diagnostics.trainedSamples,
                    gradientSamples:b.diagnostics.gradientSamples,steps:b.diagnostics.optimizerSteps,
                    unchanged:baseline===JSON.stringify(after),cancelled:a.diagnostics.trainedSamples===0,
                    tensorsUnchanged:tensors===tf.memory().numTensors};
            }finally{captures.flat().forEach(t=>t.dispose());a.dispose();b.dispose()}
        }''')
        assert accumulation['error'] < 1e-5, accumulation
        assert accumulation['initialError'] == 0 and accumulation['gradientRelative'] < 1e-4, accumulation
        assert accumulation['groupErrors']['actor']['norm'] <= .25001 and accumulation['groupErrors']['critic']['norm'] <= .25001, accumulation
        assert accumulation['batches'] == 4 and accumulation['trained'] == 17 and accumulation['gradientSamples'] == 17 and accumulation['steps'] == 1, accumulation
        assert accumulation['unchanged'] and accumulation['cancelled'] and accumulation['tensorsUnchanged'], accumulation

        # Model import is atomic, and old MLP weights remain a separate format.
        validation = page.evaluate('''data => {
            const before=JSON.stringify(wb.export());
            const bad=JSON.parse(JSON.stringify(data));bad.weights.at(-1).values=[];
            let rejected=false,legacy=false;
            try{wb.import(bad)}catch{rejected=true}
            const unchanged=before===JSON.stringify(wb.export());
            try{wb.import({format:'ice-boat-tfjs-ppo',version:13})}catch{legacy=true}
            wb.import(data);return {rejected,unchanged,legacy,roundtrip:JSON.stringify(data)===JSON.stringify(wb.export())};
        }''', after)
        assert all(validation.values()), validation
        # Numeric labels overlap another option's value. Select the actual
        # option index, as a user does, instead of Playwright's label fallback.
        page.locator('#deep-layer').select_option(index=1)
        page.locator('#deep-head').select_option(index=3)
        page.locator('#deep-view').select_option('parameters')
        page.locator('#deep-param').select_option('k')
        assert page.evaluate('wb.activeWeight().offset') == 84
        page.screenshot(path=str(ROOT/'.controller-validation'/'transformer-parameters.png'))
        page.locator('#deep-view').select_option('attention')
        page.locator('#deep-preview').click()
        page.wait_for_function("iceBoatLab.getView().inputMode === 'deep'")
        page.evaluate('''() => {
            for(let i=0;i<12&&iceBoatLab.getView().playing;i++)iceBoatLab.deepTick();
            document.getElementById('play').click();
        }''')
        assert page.locator('#deep-actions').is_visible()
        assert page.evaluate('wb.visualMode') == 'activations'
        assert page.evaluate('wb.decision.attentions.length') == 2
        page.screenshot(path=str(ROOT/'.controller-validation'/'transformer-attention.png'))
        page.locator('#deep-graph').select_option('critic')
        assert page.locator('#deep-head').is_disabled()
        assert page.evaluate('wb.activeWeight().rows') == 32
        page.locator('#deep-graph').select_option('actor')
        page.locator('#deep-new').click()
        page.wait_for_function('wb.policy.updates === 0')
        counts = page.evaluate('''async () => {
            const values=[tf.memory().numTensors];
            for(let i=0;i<3;i++){await wb.resetModel();values.push(tf.memory().numTensors)}
            return values;
        }''')
        assert len(set(counts)) == 1, counts
        assert not errors, errors
        print('ok:', 'GPU' if gpu else 'CPU', '100 Tick Transformer; masking, history, gradient, PPO, independent critic, preview and model roundtrip')
        browser.close()


if __name__ == '__main__':
    main()
