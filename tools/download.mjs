import https from 'node:https';
import { createWriteStream } from 'node:fs';
import { mkdir, rename, readFile } from 'node:fs/promises';
import { createHash } from 'node:crypto';
import { pipeline } from 'node:stream/promises';
import path from 'node:path';

const [url, destination, sha256] = process.argv.slice(2);
if (!url || !destination) throw new Error('Usage: node tools/download.mjs URL DESTINATION [SHA256]');
await mkdir(path.dirname(destination), { recursive: true });
function open(url, count = 0) {
  if (count > 8) throw new Error('Too many redirects');
  return new Promise((resolve, reject) => {
    const req = https.get(url, { headers: { 'User-Agent': 'ApkClaw-repair' } }, response => {
      if (response.statusCode >= 300 && response.statusCode < 400 && response.headers.location) {
        response.resume();
        open(new URL(response.headers.location, url).href, count + 1).then(resolve, reject);
      } else if (response.statusCode === 200) resolve(response);
      else { response.resume(); reject(new Error(`HTTP ${response.statusCode}`)); }
    });
    req.setTimeout(30000, () => req.destroy(new Error('Download stalled')));
    req.on('error', reject);
  });
}
const response = await open(url);
let bytes = 0, lastReport = 0;
response.on('data', data => {
  bytes += data.length;
  if (Date.now() - lastReport > 10000) {
    console.log(JSON.stringify({ downloaded: bytes, total: response.headers['content-length'] }));
    lastReport = Date.now();
  }
});
await pipeline(response, createWriteStream(destination + '.partial'));
const actual = createHash('sha256').update(await readFile(destination + '.partial')).digest('hex');
if (sha256 && sha256 !== actual) throw new Error('SHA-256 mismatch');
await rename(destination + '.partial', destination);
console.log(JSON.stringify({ destination, bytes, sha256: actual }));
