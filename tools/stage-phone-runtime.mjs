import {devices,shellInput}from'./adb-client.mjs';
import{readFile}from'node:fs/promises';import{createHash}from'node:crypto';
const serial=process.argv[2];
let manifest;try{manifest=JSON.parse(await readFile('.tools/claude-runtime.selected.json','utf8'))}catch(error){if(error.code!=='ENOENT')throw error;manifest=JSON.parse(await readFile('tools/phone-runtime.json','utf8'))}
if(!/^\d+\.\d+\.\d+$/.test(manifest.claudeVersion)||manifest.files.length!==3)throw Error('Invalid runtime manifest');
const allowed=new Set(['ubuntu-arm64.oci.tar','node-v24.22.1-linux-arm64.tar.xz',`claude-code-linux-arm64-${manifest.claudeVersion}.tgz`]);
if(new Set(manifest.files.map(f=>f.name)).size!==3||manifest.files.some(f=>!allowed.has(f.name)||!/^[a-f0-9]{64}$/.test(f.sha256)))throw Error('Unexpected runtime files');
// Validate every local file before sending anything to the selected phone.
const files=manifest.files.filter(f=>!process.argv.includes('--claude-only')||f.name.startsWith('claude-code-'));
for(const file of files){const data=await readFile('.tools/'+file.name);if(createHash('sha256').update(data).digest('hex')!==file.sha256)throw Error('Runtime integrity failed: '+file.name)}
if(!(await devices()).split('\n').some(r=>r.trim().split(/\s+/)[0]===serial&&r.trim().split(/\s+/)[1]==='device'))throw Error('Requested authorized device required');
for(const {name:file} of files){
 const data=await readFile('.tools/'+file);
 const result=await shellInput(serial,`run-as com.termux sh -c 'umask 077; mkdir -p files/home/apkclaw-bootstrap; cat > files/home/apkclaw-bootstrap/${file}'`,data,180000);
 if(result.code!==0)throw Error('Runtime transfer failed: '+file);
 console.log(JSON.stringify({file,bytes:data.length,sha256:createHash('sha256').update(data).digest('hex')}));
}
const staged=await shellInput(serial,"run-as com.termux sh -c 'umask 077; cat > files/home/apkclaw-bootstrap/runtime-manifest.json'",Buffer.from(JSON.stringify(manifest)));
if(staged.code!==0)throw Error('Runtime manifest transfer failed');
