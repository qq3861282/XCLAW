import readline from 'node:readline';
import { requestJSON } from './phone-http.mjs';

const base = process.env.PHONE_BRIDGE_URL;
const token = process.env.PHONE_BRIDGE_TOKEN;
if (!base?.startsWith('http://127.0.0.1:') || !token) throw new Error('Missing private phone bridge');
const send = (id, result) => process.stdout.write(JSON.stringify({ jsonrpc: '2.0', id, result }) + '\n');
let busy = false;
async function request(path, body, timeout = 125000) {
  return requestJSON(base, token, path, body, timeout);
}
async function handle(message) {
  const id = message.id;
  if (id == null) return;
  if (message.method === 'initialize') return send(id, { protocolVersion: '2024-11-05', capabilities: { tools: {} }, serverInfo: { name: 'apkclaw-phone', version: '0.2.0' } });
  if (message.method === 'ping') return send(id, {});
  if (message.method === 'tools/list') {
    const response = await request('/control/schema', null, 10000);
    if (!response.ok) throw Error('Tool schema unavailable');
    return send(id, { tools: response.value.tools });
  }
  if (message.method === 'tools/call') {
    if (busy) return send(id, { isError: true, content: [{ type: 'text', text: 'One tool at a time. This parallel call was not executed; observe the previous result before planning again.' }] });
    busy = true;
    try {
      const response = await request('/control/call', { name: message.params.name, arguments: message.params.arguments || {} });
      if (!response.ok) return send(id, { isError: true, content: [{ type: 'text', text: response.value.error || 'Action rejected; not executed' }] });
      const { imageBase64, imageMimeType, ...facts } = response.value;
      const content = [{ type: 'text', text: JSON.stringify(facts) }];
      if (imageBase64) content.push({ type: 'image', data: imageBase64, mimeType: imageMimeType || 'image/png' });
      return send(id, { isError: !!facts.failed, content });
    } catch {
      // A lost response can mean an action already happened. Stop, never repeat it.
      await request('/control/complete', { failed: true, summary: 'Phone tool response was lost; execution stopped without replaying the action.' }, 3000).catch(() => {});
      return send(id, { isError: true, content: [{ type: 'text', text: 'Session stopped: action outcome unknown. Do not retry.' }] });
    } finally { busy = false; }
  }
  process.stdout.write(JSON.stringify({ jsonrpc: '2.0', id, error: { code: -32601, message: 'Method not found' } }) + '\n');
}
const input = readline.createInterface({ input: process.stdin });
input.on('line', line => {
  let message; try { message = JSON.parse(line); } catch { return; }
  handle(message).catch(() => {
    if (message.id != null) process.stdout.write(JSON.stringify({ jsonrpc: '2.0', id: message.id, error: { code: -32603, message: 'Phone bridge unavailable' } }) + '\n');
  });
});
