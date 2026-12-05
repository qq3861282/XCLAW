import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import readline from 'node:readline';
import { spawn } from 'node:child_process';
import path from 'node:path';
import { requestJSON } from '../app/src/main/assets/phone-cli/phone-http.mjs';
import { classifyOutcome } from '../app/src/main/assets/phone-cli/phone-outcome.mjs';

async function fixture(handler) {
  const server = http.createServer((request, response) => {
    assert.equal(request.headers.authorization, 'Bearer synthetic-test-capability');
    let body = '';
    request.on('data', b => body += b);
    request.on('end', () => handler(request, response, body ? JSON.parse(body) : null));
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const child = spawn(process.execPath, [path.resolve('app/src/main/assets/phone-cli/phone-mcp.mjs')], {
    env: { ...process.env, PHONE_BRIDGE_URL: `http://127.0.0.1:${server.address().port}`, PHONE_BRIDGE_TOKEN: 'synthetic-test-capability' }, stdio: ['pipe', 'pipe', 'pipe']
  });
  const waiting = new Map();
  const lines = readline.createInterface({ input: child.stdout });
  lines.on('line', line => { const value = JSON.parse(line); waiting.get(value.id)?.(value.result); waiting.delete(value.id); });
  const call = (id, method, params = {}) => new Promise((resolve, reject) => {
    const timeout = setTimeout(() => reject(new Error('MCP response timeout')), 4000);
    waiting.set(id, result => { clearTimeout(timeout); resolve(result); });
    child.stdin.write(JSON.stringify({ jsonrpc: '2.0', id, method, params }) + '\n');
  });
  return { call, close: async () => { child.kill(); lines.close(); server.closeAllConnections(); await new Promise(resolve => server.close(resolve)); } };
}
const json = (response, data) => { response.setHeader('Content-Type', 'application/json'); response.end(JSON.stringify(data)); };

test('Continuous tasks hand off a CLI turn limit without ignoring a spend or API failure', () => {
  assert.deepEqual(classifyOutcome({ subtype: 'error_max_turns', is_error: true }, 1, null, true), { checkpoint: true, failed: false });
  assert.equal(classifyOutcome({ subtype: 'error_max_turns', is_error: true }, 1, null, false).failed, true);
  assert.equal(classifyOutcome({ subtype: 'error_max_budget_usd', is_error: true }, 1, null, true).failed, true);
  assert.equal(classifyOutcome({ subtype: 'error_during_execution', is_error: true }, 1, null, true).failed, true);
  assert.equal(classifyOutcome(null, 143, null, true).failed, true);
});

test('A pending tool does not block an independent heartbeat, including UTF-8 results', async () => {
  let complete, started;
  const pending = new Promise(resolve => { started = resolve; });
  const server = http.createServer((request, response) => {
    assert.equal(request.headers.connection, 'close');
    assert.equal(request.headers.authorization, 'Bearer synthetic-test-capability');
    if (request.url === '/control/status') return json(response, { active: true });
    complete = () => json(response, { result: '抖音已打开，结果已回传' }); started();
  });
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  try {
    const tool = requestJSON(base, 'synthetic-test-capability', '/control/call', { name: 'open_app' });
    await pending;
    const heartbeat = await requestJSON(base, 'synthetic-test-capability', '/control/status', null, 1000);
    assert.equal(heartbeat.value.active, true);
    complete(); assert.equal((await tool).value.result, '抖音已打开，结果已回传');
  } finally { server.closeAllConnections(); await new Promise(resolve => server.close(resolve)); }
});

test('MCP returns actual screen/image results and rejects a parallel action before execution', async () => {
  let calls = 0, release;
  const started = new Promise(resolve => { release = resolve; });
  let complete;
  const f = await fixture((request, response) => {
    if (request.url === '/control/schema') return json(response, { tools: [{ name: 'take_screenshot', inputSchema: { type: 'object' } }] });
    calls++; complete = () => json(response, { failed: false, currentScreen: 'fresh verified screen', result: 'actual result', imageBase64: 'AA==', imageMimeType: 'image/png' }); release();
  });
  try {
    assert.equal((await f.call(1, 'initialize')).serverInfo.name, 'apkclaw-phone');
    assert.equal((await f.call(2, 'tools/list')).tools[0].name, 'take_screenshot');
    const first = f.call(3, 'tools/call', { name: 'take_screenshot' });
    await started;
    const second = await f.call(4, 'tools/call', { name: 'tap', arguments: { x: 1, y: 2 } });
    assert.equal(second.isError, true); assert.match(second.content[0].text, /not executed/); assert.equal(calls, 1);
    complete();
    const result = await first;
    assert.match(result.content[0].text, /fresh verified screen/);
    assert.deepEqual(result.content[1], { type: 'image', data: 'AA==', mimeType: 'image/png' });
  } finally { await f.close(); }
});

test('a lost tool response stops the session without replaying its command', async () => {
  let calls = 0, stopped = false;
  const f = await fixture((request, response, body) => {
    if (request.url === '/control/call') { calls++; request.socket.destroy(); return; }
    assert.equal(request.url, '/control/complete'); assert.equal(body.failed, true); stopped = true; json(response, { accepted: true });
  });
  try {
    const result = await f.call(1, 'tools/call', { name: 'input_text', arguments: { text: 'synthetic' } });
    assert.equal(calls, 1); assert.equal(stopped, true); assert.equal(result.isError, true); assert.match(result.content[0].text, /Do not retry/);
  } finally { await f.close(); }
});
