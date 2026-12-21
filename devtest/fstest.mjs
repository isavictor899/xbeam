// End-to-end checks for whole-storage browsing, folder ZIPs, apps and uploads into a folder.
import fs from 'node:fs';
import crypto from 'node:crypto';
import { execSync } from 'node:child_process';
import { crc32 } from '../android/app/src/main/assets/web/js/util.js';
const B = 'http://127.0.0.1:8080';
const H = { 'x-beam-token': 'owner-dev-token' };
const ok = (c, m) => { console.log((c ? 'PASS ' : 'FAIL ') + m); if (!c) process.exitCode = 1; };
const j = async (p, o = {}) => { const r = await fetch(B + p, { ...o, headers: { ...H, 'content-type': 'application/json', ...(o.headers || {}) } }); return [r.status, await r.json().catch(() => null)]; };

let [s, root] = await j('/api/fs');
ok(s === 200 && root.name === 'Internal storage', 'root lists');
ok(root.shortcuts.some((x) => x.name === 'Download'), `shortcuts: ${root.shortcuts.map((x) => x.name).join(', ')}`);
ok(root.entries[0].dir === true, 'folders listed first');
const docs = root.entries.find((e) => e.name === 'Documents');
ok(docs && docs.count === 2, `Documents has ${docs?.count} items`);
let [, d] = await j(`/api/fs?id=${encodeURIComponent(docs.id)}`);
ok(d.crumbs.length === 2 && d.parentId === '', 'breadcrumbs + parent');
const clinic = d.entries.find((e) => e.name === 'Clinic');
const pdf = (await j(`/api/fs?id=${encodeURIComponent(clinic.id)}`))[1].entries.find((e) => e.name.endsWith('.pdf'));
ok(pdf.mime === 'application/pdf' && pdf.size === 900000, 'file metadata');

// single file download (range + full)
let r = await fetch(`${B}/api/files/${encodeURIComponent(pdf.id)}?dl=1`, { headers: H });
let b = Buffer.from(await r.arrayBuffer());
ok(r.status === 200 && Buffer.compare(b, fs.readFileSync('/tmp/beamroot/media/Documents/Clinic/Surgery_notes.pdf')) === 0, 'any file type downloads byte-identical');

// traversal attempt
const evil = 'p:' + Buffer.from('../../etc').toString('base64url');
[s] = await j(`/api/fs?id=${encodeURIComponent(evil)}`);
ok(s === 400, `path traversal refused (${s})`);

// folder as ZIP
r = await fetch(`${B}/api/zip?ids=${encodeURIComponent(docs.id)}&name=Documents.zip`, { headers: H });
b = Buffer.from(await r.arrayBuffer());
fs.writeFileSync('/tmp/docs.zip', b);
ok(r.status === 200 && /attachment/.test(r.headers.get('content-disposition')), `zip streamed (${(b.length / 1e6).toFixed(1)} MB)`);
execSync('rm -rf /tmp/unz && mkdir /tmp/unz && cd /tmp/unz && unzip -q /tmp/docs.zip');
const same = (a, z) => Buffer.compare(fs.readFileSync(a), fs.readFileSync(z)) === 0;
ok(same('/tmp/beamroot/media/Documents/Clinic/Surgery_notes.pdf', '/tmp/unz/Documents/Clinic/Surgery_notes.pdf')
  && same('/tmp/beamroot/media/Documents/Clinical_Medicine_Handbook.epub', '/tmp/unz/Documents/Clinical_Medicine_Handbook.epub'), 'zip keeps folder structure and contents');

// apps
let apps;
[s, apps] = await j('/api/apps');
ok(s === 200 && apps.apps.length === 2 && apps.apps.every((a) => a.kind === 'app' && a.pkg), `apps listed: ${apps.apps.map((a) => a.name).join(', ')}`);
const wa = apps.apps.find((a) => a.pkg === 'com.whatsapp');
r = await fetch(`${B}/api/files/${encodeURIComponent(wa.id)}?dl=1`, { headers: H });
b = Buffer.from(await r.arrayBuffer());
ok(r.status === 200 && b.length === 3000000, 'app APK downloads');
r = await fetch(`${B}/api/zip?ids=${encodeURIComponent(wa.id)}&name=WhatsApp.apks`, { headers: H });
ok(r.status === 200 && (await r.arrayBuffer()).byteLength > 3000000, 'app as .apks zip');

// upload straight into a chosen folder, keeping the laptop's sub-folder
const data = crypto.randomBytes(5 * 1024 * 1024 + 77);
[s, d] = await j('/api/uploads', { method: 'POST', body: JSON.stringify({ name: 'report.docx', size: data.length, relPath: 'Week 3', lastModified: 9, destDir: clinic.id }) });
ok(s === 201, 'upload into folder created');
for (let i = 0; i < d.chunks; i++) {
  const part = data.subarray(i * d.chunkSize, Math.min(data.length, (i + 1) * d.chunkSize));
  const pr = await fetch(`${B}/api/uploads/${d.id}/${i}`, { method: 'PUT', headers: { ...H, 'x-chunk-crc': crc32(part) }, body: part });
  if (pr.status !== 200) ok(false, `chunk ${i}: ${pr.status}`);
}
[s, d] = await j(`/api/uploads/${d.id}/complete`, { method: 'POST' });
const dest = '/tmp/beamroot/media/Documents/Clinic/Week 3/report.docx';
ok(s === 200 && fs.existsSync(dest) && Buffer.compare(fs.readFileSync(dest), data) === 0, 'landed in Documents/Clinic/Week 3, byte-identical');

// outbox add is phone-only
[s, d] = await j('/api/outbox/add', { method: 'POST', body: JSON.stringify({ ids: [pdf.id] }) });
ok(s === 200 && d.added === 1, 'phone can add browsed files to outbox');
