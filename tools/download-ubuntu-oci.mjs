import https from 'node:https';
import { readFile, writeFile, mkdir } from 'node:fs/promises';
import { createHash } from 'node:crypto';

function get(url, headers = {}, redirects = 0) {
  if (redirects > 6) throw new Error('Too many redirects');
  return new Promise((resolve, reject) => {
    const req = https.get(url, { headers }, res => {
      if (res.statusCode >= 300 && res.statusCode < 400 && res.headers.location) {
        res.resume(); const next = new URL(res.headers.location, url);
        get(next.href, next.host === new URL(url).host ? headers : {}, redirects + 1).then(resolve, reject); return;
      }
      if (res.statusCode !== 200) { res.resume(); reject(new Error(`Registry HTTP ${res.statusCode}`)); return; }
      const chunks = []; res.on('data', b => chunks.push(b)); res.on('end', () => resolve(Buffer.concat(chunks))); res.on('error', reject);
    });
    req.setTimeout(45000, () => req.destroy(new Error('Registry download stalled'))); req.on('error', reject);
  });
}
const root = '.tools/ubuntu-arm64-oci';
await mkdir(`${root}/blobs/sha256`, { recursive: true });
const token = JSON.parse(await get('https://auth.docker.io/token?service=registry.docker.io&scope=repository:library/ubuntu:pull')).token;
const headers = { Authorization: `Bearer ${token}`, Accept: 'application/vnd.oci.image.index.v1+json,application/vnd.docker.distribution.manifest.list.v2+json,application/vnd.oci.image.manifest.v1+json,application/vnd.docker.distribution.manifest.v2+json' };
const index = JSON.parse(await get('https://registry-1.docker.io/v2/library/ubuntu/manifests/24.04', headers));
const selected = index.manifests.find(item => item.platform?.os === 'linux' && item.platform?.architecture === 'arm64');
if (!selected) throw new Error('No ARM64 Ubuntu image');
const verify = (data, digest, size) => {
  if (createHash('sha256').update(data).digest('hex') !== digest.replace('sha256:', '') || (size != null && data.length !== size)) throw new Error('OCI blob integrity mismatch');
};
const manifestData = await get(`https://registry-1.docker.io/v2/library/ubuntu/manifests/${selected.digest}`, headers);
verify(manifestData, selected.digest, selected.size);
await writeFile(`${root}/blobs/sha256/${selected.digest.slice(7)}`, manifestData);
const manifest = JSON.parse(manifestData);
for (const blob of [manifest.config, ...manifest.layers]) {
  const destination = `${root}/blobs/sha256/${blob.digest.slice(7)}`;
  let data; try { data = await readFile(destination); verify(data, blob.digest, blob.size); } catch { data = await get(`https://registry-1.docker.io/v2/library/ubuntu/blobs/${blob.digest}`, headers); }
  verify(data, blob.digest, blob.size); await writeFile(destination, data);
  console.log(JSON.stringify({ verifiedBlob: blob.digest, bytes: data.length }));
}
await writeFile(`${root}/oci-layout`, JSON.stringify({ imageLayoutVersion: '1.0.0' }));
await writeFile(`${root}/index.json`, JSON.stringify({ schemaVersion: 2, manifests: [{ ...selected, annotations: { 'org.opencontainers.image.ref.name': 'ubuntu:24.04' } }] }));
console.log(JSON.stringify({ officialImage: 'docker.io/library/ubuntu:24.04', architecture: 'arm64', digest: selected.digest, directory: root }));
