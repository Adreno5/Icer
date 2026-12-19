(() => {
  'use strict';

  const {
    ACTIONS, OBSERVATIONS, CONTEXT_TICKS, MODEL_WIDTH, HEADS, BLOCKS, CRITIC_HIDDEN, IceBoatPolicy,
    DEFAULT_LEARNING_RATE, DEFAULT_BATCH_SIZE, DEFAULT_UPDATE_BATCH_SIZE, REWARD_SCHEMA,
  } = globalThis.IceBoatDeepLearning;
  const clamp = (value, low, high) => Math.max(low, Math.min(high, value));
  const $ = id => document.getElementById(id);
  const STORAGE_KEY = 'ice-boat-rl-policy-v16-transformer-100';
  const PREVIOUS_TRANSFORMER_STORAGE_KEY = 'ice-boat-rl-policy-v15-transformer-100';
  const TRANSFORMER_STORAGE_KEY = 'ice-boat-rl-policy-v14-transformer-100';
  const PREVIOUS_STORAGE_KEY = 'ice-boat-rl-policy-v13-history-motion';
  const OLD_STORAGE_KEYS = [
    'ice-boat-rl-policy-v1', 'ice-boat-rl-policy-v2', 'ice-boat-rl-policy-v3',
    'ice-boat-rl-policy-v4', 'ice-boat-rl-policy-v5', 'ice-boat-rl-policy-v5-reward',
    'ice-boat-rl-policy-v6-route-grid',
    'ice-boat-rl-policy-v7-route-frame', 'ice-boat-rl-policy-v8-ray-field',
    'ice-boat-rl-policy-v9-ray-reward',
    'ice-boat-rl-policy-v10-ray-reward',
    'ice-boat-rl-policy-v11-independent-critic',
    PREVIOUS_STORAGE_KEY,
    'ice-boat-rl-policy-v12-normalized-actor',
  ];
  const RAY_COUNT = 36;
  const RAY_ANGLE_STEP = Math.PI * 2 / RAY_COUNT;
  const RAY_COS = Array.from({ length: RAY_COUNT }, (_, i) => Math.cos(i * RAY_ANGLE_STEP));
  const RAY_SIN = Array.from({ length: RAY_COUNT }, (_, i) => Math.sin(i * RAY_ANGLE_STEP));
  const DEFAULT_RAY_RANGE = 64;
  const MOTION_ANGLES = [-40, -20, 0, 20, 40].map(degrees => degrees * Math.PI / 180);
  const EMPTY_HISTORY = Object.freeze([]);
  const CONTROL_VALUES = ACTIONS.map(({ keys }) => [keys.w ? 1 : keys.s ? -0.125 : (keys.a || keys.d) ? 0.125 : 0,
    keys.a ? -1 : keys.d ? 1 : 0]);

  class IceBoatWorkbench {
    constructor(environment) {
      this.environment = environment;
      this.policy = null;
      this.readyPromise = null;
      this.visible = false;
      this.trainingRequested = false;
      this.trainingPromise = null;
      this.decision = null;
      this.weights = null;
      this.backend = 'CPU';
      this.visualMode = 'weights';
      this.graphMode = 'actor';
      this.attentionLayer = 0;
      this.attentionHead = 0;
      this.parameterName = 'q';
      this.networkView = 'attention';
      this.selectedNeuron = { layer: 1, index: 0 };
      this.nodePositions = [];
      this.seed = 0x26b02;
      this.previewSeed = 0x26b02;
      this.resetPreviewHistory();
      this.episodes = 0;
      this.wins = 0;
      this.lastLoss = NaN;
      this.lastRewardTerms = null;
      this.trainingConfig = null;
      this.trainingMetrics = null;
      this.rolloutState = null;
      this.quality = null;
      this.bestModel = null;
      this.bestScore = -Infinity;
      this.qualityRevision = -1;
      this.qualitySignature = null;
      this.rayRangeInput = $('deep-ray-range');
      this.learningRateInput = $('deep-learning-rate');
      this.batchSizeInput = $('deep-batch-size');
      this.updateBatchSizeInput = $('deep-update-batch-size');
      if (this.rayRangeInput) {
        this.rayRangeInput.value = String(DEFAULT_RAY_RANGE);
        this.rayRangeInput.addEventListener('change', () => {
          const value = this.rayRange();
          this.rayRangeInput.value = String(value);
          this.resetPreviewHistory(); this.rolloutState = null;
          this.status(`射线视距 · ${value} 格`);
          if (this.visible && this.decision) this.render();
        });
      }
      this.normalizeTrainingInputs();
      $('deep-graph').addEventListener('change', event => {
        this.graphMode = event.target.value;
        this.selectedNeuron = { layer: 1, index: 0 };
        if (this.policy) this.weights = this.policy.connectionWeights(this.graphMode);
        this.render();
      });
      for (const [id, property] of [['deep-layer','attentionLayer'],['deep-head','attentionHead'],['deep-view','networkView'],['deep-param','parameterName']]) {
        $(id).addEventListener('change', event => {
          this[property] = property.startsWith('attention') ? Number(event.target.value) : event.target.value;
          this.selectedNeuron.index = 0;
          this.render();
        });
      }
      for (const input of [this.learningRateInput, this.batchSizeInput, this.updateBatchSizeInput]) {
        input?.addEventListener('change', () => {
          const config = this.normalizeTrainingInputs();
          if (!this.trainingRequested && this.policy) this.policy.setLearningRate(config.learningRate);
          this.status(`训练参数 · 学习率 ${config.learningRate} · 采样 ${config.batchSize} · 更新 ${config.updateBatchSize}`);
          this.refreshStats();
        });
      }
      this.actionNodes = ACTIONS.map((action, index) => {
        const node = document.createElement('div');
        node.className = 'deep-action';
        node.innerHTML = `<span><b>${action.label}</b><small>0%</small></span>`;
        $('deep-actions').append(node);
        return node;
      });
      this.canvas = $('deep-network');
      this.context = this.canvas.getContext('2d');
      this.strip = $('deep-weight-strip');
      this.stripContext = this.strip.getContext('2d');
      this.canvas.addEventListener('pointermove', event => {
        this.inspectCell(event);
      });
      this.status('加载 TensorFlow.js…');
    }

    async ready() {
      if (!this.readyPromise) this.readyPromise = (async () => {
        await this.chooseBackend();
        this.policy = new IceBoatPolicy();
        let legacy = false;
        try {
          const saved = localStorage.getItem(STORAGE_KEY) ?? localStorage.getItem(PREVIOUS_TRANSFORMER_STORAGE_KEY)
            ?? localStorage.getItem(TRANSFORMER_STORAGE_KEY);
          if (saved) {
            this.policy.import(JSON.parse(saved));
          }
          else legacy = OLD_STORAGE_KEYS.some(key => !!localStorage.getItem(key));
          const best = JSON.parse(localStorage.getItem(`${STORAGE_KEY}-best`)
            ?? localStorage.getItem(`${PREVIOUS_TRANSFORMER_STORAGE_KEY}-best`)
            ?? localStorage.getItem(`${TRANSFORMER_STORAGE_KEY}-best`) ?? 'null');
          if ([14,15].includes(best?.model?.version)) {
            const converter = new IceBoatPolicy();
            try { converter.import(best.model); best.model = converter.export(); }
            finally { converter.dispose(); }
          }
          if (best?.signature === this.environment.signature() && best.model?.version === 16
            && best.model.rewardSchema === REWARD_SCHEMA && Number.isFinite(best.score)) {
            this.bestModel = best.model; this.bestScore = best.score; this.quality = best.quality;
            this.qualityRevision = this.environment.revision(); this.qualitySignature = best.signature;
          }
        } catch (error) { this.status(`自动恢复模型失败：${error.message}`); }
        this.weights = this.policy.connectionWeights(this.graphMode);
        this.status(this.policy.updates ? '已恢复 Transformer · 可继续训练或预览'
          : legacy ? '100 Tick Transformer 待训练 · 旧版 MLP 权重仍保留'
            : '100 Tick Transformer 待训练 · 注意力和参数可切换查看');
        this.refreshStats();
        return this.policy;
      })();
      return this.readyPromise;
    }

    async chooseBackend() {
      let software = false;
      try {
        const gl = document.createElement('canvas').getContext('webgl2');
        const info = gl?.getExtension('WEBGL_debug_renderer_info');
        const renderer = info ? gl.getParameter(info.UNMASKED_RENDERER_WEBGL) : gl?.getParameter(gl.RENDERER);
        software = /swiftshader|llvmpipe|software|microsoft basic/i.test(renderer || '');
      } catch (_) { /* GPU probing is optional */ }
      let selected = false;
      const hasWebGpuBackend = typeof tf.findBackendFactory === 'function'
        && !!tf.findBackendFactory('webgpu');
      // WebGL can be software-rendered while WebGPU still has a real adapter;
      // do not let the WebGL probe disable an otherwise usable WebGPU path.
      if (navigator.gpu && hasWebGpuBackend) {
        try { selected = await tf.setBackend('webgpu'); await tf.ready(); } catch (_) { selected = false; }
      }
      if (!selected && !software) {
        try { selected = await tf.setBackend('webgl'); await tf.ready(); } catch (_) { selected = false; }
      }
      if (!selected) { await tf.setBackend('cpu'); await tf.ready(); }
      this.backend = tf.getBackend().toUpperCase();
    }

    setVisible(visible) {
      this.visible = visible;
      $('deep-panel').hidden = !visible;
      if (!visible) this.trainingRequested = false;
      else this.render();
    }

    status(message) { $('deep-status').textContent = message; }

    showWeights() { this.visualMode = 'weights'; this.render(); }
    showActivations() { this.visualMode = 'activations'; this.render(); }

    random() {
      this.seed ^= this.seed << 13;
      this.seed ^= this.seed >>> 17;
      this.seed ^= this.seed << 5;
      return (this.seed >>> 0) / 4294967296;
    }

    previewRandom() {
      this.previewSeed ^= this.previewSeed << 13;
      this.previewSeed ^= this.previewSeed >>> 17;
      this.previewSeed ^= this.previewSeed << 5;
      return (this.previewSeed >>> 0) / 4294967296;
    }

    resetPreviewHistory() {
      this.previewHistory = [...EMPTY_HISTORY];
      this.previewHistoryTick = null;
      this.previewLastToken = null;
    }

    recordToken(history, token) {
      history.push(token);
      if (history.length >= CONTEXT_TICKS) history.splice(0, history.length - CONTEXT_TICKS + 1);
    }

    motionContext(state, sampler = this.environment) {
      const speed = Math.hypot(state.vx, state.vz), range = this.rayRange();
      const yaw = state.yaw * Math.PI / 180;
      const dx = speed > 1e-6 ? state.vx / speed : -Math.sin(yaw);
      const dz = speed > 1e-6 ? state.vz / speed : Math.cos(yaw);
      const half = this.environment.hullHalfWidth;
      const rawDistances = MOTION_ANGLES.map(angle => {
        const x = dx * Math.cos(angle) - dz * Math.sin(angle);
        const z = dz * Math.cos(angle) + dx * Math.sin(angle);
        return sampler.rayDistance(state.x, state.z, x, z, range);
      });
      const distances = rawDistances.map((distance, i) => {
        const angle = MOTION_ANGLES[i], x = dx * Math.cos(angle) - dz * Math.sin(angle);
        const z = dz * Math.cos(angle) + dx * Math.sin(angle);
        return Math.max(0, distance - half * (Math.abs(x) + Math.abs(z)));
      });
      // Swept hull clearance along momentum, including edge midpoints. A
      // centre-only ray can miss a corner grazing a non-ice block.
      let clearance = distances[2];
      let hitBoundary = rawDistances[2] < range;
      for (const [x, z] of [[-half,-half],[-half,0],[-half,half],[0,-half],[0,half],[half,-half],[half,0],[half,half]]) {
        const distance = sampler.rayDistance(state.x + x, state.z + z, dx, dz, range);
        hitBoundary ||= distance < range;
        clearance = Math.min(clearance, distance);
      }
      distances[2] = clearance;
      const friction = clamp(this.environment.friction(state.x, state.z), 0.001, 0.999999);
      const coastTravel = speed * friction / (1 - friction);
      const timeToEdge = hitBoundary && speed > 1e-6 && clearance < coastTravel
        ? Math.max(0, Math.log1p(-clearance / coastTravel) / Math.log(friction)) : Infinity;
      const brakeTicks = Math.log(1 / (1 + (1 - friction) * Math.abs(state.omega))) / Math.log(friction);
      // W redirects momentum by at most .04 blocks/tick per tick. The
      // network should see danger before the remaining coast time falls
      // below that response time, including cancellation of existing spin.
      const responseTicks = speed / 0.04 + brakeTicks + 4;
      const risk = Number.isFinite(timeToEdge) ? clamp(1 - timeToEdge / responseTicks, 0, 1) : 0;
      return { clearance, timeToEdge, responseTicks, risk, features: [
        ...distances.map(distance => 2 * Math.log1p(clamp(distance, 0, range)) / Math.log1p(range) - 1),
        Number.isFinite(timeToEdge) ? Math.tanh(timeToEdge / 40) : 1,
        2 * risk - 1, Math.tanh(brakeTicks / 20),
      ] };
    }

    rayRange() {
      const value = Number(this.rayRangeInput?.value);
      return Number.isFinite(value) && value > 0 ? value : DEFAULT_RAY_RANGE;
    }

    normalizeTrainingInputs() {
      const learningRateValue = Number(this.learningRateInput?.value);
      const learningRate = Number.isFinite(learningRateValue) && learningRateValue > 0
        ? learningRateValue : DEFAULT_LEARNING_RATE;
      const batchValue = Number(this.batchSizeInput?.value);
      const batchSize = Number.isFinite(batchValue) && batchValue > 0
        ? Math.max(1, Math.floor(batchValue)) : DEFAULT_BATCH_SIZE;
      if (this.learningRateInput) this.learningRateInput.value = String(learningRate);
      if (this.batchSizeInput) this.batchSizeInput.value = String(batchSize);
      const rawUpdate = Number(this.updateBatchSizeInput?.value);
      const updateBatchSize = Number.isFinite(rawUpdate) && rawUpdate > 0 ? Math.max(1, Math.floor(rawUpdate)) : DEFAULT_UPDATE_BATCH_SIZE;
      if (this.updateBatchSizeInput) this.updateBatchSizeInput.value = String(updateBatchSize);
      return { learningRate, batchSize, updateBatchSize };
    }

    featureLabel(index) {
      if (index < RAY_COUNT) {
        const degrees = Math.round(index * 360 / RAY_COUNT);
        return `射线 ${degrees}° · 从船头向 D 方向 · 有符号对数距离`;
      }
      const stateLabels = [
        '船速 · 前向', '船速 · 右向', '速度', '侧滑角 · D 为正', '角速度 · D 为正', '当前位置摩擦',
        '船头 · 沿线', '船头 · 路线右向', '路线横向误差 · 右为正', '路线曲率 · D 为正', '右侧余宽', '左侧余宽',
        '投影距离', '已行进路线', '剩余路线',
      ];
      if (index < RAY_COUNT + stateLabels.length) return stateLabels[index - RAY_COUNT];
      if (index === 51) return '上一 Tick · 推进量';
      if (index === 52) return '上一 Tick · 转向量';
      return ['速度方向射线 −40°', '速度方向射线 −20°', '速度方向射线 0°',
        '速度方向射线 +20°', '速度方向射线 +40°', '预计惯性离冰时间', '惯性离冰风险', '反打消除角速度时间'][index - 53];
    }

    observe(state, hint, previousAction = -1, sampler = this.environment, history = EMPTY_HISTORY, motion = null) {
      const env = this.environment;
      const projection = env.project(state.x, state.z, hint);
      if (!projection) throw Error('请先绘制路线');
      const tx = projection.tx, tz = projection.tz;
      const nx = -tz, nz = tx;
      const lateral = (state.x - projection.x) * nx + (state.z - projection.z) * nz;
      const half = env.halfWidth(projection);
      const room = Math.max(0.25, half - env.hullHalfWidth);
      const angle = state.yaw * Math.PI / 180;
      const bowX = -Math.sin(angle), bowZ = Math.cos(angle);
      const friction = env.friction(state.x, state.z);
      const features = [];
      // The policy sees the ice boundary directly through a radial range scan.
      // Angles are relative to the boat bow: 0° is forward and then clockwise.
      // A ray reports the first non-ice block, or the configured max range.
      // Minecraft yaw increases with D. Its bow derivative is (-bowZ,bowX),
      // so this is the physical right direction, for every heading.
      const rightX = -bowZ, rightZ = bowX;
      const maxRange = this.rayRange();
      for (let ray = 0; ray < RAY_COUNT; ray++) {
        const c = RAY_COS[ray], s = RAY_SIN[ray];
        const dx = bowX * c + rightX * s, dz = bowZ * c + rightZ * s;
        const distance = sampler.rayDistance(state.x, state.z, dx, dz, maxRange);
        // Resolve near-wall changes without squashing the first several blocks
        // into nearly zero inputs. Signed log ranges also remove the positive
        // common offset that used to drive tanh units toward saturation.
        features.push(2 * Math.log1p(clamp(distance, 0, maxRange)) / Math.log1p(maxRange) - 1);
      }
      const forwardSpeed = state.vx * bowX + state.vz * bowZ;
      const lateralSpeed = state.vx * rightX + state.vz * rightZ;
      const speed = Math.hypot(state.vx, state.vz);
      const slip = Math.atan2(lateralSpeed, Math.max(0.05, Math.abs(forwardSpeed))) / Math.PI;
      const routeDistance = Number.isFinite(projection.distance) ? projection.distance : 0;
      const curvature = Number.isFinite(projection.curvature) ? projection.curvature : 0;
      const rightRoom = Math.max(0, half - lateral - env.hullHalfWidth);
      const leftRoom = Math.max(0, half + lateral - env.hullHalfWidth);
      // Compact route and dynamics context. The full route grid is gone; the
      // route contributes only local geometry and a progress target.
      features.push(
        clamp(forwardSpeed / 3.6, -3, 3), clamp(lateralSpeed / 3.6, -3, 3),
        clamp(speed / 3.6, 0, 3), clamp(slip, -1, 1),
        Math.asinh(state.omega / 6) / Math.asinh(15),
        clamp((friction - 0.6) / 0.389, 0, 1),
        bowX * tx + bowZ * tz, bowX * nx + bowZ * nz,
        clamp(lateral / Math.max(1, half), -2, 2), clamp(curvature * 40, -2, 2),
        clamp(rightRoom / 8, 0, 2), clamp(leftRoom / 8, 0, 2),
        clamp(routeDistance / 16, 0, 4), clamp(projection.s / 100, 0, 4),
        clamp((env.length() - projection.s) / 100, 0, 4));
      // -1 represents the real initial state before any key has been pressed.
      features.push(...(CONTROL_VALUES[previousAction] ?? [0, 0]));
      motion ??= this.motionContext(state, sampler);
      features.push(...motion.features);
      if (features.length !== OBSERVATIONS) throw Error('观察量维度不匹配');
      const context = [...history.slice(-(CONTEXT_TICKS - 1)), features];
      return { features, context, projection, lateral, room, motion };
    }

    decide(state, hint, previousAction = -1, sample = false) {
      if (!this.policy) throw Error('神经网络尚未就绪');
      if (this.previewHistoryTick !== null && (state.tick < this.previewHistoryTick || state.tick > this.previewHistoryTick + 1)) this.resetPreviewHistory();
      if (this.previewHistoryTick !== null && state.tick > this.previewHistoryTick && this.previewLastToken)
        this.recordToken(this.previewHistory, this.previewLastToken);
      this.previewHistoryTick = state.tick;
      const observed = this.observe(state, hint, previousAction, this.environment, this.previewHistory);
      const probabilistic = sample || $('deep-preview-mode').value === 'sample';
      const decision = this.policy.decide(observed.context, probabilistic, () => this.previewRandom());
      this.previewLastToken = observed.features;
      this.decision = decision;
      if (this.visible) this.render();
      return { ...decision, projection: observed.projection };
    }

    refreshStats() {
      if (!this.policy) return;
      if (this.bestModel && this.qualityRevision !== this.environment.revision()) {
        this.bestModel = null; this.bestScore = -Infinity; this.quality = null;
      }
      const busy = this.trainingRequested || !!this.trainingPromise;
      $('deep-steps').textContent = this.policy.steps.toLocaleString('zh-CN');
      $('deep-updates').textContent = String(this.policy.updates);
      const diagnostics = this.policy.diagnostics;
      $('deep-effective-samples').textContent = diagnostics
        ? `${diagnostics.trainedSamples}/${diagnostics.collectedSamples}` : '—';
      $('deep-selected').textContent = `${this.backend} · ${this.trainingRequested ? '训练中' : this.policy.updates ? '已更新' : '未训练'}`;
      $('deep-train').disabled = busy || this.environment.length() < 2;
      $('deep-pause').disabled = !this.trainingRequested;
      $('deep-preview').disabled = this.environment.length() < 2;
      $('deep-best').disabled = !this.bestModel;
      if (this.learningRateInput) this.learningRateInput.disabled = busy;
      if (this.batchSizeInput) this.batchSizeInput.disabled = busy;
      if (this.updateBatchSizeInput) this.updateBatchSizeInput.disabled = busy;
      if (this.rayRangeInput) this.rayRangeInput.disabled = busy;
      $('deep-action-label').textContent = this.decision?.label ?? '—';
    }

    render() {
      if (!this.visible) return;
      this.refreshStats();
      if (!this.policy) return;
      $('deep-weight-panel').hidden = false;
      $('deep-actions').hidden = false;
      const probabilities = this.decision?.probabilities ?? ACTIONS.map(() => 0);
      this.actionNodes.forEach((node, index) => {
        node.classList.toggle('chosen', index === this.decision?.action);
        node.style.setProperty('--probability', (probabilities[index] * 100).toFixed(1) + '%');
        node.querySelector('small').textContent = (probabilities[index] * 100).toFixed(0) + '%';
      });
      $('deep-head').disabled = this.graphMode === 'critic';
      $('deep-view').disabled = this.graphMode === 'critic';
      $('deep-param').disabled = this.graphMode === 'critic';
      const count = this.decision?.contextLength ?? 0;
      const entropy = -probabilities.reduce((sum, p) => sum + (p > 0 ? p * Math.log(p) : 0), 0);
      $('deep-network-title').textContent = this.graphMode === 'critic'
        ? '独立价值网络 · 61→32→32→1' : 'Transformer · 2层 / 4头 / 48维';
      $('deep-network-title').title = '100 Tick 上下文 · 每 Tick 61 维状态 · 当前窗口 ' + count + '/100';
      $('deep-legend').textContent = this.graphMode === 'critic' || this.networkView === 'parameters'
        ? '参数 · 青色正权重 / 橙色负权重 · 悬停选择输出维度'
        : '注意力 · 每行相对强度，悬停查看概率 · ' + count + '/100 Tick · 动作熵 ' + entropy.toFixed(2);
      if (this.policy.diagnostics) $('deep-selected').title =
        'PPO KL ' + this.policy.diagnostics.kl.toFixed(4)
        + ' · 有效样本 ' + this.policy.diagnostics.trainedSamples + '/' + this.policy.diagnostics.collectedSamples
        + ' · 梯度分块 ' + this.policy.diagnostics.actualBatchSize + '（配置 ' + this.policy.diagnostics.updateBatchSize + '）'
        + ' · ' + this.policy.diagnostics.gradientBatches + ' 个分块 · ' + this.policy.diagnostics.optimizerSteps + ' 次优化步';
      else $('deep-selected').removeAttribute('title');
      this.drawNetwork();
      this.drawWeightStrip();
    }

    activeWeight() {
      if (!this.policy) return null;
      let name, offset = 0, columns;
      if (this.graphMode === 'critic') name = 'critic_' + (this.attentionLayer + 1) + '/kernel';
      else if (['q', 'k', 'v'].includes(this.parameterName)) {
        name = 'block_' + (this.attentionLayer + 1) + '/qkv/kernel';
        offset = ['q', 'k', 'v'].indexOf(this.parameterName) * MODEL_WIDTH + this.attentionHead * MODEL_WIDTH / HEADS;
        columns = MODEL_WIDTH / HEADS;
      } else name = this.parameterName === 'embedding' ? 'embedding/kernel'
        : 'block_' + (this.attentionLayer + 1) + '/' + this.parameterName + '/kernel';
      const entry = this.policy.mirror.get(name);
      if (!entry) return null;
      return { name, ...entry, rows: entry.shape[0], columns: columns ?? entry.shape[1], offset, stride: entry.shape[1] };
    }

    drawNetwork() {
      const canvas = this.canvas, ctx = this.context, dpr = Math.min(devicePixelRatio || 1, 2);
      const width = canvas.clientWidth, height = canvas.clientHeight;
      if (!width || !height) return;
      if (canvas.width !== Math.round(width * dpr) || canvas.height !== Math.round(height * dpr)) {
        canvas.width = Math.round(width * dpr); canvas.height = Math.round(height * dpr);
      }
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctx.fillStyle = '#1e1e1e'; ctx.fillRect(0, 0, width, height);
      ctx.font = '10px Consolas, monospace'; ctx.textAlign = 'left'; ctx.fillStyle = '#9da0a4';
      const x = 32, y = 25, w = width - 43, h = height - 94;
      this.heatGeometry = { x, y, w, h };
      if (this.graphMode === 'critic' || this.networkView === 'parameters') {
        const entry = this.activeWeight(); if (!entry) return;
        let peak = .001;
        for (let row = 0; row < entry.rows; row++) for (let col = 0; col < entry.columns; col++)
          peak = Math.max(peak, Math.abs(entry.values[row * entry.stride + entry.offset + col]));
        const cw = w / entry.columns, ch = h / entry.rows;
        for (let row = 0; row < entry.rows; row++) for (let col = 0; col < entry.columns; col++) {
          const value = entry.values[row * entry.stride + entry.offset + col], a = .08 + .92 * Math.sqrt(Math.abs(value) / peak);
          ctx.fillStyle = value >= 0 ? 'rgba(78,201,176,' + a + ')' : 'rgba(244,135,113,' + a + ')';
          ctx.fillRect(x + col * cw, y + row * ch, Math.max(.5, cw - .35), Math.max(.5, ch - .35));
        }
        const selected = Math.min(this.selectedNeuron.index, entry.columns - 1);
        ctx.strokeStyle = '#d4d4d4'; ctx.lineWidth = .8; ctx.strokeRect(x + selected * cw, y, cw, h);
        ctx.fillStyle = '#9da0a4';
        ctx.fillText(entry.rows + ' × ' + entry.columns + ' · max |W| ' + peak.toFixed(3), x, 15);
        ctx.fillText('输入维度 ↓ · 输出维度 →', x, y + h + 18);
        return;
      }
      const count = this.decision?.contextLength ?? 0, start = CONTEXT_TICKS - count;
      const layers = this.decision?.attentions ?? [], matrix = layers[this.attentionLayer]?.[this.attentionHead];
      const cw = w / CONTEXT_TICKS, ch = h / CONTEXT_TICKS;
      for (let query = 0; query < CONTEXT_TICKS; query++) {
        let peak = 1e-9;
        if (query >= start && matrix) {
          for (let key = start; key <= query; key++)
            peak = Math.max(peak, matrix[(query - start) * count + key - start] ?? 0);
        }
        for (let key = 0; key < CONTEXT_TICKS; key++) {
          const valid = query >= start && key >= start && key <= query;
          const probability = valid && matrix ? matrix[(query - start) * count + key - start] : 0;
          ctx.fillStyle = !valid ? '#262629' : 'rgba(78,201,176,' + (.04 + .96 * Math.sqrt(probability / peak)) + ')';
          ctx.fillRect(x + key * cw, y + query * ch, Math.max(.5, cw), Math.max(.5, ch));
        }
      }
      ctx.strokeStyle = '#9da0a4'; ctx.lineWidth = .7; ctx.strokeRect(x, y + h - ch, w, ch);
      ctx.fillStyle = '#9da0a4'; ctx.fillText('L' + (this.attentionLayer + 1) + ' · H' + (this.attentionHead + 1), x, 15);
      ctx.fillText('−99', 2, y + 7); ctx.fillText('现在', 2, y + h);
      ctx.fillText('−99 Tick', x, y + h + 15); ctx.textAlign = 'right'; ctx.fillText('现在', x + w, y + h + 15); ctx.textAlign = 'left';
      for (let head = 0; head < HEADS; head++) {
        const row = layers[this.attentionLayer]?.[head], top = y + h + 25 + head * 10;
        let peak = 1e-9;
        if (row) for (let key = 0; key < count; key++) peak = Math.max(peak, row[(count - 1) * count + key] ?? 0);
        ctx.fillStyle = '#9da0a4'; ctx.fillText('H' + (head + 1), 7, top + 7);
        for (let key = 0; key < CONTEXT_TICKS; key++) {
          const probability = key >= start && row ? row[(count - 1) * count + key - start] : 0;
          ctx.fillStyle = key < start ? '#262629' : 'rgba(88,196,221,' + (.05 + .95 * Math.sqrt(probability / peak)) + ')';
          ctx.fillRect(x + key * cw, top, cw, 7);
        }
      }
    }

    inspectCell(event) {
      const rect = this.canvas.getBoundingClientRect(), g = this.heatGeometry;
      if (!g) return;
      const px = event.clientX - rect.left, py = event.clientY - rect.top;
      if (px < g.x || px >= g.x + g.w || py < g.y || py >= g.y + g.h) return;
      if (this.graphMode === 'critic' || this.networkView === 'parameters') {
        const entry = this.activeWeight(); if (!entry) return;
        const row = Math.floor((py - g.y) / g.h * entry.rows), col = Math.floor((px - g.x) / g.w * entry.columns);
        this.canvas.title = entry.name + '[' + row + ',' + (entry.offset + col) + '] = '
          + entry.values[row * entry.stride + entry.offset + col].toFixed(6);
        if (this.selectedNeuron.index !== col) { this.selectedNeuron.index = col; this.render(); }
      } else {
        const query = Math.floor((py - g.y) / g.h * CONTEXT_TICKS), key = Math.floor((px - g.x) / g.w * CONTEXT_TICKS);
        const count = this.decision?.contextLength ?? 0, start = CONTEXT_TICKS - count;
        const matrix = this.decision?.attentions?.[this.attentionLayer]?.[this.attentionHead];
        const probability = matrix && query >= start && key >= start ? matrix[(query - start) * count + key - start] : 0;
        this.canvas.title = query < start || key < start ? '缺失历史帧 · 已屏蔽'
          : key > query ? '未来帧 · 已屏蔽'
            : '查询 T' + (query - 99) + ' → T' + (key - 99) + ' · ' + ((probability ?? 0) * 100).toFixed(3) + '%';
      }
    }

    drawWeightStrip() {
      const canvas = this.strip, ctx = this.stripContext, dpr = Math.min(devicePixelRatio || 1, 2);
      const width = canvas.clientWidth, height = canvas.clientHeight;
      if (!width || !height) return;
      if (canvas.width !== Math.round(width * dpr) || canvas.height !== Math.round(height * dpr)) {
        canvas.width = Math.round(width * dpr); canvas.height = Math.round(height * dpr);
      }
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0); ctx.fillStyle = '#202022'; ctx.fillRect(0, 0, width, height);
      let values = [], title;
      if (this.visualMode === 'weights') {
        const entry = this.activeWeight(); if (!entry) return;
        const index = Math.min(this.selectedNeuron.index, entry.columns - 1);
        values = Array.from({ length: entry.rows }, (_, row) => entry.values[row * entry.stride + entry.offset + index]);
        const norm = Math.sqrt(values.reduce((sum, x) => sum + x * x, 0));
        title = (this.graphMode === 'critic' ? 'C' : this.parameterName.toUpperCase()) + ' · 输出 '
          + (entry.offset + index + 1) + ' · ' + values.length + ' 权重 · L2 ' + norm.toFixed(3);
        $('deep-neuron-detail').title = entry.name + ' · ' + values.filter(x => x < 0).length + ' 负权重';
      } else {
        values = this.graphMode === 'critic' ? this.decision?.criticLayers?.[this.attentionLayer] ?? []
          : this.decision?.activations?.[this.attentionLayer] ?? [];
        title = (this.graphMode === 'critic' ? 'C' : 'L') + (this.attentionLayer + 1) + ' · 当前 Tick · ' + values.length + ' 维激活';
      }
      $('deep-neuron-detail').textContent = title;
      const peak = Math.max(.01, ...values.map(Math.abs)), baseline = height / 2, step = (width - 46) / Math.max(1, values.length);
      ctx.strokeStyle = '#454545'; ctx.beginPath(); ctx.moveTo(37, baseline); ctx.lineTo(width - 7, baseline); ctx.stroke();
      ctx.font = '9px Consolas, monospace'; ctx.fillStyle = '#9da0a4'; ctx.textAlign = 'left';
      ctx.fillText('+' + peak.toFixed(2), 2, 11); ctx.fillText('0', 2, baseline + 3); ctx.fillText('−' + peak.toFixed(2), 2, height - 3);
      values.forEach((value, i) => {
        ctx.strokeStyle = value >= 0 ? '#4ec9b0' : '#f48771'; ctx.lineWidth = Math.max(.6, Math.min(4, step * .7));
        const x = 38 + (i + .5) * step; ctx.beginPath(); ctx.moveTo(x, baseline);
        ctx.lineTo(x, baseline - value / peak * (height / 2 - 6)); ctx.stroke();
      });
    }

    randomStart() {
      const env = this.environment, length = env.length();
      const difficulty = clamp((this.policy?.updates ?? 0) / 60, 0, 1);
      for (let attempt = 0; attempt < 40; attempt++) {
        // Every bend receives training data from the beginning. Restarting
        // only at s=0 left later parts of the route effectively unseen.
        const s = attempt === 0 && this.random() < 0.25 ? 0 : this.random() * Math.max(0, length - 6);
        const p = env.routeAt(s);
        const coldStart = this.random() < 0.25;
        const room = Math.max(0, Math.min(1, env.halfWidth(p) - env.hullHalfWidth - 0.2));
        const offset = (this.random() * 2 - 1) * room * difficulty * Number(!coldStart);
        const x = p.x - p.tz * offset, z = p.z + p.tx * offset;
        if (!env.hullOnIce(x, z)) continue;
        const safeSpeed = Math.min(1.2, 0.2 / Math.sqrt(Math.max(Math.abs(p.curvature ?? 0), 0.003)));
        const speed = this.random() * Math.min(0.2 + difficulty, safeSpeed * 0.65) * Number(!coldStart);
        return {
          state: { x, z, vx: p.tx * speed, vz: p.tz * speed,
            yaw: Math.fround(Math.atan2(-p.tx, p.tz) * 180 / Math.PI + (this.random() * 2 - 1) * 8 * difficulty * Number(!coldStart)),
            omega: Math.fround((this.random() * 2 - 1) * 0.7 * difficulty * Number(!coldStart)), tick: 0 },
          progress: s, previousAction: -1, history: [...EMPTY_HISTORY], age: 0,
        };
      }
      throw Error('路线上找不到整船压冰的训练起点');
    }

    drivingReward(previous, next, nearest, keys = {}) {
      const distance = Number.isFinite(nearest.distance)
        ? nearest.distance : Math.hypot(next.x - nearest.x, next.z - nearest.z);
      const routePenalty = distance ** 2 + 8 * Math.max(0, distance - 1) ** 2;
      const speed = Math.hypot(previous.vx, previous.vz), nextSpeed = Math.hypot(next.vx, next.vz);
      // Increasing, bounded speed score. Differencing the same potential for
      // acceleration and braking prevents profitable accelerate/brake cycles.
      // Its diminishing high-speed gain cannot outweigh a >1-block deviation.
      const potential = v => 1 - 1 / (1 + (v / 1.2) ** 2);
      const speedReward = 16 * (potential(nextSpeed) - potential(speed))
        - (nextSpeed - speed <= 1e-6 ? 0.05 : 0);
      const keyReward = (keys.w ? 0.3 : 0) - (keys.s ? 0.3 : 0);
      // omega is the actual post-physics angular velocity in degrees/Tick.
      const angularPenalty = (next.omega / 15) ** 2;
      return { reward: speedReward - routePenalty + keyReward - angularPenalty,
        routePenalty, speedReward, keyReward, angularPenalty };
    }

    async collectBatch(count = this.trainingConfig?.batchSize ?? DEFAULT_BATCH_SIZE) {
      const env = this.environment;
      const revision = env.revision();
      const lanes = this.trainingLanes(count);
      if (!this.rolloutState || this.rolloutState.revision !== revision || this.rolloutState.episodes.length !== lanes) {
        this.rolloutState = { revision, sampler: env.createTrainingSampler?.() ?? env,
          episodes: Array.from({ length: lanes }, () => this.randomStart()) };
      }
      const { episodes, sampler } = this.rolloutState;
      const trajectories = Array.from({ length: lanes }, () => []);
      let collected = 0, completed = 0, wins = 0, lastRender = performance.now();
      while (collected < count && this.trainingRequested) {
        if (env.revision() !== revision) throw Error('地图或路线已修改，请重新开始训练');
        const active = Math.min(lanes, count - collected);
        const observations = episodes.slice(0, active).map(episode =>
          this.observe(episode.state, episode.progress, episode.previousAction, sampler, episode.history, episode.motion));
        const decisions = await this.policy.decideBatch(observations.map(row => row.context), () => this.random());
        for (let lane = 0; lane < active; lane++) {
          const episode = episodes[lane], observed = observations[lane], decision = decisions[lane];
          // Record the likelihood of the exact sampled action.
          const next = env.step(episode.state, decision.keys);
          const projected = env.project(next.x, next.z, episode.progress);
          // The reward uses the globally nearest route point, independent of
          // the local progress anchor used to keep observations continuous.
          const nearest = env.nearestRoute?.(next.x, next.z, episode.progress) ?? projected;
          const rewardTerms = this.drivingReward(episode.state, next, nearest, decision.keys);
          const onIce = env.hullOnIce(next.x, next.z);
          const nextMotion = this.motionContext(next, sampler);
          const end = env.routeAt(env.length());
          const finished = onIce && projected.s >= env.length() - 1.5 && Math.hypot(next.x - end.x, next.z - end.z) < 4;
          const timedOut = episode.age + 1 >= Math.max(220, Math.min(650, env.length() * 3));
          // Standing still and leaving the ice do not shorten the negative
          // return. Time limits truncate a trajectory with value bootstrapping;
          // they are not terminals that let the agent escape future penalties.
          const transition = { observation: observed.features, context: observed.context, action: decision.action,
            logProbability: decision.logProbability, value: decision.value,
            reward: rewardTerms.reward, rewardTerms, done: finished };
          if (timedOut && !finished) {
            transition.trajectoryEnd = true;
            const tail = this.observe(next, projected.s, decision.action, sampler, [], nextMotion);
            transition.nextValue = this.policy.fastDecide(tail.context, false, () => 0.5, false).value;
          }
          trajectories[lane].push(transition);
          this.lastRewardTerms = rewardTerms;
          if (finished || timedOut) {
            completed++; wins += Number(finished);
            this.episodes++;
            this.wins += Number(finished);
            episodes[lane] = this.randomStart();
          } else {
            episode.state = next;
            episode.progress = projected.s;
            episode.previousAction = decision.action;
            episode.history ??= [...EMPTY_HISTORY];
            this.recordToken(episode.history, observed.features);
            episode.motion = nextMotion;
            episode.age++;
          }
        }
        collected += active;
        if (performance.now() - lastRender >= 80 || collected === count) {
          this.inspectionContext = observations[0].context;
          this.decision = this.policy.fastDecide(this.inspectionContext);
          this.status(`采样 ${collected}/${count} tick · ${lanes} 艘并行 · 本轮 ${completed} 次结束`);
          this.render();
          await new Promise(resolve => setTimeout(resolve, 0));
          lastRender = performance.now();
        }
      }
      const continuing = trajectories.map((steps, lane) => ({ steps, lane }))
        .filter(({ steps }) => steps.length && !steps.at(-1).done && !steps.at(-1).trajectoryEnd);
      if (continuing.length) {
        const tails = await this.policy.decideBatch(continuing.map(({ lane }) => {
          const episode = episodes[lane];
          return this.observe(episode.state, episode.progress, episode.previousAction, sampler, episode.history, episode.motion).context;
        }), () => this.random());
        continuing.forEach(({ steps }, i) => {
          steps.at(-1).nextValue = tails[i].value;
          steps.at(-1).trajectoryEnd = true;
        });
      }
      return { transitions: trajectories.flat(), bootstrap: 0, completed, wins, lanes };
    }

    trainingLanes(count) {
      // Keep at least 128 consecutive ticks per trajectory for GAE. Increasing
      // the user's batch expands independent boats instead of a single run.
      return Math.min(2048, Math.max(1, Math.floor(count / 128)));
    }

    async evaluatePolicy(cancelable = false, mode = $('deep-preview-mode').value) {
      const env = this.environment, revision = env.revision();
      if (this.qualityRevision !== revision || (this.quality && this.quality.mode !== mode)) {
        this.qualityRevision = revision; this.bestScore = -Infinity; this.bestModel = null;
        this.qualitySignature = env.signature();
      }
      const sampler = env.createTrainingSampler?.() ?? env, length = env.length(), end = env.routeAt(length);
      let progressTotal = 0, wins = 0, departures = 0, spinTotal = 0;
      for (const start of [0, 0.25, 0.5, 0.75]) {
        const point = env.routeAt(length * start);
        if (!env.hullOnIce(point.x, point.z)) { departures++; continue; }
        let state = { x: point.x, z: point.z, vx: 0, vz: 0, yaw: Math.fround(Math.atan2(-point.tx, point.tz) * 180 / Math.PI), omega: 0, tick: 0 };
        let progress = point.s, previousAction = -1, bestProgress = progress, maxSpin = 0;
        const history = [...EMPTY_HISTORY];
        let seed = 0x2602 + Math.round(start * 1000);
        const random = () => { seed ^= seed << 13; seed ^= seed >>> 17; seed ^= seed << 5; return (seed >>> 0) / 4294967296; };
        for (let tick = 0; tick < Math.max(220, Math.min(650, length * 8)); tick++) {
          if (tick % 8 === 0) {
            await new Promise(resolve => setTimeout(resolve, 0));
            if ((cancelable && !this.trainingRequested) || env.revision() !== revision) return this.quality;
          }
          const observed = this.observe(state, progress, previousAction, sampler, history);
          const decision = this.policy.fastDecide(observed.context, mode === 'sample', random, false);
          state = env.step(state, decision.keys); previousAction = decision.action;
          this.recordToken(history, observed.features);
          progress = env.project(state.x, state.z, progress).s;
          bestProgress = Math.max(bestProgress, progress); maxSpin = Math.max(maxSpin, Math.abs(state.omega));
          if (!env.hullOnIce(state.x, state.z)) { departures++; break; }
          if (progress >= length - 1.5 && Math.hypot(state.x - end.x, state.z - end.z) < 4) { wins++; bestProgress = length; break; }
        }
        progressTotal += clamp((bestProgress - point.s) / Math.max(1, length - point.s), 0, 1);
        spinTotal += maxSpin;
      }
      this.quality = { progress: progressTotal / 4, wins, departures, maxSpin: spinTotal / 4, updates: this.policy.updates, mode };
      const score = wins + this.quality.progress - departures * 0.15 - spinTotal * 0.0005;
      if (score > this.bestScore) {
        this.bestScore = score; this.bestModel = this.policy.export();
        try { localStorage.setItem(`${STORAGE_KEY}-best`, JSON.stringify({ signature: this.qualitySignature, score, model: this.bestModel, quality: this.quality })); }
        catch (_) { /* the live checkpoint remains available */ }
      }
      return this.quality;
    }

    async train() {
      await this.ready();
      if (this.trainingPromise) return this.trainingPromise;
      if (this.environment.length() < 2) throw Error('请先画至少 2 格的路线');
      if (this.policy.rewardSchema !== REWARD_SCHEMA) {
        // The old critic estimates a different return. Reset its output before
        // collecting new rewards; preserve the learned decision policy.
        tf.tidy(() => {
          for (const name of ['value/kernel', 'value/bias']) {
            const variable = this.policy.parameters.get(name);
            variable.assign(tf.zeros(variable.shape));
          }
        });
        this.policy.optimizer.dispose();
        this.policy.optimizer = tf.train.adam(this.policy.learningRate, .9, .999, 1e-5);
        this.policy.rewardSchema = REWARD_SCHEMA;
        await this.policy.syncWeightsAsync();
        this.rolloutState = null;
        this.quality = null; this.bestModel = null; this.bestScore = -Infinity;
      }
      this.showWeights();
      this.trainingConfig = this.normalizeTrainingInputs();
      this.policy.setLearningRate(this.trainingConfig.learningRate);
      this.trainingRequested = true;
      this.refreshStats();
      this.trainingPromise = (async () => {
        try {
          this.status('测量 CPU / GPU 批量决策耗时…');
          const observation = this.observe(this.randomStart().state, 0).features;
          await this.policy.configureRollout(Array.from({ length: this.trainingLanes(this.trainingConfig.batchSize) }, () => [observation]));
          while (this.trainingRequested && this.visible) {
            const start = performance.now();
            const batch = await this.collectBatch(this.trainingConfig.batchSize);
            if (!this.trainingRequested || !batch.transitions.length) break;
            const sampled = performance.now();
            this.status(`正在更新 PPO · 采样 ${batch.transitions.length} · 更新批次 ${this.trainingConfig.updateBatchSize} · lr ${this.trainingConfig.learningRate}`);
            this.lastLoss = await this.policy.update(batch.transitions, batch.bootstrap, () => this.random(), {
              ...this.trainingConfig, shouldStop: () => !this.trainingRequested || !this.visible,
              onProgress: progress => this.status(`汇总梯度 · 第 ${progress.epoch}/4 轮 · ${progress.samples}/${progress.total} 个样本`),
            });
            const updated = performance.now();
            this.trainingMetrics = { samplingMs: sampled - start, updateMs: updated - sampled,
              samplesPerSecond: batch.transitions.length * 1000 / (updated - start), lanes: batch.lanes,
              inference: this.policy.rolloutBackend, inferenceBenchmark: this.policy.rolloutBenchmarks };
            this.weights = this.policy.connectionWeights(this.graphMode);
            if (this.inspectionContext) this.decision = this.policy.fastDecide(this.inspectionContext);
            if (!this.quality || this.policy.updates % 50 === 0) await this.evaluatePolicy(true);
            try { localStorage.setItem(STORAGE_KEY, JSON.stringify(this.policy.export())); }
            catch (error) { this.status(`模型已更新；自动保存失败：${error.message}`); }
            this.status(`第 ${this.policy.updates} 批 · ${Math.round(this.trainingMetrics.samplesPerSecond).toLocaleString()} tick/s · ${this.policy.rolloutBackend.toUpperCase()} 采样 ${Math.round(this.trainingMetrics.samplingMs)}ms / ${this.backend} 更新 ${Math.round(this.trainingMetrics.updateMs)}ms`);
            if (this.policy.diagnostics?.rolledBack) this.status(`本批更新已回滚 · 步长过大或损失非有限 · 学习率 ${this.trainingConfig.learningRate}`);
            else if (this.policy.diagnostics?.backtracks) this.status(`第 ${this.policy.updates} 批 · lr ${this.trainingConfig.learningRate} · 更新步缩至 ${(this.policy.diagnostics.stepScale * 100).toFixed(1)}% · ${Math.round(this.trainingMetrics.samplesPerSecond).toLocaleString()} tick/s`);
            $('deep-status').title = `采样 ${this.trainingConfig.batchSize} · 更新 ${this.trainingConfig.updateBatchSize} · lr ${this.trainingConfig.learningRate} · ${batch.lanes} 艘 · 完成 ${batch.wins}/${batch.completed} · 损失 ${Number.isFinite(this.lastLoss) ? this.lastLoss.toFixed(3) : '暂停前未完成批次'}`;
            if (this.quality) $('deep-status').title += ` · 四段试驾 ${this.quality.wins}/4 到达 · 平均进度 ${(this.quality.progress * 100).toFixed(0)}%`;
            if (this.policy.diagnostics) $('deep-status').title += ` · 有效样本 ${this.policy.diagnostics.trainedSamples}/${this.policy.diagnostics.collectedSamples} · ${this.policy.diagnostics.gradientBatches} 个梯度分块 · KL ${this.policy.diagnostics.kl.toFixed(4)} · 动作熵 ${this.policy.diagnostics.entropy.toFixed(2)} · ${this.policy.diagnostics.optimizerSteps} 次优化 · 更新步 ${(this.policy.diagnostics.stepScale * 100).toFixed(1)}%`;
            if (this.lastRewardTerms) $('deep-status').title += ` · 最近 Tick：路线 −${this.lastRewardTerms.routePenalty.toFixed(3)} / 速度 ${this.lastRewardTerms.speedReward.toFixed(3)} / 按键 ${this.lastRewardTerms.keyReward.toFixed(3)} / 角速 −${this.lastRewardTerms.angularPenalty.toFixed(3)}`;
            this.render();
            await tf.nextFrame();
          }
        } finally {
          this.trainingRequested = false;
          this.trainingPromise = null;
          this.trainingConfig = null;
          this.refreshStats();
          if (this.visible) this.status(`训练已暂停 · ${this.policy.updates} 批 / ${this.policy.steps} tick · 可预览当前权重`);
        }
      })();
      return this.trainingPromise;
    }

    async pause() {
      this.trainingRequested = false;
      if (this.trainingPromise) await this.trainingPromise;
      this.render();
    }

    async resetModel() {
      await this.pause();
      await this.ready();
      // Preserve the current model before replacing it, including unsaved work.
      localStorage.setItem(`${STORAGE_KEY}-previous`, JSON.stringify(this.policy.export()));
      this.policy.dispose();
      this.policy = new IceBoatPolicy();
      this.readyPromise = Promise.resolve(this.policy);
      this.policy.setLearningRate(this.normalizeTrainingInputs().learningRate);
      this.resetPreviewHistory();
      this.weights = this.policy.connectionWeights(this.graphMode);
      this.rolloutState = null; this.trainingMetrics = null; this.decision = null;
      this.lastRewardTerms = null;
      this.episodes = 0; this.wins = 0; this.seed = 0x26b02;
      this.bestModel = null; this.bestScore = -Infinity; this.quality = null;
      localStorage.setItem(STORAGE_KEY, JSON.stringify(this.policy.export()));
      this.status('已新建网络 · 上一模型已备份 · 请开始训练');
      this.render();
    }

    async restoreBest() {
      await this.pause();
      if (!this.bestModel) return;
      this.import(this.bestModel);
      this.status(`已恢复最佳试驾模型 · 第 ${this.policy.updates} 批`);
    }

    requestPause() { this.trainingRequested = false; }

    export() { return this.policy.export(); }

    import(data) {
      const result = this.policy.import(data);
      this.rolloutState = null;
      this.resetPreviewHistory();
      this.lastRewardTerms = null;
      this.weights = this.policy.connectionWeights(this.graphMode);
      try { localStorage.setItem(STORAGE_KEY, JSON.stringify(this.policy.export())); } catch (_) { /* export still works */ }
      this.decision = null;
      this.status(`Transformer 已导入 · ${this.policy.updates} 批 · 上下文 ${CONTEXT_TICKS} Tick`);
      this.render();
      return result;
    }
  }

  globalThis.IceBoatWorkbench = IceBoatWorkbench;
})();
