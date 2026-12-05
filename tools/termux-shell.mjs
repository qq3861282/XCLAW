import {devices,shellInput} from './adb-client.mjs';
import {readFile,writeFile} from 'node:fs/promises';
const [serial,scriptFile,output]=process.argv.slice(2);
if(!serial||!scriptFile)throw Error('Usage: node tools/termux-shell.mjs SERIAL SCRIPT_FILE [PRIVATE_OUTPUT]');
if(!(await devices()).split('\n').some(r=>{const p=r.trim().split(/\s+/);return p[0]===serial&&p[1]==='device'}))throw Error('Requested phone is not authorized');
const prefix=`export PREFIX=/data/data/com.termux/files/usr
export PATH="$PREFIX/bin:/system/bin"
export LD_LIBRARY_PATH="$PREFIX/lib"
export HOME=/data/data/com.termux/files/home
`;
const result=await shellInput(serial,'run-as com.termux /data/data/com.termux/files/usr/bin/bash --noprofile --norc',Buffer.from(prefix+(await readFile(scriptFile,'utf8')).replaceAll('\r\n','\n')),900000);
if(output)await writeFile(output,Buffer.concat([result.stdout,result.stderr]),{flag:'wx'});
else {process.stdout.write(result.stdout);process.stderr.write(result.stderr)}
process.exitCode=result.code;
