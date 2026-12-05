import fs from 'node:fs';
import { readFile, writeFile, rename } from 'node:fs/promises';
import { createHash } from 'node:crypto';
import { Readable, Transform } from 'node:stream';
import { pipeline } from 'node:stream/promises';

// Run from the project root. Checking the registry never changes the selected runtime.
const command = process.argv[2] || 'check';
const pinned = JSON.parse(await readFile('tools/phone-runtime.json', 'utf8'));
const selection = '.tools/claude-runtime.selected.json';
const selected = fs.existsSync(selection) ? JSON.parse(await readFile(selection, 'utf8')) : pinned;
async function registry(name, version) {
  const url = `https://registry.npmjs.org/@anthropic-ai/${name}/${version}`;
  const response = await fetch(url, { redirect: 'error', signal: AbortSignal.timeout(20000) });
  if (!response.ok) throw Error(`Registry HTTP ${response.status}`);
  return response.json();
}
if (command === 'check') {
  const latest = process.argv.includes('--offline') ? null : (await registry('claude-code', 'latest')).version;
  console.log(JSON.stringify({ pinned: pinned.claudeVersion, selected: selected.claudeVersion, latest,
    updateAvailable: latest ? latest !== selected.claudeVersion : null, autoUpdate: false, checkedAt: new Date().toISOString() }, null, 2));
} else if (command === 'download') {
  let version = process.argv[3];
  if (version === 'latest') version = (await registry('claude-code', 'latest')).version;
  if (!/^\d+\.\d+\.\d+$/.test(version || '')) throw Error('Specify a version, or explicitly choose latest');
  const meta = await registry('claude-code-linux-arm64', version);
  const archive = `claude-code-linux-arm64-${version}.tgz`;
  const url = new URL(meta.dist.tarball);
  if (meta.name !== '@anthropic-ai/claude-code-linux-arm64' || meta.version !== version || url.origin !== 'https://registry.npmjs.org' || !url.pathname.endsWith('/' + archive) || !/^sha512-[A-Za-z0-9+/]+=*$/.test(meta.dist.integrity)) throw Error('Unexpected official package metadata');
  const digest = createHash('sha512'), sha = createHash('sha256'), target = '.tools/' + archive;
  const cached = fs.existsSync(target);
  if (cached) {
    for await (const chunk of fs.createReadStream(target)) { digest.update(chunk); sha.update(chunk); }
  } else {
    const response = await fetch(url, { redirect: 'error', signal: AbortSignal.timeout(300000) });
    if (!response.ok) throw Error(`Download HTTP ${response.status}`);
    await pipeline(Readable.fromWeb(response.body), new Transform({ transform(chunk, encoding, done) { digest.update(chunk); sha.update(chunk); done(null, chunk); } }), fs.createWriteStream(target + '.partial', { mode: 0o600 }));
  }
  if ('sha512-' + digest.digest('base64') !== meta.dist.integrity) throw Error('Package integrity failed; the partial file was not selected');
  const sha256 = sha.digest('hex');
  if (!cached) await rename(target + '.partial', target);
  const manifest = { ...pinned, claudeVersion: version, autoUpdate: false,
    files: [...pinned.files.filter(f => !f.name.startsWith('claude-code-')), { name: archive, sha256 }],
    source: meta.dist.tarball, npmIntegrity: meta.dist.integrity, selectedAt: new Date().toISOString(), phoneValidated: false };
  await writeFile(target + '.manifest.json', JSON.stringify(manifest, null, 2));
  if (process.argv.includes('--select')) await writeFile(selection, JSON.stringify(manifest, null, 2));
  console.log(JSON.stringify({ version, archive: target, sha256, integrityVerified: true,
    selected: process.argv.includes('--select'), phoneValidated: false }, null, 2));
} else if (command === 'reset') {
  await writeFile(selection, JSON.stringify(pinned, null, 2));
  console.log('Selected the pinned runtime. No phone was changed.');
} else throw Error('Usage: node tools/claude-runtime.mjs check [--offline] | download VERSION|latest [--select] | reset');
