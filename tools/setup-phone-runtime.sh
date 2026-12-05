set -euo pipefail
stage="$HOME/apkclaw-bootstrap"
guest="$PREFIX/var/lib/proot-distro/containers/ubuntu/rootfs"
if [ -e "$guest" ]; then
  echo 'Refusing to overwrite an existing Ubuntu container' >&2
  exit 1
fi
python3 - "$stage" "$guest" <<'PY'
import os, sys, tarfile, shutil, json, hashlib, re
from pathlib import Path
stage, guest = map(Path, sys.argv[1:])
manifest = json.loads((stage / 'runtime-manifest.json').read_text())
version = manifest['claudeVersion']
if not re.fullmatch(r'\d+\.\d+\.\d+', version): raise RuntimeError('Invalid Claude version')
expected = {'ubuntu-arm64.oci.tar', 'node-v24.22.1-linux-arm64.tar.xz', f'claude-code-linux-arm64-{version}.tgz'}
if len(manifest['files']) != 3 or {f['name'] for f in manifest['files']} != expected: raise RuntimeError('Unexpected runtime files')
for entry in manifest['files']:
    with open(stage / entry['name'], 'rb') as source:
        digest = hashlib.sha256()
        for chunk in iter(lambda: source.read(1024 * 1024), b''): digest.update(chunk)
        actual = digest.hexdigest()
    if actual != entry['sha256']: raise RuntimeError('Runtime integrity mismatch')
PY
proot-distro install "$stage/ubuntu-arm64.oci.tar" --name ubuntu
python3 - "$stage" "$guest" <<'PY'
import os, sys, tarfile, shutil, json
from pathlib import Path
stage, guest = map(Path, sys.argv[1:])
version = json.loads((stage / 'runtime-manifest.json').read_text())['claudeVersion']
destination = guest / 'usr/local/bin'
destination.mkdir(parents=True, exist_ok=True)
for archive, member, name in [
    ('node-v24.22.1-linux-arm64.tar.xz', 'node-v24.22.1-linux-arm64/bin/node', 'node'),
    (f'claude-code-linux-arm64-{version}.tgz', 'package/claude', 'claude')]:
    with tarfile.open(stage / archive, 'r:*') as bundle:
        item = bundle.getmember(member)
        if not item.isfile(): raise RuntimeError('Expected executable file')
        with bundle.extractfile(item) as source, open(destination / name, 'wb') as out:
            shutil.copyfileobj(source, out)
        os.chmod(destination / name, 0o755)
work = guest / 'root/apkclaw-phone'
work.mkdir(parents=True, exist_ok=True)
os.chmod(work, 0o700)
properties = Path(os.environ['HOME']) / '.termux/termux.properties'
properties.parent.mkdir(parents=True, exist_ok=True)
text = properties.read_text() if properties.exists() else ''
import re
text = re.sub(r'(?m)^\s*allow-external-apps\s*=.*$', 'allow-external-apps=true', text)
if not re.search(r'(?m)^allow-external-apps=true$', text): text += '\nallow-external-apps=true\n'
properties.write_text(text)
PY
proot-distro login ubuntu -- /bin/sh -c '/usr/local/bin/node --version; /usr/local/bin/claude --version; cat /etc/os-release | head -4'
