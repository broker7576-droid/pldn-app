// PLDN-FAYL: stories.js | versiya: story-srv-1.1
// Hikoya va chat/guruh/kanal videolari serveri (pm2: stories, 127.0.0.1:3030, Caddy: /story/*). Faylni o'zgartirmasdan (asl sifatda) saqlaydi va uzatadi.
'use strict';
const http = require('http');
const fs = require('fs');
const fsp = fs.promises;
const path = require('path');
const crypto = require('crypto');
const { initializeApp, cert } = require('firebase-admin/app');
const { getAuth } = require('firebase-admin/auth');
const { getFirestore } = require('firebase-admin/firestore');

initializeApp({ credential: cert(require('./serviceAccount.json')) });
const adb = getFirestore();

const PORT = 3030;
const DIR = path.join(__dirname, 'data', 'stories');
const GB = 1024 * 1024 * 1024;
const MAX_VIDEO = 4 * GB;           // bitta video
const MIN_FREE = 1 * GB;            // disk to'lib qolsa server to'xtaydi, shuning uchun zaxira
const MAX_BODY = 3 * 1024 * 1024;   // bitta bo'lak
const TICKET_MS = 12 * 3600 * 1000;

fs.mkdirSync(DIR, { recursive: true });
const secretFile = path.join(DIR, 'secret.key');
let SECRET;
try { SECRET = fs.readFileSync(secretFile); } catch (_) { SECRET = crypto.randomBytes(32); fs.writeFileSync(secretFile, SECRET, { mode: 0o600 }); }

const busy = new Set();
const fail = (status, code, extra) => Object.assign(new Error(code), { status, code, extra });
const file = (sid, ext) => path.join(DIR, sid + ext);
const sizeOf = async (p) => { try { return (await fsp.stat(p)).size; } catch (_) { return 0; } };
const readMeta = async (sid) => { try { return JSON.parse(await fsp.readFile(file(sid, '.json'), 'utf8')); } catch (_) { return null; } };
const sign = (sid, e) => crypto.createHmac('sha256', SECRET).update(sid + '.' + e).digest('hex');

function send(res, status, obj) {
  const b = Buffer.from(JSON.stringify(obj));
  res.writeHead(status, { 'Content-Type': 'application/json', 'Content-Length': b.length, 'Cache-Control': 'no-store' });
  res.end(b);
}
async function auth(req) {
  const h = req.headers.authorization || '';
  if (!h.startsWith('Bearer ')) throw fail(401, 'auth');
  try { return (await getAuth().verifyIdToken(h.slice(7))).uid; } catch (_) { throw fail(401, 'auth'); }
}
// id: hikoya = "<storyId>", chat videosi = "c.<chatId>.<msgId>"
const isChat = (id) => id.startsWith('c.');
const docRef = (id) => {
  if (!isChat(id)) return adb.collection('stories').doc(id);
  const [, chat, msg] = id.split('.');
  return adb.collection('chats').doc(chat).collection('messages').doc(msg);
};
async function getDoc(id) { const d = await docRef(id).get(); return d.exists ? d.data() : null; }
async function canSee(uid, id, d) {
  if (isChat(id)) {
    const chat = id.split('.')[1];
    if (chat.split('_').includes(uid)) return true;
    const c = await adb.collection('chats').doc(chat).get();
    return c.exists && (c.data().members || []).includes(uid);
  }
  if (uid === d.author) return true;
  const link = uid < d.author ? uid + '_' + d.author : d.author + '_' + uid;
  const l = await adb.collection('storyLinks').doc(link).get();
  return l.exists && l.data().status === 'accepted';
}
async function remove(sid) { for (const ext of ['.part', '.bin', '.json']) await fsp.rm(file(sid, ext), { force: true }); }

async function upload(req, res, sid, q) {
  const uid = await auth(req);
  const off = Number(q.get('off')), total = Number(q.get('total'));
  if (!Number.isSafeInteger(off) || off < 0 || !Number.isSafeInteger(total) || total < 1) throw fail(400, 'bad-size');
  if (busy.has(sid)) throw fail(429, 'busy');
  busy.add(sid);
  try {
    let m = await readMeta(sid);
    if (!m) {
      const s = await getDoc(sid);
      if (!s || (isChat(sid) ? s.from : s.author) !== uid || s.srv !== true || s.ready) throw fail(403, 'denied');
      if (isChat(sid) && !(await canSee(uid, sid, s))) throw fail(403, 'denied');
      const mime = String(s.mime || '').toLowerCase();
      if (!/^(image|video)\/[a-z0-9.+-]+$/.test(mime) || mime.includes('svg')) throw fail(415, 'bad-type');
      if (mime.startsWith('video/') && total > MAX_VIDEO) throw fail(413, 'file-too-large');
      const st = await fsp.statfs(DIR);
      if (st.bavail * st.bsize - total < MIN_FREE) throw fail(507, 'disk-full');
      m = { uid, mime, total };
      await fsp.writeFile(file(sid, '.json'), JSON.stringify(m));
    }
    if (m.uid !== uid || m.total !== total) throw fail(403, 'denied');
    if (await sizeOf(file(sid, '.bin')) === total) return send(res, 200, { size: total, done: true });
    const have = await sizeOf(file(sid, '.part'));
    if (off !== have) throw fail(409, 'offset', { size: have });
    const parts = []; let n = 0;
    for await (const c of req) {
      n += c.length;
      if (n > MAX_BODY || off + n > total) throw fail(413, 'too-large');
      parts.push(c);
    }
    await fsp.appendFile(file(sid, '.part'), Buffer.concat(parts));
    const size = off + n;
    if (size === total) await fsp.rename(file(sid, '.part'), file(sid, '.bin'));
    send(res, 200, { size, done: size === total });
  } finally { busy.delete(sid); }
}

async function ticket(req, res, sid) {
  const uid = await auth(req);
  const s = await getDoc(sid);
  if (!s || !(await canSee(uid, sid, s))) throw fail(403, 'denied');
  if (!(await sizeOf(file(sid, '.bin')))) throw fail(404, 'no-file');
  const e = Date.now() + TICKET_MS;
  send(res, 200, { path: 'f/' + sid + '?e=' + e + '&s=' + sign(sid, e) });
}

async function serve(req, res, sid, q) {
  const e = Number(q.get('e')), s = Buffer.from(String(q.get('s') || '')), want = Buffer.from(sign(sid, e));
  if (!(e > Date.now()) || s.length !== want.length || !crypto.timingSafeEqual(s, want)) throw fail(403, 'ticket');
  const m = await readMeta(sid), size = await sizeOf(file(sid, '.bin'));
  if (!m || !size) throw fail(404, 'no-file');
  let a = 0, b = size - 1, status = 200;
  const r = /^bytes=(\d*)-(\d*)$/.exec(req.headers.range || '');
  if (r && (r[1] || r[2])) {
    if (r[1]) { a = Number(r[1]); if (r[2]) b = Math.min(b, Number(r[2])); }
    else a = Math.max(0, size - Number(r[2]));
    if (a > b) { res.writeHead(416, { 'Content-Range': 'bytes */' + size }); return res.end(); }
    status = 206;
  }
  const h = { 'Content-Type': m.mime, 'Content-Length': b - a + 1, 'Accept-Ranges': 'bytes', 'Cache-Control': 'private, max-age=3600', 'X-Content-Type-Options': 'nosniff', 'Content-Security-Policy': 'sandbox' };
  if (status === 206) h['Content-Range'] = 'bytes ' + a + '-' + b + '/' + size;
  res.writeHead(status, h);
  if (req.method === 'HEAD') return res.end();
  const rs = fs.createReadStream(file(sid, '.bin'), { start: a, end: b });
  rs.on('error', () => res.destroy());
  res.on('close', () => rs.destroy());
  rs.pipe(res);
}

async function del(req, res, sid) {
  const uid = await auth(req);
  const m = await readMeta(sid);
  if (m && m.uid !== uid) throw fail(403, 'denied');
  await remove(sid);
  send(res, 200, { ok: true });
}

// Faqat Firestore'da o'chirilgan hikoya/xabarlarning fayllari tozalanadi (muddat yo'q)
async function sweep() {
  for (const f of await fsp.readdir(DIR)) {
    if (!f.endsWith('.json')) continue;
    const sid = f.slice(0, -5);
    try {
      let gone = !(await getDoc(sid));
      if (!gone && isChat(sid)) {
        const chat = sid.split('.')[1];
        if (!chat.includes('_')) gone = !(await adb.collection('chats').doc(chat).get()).exists; // o'chirilgan guruh/kanal
      }
      if (gone) await remove(sid);
    } catch (e) { console.error('tozalash', sid, e.message); }
  }
}
setInterval(() => sweep().catch(console.error), 60 * 60 * 1000);

const server = http.createServer(async (req, res) => {
  res.setHeader('Access-Control-Allow-Origin', '*');
  res.setHeader('Access-Control-Allow-Headers', 'Authorization, Content-Type, Range');
  res.setHeader('Access-Control-Allow-Methods', 'GET, HEAD, PUT, DELETE, OPTIONS');
  res.setHeader('Access-Control-Expose-Headers', 'Content-Range, Content-Length');
  res.setHeader('Access-Control-Max-Age', '86400');
  try {
    if (req.method === 'OPTIONS') { res.writeHead(204); return res.end(); }
    const u = new URL(req.url, 'http://x');
    if (u.pathname === '/story/health') return send(res, 200, { ok: true });
    const m = /^\/story\/(up|ticket|f)\/([A-Za-z0-9]{10,40}|c\.[A-Za-z0-9_]{10,90}\.[A-Za-z0-9]{10,40})$/.exec(u.pathname);
    if (!m) throw fail(404, 'not-found');
    const [, op, sid] = m;
    if (op === 'up' && req.method === 'PUT') return await upload(req, res, sid, u.searchParams);
    if (op === 'ticket' && req.method === 'GET') return await ticket(req, res, sid);
    if (op === 'f' && (req.method === 'GET' || req.method === 'HEAD')) return await serve(req, res, sid, u.searchParams);
    if (op === 'f' && req.method === 'DELETE') return await del(req, res, sid);
    throw fail(405, 'method');
  } catch (e) {
    if (!e.status) console.error(e);
    if (res.headersSent) return res.destroy();
    send(res, e.status || 500, Object.assign({ error: e.code || 'server' }, e.extra));
    req.resume();
  }
});
server.requestTimeout = 10 * 60 * 1000;
server.listen(PORT, '127.0.0.1', () => console.log('stories server', PORT));
