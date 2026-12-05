/** Only a short-lived loopback capability enters the CLI, never a provider API key. */
export function modelEnvironment(config, inherited = {}) {
  const env = { ...inherited };
  for (const key of ['ANTHROPIC_API_KEY', 'ANTHROPIC_CUSTOM_HEADERS', 'CLAUDE_CODE_MAX_TURNS',
    'CLAUDE_CODE_AUTO_COMPACT_WINDOW', 'CLAUDE_CODE_MAX_CONTEXT_TOKENS', 'CLAUDE_CODE_EFFORT_LEVEL',
    'MAX_THINKING_TOKENS', 'CLAUDE_CODE_DISABLE_THINKING']) delete env[key];
  Object.assign(env, { ANTHROPIC_BASE_URL: config.url, ANTHROPIC_AUTH_TOKEN: config.token,
    ANTHROPIC_MODEL: config.model, ANTHROPIC_DEFAULT_SONNET_MODEL: config.model,
    ANTHROPIC_DEFAULT_OPUS_MODEL: config.model, ANTHROPIC_DEFAULT_HAIKU_MODEL: config.model,
    ANTHROPIC_DEFAULT_FABLE_MODEL: config.model, ANTHROPIC_SMALL_FAST_MODEL: config.model,
    CLAUDE_CODE_SUBAGENT_MODEL: config.model, CLAUDE_CODE_MAX_OUTPUT_TOKENS: '8192',
    CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC: '1', CLAUDE_CODE_DISABLE_EXPERIMENTAL_BETAS: '1',
    DISABLE_AUTOUPDATER: '1' });
  if (config.vendor === 'KIMI_CODE') {
    const million = /\[1m\]$/i.test(config.model) || config.model === 'kimi-for-coding';
    env.CLAUDE_CODE_EFFORT_LEVEL = 'high';
    env.CLAUDE_CODE_AUTO_COMPACT_WINDOW = env.CLAUDE_CODE_MAX_CONTEXT_TOKENS = million ? '1048576' : '262144';
  }
  return env;
}
