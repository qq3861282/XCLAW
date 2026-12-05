// Uses an already-authorized local ADB server. Does not start servers or change drivers.
import net from 'node:net';
import { writeFile } from 'node:fs/promises';

const request = value => Buffer.from(Buffer.byteLength(value).toString(16).padStart(4, '0') + value);

function channel(timeout = 30000) {
  const socket = net.createConnection({ host: '127.0.0.1', port: 5037 });
  let buffer = Buffer.alloc(0), ended = false, failure;
  let wake;
  const changed = () => { const fn = wake; wake = undefined; fn?.(); };
  socket.setTimeout(timeout, () => socket.destroy(new Error('ADB connection timed out')));
  socket.on('data', data => { buffer = Buffer.concat([buffer, data]); changed(); });
  socket.on('end', () => { ended = true; changed(); });
  socket.on('error', error => { failure = error; ended = true; changed(); });
  const read = async size => {
    while (buffer.length < size) {
      if (failure) throw failure;
      if (ended) throw new Error('Unexpected end of ADB response');
      await new Promise(resolve => { wake = resolve; });
    }
    const result = buffer.subarray(0, size);
    buffer = buffer.subarray(size);
    return result;
  };
  const status = async () => {
    const code = (await read(4)).toString();
    if (code === 'OKAY') return;
    if (code !== 'FAIL') throw new Error(`Unexpected ADB status: ${code}`);
    const length = parseInt((await read(4)).toString(), 16);
    throw new Error((await read(length)).toString());
  };
  return { socket, read, status, async rest() {
    const chunks = [];
    while (true) {
      if (buffer.length) { chunks.push(buffer); buffer = Buffer.alloc(0); }
      if (failure) throw failure;
      if (ended) return Buffer.concat(chunks);
      await new Promise(resolve => { wake = resolve; });
    }
  }};
}

export async function devices() {
  const c = channel();
  try {
    c.socket.write(request('host:devices-l'));
    await c.status();
    const size = parseInt((await c.read(4)).toString(), 16);
    return (await c.read(size)).toString();
  } finally { c.socket.destroy(); }
}

async function transport(serial, service, timeout) {
  if (!serial || /[\r\n\0]/.test(serial)) throw new Error('A device serial is required');
  const c = channel(timeout);
  try {
    c.socket.write(request(`host:transport:${serial}`));
    await c.status();
    c.socket.write(request(service));
    await c.status();
    return c;
  } catch (error) { c.socket.destroy(); throw error; }
}

export async function shell(serial, command, timeout = 30000) {
  const c = await transport(serial, `shell:${command}`, timeout);
  try { return await c.rest(); } finally { c.socket.destroy(); }
}

/** Binary stdin is separate from command text, so secrets never enter adbd's command log. */
export async function shellInput(serial, command, input, timeout = 30000) {
  const c = await transport(serial, `shell,v2,raw:${command}`, timeout);
  const packet = (id, data = Buffer.alloc(0)) => {
    const header = Buffer.alloc(5); header[0] = id; header.writeUInt32LE(data.length, 1);
    c.socket.write(Buffer.concat([header, data]));
  };
  try {
    for (let offset = 0; offset < input.length; offset += 65536) packet(0, input.subarray(offset, offset + 65536));
    packet(4);
    const output = [], errors = [];
    while (true) {
      const header = await c.read(5);
      const size = header.readUInt32LE(1);
      if (size > 1024 * 1024) throw new Error('Invalid shell v2 frame');
      const data = await c.read(size);
      if (header[0] === 1) output.push(data);
      else if (header[0] === 2) errors.push(data);
      else if (header[0] === 3) return { code: data[0], stdout: Buffer.concat(output), stderr: Buffer.concat(errors) };
    }
  } finally { c.socket.destroy(); }
}

export async function pull(serial, remotePath, localPath) {
  const c = await transport(serial, 'sync:', 120000);
  try {
    const path = Buffer.from(remotePath);
    const header = Buffer.alloc(8);
    header.write('RECV'); header.writeUInt32LE(path.length, 4);
    c.socket.write(Buffer.concat([header, path]));
    const chunks = [];
    while (true) {
      const frame = await c.read(8);
      const id = frame.subarray(0, 4).toString();
      const size = frame.readUInt32LE(4);
      if (id === 'DONE') break;
      if (size > 1024 * 1024) throw new Error('Invalid ADB sync frame');
      const data = await c.read(size);
      if (id === 'FAIL') throw new Error(data.toString());
      if (id !== 'DATA') throw new Error(`Unexpected sync frame: ${id}`);
      chunks.push(data);
    }
    const contents = Buffer.concat(chunks);
    await writeFile(localPath, contents, { flag: 'wx' });
    return contents.length;
  } finally { c.socket.destroy(); }
}

export async function push(serial, contents, remotePath, mode = 0o600) {
  const c = await transport(serial, 'sync:', 120000);
  const frame = (id, data) => {
    const header = Buffer.alloc(8);
    header.write(id); header.writeUInt32LE(data.length, 4);
    c.socket.write(Buffer.concat([header, data]));
  };
  try {
    frame('SEND', Buffer.from(`${remotePath},${mode}`));
    for (let offset = 0; offset < contents.length; offset += 65536) {
      frame('DATA', contents.subarray(offset, offset + 65536));
    }
    const done = Buffer.alloc(8);
    done.write('DONE'); done.writeUInt32LE(Math.floor(Date.now() / 1000), 4);
    c.socket.write(done);
    const reply = await c.read(8);
    if (reply.subarray(0, 4).toString() !== 'OKAY') {
      throw new Error((await c.read(reply.readUInt32LE(4))).toString());
    }
  } finally { c.socket.destroy(); }
}
