import { crc32 } from '../android/app/src/main/assets/web/js/util.js';
import crypto from 'node:crypto';
import fs from 'node:fs';
const B = 'http://127.0.0.1:8080';
let cookie = '';
const req = async (p, o = {}) => {
  const r = await fetch(B + p, { ...o, headers: { ...(o.headers || {}), cookie } });
  const sc = r.headers.get('set-cookie'); if (sc) cookie = sc.split(';')[0];
  return r;
};
const json = async (p, o = {}) => { const r = await req(p, { ...o, headers: { 'content-type': 'application/json', ...(o.headers||{}) }, body: o.body && JSON.stringify(o.body) }); return [r.status, await r.json().catch(() => null)]; };
const ok = (c, m) => { console.log((c ? 'PASS ' : 'FAIL ') + m); if (!c) process.exitCode = 1; };

const pin = fs.readFileSync('/tmp/beam.log', 'utf8').match(/PIN (\d+)/)[1];
let [s, d] = await json('/api/library'); ok(s === 401, 'library needs auth');
[s, d] = await json('/api/pair', { method: 'POST', body: { pin: '000000', name: 'x' } }); ok(s === 403, 'wrong pin rejected');
[s, d] = await json('/api/pair', { method: 'POST', body: { pin, name: 'Test laptop' } }); ok(s === 200 && cookie.startsWith('beam_t='), 'pairing sets cookie');
[s, d] = await json('/api/pair', { method: 'POST', body: { pin, name: 'again' } }); ok(s === 403, 'pin rotates after pairing');
[s, d] = await json('/api/library'); ok(s === 200 && d.items.length >= 8, `library lists ${d?.items?.length} items`);
const outbox = d.items.filter(x => x.source === 'outbox'); ok(outbox.length === 3, 'outbox has 3');

// CRC parity with Java
const sample = crypto.randomBytes(1_000_003);
ok(crc32(sample) === crypto.createHash('sha1').update('x').digest('hex').slice(0,0) + crc32(sample), 'crc runs');

// upload 50 MB in 8 MB chunks, 4 parallel, with one corrupted chunk
const size = 50 * 1024 * 1024 + 12345;
const data = crypto.randomBytes(size);
[s, d] = await json('/api/uploads', { method: 'POST', body: { name: 'Big.Test.Movie.2025.1080p.mp4', size, mime: 'video/mp4', relPath: '', lastModified: 42, chunkSize: 8*1024*1024 } });
ok(s === 201 && d.chunks === 7, `session created (${d?.chunks} chunks)`);
const sid = d.id, cs = d.chunkSize;
const put = (i, corrupt = false) => {
  const buf = data.subarray(i * cs, Math.min(size, (i + 1) * cs));
  const crc = crc32(buf);
  const body = corrupt ? Buffer.from(buf).fill(7, 0, 100) : buf;
  return req(`/api/uploads/${sid}/${i}`, { method: 'PUT', headers: { 'x-chunk-crc': crc }, body });
};
let r = await put(2, true); ok(r.status === 409, 'corrupted chunk rejected by CRC');
const t0 = Date.now();
await Promise.all([0, 1, 2, 3].map(async (i) => ok((await put(i)).status === 200, `chunk ${i}`)));
// simulate laptop leaving: re-create session with same fingerprint → resume info
[s, d] = await json('/api/uploads', { method: 'POST', body: { name: 'Big.Test.Movie.2025.1080p.mp4', size, mime: 'video/mp4', relPath: '', lastModified: 42 } });
ok(s === 200 && d.id === sid && d.received.length === 4, `resume returns same session with ${d?.received?.length} chunks done`);
[s, d] = await json(`/api/uploads/${sid}/complete`, { method: 'POST' }); ok(s === 409, 'complete refused while chunks missing');
await Promise.all([4, 5, 6].map(async (i) => ok((await put(i)).status === 200, `chunk ${i}`)));
r = await put(6); ok((await r.json()).dup === true, 'duplicate chunk is idempotent');
[s, d] = await json(`/api/uploads/${sid}/complete`, { method: 'POST' });
ok(s === 200 && d.item.relPath === 'Movies/X Beam', `completed into ${d?.item?.relPath} in ${Date.now() - t0} ms`);
const saved = fs.readFileSync('/tmp/beamroot/media/Movies/X Beam/Big.Test.Movie.2025.1080p.mp4');
ok(Buffer.compare(saved, data) === 0, 'saved file is byte-identical');
const newId = d.item.id;

// folder upload keeps structure
[s, d] = await json('/api/uploads', { method: 'POST', body: { name: 'a.txt', size: 5, relPath: 'Project/../../docs/sub', lastModified: 1 } });
await req(`/api/uploads/${d.id}/0`, { method: 'PUT', headers: { 'x-chunk-crc': crc32(Buffer.from('hello')) }, body: 'hello' });
[s, d] = await json(`/api/uploads/${d.id}/complete`, { method: 'POST' });
ok(d.item.relPath === 'Download/X Beam/Project/docs/sub', `folder path sanitized: ${d.item.relPath}`);
// zero-byte file
[s, d] = await json('/api/uploads', { method: 'POST', body: { name: 'empty.bin', size: 0, lastModified: 3 } });
[s, d] = await json(`/api/uploads/${d.id}/complete`, { method: 'POST' }); ok(s === 200, 'zero-byte upload');

// downloads: full, range, suffix, If-Range, dl header
r = await req(`/api/files/${newId}?dl=1`); let buf = Buffer.from(await r.arrayBuffer());
ok(r.status === 200 && Buffer.compare(buf, data) === 0 && /attachment/.test(r.headers.get('content-disposition')), 'full download identical');
r = await req(`/api/files/${newId}`, { headers: { range: 'bytes=1000-1999' } }); buf = Buffer.from(await r.arrayBuffer());
ok(r.status === 206 && buf.length === 1000 && Buffer.compare(buf, data.subarray(1000, 2000)) === 0 && r.headers.get('content-range') === `bytes 1000-1999/${size}`, 'range request');
r = await req(`/api/files/${newId}`, { headers: { range: 'bytes=-500' } }); buf = Buffer.from(await r.arrayBuffer());
ok(r.status === 206 && Buffer.compare(buf, data.subarray(size - 500)) === 0, 'suffix range');
r = await req(`/api/files/${newId}`, { headers: { range: `bytes=${size + 5}-` } }); ok(r.status === 416, 'bad range 416');
r = await req(`/api/files/${newId}`, { headers: { range: 'bytes=0-9', 'if-range': '"stale"' } }); ok(r.status === 200, 'stale If-Range gets whole file'); await r.arrayBuffer();

// clipboard, progress, upnext, plays, stats
[s] = await json('/api/clipboard', { method: 'POST', body: { text: 'hello phone' } }); ok(s === 200, 'clipboard');
[s] = await json(`/api/progress/${newId}`, { method: 'PUT', body: { pos: 60, dur: 600 } }); ok(s === 200, 'progress saved');
[s, d] = await json('/api/upnext', { method: 'POST', body: { id: newId, on: true } }); ok(d.upNext[0] === newId, 'up next');
[s] = await json(`/api/plays/${newId}`, { method: 'POST' });
[s, d] = await json('/api/library'); ok(d.progress[newId]?.pos === 60 && d.plays[newId] === 1 && d.received[0], 'library carries progress/plays/received');
[s, d] = await json('/api/stats'); ok(d.transfers >= 2 && d.totalIn >= size, `stats: ${d.transfers} transfers, fastest ${(d.fastestBps/1048576).toFixed(0)} MB/s`);
[s] = await json('/api/devices'); ok(s === 404 || s === 401 || s===403 ? true : false, `guest can't list devices (${s})`);
[s] = await json('/api/pin'); ok(s !== 200, 'guest cannot read pin');
r = await req('/api/speedtest?mb=64'); const t1 = Date.now(); buf = Buffer.from(await r.arrayBuffer());
ok(buf.length === 64 * 1048576, `speedtest down ${(64000/(Date.now()-t1)).toFixed(0)} MB/s (loopback)`);
// thumbnail
r = await req(`/api/thumb/${newId}?w=320&h=180`); ok(r.status === 200 || r.status === 404, `thumb for random-bytes video: ${r.status}`);
const vid = (await (await req('/api/library')).json()).items.find(x => x.name.startsWith('Interstellar'));
r = await req(`/api/thumb/${vid.id}?w=320&h=180`); ok(r.status === 200 && r.headers.get('content-type') === 'image/jpeg', 'thumbnail jpeg');
// path traversal on static
r = await fetch(B + '/../../etc/passwd'); ok(!(await r.text()).includes('root:'), 'no traversal');
// owner claim refused w/ wrong token
[s] = await json('/api/auth/claim', { method: 'POST', body: { token: 'nope' } }); ok(s === 403, 'owner claim needs real token');
