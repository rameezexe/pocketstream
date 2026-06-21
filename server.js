#!/usr/bin/env node
/*
 * PocketStream — stream your phone's files to a locked-down PC over the LAN/hotspot.
 * Zero install on the PC: it just opens a link in the browser.
 *
 * Security model (LAN HTTP server hardening):
 *   - Access token required for every request (auto-generated, or set PIN=).
 *     The startup banner prints the full URL with the token baked in.
 *   - DNS-rebinding defense: Host header must be an IP literal / localhost.
 *   - Brute-force throttle on bad tokens (per-IP lockout).
 *   - Read-only. No upload/delete/rename routes exist. Path-traversal proof.
 *   - Resource caps: max concurrent ffmpeg transcodes (protects the phone).
 *   - Hardening headers; dotfiles hidden; explicit share dir.
 *
 * Run:  node server.js [shareDir]
 *   PORT=8080 PIN=1234 MAX_TRANSCODES=2 node server.js /sdcard/Download
 *
 * Deps: none (Node built-ins). ffmpeg/ffprobe required for mkv/avi only.
 */
'use strict';
const http = require('http');
const fs = require('fs');
const fsp = require('fs/promises');
const path = require('path');
const os = require('os');
const crypto = require('crypto');
const { spawn, spawnSync } = require('child_process');

const ROOT = path.resolve(process.argv[2] || process.env.SHARE_DIR || process.cwd());
const PORT = parseInt(process.env.PORT || '8080', 10);
// Secret access token. Human PIN if provided, else a strong random url-safe token.
const TOKEN = (process.env.PIN || '').trim() || crypto.randomBytes(12).toString('base64url');
const IS_PIN = !!(process.env.PIN || '').trim();
const MAX_XCODE = parseInt(process.env.MAX_TRANSCODES || '2', 10);
const PUBLIC = path.join(__dirname, 'public');

const NATIVE_VIDEO = new Set(['.mp4', '.m4v', '.webm', '.ogv', '.mov']);
const XCODE_VIDEO  = new Set(['.mkv', '.avi', '.flv', '.ts', '.m2ts', '.wmv', '.mpg', '.mpeg', '.vob', '.3gp', '.divx']);
const IMAGE        = new Set(['.jpg', '.jpeg', '.png', '.gif', '.webp', '.bmp', '.svg', '.avif']);
const MIME = {
  '.mp4': 'video/mp4', '.m4v': 'video/mp4', '.mov': 'video/quicktime',
  '.webm': 'video/webm', '.ogv': 'video/ogg',
  '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.png': 'image/png', '.gif': 'image/gif',
  '.webp': 'image/webp', '.bmp': 'image/bmp', '.svg': 'image/svg+xml', '.avif': 'image/avif',
  '.pdf': 'application/pdf', '.txt': 'text/plain; charset=utf-8',
  '.html': 'text/html; charset=utf-8', '.js': 'text/javascript', '.css': 'text/css',
};

// Hardening headers applied to every response.
const SEC = {
  'X-Content-Type-Options': 'nosniff',
  'X-Frame-Options': 'DENY',
  'Referrer-Policy': 'no-referrer',
  'Cross-Origin-Resource-Policy': 'same-origin',
};

// --- ffmpeg detection -------------------------------------------------------
function has(bin) { try { return spawnSync(bin, ['-version']).status === 0; } catch { return false; } }
const HAS_FFMPEG = has('ffmpeg');
const HAS_FFPROBE = has('ffprobe');
let activeXcode = 0; // concurrent transcode guard

// --- helpers ----------------------------------------------------------------
function lanIPs() {
  const out = [];
  const ifs = os.networkInterfaces();
  for (const name of Object.keys(ifs)) for (const ni of ifs[name] || [])
    if (ni.family === 'IPv4' && !ni.internal) out.push(ni.address);
  out.sort((a, b) => rank(a) - rank(b));
  return out;
}
function rank(ip) {
  if (ip.startsWith('192.168.43.') || ip.startsWith('192.168.49.')) return 0;
  if (ip.startsWith('10.')) return 1;
  if (ip.startsWith('192.168.')) return 2;
  if (ip.startsWith('172.')) return 3;
  return 9;
}
function safe(rel) {
  const clean = decodeURIComponent(rel || '').replace(/\\/g, '/');
  const abs = path.resolve(ROOT, '.' + path.posix.normalize('/' + clean));
  if (abs !== ROOT && !abs.startsWith(ROOT + path.sep)) return null;
  return abs;
}
function relOf(abs) { return path.relative(ROOT, abs).split(path.sep).join('/'); }
function kind(ext) {
  if (NATIVE_VIDEO.has(ext)) return 'native';
  if (XCODE_VIDEO.has(ext)) return 'xcode';
  if (IMAGE.has(ext)) return 'image';
  return 'file';
}
function json(res, code, obj) {
  const body = Buffer.from(JSON.stringify(obj));
  res.writeHead(code, { ...SEC, 'Content-Type': 'application/json', 'Content-Length': body.length });
  res.end(body);
}
// constant-time token compare
function tokenOK(v) {
  if (!v) return false;
  const a = Buffer.from(String(v)); const b = Buffer.from(TOKEN);
  return a.length === b.length && crypto.timingSafeEqual(a, b);
}

// --- ffprobe ----------------------------------------------------------------
function probe(file) {
  if (!HAS_FFPROBE) return { vcodec: null, acodec: null, duration: 0 };
  const run = (a) => (spawnSync('ffprobe', a, { encoding: 'utf8' }).stdout || '').trim();
  const vcodec = run(['-v', 'error', '-select_streams', 'v:0', '-show_entries', 'stream=codec_name', '-of', 'default=nw=1:nk=1', file]);
  const acodec = run(['-v', 'error', '-select_streams', 'a:0', '-show_entries', 'stream=codec_name', '-of', 'default=nw=1:nk=1', file]);
  const dur = parseFloat(run(['-v', 'error', '-show_entries', 'format=duration', '-of', 'default=nw=1:nk=1', file])) || 0;
  return { vcodec, acodec, duration: dur };
}
const VOK = new Set(['h264', 'avc1']);
const AOK = new Set(['aac', 'mp3']);

// --- auth / abuse protection ------------------------------------------------
const fails = new Map(); // ip -> { n, until }
function throttled(ip) {
  const f = fails.get(ip);
  return f && f.until > Date.now();
}
function noteFail(ip) {
  const f = fails.get(ip) || { n: 0, until: 0 };
  f.n++;
  if (f.n >= 10) { f.until = Date.now() + 60_000; f.n = 0; } // 1-min lockout after 10 bad tries
  fails.set(ip, f);
}
function cookieToken(req) {
  const m = (req.headers.cookie || '').match(/ps_tok=([^;]+)/);
  return m ? m[1] : null;
}
function authed(req, u) {
  return tokenOK(cookieToken(req)) || tokenOK(u.searchParams.get('t'));
}
// DNS-rebinding defense: only serve when Host is an IP literal or localhost.
function hostOK(req) {
  const h = (req.headers.host || '').split(':')[0].toLowerCase();
  return h === 'localhost' || h === '[::1]' || /^\d{1,3}(\.\d{1,3}){3}$/.test(h) || /^\[[0-9a-f:]+\]$/.test(h);
}

// --- request handler --------------------------------------------------------
const server = http.createServer(async (req, res) => {
  const ip = req.socket.remoteAddress || '?';
  const u = new URL(req.url, 'http://x');
  const p = u.pathname;

  if (!hostOK(req)) { res.writeHead(421, SEC); return res.end('bad host'); }
  if (throttled(ip)) { res.writeHead(429, SEC); return res.end('too many attempts, wait a minute'); }

  if (!authed(req, u)) {
    if (p === '/login' && req.method === 'POST') {
      let b = ''; req.on('data', c => (b += c));
      req.on('end', () => {
        const tok = new URLSearchParams(b).get('pin') || '';
        if (tokenOK(tok)) { res.writeHead(302, { ...SEC, 'Set-Cookie': cookieStr(), Location: '/' }); res.end(); }
        else { noteFail(ip); res.writeHead(302, { ...SEC, Location: '/?bad=1' }); res.end(); }
      });
      return;
    }
    if (u.searchParams.get('t') !== null) noteFail(ip);
    return sendLogin(res, u.searchParams.has('bad'));
  }

  // valid token in URL -> set cookie so media/api requests carry it automatically
  const setCookie = tokenOK(u.searchParams.get('t')) && !tokenOK(cookieToken(req));

  try {
    if (p === '/' || p === '/index.html') return sendFile(res, path.join(PUBLIC, 'index.html'), setCookie);
    if (p === '/api/meta') return json(res, 200, { root: ROOT, ffmpeg: HAS_FFMPEG, ffprobe: HAS_FFPROBE });
    if (p === '/api/list') return apiList(res, u.searchParams.get('p') || '');
    if (p === '/api/info') return apiInfo(res, u.searchParams.get('p') || '');
    if (p === '/raw') return serveRaw(req, res, u.searchParams.get('p') || '', false);
    if (p === '/download') return serveRaw(req, res, u.searchParams.get('p') || '', true);
    if (p === '/stream') return serveStream(req, res, u.searchParams.get('p') || '', parseFloat(u.searchParams.get('start') || '0'));
    res.writeHead(404, SEC); res.end('not found');
  } catch (e) { res.writeHead(500, SEC); res.end('error'); }
});

function cookieStr() { return `ps_tok=${TOKEN}; Path=/; Max-Age=86400; HttpOnly; SameSite=Strict`; }

function sendLogin(res, bad) {
  res.writeHead(200, { ...SEC, 'Content-Type': 'text/html; charset=utf-8' });
  res.end(`<!doctype html><meta name=viewport content="width=device-width,initial-scale=1">
  <body style="font-family:system-ui;background:#0b0f14;color:#e6edf3;display:grid;place-items:center;height:100vh;margin:0">
  <form method=POST action=/login style="background:#161b22;padding:28px;border-radius:14px;width:280px">
  <h2 style="margin:0 0 12px">🔒 PocketStream</h2>
  ${bad ? '<p style="color:#f85149;margin:.3em 0">Wrong code</p>' : ''}
  <input name=pin type=password placeholder="Access code" autofocus
   style="width:100%;padding:12px;border-radius:8px;border:1px solid #30363d;background:#0d1117;color:#fff;box-sizing:border-box">
  <button style="width:100%;margin-top:12px;padding:12px;border:0;border-radius:8px;background:#238636;color:#fff;font-size:15px">Unlock</button>
  </form></body>`);
}

async function sendFile(res, file, setCookie) {
  try {
    const data = await fsp.readFile(file);
    const h = { ...SEC, 'Content-Type': MIME[path.extname(file).toLowerCase()] || 'application/octet-stream' };
    if (setCookie) h['Set-Cookie'] = cookieStr();
    res.writeHead(200, h); res.end(data);
  } catch { res.writeHead(404, SEC); res.end('not found'); }
}

async function apiList(res, rel) {
  const dir = safe(rel);
  if (!dir) return json(res, 403, { error: 'forbidden' });
  let st; try { st = await fsp.stat(dir); } catch { return json(res, 404, { error: 'not found' }); }
  if (!st.isDirectory()) return json(res, 400, { error: 'not a dir' });
  const entries = [];
  for (const name of await fsp.readdir(dir)) {
    if (name.startsWith('.')) continue;
    try {
      const s = await fsp.stat(path.join(dir, name));
      const ext = path.extname(name).toLowerCase();
      entries.push({ name, rel: relOf(path.join(dir, name)), dir: s.isDirectory(), size: s.size, kind: s.isDirectory() ? 'dir' : kind(ext) });
    } catch {}
  }
  entries.sort((a, b) => (b.dir - a.dir) || a.name.localeCompare(b.name, undefined, { numeric: true }));
  json(res, 200, { path: relOf(dir), parent: dir === ROOT ? null : relOf(path.dirname(dir)), entries });
}

async function apiInfo(res, rel) {
  const file = safe(rel);
  if (!file) return json(res, 403, { error: 'forbidden' });
  const ext = path.extname(file).toLowerCase();
  const k = kind(ext);
  const info = { kind: k, duration: 0, transcode: false, ffmpeg: HAS_FFMPEG };
  if (k === 'xcode') {
    const pr = probe(file);
    info.duration = pr.duration;
    info.transcode = !(VOK.has(pr.vcodec) && AOK.has(pr.acodec));
    info.vcodec = pr.vcodec; info.acodec = pr.acodec;
  }
  json(res, 200, info);
}

async function serveRaw(req, res, rel, asDownload) {
  const file = safe(rel);
  if (!file) { res.writeHead(403, SEC); return res.end(); }
  let st; try { st = await fsp.stat(file); } catch { res.writeHead(404, SEC); return res.end(); }
  if (st.isDirectory()) { res.writeHead(400, SEC); return res.end(); }
  const ext = path.extname(file).toLowerCase();
  const headers = { ...SEC, 'Content-Type': asDownload ? 'application/octet-stream' : (MIME[ext] || 'application/octet-stream'),
    'Accept-Ranges': 'bytes', 'Cache-Control': 'private, no-store' };
  if (asDownload) headers['Content-Disposition'] = `attachment; filename="${path.basename(file).replace(/"/g, '')}"`;
  const range = req.headers.range;
  if (range) {
    const m = /bytes=(\d*)-(\d*)/.exec(range);
    let start = m[1] ? parseInt(m[1], 10) : 0;
    let end = m[2] ? parseInt(m[2], 10) : st.size - 1;
    if (isNaN(start) || start >= st.size) { res.writeHead(416, { ...SEC, 'Content-Range': `bytes */${st.size}` }); return res.end(); }
    end = Math.min(end, st.size - 1);
    headers['Content-Range'] = `bytes ${start}-${end}/${st.size}`;
    headers['Content-Length'] = end - start + 1;
    res.writeHead(206, headers);
    if (req.method === 'HEAD') return res.end();
    fs.createReadStream(file, { start, end }).pipe(res);
  } else {
    headers['Content-Length'] = st.size;
    res.writeHead(200, headers);
    if (req.method === 'HEAD') return res.end();
    fs.createReadStream(file).pipe(res);
  }
}

function serveStream(req, res, rel, start) {
  const file = safe(rel);
  if (!file) { res.writeHead(403, SEC); return res.end(); }
  if (!fs.existsSync(file) || fs.statSync(file).isDirectory()) { res.writeHead(404, SEC); return res.end(); }
  if (!HAS_FFMPEG) { res.writeHead(501, SEC); return res.end('ffmpeg not installed'); }
  if (activeXcode >= MAX_XCODE) { res.writeHead(503, { ...SEC, 'Retry-After': '5' }); return res.end('server busy — too many active streams'); }

  const pr = probe(file);
  const vcopy = VOK.has(pr.vcodec), acopy = AOK.has(pr.acodec);
  const args = [];
  if (start > 0) args.push('-ss', String(start));
  args.push('-i', file, '-c:v', vcopy ? 'copy' : 'libx264');
  if (!vcopy) args.push('-preset', 'veryfast', '-crf', '23', '-pix_fmt', 'yuv420p');
  args.push('-c:a', acopy ? 'copy' : 'aac');
  if (!acopy) args.push('-b:a', '128k');
  args.push('-movflags', 'frag_keyframe+empty_moov+default_base_moof', '-f', 'mp4', 'pipe:1');

  activeXcode++;
  res.writeHead(200, { ...SEC, 'Content-Type': 'video/mp4', 'Cache-Control': 'private, no-store' });
  const ff = spawn('ffmpeg', args, { stdio: ['ignore', 'pipe', 'ignore'] });
  ff.stdout.pipe(res);
  let done = false;
  const cleanup = () => { if (done) return; done = true; activeXcode--; try { ff.kill('SIGKILL'); } catch {} };
  req.on('close', cleanup); res.on('close', cleanup);
  ff.on('exit', cleanup); ff.on('error', () => { cleanup(); try { res.end(); } catch {} });
}

server.listen(PORT, '0.0.0.0', () => {
  const ips = lanIPs();
  const line = '─'.repeat(60);
  console.log('\n' + line + '\n  📡  PocketStream is live (secured)\n' + line);
  console.log('  Sharing : ' + ROOT);
  console.log('  ffmpeg  : ' + (HAS_FFMPEG ? `yes (max ${MAX_XCODE} concurrent transcodes)` : 'NO → mkv/avi download-only'));
  console.log('  Access  : ' + (IS_PIN ? `PIN ${TOKEN}` : 'token below — only someone with this link can connect'));
  console.log(line + '\n  Open this EXACT link on the locked PC (token included):');
  if (!ips.length) console.log('    (no network — connect the PC to this phone\'s hotspot)');
  for (const ip of ips) console.log(`    →  http://${ip}:${PORT}/?t=${TOKEN}`);
  console.log(line);
  console.log('  Anyone on this Wi-Fi WITHOUT the link is blocked. Ctrl+C to stop.\n');
});
