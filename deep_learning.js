(() => {
  'use strict';

  // The browser trainer and the live driver share this exact TensorFlow.js model.
  const HISTORY_TICKS = 40;
  const LEGACY_OBSERVATIONS = 60;
  const OBSERVATIONS = LEGACY_OBSERVATIONS + HISTORY_TICKS * 2 + 8;
  const OBSERVATION_SCHEMA = 'rays-motion-40tick-controls-v7';
  const HIDDEN = Object.freeze([48, 48, 32, 16]);
  const CRITIC_HIDDEN = Object.freeze([32, 32]);
  const REWARD_SCALE = 0.05;
  const EXPLORATION = 0.02;
  class CenteredTanh extends tf.layers.Layer {
    static className = 'CenteredTanh';
    computeOutputShape(shape) { return shape; }
    call(inputs) {
      return tf.tidy(() => {
        const input = Array.isArray(inputs) ? inputs[0] : inputs;
        const { mean, variance } = tf.moments(input, 1, true);
        return tf.tanh(tf.div(tf.sub(input, mean), tf.sqrt(tf.add(variance, 1e-5))));
      });
    }
  }
  tf.serialization.registerClass(CenteredTanh);
  const DEFAULT_LEARNING_RATE = 0.00025;
  const DEFAULT_BATCH_SIZE = 1024;
  const ACTIONS = Object.freeze([
    { label: '—', keys: {} },
    { label: 'W', keys: { w: true } },
    { label: 'A', keys: { a: true } },
    { label: 'D', keys: { d: true } },
    { label: 'S', keys: { s: true } },
    { label: 'WA', keys: { w: true, a: true } },
    { label: 'WD', keys: { w: true, d: true } },
    { label: 'SA', keys: { s: true, a: true } },
    { label: 'SD', keys: { s: true, d: true } },
  ]);

  class IceBoatPolicy {
    constructor() {
      if (!globalThis.tf) throw Error('TensorFlow.js 未加载');
      const input = tf.input({ shape: [OBSERVATIONS] });
      const hidden = [];
      this.denseLayers = [];
      let previous = input;
      HIDDEN.forEach((units, index) => {
        const layer = tf.layers.dense({ units, name: `hidden_${index + 1}`,
          kernelInitializer: tf.initializers.glorotUniform({ seed: 26 + index }) });
        this.denseLayers.push(layer);
        previous = new CenteredTanh({ name: `actor_norm_${index + 1}` }).apply(layer.apply(previous));
        hidden.push(previous);
      });
      const actor = tf.layers.dense({ units: ACTIONS.length, name: 'actions',
        kernelInitializer: tf.initializers.randomNormal({ stddev: 0.01, seed: 31 }) });
      this.denseLayers.push(actor);
      const logits = actor.apply(previous);
      const valueHidden = [];
      previous = input;
      CRITIC_HIDDEN.forEach((units, index) => {
        const layer = tf.layers.dense({ units, name: `critic_${index + 1}`,
          kernelInitializer: tf.initializers.glorotUniform({ seed: 40 + index }) });
        this.denseLayers.push(layer);
        previous = new CenteredTanh({ name: `critic_norm_${index + 1}` }).apply(layer.apply(previous));
        valueHidden.push(previous);
      });
      const critic = tf.layers.dense({ units: 1, name: 'value',
        kernelInitializer: tf.initializers.randomNormal({ stddev: 0.01, seed: 44 }) });
      this.denseLayers.push(critic);
      const value = critic.apply(previous);
      this.actorModel = tf.model({ inputs: input, outputs: logits });
      this.criticModel = tf.model({ inputs: input, outputs: value });
      this.model = tf.model({ inputs: input, outputs: [...hidden, logits, ...valueHidden, value] });
      this.trainModel = tf.model({ inputs: input, outputs: [logits, value] });
      const initial = actor.getWeights();
      const actionBias = tf.tensor1d([0, 0.3, 0, 0, 0, 0.15, 0.15, 0, 0]);
      try { actor.setWeights([initial[0], actionBias]); }
      finally { actionBias.dispose(); }
      this.learningRate = DEFAULT_LEARNING_RATE;
      this.optimizer = tf.train.adam(this.learningRate);
      this.updates = 0;
      this.steps = 0;
      this.rolloutBackend = 'cpu';
      this.rolloutBenchmarks = null;
      this.diagnostics = null;
      this.syncWeights();
    }

    setLearningRate(value) {
      const next = Number(value);
      if (!Number.isFinite(next) || next <= 0 || next === this.learningRate) return this.learningRate;
      if (typeof this.optimizer.dispose === 'function') this.optimizer.dispose();
      this.learningRate = next;
      this.optimizer = tf.train.adam(this.learningRate);
      return this.learningRate;
    }

    syncWeights() {
      this.dense = this.denseLayers.map(layer => {
        const [kernel, bias] = layer.getWeights();
        return { kernel: Float32Array.from(kernel.dataSync()), bias: Float32Array.from(bias.dataSync()),
          source: kernel.shape[0], target: kernel.shape[1] };
      });
    }

    result(observation, hidden, raw, value, sample, random, valueHidden = []) {
      const peak = Math.max(...raw);
      const exps = raw.map(x => Math.exp(x - peak));
      const total = exps.reduce((a, b) => a + b, 0);
      const probabilities = exps.map(x => (1 - EXPLORATION) * x / total + EXPLORATION / ACTIONS.length);
      let action = probabilities.indexOf(Math.max(...probabilities));
      if (sample) {
        let threshold = random();
        for (let i = 0; i < probabilities.length; i++) {
          threshold -= probabilities[i];
          if (threshold <= 0) { action = i; break; }
        }
      }
      return {
        action, label: ACTIONS[action].label, keys: { w: false, a: false, s: false, d: false, ...ACTIONS[action].keys },
        probability: probabilities[action], logProbability: Math.log(Math.max(1e-9, probabilities[action])),
        probabilities, value, layers: [observation.slice(), ...hidden, [...probabilities, Math.tanh(value / 10)]],
        valueLayers: [observation.slice(), ...valueHidden, [Math.tanh(value / 2)]],
      };
    }

    decide(observation, sample = false, random = Math.random) {
      return this.fastDecide(observation, sample, random);
    }

    // Browser physics stays on the CPU. Use a Float32 mirror of the exact
    // TensorFlow.js weights for rollout inference, avoiding one GPU readback
    // for every simulated tick; PPO gradient batches still run on the GPU.
    fastDecide(observation, sample = false, random = Math.random) {
      if (observation.length !== OBSERVATIONS || observation.some(x => !Number.isFinite(x))) {
        throw Error('神经网络观察量无效');
      }
      let source = observation;
      const hidden = [];
      for (let layer = 0; layer < HIDDEN.length; layer++) {
        const dense = this.dense[layer], output = new Array(dense.target);
        for (let j = 0; j < dense.target; j++) {
          let sum = dense.bias[j];
          for (let i = 0; i < dense.source; i++) sum += source[i] * dense.kernel[i * dense.target + j];
          output[j] = sum;
        }
        this.normalizeHidden(output);
        hidden.push(output);
        source = output;
      }
      const actor = this.dense[HIDDEN.length];
      const raw = new Array(actor.target);
      for (let j = 0; j < actor.target; j++) {
        let sum = actor.bias[j];
        for (let i = 0; i < actor.source; i++) sum += source[i] * actor.kernel[i * actor.target + j];
        raw[j] = sum;
      }
      source = observation;
      const valueHidden = [];
      for (let layer = 0; layer < CRITIC_HIDDEN.length; layer++) {
        const dense = this.dense[HIDDEN.length + 1 + layer], output = new Array(dense.target);
        for (let j = 0; j < dense.target; j++) {
          let sum = dense.bias[j];
          for (let i = 0; i < dense.source; i++) sum += source[i] * dense.kernel[i * dense.target + j];
          output[j] = sum;
        }
        this.normalizeHidden(output);
        valueHidden.push(output); source = output;
      }
      const critic = this.dense.at(-1);
      let value = critic.bias[0];
      for (let i = 0; i < critic.source; i++) value += source[i] * critic.kernel[i];
      return this.result(observation, hidden, raw, value, sample, random, valueHidden);
    }

    normalizeHidden(values) {
      const mean = values.reduce((sum, value) => sum + value, 0) / values.length;
      const variance = values.reduce((sum, value) => sum + (value - mean) ** 2, 0) / values.length;
      const scale = 1 / Math.sqrt(variance + 1e-5);
      for (let i = 0; i < values.length; i++) values[i] = Math.tanh((values[i] - mean) * scale);
    }

    // Independent boats share one GPU forward pass and one asynchronous read.
    // No intermediate activation readbacks are needed while showing weights.
    async decideBatch(observations, random = Math.random) {
      if (this.rolloutBackend !== 'gpu' || tf.getBackend() === 'cpu') {
        return observations.map(row => this.fastDecide(row, true, random));
      }
      const packed = new Float32Array(observations.length * OBSERVATIONS);
      observations.forEach((row, i) => packed.set(row, i * OBSERVATIONS));
      const prediction = tf.tidy(() => {
        const input = tf.tensor2d(packed, [observations.length, OBSERVATIONS]);
        const [logits, value] = this.trainModel.predict(input);
        return tf.concat([logits, value], 1);
      });
      try {
        const values = await prediction.data();
        const stride = ACTIONS.length + 1;
        return observations.map((row, i) => this.result(row, [],
          Array.from(values.subarray(i * stride, i * stride + ACTIONS.length)),
          values[i * stride + ACTIONS.length], true, random));
      } finally { prediction.dispose(); }
    }

    async configureRollout(observations) {
      this.rolloutBackend = 'cpu';
      if (tf.getBackend() === 'cpu') return;
      const timings = { cpu: [], gpu: [] };
      for (const backend of ['cpu', 'gpu']) {
        this.rolloutBackend = backend;
        // Exclude shader compilation and JS warmup from the comparison.
        await this.decideBatch(observations, () => 0.5);
        for (let i = 0; i < 3; i++) {
          const start = performance.now();
          await this.decideBatch(observations, () => 0.5);
          timings[backend].push(performance.now() - start);
        }
      }
      const median = values => values.sort((a, b) => a - b)[1];
      this.rolloutBenchmarks = { cpuMs: median(timings.cpu), gpuMs: median(timings.gpu) };
      this.rolloutBackend = this.rolloutBenchmarks.gpuMs < this.rolloutBenchmarks.cpuMs ? 'gpu' : 'cpu';
    }

    estimateAdvantages(transitions, bootstrap = 0) {
      const gamma = 0.995, lambda = 0.97;
      const advantages = new Array(transitions.length);
      const returns = new Array(transitions.length);
      let gae = 0;
      for (let i = transitions.length - 1; i >= 0; i--) {
        const step = transitions[i];
        const nextValue = step.done ? 0 : (step.nextValue ?? transitions[i + 1]?.value ?? bootstrap);
        gae = step.reward * REWARD_SCALE + gamma * nextValue * (step.done ? 0 : 1) - step.value
          + gamma * lambda * (step.done || step.trajectoryEnd ? 0 : 1) * gae;
        advantages[i] = gae;
        returns[i] = gae + step.value;
      }
      const mean = advantages.reduce((a, b) => a + b, 0) / advantages.length;
      const spread = Math.sqrt(advantages.reduce((a, b) => a + (b - mean) ** 2, 0) / advantages.length + 1e-8);
      for (let i = 0; i < advantages.length; i++) advantages[i] = (advantages[i] - mean) / spread;
      return { advantages, returns };
    }

    // PPO with generalized advantage estimation; each transition holds the
    // exact observation and action that the browser simulator used that tick.
    async update(transitions, bootstrap = 0, random = Math.random, options = {}) {
      if (!transitions.length) return NaN;
      const learningRate = Number.isFinite(Number(options.learningRate))
        && Number(options.learningRate) > 0 ? Number(options.learningRate) : this.learningRate;
      const batchSize = Number.isFinite(Number(options.batchSize)) && Number(options.batchSize) > 0
        ? Math.max(1, Math.floor(Number(options.batchSize))) : DEFAULT_BATCH_SIZE;
      this.setLearningRate(learningRate);
      const { advantages, returns } = this.estimateAdvantages(transitions, bootstrap);
      let lastLoss = NaN;
      const epochs = 10;
      // Upload a rollout once. In the common full-batch case, shuffling rows
      // cannot change the loss; reuse these tensors across all PPO epochs.
      const packed = new Float32Array(transitions.length * OBSERVATIONS);
      transitions.forEach((step, i) => packed.set(step.observation, i * OBSERVATIONS));
      const rollout = [
        tf.tensor2d(packed, [transitions.length, OBSERVATIONS]),
        tf.tensor1d(transitions.map(step => step.action), 'int32'),
        tf.tensor1d(transitions.map(step => step.logProbability)),
        tf.tensor1d(advantages), tf.tensor1d(returns), tf.tensor1d(transitions.map(step => step.value)),
      ];
      const order = transitions.map((_, i) => i);
      const actorVariables = this.actorModel.trainableWeights.map(weight => weight.val);
      const criticVariables = this.criticModel.trainableWeights.map(weight => weight.val);
      const variableGroups = [actorVariables, criticVariables];
      let metrics = [0, 0, 0], epochsRun = 0;
      let rolledBack = false;
      try {
        for (let epoch = 0; epoch < epochs; epoch++) {
          if (options.shouldStop?.()) break;
          const snapshot = this.denseLayers.flatMap(layer => layer.getWeights().map(weight => weight.clone()));
          try {
            for (let i = batchSize < order.length ? order.length - 1 : 0; i > 0; i--) {
              const j = Math.floor(random() * (i + 1));
              [order[i], order[j]] = [order[j], order[i]];
            }
            for (let offset = 0; offset < order.length; offset += batchSize) {
              const fullBatch = batchSize >= order.length;
              const tensors = fullBatch ? rollout : tf.tidy(() => {
                const ids = tf.tensor1d(order.slice(offset, offset + batchSize), 'int32');
                return rollout.map(tensor => tf.gather(tensor, ids));
              });
              const [xs, acts, oldLog, adv, target, oldValue] = tensors;
              // Reading a scalar from WebGL/WebGPU synchronizes the whole queue.
              // Read only the last minibatch of an epoch before checking KL.
              const reportLoss = offset + batchSize >= order.length;
              try {
                const loss = tf.tidy(() => {
                  const { value: cost, grads } = tf.variableGrads(() => {
                    const outputs = this.trainModel.apply(xs, { training: true });
                    const logits = outputs[0], value = outputs[1];
                    const probabilities = tf.add(tf.mul(tf.softmax(logits), 1 - EXPLORATION), EXPLORATION / ACTIONS.length);
                    const logAll = tf.log(probabilities);
                    const selected = tf.sum(tf.mul(logAll, tf.oneHot(acts, ACTIONS.length)), 1);
                    const ratio = tf.exp(tf.sub(selected, oldLog));
                    const clipped = tf.clipByValue(ratio, 0.8, 1.2);
                    const policy = tf.neg(tf.mean(tf.minimum(tf.mul(ratio, adv), tf.mul(clipped, adv))));
                    const prediction = tf.squeeze(value, [1]);
                    const clippedValue = tf.add(oldValue, tf.clipByValue(tf.sub(prediction, oldValue), -0.2, 0.2));
                    const critic = tf.mul(0.5, tf.mean(tf.maximum(tf.square(tf.sub(prediction, target)),
                      tf.square(tf.sub(clippedValue, target)))));
                    const entropy = tf.neg(tf.mean(tf.sum(tf.mul(probabilities, logAll), 1)));
                    const centeredLogits = tf.sub(logits, tf.mean(logits, 1, true));
                    const logitPenalty = tf.mul(0.0001, tf.mean(tf.square(centeredLogits)));
                    // Layer normalization hides common offsets and scale drift.
                    // A small L2 cost discourages large redundant hidden weights.
                    const hiddenKernels = this.denseLayers.filter((_, i) => i !== HIDDEN.length && i !== this.denseLayers.length - 1);
                    const weightPenalty = tf.mul(0.0001, tf.addN(hiddenKernels.map(layer => tf.mean(tf.square(layer.trainableWeights[0].val)))));
                    return tf.add(tf.add(tf.sub(tf.add(policy, critic), tf.mul(0.01, entropy)), logitPenalty), weightPenalty);
                  }, [...actorVariables, ...criticVariables]);
                  const clippedGradients = {};
                  // Separate gradient norms keep value fitting from reducing the
                  // actor's step; there are no shared hidden parameters.
                  for (const variables of variableGroups) {
                    const norm = tf.sqrt(tf.addN(variables.map(variable => tf.sum(tf.square(grads[variable.name])))));
                    const scale = tf.minimum(1, tf.div(0.5, tf.add(norm, 1e-8)));
                    variables.forEach(variable => { clippedGradients[variable.name] = tf.mul(grads[variable.name], scale); });
                  }
                  this.optimizer.applyGradients(clippedGradients);
                  return reportLoss ? cost : null;
                });
                if (reportLoss && loss) {
                  lastLoss = (await loss.data())[0];
                  loss.dispose();
                }
              } finally {
                if (!fullBatch) tensors.forEach(tensor => tensor.dispose());
              }
            }
            const diagnostics = tf.tidy(() => {
              const [logits, values] = this.trainModel.predict(rollout[0]);
              const probabilities = tf.add(tf.mul(tf.softmax(logits), 1 - EXPLORATION), EXPLORATION / ACTIONS.length);
              const logAll = tf.log(probabilities);
              const selected = tf.sum(tf.mul(logAll, tf.oneHot(rollout[1], ACTIONS.length)), 1);
              const difference = tf.sub(selected, rollout[2]);
              const kl = tf.mean(tf.sub(tf.sub(tf.exp(difference), 1), difference));
              const entropy = tf.neg(tf.mean(tf.sum(tf.mul(probabilities, logAll), 1)));
              const valueError = tf.mean(tf.square(tf.sub(tf.squeeze(values, [1]), rollout[4])));
              return tf.stack([kl, entropy, valueError]);
            });
            try { metrics = Array.from(await diagnostics.data()); }
            finally { diagnostics.dispose(); }
            if (!metrics.every(Number.isFinite) || metrics[0] > 0.06) {
              this.denseLayers.forEach((layer, i) => layer.setWeights(snapshot.slice(i * 2, i * 2 + 2)));
              this.optimizer.dispose(); this.optimizer = tf.train.adam(this.learningRate);
              rolledBack = true;
              break;
            }
            epochsRun++;
            if (metrics[0] > 0.015) break;
          } finally { snapshot.forEach(weight => weight.dispose()); }
          if (tf.getBackend() === 'cpu') await new Promise(resolve => setTimeout(resolve, 0));
        }
      } finally { rollout.forEach(tensor => tensor.dispose()); }
      await this.syncWeightsAsync();
      this.updates++;
      this.steps += transitions.length;
      this.diagnostics = { kl: metrics[0], entropy: metrics[1], valueError: metrics[2], epochs: epochsRun,
        rolledBack, rewardScale: REWARD_SCALE };
      return lastLoss;
    }

    async syncWeightsAsync() {
      const weights = this.denseLayers.flatMap(layer => layer.getWeights());
      const arrays = await Promise.all(weights.map(weight => weight.data()));
      this.dense = Array.from({ length: this.denseLayers.length }, (_, i) => ({
        kernel: Float32Array.from(arrays[i * 2]), bias: Float32Array.from(arrays[i * 2 + 1]),
        source: weights[i * 2].shape[0], target: weights[i * 2].shape[1],
      }));
    }

    export() {
      return {
        format: 'ice-boat-tfjs-ppo', version: 13, observations: OBSERVATIONS,
        observationSchema: OBSERVATION_SCHEMA,
        historyTicks: HISTORY_TICKS,
        hidden: [...HIDDEN],
        criticHidden: [...CRITIC_HIDDEN],
        actions: ACTIONS.map(action => action.label), updates: this.updates, steps: this.steps,
        weights: this.dense.flatMap(layer => [
          { shape: [layer.source, layer.target], values: Array.from(layer.kernel) },
          { shape: [layer.target], values: Array.from(layer.bias) },
        ]),
      };
    }

    connectionWeights(mode = 'actor') {
      return mode === 'critic' ? this.dense.slice(HIDDEN.length + 1) : this.dense.slice(0, HIDDEN.length + 1);
    }

    import(data) {
      const reference = this.denseLayers.flatMap(layer => layer.getWeights());
      const legacy = data?.version === 12 && data?.observations === LEGACY_OBSERVATIONS
        && data?.observationSchema === 'centered-log-rays-v6-layernorm';
      if (!data || data.format !== 'ice-boat-tfjs-ppo' || (!legacy && (data.version !== 13
          || data.observationSchema !== OBSERVATION_SCHEMA || data.historyTicks !== HISTORY_TICKS
          || data.observations !== OBSERVATIONS)) || !Array.isArray(data.weights)
          || data.weights.length !== reference.length
          || JSON.stringify(data.hidden) !== JSON.stringify(HIDDEN)
          || JSON.stringify(data.criticHidden) !== JSON.stringify(CRITIC_HIDDEN)
          || JSON.stringify(data.actions) !== JSON.stringify(ACTIONS.map(action => action.label))) {
        throw Error('模型格式或网络结构不匹配');
      }
      const weights = [];
      try {
        for (let index = 0; index < reference.length; index++) {
          const entry = data.weights[index];
          const extendedInput = legacy && (index === 0 || index === (HIDDEN.length + 1) * 2);
          const expectedShape = extendedInput ? [LEGACY_OBSERVATIONS, reference[index].shape[1]] : reference[index].shape;
          const expectedSize = expectedShape.reduce((a, b) => a * b, 1);
          if (!Array.isArray(entry.shape) || JSON.stringify(entry.shape) !== JSON.stringify(expectedShape)
              || !Array.isArray(entry.values) || entry.values.length !== expectedSize
              || !entry.values.every(Number.isFinite)) throw Error('模型权重无效');
          const values = extendedInput ? new Float32Array(reference[index].size) : entry.values;
          if (extendedInput) values.set(entry.values);
          weights.push(tf.tensor(values, reference[index].shape));
        }
        this.denseLayers.forEach((layer, i) => layer.setWeights(weights.slice(i * 2, i * 2 + 2)));
      } finally { weights.forEach(weight => weight.dispose()); }
      this.updates = Number.isSafeInteger(data.updates) && data.updates >= 0 ? data.updates : 0;
      this.steps = Number.isSafeInteger(data.steps) && data.steps >= 0 ? data.steps : 0;
      this.optimizer.dispose(); this.optimizer = tf.train.adam(this.learningRate);
      this.diagnostics = null;
      this.syncWeights();
      return { migrated: legacy };
    }

    dispose() {
      this.optimizer.dispose();
      // All views share the same layer objects. The complete graph owns every
      // layer, so dispose it once and release the remaining graph views.
      this.model.dispose();
      this.model = this.trainModel = this.actorModel = this.criticModel = null;
    }
  }

  globalThis.IceBoatDeepLearning = Object.freeze({ IceBoatPolicy, ACTIONS, OBSERVATIONS, HIDDEN, CRITIC_HIDDEN,
    HISTORY_TICKS, REWARD_SCALE, DEFAULT_LEARNING_RATE, DEFAULT_BATCH_SIZE });
})();
