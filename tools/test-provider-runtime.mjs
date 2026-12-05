import test from 'node:test';
import assert from 'node:assert/strict';
import { modelEnvironment } from '../app/src/main/assets/phone-cli/phone-models.mjs';

test('Switching providers replaces model aliases and removes inherited credentials and task caps', () => {
  const env = modelEnvironment({ url: 'http://127.0.0.1:1234', token: 'synthetic-capability', model: 'MiniMax-M3.1-Flash', vendor: 'MINIMAX' },
    { ANTHROPIC_API_KEY: 'old-key', ANTHROPIC_AUTH_TOKEN: 'old-token', ANTHROPIC_CUSTOM_HEADERS: 'old',
      ANTHROPIC_DEFAULT_FABLE_MODEL: 'old-model', CLAUDE_CODE_MAX_TURNS: '100', CLAUDE_CODE_MAX_CONTEXT_TOKENS: '123', PATH: '/test/bin' });
  assert.equal(env.ANTHROPIC_API_KEY, undefined);
  assert.equal(env.ANTHROPIC_CUSTOM_HEADERS, undefined);
  assert.equal(env.ANTHROPIC_AUTH_TOKEN, 'synthetic-capability');
  assert.equal(env.ANTHROPIC_BASE_URL, 'http://127.0.0.1:1234');
  assert.equal(env.CLAUDE_CODE_MAX_TURNS, undefined);
  assert.equal(env.CLAUDE_CODE_MAX_CONTEXT_TOKENS, undefined);
  for (const key of ['ANTHROPIC_DEFAULT_FABLE_MODEL', 'ANTHROPIC_DEFAULT_HAIKU_MODEL', 'ANTHROPIC_DEFAULT_SONNET_MODEL',
    'ANTHROPIC_DEFAULT_OPUS_MODEL', 'ANTHROPIC_SMALL_FAST_MODEL', 'CLAUDE_CODE_SUBAGENT_MODEL']) assert.equal(env[key], 'MiniMax-M3.1-Flash');
  assert.equal(env.DISABLE_AUTOUPDATER, '1'); assert.equal(env.PATH, '/test/bin');
});
test('Kimi context limits follow the chosen model without carrying them into another vendor', () => {
  const config = { url: 'http://127.0.0.1:1234', token: 'synthetic', model: 'k3.1-pro', vendor: 'KIMI_CODE' };
  const normal = modelEnvironment(config);
  assert.equal(normal.CLAUDE_CODE_MAX_CONTEXT_TOKENS, '262144');
  assert.equal(normal.CLAUDE_CODE_EFFORT_LEVEL, 'high');
  assert.equal(modelEnvironment({ ...config, model: 'k3.1-pro[1m]' }).CLAUDE_CODE_MAX_CONTEXT_TOKENS, '1048576');
  assert.equal(modelEnvironment({ ...config, vendor: 'CUSTOM' }, normal).CLAUDE_CODE_EFFORT_LEVEL, undefined);
});
