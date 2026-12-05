import http from 'node:http';

/** Isolated short connections: a pending tool must never block control heartbeats. */
export function requestJSON(base, token, path, body, timeout = 10000) {
  const address = new URL(base);
  if (address.protocol !== 'http:' || address.hostname !== '127.0.0.1' || !address.port || !path.startsWith('/')) {
    throw new Error('Only the local phone bridge is allowed');
  }
  const payload = body == null ? undefined : Buffer.from(JSON.stringify(body), 'utf8');
  return new Promise((resolve, reject) => {
    const headers = { Authorization: `Bearer ${token}`, Connection: 'close' };
    if (payload) { headers['Content-Type'] = 'application/json; charset=utf-8'; headers['Content-Length'] = payload.length; }
    const request = http.request(new URL(path, address), { method: payload ? 'POST' : 'GET', headers,
      agent: false, signal: AbortSignal.timeout(timeout) }, response => {
      const chunks = []; let bytes = 0;
      response.on('data', data => {
        bytes += data.length;
        if (bytes > 32 * 1024 * 1024) { response.destroy(new Error('Bridge response too large')); return; }
        chunks.push(data);
      });
      response.on('error', reject);
      response.on('end', () => {
        try {
          const status = response.statusCode || 0;
          resolve({ ok: status >= 200 && status < 300, status,
            value: JSON.parse(Buffer.concat(chunks).toString('utf8')) });
        } catch (error) { reject(error); }
      });
    });
    request.on('error', reject);
    request.end(payload);
  });
}
