#!/usr/bin/env node
'use strict';
/**
 * OpenCrow bridge: lets the OpenCrow phone app use DeepSeek Harness (dsh) running on your PC.
 *
 *   node opencrow-bridge.js --cwd C:\work\myproject --lan
 *
 * dsh only speaks JSON-RPC over stdio, so this program starts `dsh --profile sdk`, keeps it running,
 * and exposes a small HTTP + server-sent-events API with a secret token. It also turns dsh's
 * internal event format into a few simple events, so a dsh update only ever needs a fix here.
 *
 * Needs Node 18+. No other dependencies.
 */
const http = require('http');
const https = require('https');
const fs = require('fs');
const os = require('os');
const path = require('path');
const crypto = require('crypto');
const zlib = require('zlib');
const { spawn, spawnSync } = require('child_process');

// ------------------------------------------------------------------ options
function parseArgs(argv) {
  const o = {
    port: 3081, host: '', lan: false, tailscale: false, cwd: process.cwd(), dsh: '', home: process.env.DSH_HOME || '',
    provider: 'deepseek-official', model: 'deepseek-v4-flash', effort: 'high', newToken: false, tlsCert: '', tlsKey: '',
    state: path.join(os.homedir(), '.opencrow-bridge'),
  };
  const flags = new Set(['lan', 'tailscale', 'new-token', 'help']);
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (!a.startsWith('--')) throw new Error(`Unexpected argument: ${a}`);
    const k = a.slice(2);
    const key = k.replace(/-([a-z])/g, (_, c) => c.toUpperCase());
    if (flags.has(k)) { o[key] = true; continue; }
    if (!(key in o)) throw new Error(`Unknown option: ${a}`);
    if (i + 1 >= argv.length) throw new Error(`${a} needs a value`);
    o[key] = typeof o[key] === 'number' ? Number(argv[++i]) : argv[++i];
  }
  return o;
}

const HELP = `OpenCrow bridge for DeepSeek Harness

  --cwd <dir>        project folder dsh works in (default: current folder)
  --lan              listen on this PC's private network address (for the phone on the same Wi-Fi)
  --tailscale        listen on this PC's Tailscale address (100.x)
  --host <ip>        listen on one specific local address (default: 127.0.0.1)
  --port <n>         default 3081
  --model <id>       default deepseek-v4-flash      --effort off|low|high|max   default high
  --dsh "<command>"  how to start dsh (default: dsh if installed, else npx @deepseek-ai/dsh@latest)
  --home <dir>       DSH_HOME (where dsh keeps its sessions)
  --tls-cert/--tls-key <file>   serve HTTPS
  --new-token        replace the saved pairing token

Your DeepSeek key: set DEEPSEEK_API_KEY before starting (or save it once in dsh's own settings).
Anyone with the token can run commands on this PC, so keep it private and use Wi-Fi you trust or Tailscale.`;

// ------------------------------------------------------------------ small helpers
const log = (...a) => console.log(new Date().toISOString().slice(11, 19), ...a);
const textOf = (blocks) => (Array.isArray(blocks) ? blocks : []).filter((b) => b && b.type === 'text').map((b) => b.text).join('');
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const safeId = (s) => /^[A-Za-z0-9._-]{1,100}$/.test(s) && s !== '.' && s !== '..';

function pickAddress(kind) {
  const all = [].concat(...Object.values(os.networkInterfaces())).filter((n) => n && n.family === 'IPv4' && !n.internal).map((n) => n.address);
  const isPrivate = (a) => /^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(a);
  const isTailscale = (a) => /^100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\./.test(a);
  const found = all.find(kind === 'tailscale' ? isTailscale : isPrivate);
  if (!found) throw new Error(kind === 'tailscale' ? 'No Tailscale address found. Is Tailscale running?' : 'No private network address found. Are you on Wi-Fi?');
  return found;
}

// ------------------------------------------------------------------ dsh events -> simple events
/**
 * Turns one dsh session event ({type, seq, time, data}) into zero or more simple events.
 * Only these are produced: user, assistant, tool_result, turn_end, title.
 */
function normalize(ev) {
  const d = ev && ev.data ? ev.data : {};
  switch (ev && ev.type) {
    case 'user/message': {
      const src = d.source && d.source.kind;
      if (src && src !== 'user') return []; // reminders and time notes dsh adds for the model
      return [{ type: 'user', text: textOf(d.content), messageId: d.id }];
    }
    case 'assistant/message': {
      const blocks = (d.message && d.message.content) || [];
      const u = d.usage || {};
      return [{
        type: 'assistant', step: d.step,
        reasoning: blocks.filter((b) => b.type === 'reasoning').map((b) => b.text).join(''),
        text: textOf(blocks),
        toolCalls: blocks.filter((b) => b.type === 'tool-call').map((b) => ({ id: b.id, name: b.name, arguments: b.arguments })),
        usage: { input: u.inputTokens || 0, output: u.outputTokens || 0, cached: u.cacheReadTokens || 0 },
      }];
    }
    case 'tool/result': {
      const m = d.message || {};
      return [{ type: 'tool_result', callId: m.toolCallId, text: textOf(m.content), isError: !!m.isError }];
    }
    case 'turn/end': {
      const r = d.reason || {};
      const message = r.error && r.error.message;
      return [{ type: 'turn_end', reason: r.kind || 'completed', message }];
    }
    case 'session/title':
      return d.title ? [{ type: 'title', title: d.title }] : [];
    default:
      return [];
  }
}

/** dsh appends a new zstd frame per write, so decode frame by frame (a one-shot decode stops after the first). */
function zstdFrames(buf) {
  const magic = Buffer.from([0x28, 0xb5, 0x2f, 0xfd]);
  const starts = [];
  for (let i = buf.indexOf(magic); i >= 0; i = buf.indexOf(magic, i + 1)) starts.push(i);
  const out = [];
  for (let k = 0; k < starts.length; k++) {
    // If a "magic" turns up inside compressed data the segment fails to decode; join it with the next one.
    for (let j = k; j < starts.length; j++) {
      try { out.push(zlib.zstdDecompressSync(buf.subarray(starts[k], starts[j + 1] === undefined ? buf.length : starts[j + 1]))); k = j; break; } catch { /* try a longer segment */ }
    }
  }
  return Buffer.concat(out);
}

// ------------------------------------------------------------------ chats: a plain log per chat
class ChatStore {
  constructor(dir, dshHome, cwd) {
    this.dir = path.join(dir, 'chats');
    fs.mkdirSync(this.dir, { recursive: true });
    this.dshHome = dshHome; this.cwd = cwd;
    this.cache = new Map(); // id -> {events:[], title, updated}
  }
  file(id) { return path.join(this.dir, id + '.jsonl'); }

  /** All simple events of a chat, with seq numbers 1, 2, 3... in order. */
  load(id) {
    let c = this.cache.get(id);
    if (c) return c;
    c = { events: [], title: '', updated: 0 };
    const f = this.file(id);
    if (fs.existsSync(f)) {
      for (const line of fs.readFileSync(f, 'utf8').split('\n')) {
        if (!line.trim()) continue;
        try { this._add(c, JSON.parse(line)); } catch { /* skip a torn last line */ }
      }
      c.updated = fs.statSync(f).mtimeMs;
    } else {
      const imported = this.importFromDsh(id);
      if (imported) { for (const e of imported) this._add(c, e); this.persist(id, c.events); c.updated = Date.now(); }
    }
    this.cache.set(id, c);
    return c;
  }
  _add(c, e) {
    e.seq = c.events.length + 1;
    if (e.type === 'title') c.title = e.title;
    c.events.push(e);
  }
  persist(id, events) { fs.writeFileSync(this.file(id), events.map((e) => JSON.stringify(e)).join('\n') + '\n'); }

  append(id, e) {
    const c = this.load(id);
    this._add(c, e);
    c.updated = Date.now();
    fs.appendFileSync(this.file(id), JSON.stringify(e) + '\n');
    return e;
  }

  /** Reads an existing dsh session from disk (only possible if this Node can read zstd). */
  dshSessionFiles() {
    const out = [];
    const root = this.dshHome ? path.join(this.dshHome, 'sessions') : '';
    if (!root || !fs.existsSync(root)) return out;
    for (const ws of fs.readdirSync(root)) {
      const wsDir = path.join(root, ws);
      let ids; try { ids = fs.readdirSync(wsDir); } catch { continue; }
      for (const id of ids) {
        const dir = path.join(wsDir, id);
        let files; try { files = fs.readdirSync(dir).filter((n) => /^session(\.v\d+)?\.jsonl(\.zstd)?$/.test(n)); } catch { continue; }
        if (!files.length) continue;
        files.sort((a, b) => (parseInt((b.match(/\.v(\d+)\./) || [0, 0])[1]) - parseInt((a.match(/\.v(\d+)\./) || [0, 0])[1])));
        const f = path.join(dir, files[0]);
        out.push({ id, file: f, updated: fs.statSync(f).mtimeMs });
      }
    }
    return out;
  }
  importFromDsh(id) {
    const hit = this.dshSessionFiles().find((s) => s.id === id);
    if (!hit) return null;
    try {
      let raw = fs.readFileSync(hit.file);
      if (hit.file.endsWith('.zstd')) {
        if (typeof zlib.zstdDecompressSync !== 'function') return null; // old Node: start fresh instead
        raw = zstdFrames(raw);
      }
      const events = [];
      for (const line of raw.toString('utf8').split('\n')) {
        if (!line.trim()) continue;
        let ev; try { ev = JSON.parse(line); } catch { continue; }
        events.push(...normalize(ev.event || ev));
      }
      return events;
    } catch (e) { log('could not import', id, e.message); return null; }
  }

  list() {
    const rows = new Map();
    for (const f of fs.readdirSync(this.dir)) {
      if (!f.endsWith('.jsonl')) continue;
      const id = f.slice(0, -6);
      const c = this.load(id);
      rows.set(id, { id, title: c.title || '', updated: c.updated, messages: c.events.filter((e) => e.type === 'user').length });
    }
    // Chats made in dsh itself: listed by id and time only (their history is read when opened).
    for (const s of this.dshSessionFiles()) if (!rows.has(s.id)) rows.set(s.id, { id: s.id, title: '', updated: s.updated, messages: 0, external: true });
    return [...rows.values()].sort((a, b) => b.updated - a.updated).slice(0, 100);
  }
}

// ------------------------------------------------------------------ the dsh process
class Runtime {
  constructor(opts, onNotify, onRequest) {
    this.o = opts; this.onNotify = onNotify; this.onRequest = onRequest;
    this.child = null; this.ready = null; this.nextId = 1; this.pending = new Map(); this.resumed = new Set();
    this.settings = { model: opts.model, effort: opts.effort };
  }
  command() {
    if (this.o.dsh) { const p = this.o.dsh.match(/"[^"]*"|\S+/g).map((s) => s.replace(/^"|"$/g, '')); return [p[0], p.slice(1)]; }
    const has = spawnSync('dsh', ['--version'], { shell: process.platform === 'win32', stdio: 'ignore' });
    if (has.status === 0) return ['dsh', []];
    return ['npx', ['--yes', '@deepseek-ai/dsh@latest']];
  }
  ensure() {
    if (this.ready) return this.ready;
    this.ready = (async () => {
      const [cmd, pre] = this.command();
      const env = { ...process.env };
      if (this.o.home) env.DSH_HOME = this.o.home;
      log('starting dsh:', cmd, ...pre, '--profile sdk');
      const child = spawn(cmd, [...pre, '--profile', 'sdk'], { cwd: this.o.cwd, env, shell: process.platform === 'win32', stdio: ['pipe', 'pipe', 'pipe'] });
      this.child = child; this.resumed = new Set();
      let buf = '';
      child.stdout.on('data', (d) => {
        buf += d;
        let i;
        while ((i = buf.indexOf('\n')) >= 0) { const line = buf.slice(0, i); buf = buf.slice(i + 1); if (line.trim()) this.handle(line); }
      });
      child.stderr.on('data', (d) => { const s = String(d).trim(); if (s) log('dsh:', s.slice(0, 300)); });
      child.on('exit', (code) => { if (this.child === child) this.died(`dsh exited (${code})`); });
      child.on('error', (e) => { if (this.child === child) this.died(`could not start dsh: ${e.message}`); });
      await this.request('initialize', {
        cwd: this.o.cwd, provider: this.o.provider, model: this.settings.model,
        reasoningEffort: this.settings.effort, approvalRequests: true,
      });
    })().catch((e) => { this.ready = null; throw e; });
    return this.ready;
  }
  died(why) {
    log(why);
    for (const p of this.pending.values()) p.reject(new Error(why));
    this.pending.clear(); this.child = null; this.ready = null;
    this.onNotify({ method: 'runtime/died', params: { why } });
  }
  handle(line) {
    let m; try { m = JSON.parse(line); } catch { return; }
    if (m.id !== undefined && (m.result !== undefined || m.error) && !m.method) {
      const p = this.pending.get(m.id);
      if (p) { this.pending.delete(m.id); m.error ? p.reject(new Error(m.error.message || 'dsh error')) : p.resolve(m.result); }
    } else if (m.method && m.id !== undefined) {
      this.onRequest(m, (result) => this.write({ jsonrpc: '2.0', id: m.id, result }));
    } else if (m.method) {
      this.onNotify(m);
    }
  }
  write(o) { if (this.child && this.child.stdin.writable) this.child.stdin.write(JSON.stringify(o) + '\n'); }
  request(method, params) {
    return new Promise((resolve, reject) => {
      if (!this.child) return reject(new Error('dsh is not running'));
      const id = this.nextId++;
      this.pending.set(id, { resolve, reject });
      this.write({ jsonrpc: '2.0', id, method, params });
    });
  }
  kill() { const c = this.child; this.child = null; this.ready = null; if (c) { try { c.kill(); } catch { /* gone */ } } for (const p of this.pending.values()) p.reject(new Error('stopped')); this.pending.clear(); }
}

// ------------------------------------------------------------------ server
function main() {
  const o = parseArgs(process.argv.slice(2));
  if (o.help) { console.log(HELP); return; }
  o.cwd = path.resolve(o.cwd);
  if (!fs.existsSync(o.cwd)) throw new Error(`Folder not found: ${o.cwd}`);
  fs.mkdirSync(o.state, { recursive: true });
  const host = o.host || (o.lan ? pickAddress('lan') : o.tailscale ? pickAddress('tailscale') : '127.0.0.1');
  if (host === '0.0.0.0' || host === '::') throw new Error('Pick one address with --host, --lan or --tailscale instead of listening on everything.');

  const tokenFile = path.join(o.state, 'token');
  let token = !o.newToken && fs.existsSync(tokenFile) ? fs.readFileSync(tokenFile, 'utf8').trim() : '';
  if (!token) { token = crypto.randomBytes(24).toString('base64url'); fs.writeFileSync(tokenFile, token, { mode: 0o600 }); }
  const tokenBuf = Buffer.from(token);

  const store = new ChatStore(o.state, o.home, o.cwd);
  const subs = new Map();      // chatId -> Set<res>
  const running = new Set();   // chatIds with a turn in progress
  const approvals = new Map(); // requestId -> {chatId, reply}
  let allSubs = new Set();

  const send = (res, e) => { try { res.write(`id: ${e.seq || ''}\ndata: ${JSON.stringify(e)}\n\n`); } catch { /* client left */ } };
  const broadcast = (chatId, e) => { for (const r of subs.get(chatId) || []) send(r, e); };
  const emit = (chatId, e) => broadcast(chatId, store.append(chatId, e));
  const status = (chatId, s) => {
    s === 'running' ? running.add(chatId) : running.delete(chatId);
    broadcast(chatId, { type: 'status', status: s });
  };

  const rt = new Runtime(o, (m) => {
    const p = m.params || {};
    if (m.method === 'session.event' && p.sessionId) {
      for (const e of normalize(p.event)) emit(p.sessionId, e);
    } else if (m.method === 'session.status' && p.sessionId) {
      status(p.sessionId, p.status);
    } else if (m.method === 'runtime/died') {
      for (const id of [...running]) { emit(id, { type: 'turn_end', reason: 'error', message: p.why }); status(id, 'idle'); }
      for (const [rid, a] of approvals) { approvals.delete(rid); }
    }
  }, (m, reply) => {
    const p = m.params || {};
    if (m.method === 'approval/request') {
      const requestId = String(m.id);
      const ask = { type: 'approval', requestId, toolName: p.toolName, callId: p.callId, reason: p.reason };
      approvals.set(requestId, { chatId: p.sessionId, reply, ask });
      broadcast(p.sessionId, ask);
    } else if (m.method === 'user-question/ask') {
      reply({ cancelled: true }); // v1: dsh asking multiple-choice questions isn't supported on the phone yet
    } else {
      reply({});
    }
  });

  const json = (res, code, body) => { const s = JSON.stringify(body); res.writeHead(code, { 'content-type': 'application/json', 'cache-control': 'no-store' }); res.end(s); };
  const readBody = (req) => new Promise((resolve, reject) => {
    let n = 0; const chunks = [];
    req.on('data', (c) => { n += c.length; if (n > 25 * 1024 * 1024) { reject(new Error('too large')); req.destroy(); } else chunks.push(c); });
    req.on('end', () => { try { resolve(chunks.length ? JSON.parse(Buffer.concat(chunks).toString('utf8')) : {}); } catch { reject(new Error('bad json')); } });
  });
  const authorized = (req) => {
    const h = String(req.headers.authorization || '');
    const got = Buffer.from(h.startsWith('Bearer ') ? h.slice(7) : '');
    return got.length === tokenBuf.length && crypto.timingSafeEqual(got, tokenBuf);
  };

  const handler = async (req, res) => {
    const url = new URL(req.url, 'http://x');
    const parts = url.pathname.split('/').filter(Boolean); // v1, sessions, :id, action
    try {
      if (!authorized(req)) return json(res, 401, { error: 'unauthorized' });
      if (parts[0] !== 'v1') return json(res, 404, { error: 'not found' });

      if (req.method === 'GET' && parts[1] === 'info') {
        return json(res, 200, { name: 'opencrow-bridge', version: 1, cwd: o.cwd, model: rt.settings.model, effort: rt.settings.effort, host: os.hostname(), platform: process.platform });
      }
      if (parts[1] === 'settings') {
        if (req.method === 'GET') return json(res, 200, rt.settings);
        if (req.method === 'PUT') {
          const b = await readBody(req);
          if (running.size) return json(res, 409, { error: 'A chat is running. Stop it first.' });
          if (b.effort && !['off', 'low', 'high', 'max'].includes(b.effort)) return json(res, 400, { error: 'effort must be off, low, high or max' });
          if (b.model && !/^[A-Za-z0-9._:-]{1,80}$/.test(b.model)) return json(res, 400, { error: 'bad model' });
          rt.settings = { model: b.model || rt.settings.model, effort: b.effort || rt.settings.effort };
          rt.kill(); // takes effect on the next message
          return json(res, 200, rt.settings);
        }
      }
      if (parts[1] === 'sessions' && parts.length === 2) {
        if (req.method === 'GET') return json(res, 200, { sessions: store.list().map((s) => ({ ...s, running: running.has(s.id) })) });
        if (req.method === 'POST') {
          const id = crypto.randomUUID();
          store.load(id); store.persist(id, []);
          return json(res, 200, { id });
        }
      }
      if (parts[1] === 'sessions' && parts[2] && safeId(parts[2])) {
        const id = parts[2];
        const action = parts[3];
        if (req.method === 'GET' && action === 'events') {
          const after = Number(url.searchParams.get('after') || 0);
          res.writeHead(200, { 'content-type': 'text/event-stream', 'cache-control': 'no-store', connection: 'keep-alive', 'x-accel-buffering': 'no' });
          const c = store.load(id);
          for (const e of c.events) if (e.seq > after) send(res, e);
          send(res, { type: 'status', status: running.has(id) ? 'running' : 'idle' });
          for (const a of approvals.values()) if (a.chatId === id) send(res, a.ask); // a phone that reconnects sees what is still waiting
          if (!subs.has(id)) subs.set(id, new Set());
          subs.get(id).add(res);
          const beat = setInterval(() => { try { res.write(': ping\n\n'); } catch { /* closed */ } }, 15000);
          req.on('close', () => { clearInterval(beat); subs.get(id).delete(res); });
          return;
        }
        if (req.method === 'POST' && action === 'prompt') {
          const b = await readBody(req);
          const text = String(b.text || '').trim();
          const images = (Array.isArray(b.images) ? b.images : []).filter((i) => i && typeof i.data === 'string' && /^image\/(png|jpeg|webp|gif)$/.test(i.mimeType));
          if (!text && !images.length) return json(res, 400, { error: 'empty message' });
          if (running.has(id)) return json(res, 409, { error: 'This chat is already working.' });
          await rt.ensure();
          store.load(id);
          if (!rt.resumed.has(id)) {
            rt.resumed.add(id);
            const known = store.load(id).events.length > 0 || store.dshSessionFiles().some((s) => s.id === id);
            if (known) await rt.request('session/resume', { sessionId: id }).catch((e) => log('resume:', e.message));
          }
          const blocks = [];
          if (text) blocks.push({ type: 'text', text });
          for (const i of images) blocks.push({ type: 'image', data: i.data, mimeType: i.mimeType });
          const r = await rt.request('session/prompt', { sessionId: id, contentBlocks: blocks, timeZone: String(b.timeZone || 'UTC') });
          return json(res, 200, { messageId: r.messageId });
        }
        if (req.method === 'POST' && action === 'approval') {
          const b = await readBody(req);
          const a = approvals.get(String(b.requestId));
          if (!a || a.chatId !== id) return json(res, 404, { error: 'no such request' });
          const outcome = ['allowed-once', 'rejected', 'cancelled'].includes(b.outcome) ? b.outcome : 'rejected';
          approvals.delete(String(b.requestId));
          a.reply({ outcome });
          broadcast(id, { type: 'approval_done', requestId: String(b.requestId), outcome });
          return json(res, 200, { ok: true });
        }
        if (req.method === 'POST' && action === 'stop') {
          // dsh has no cancel call, so stopping restarts it. Other running chats stop too.
          const was = [...running];
          rt.kill();
          approvals.clear();
          for (const c of was) { emit(c, { type: 'turn_end', reason: 'stopped' }); status(c, 'idle'); }
          return json(res, 200, { stopped: was });
        }
      }
      return json(res, 404, { error: 'not found' });
    } catch (e) {
      if (!res.headersSent) json(res, 500, { error: String((e && e.message) || e) });
      else try { res.end(); } catch { /* closed */ }
    }
  };

  const server = o.tlsCert && o.tlsKey
    ? https.createServer({ cert: fs.readFileSync(o.tlsCert), key: fs.readFileSync(o.tlsKey) }, handler)
    : http.createServer(handler);
  server.keepAliveTimeout = 0;
  server.listen(o.port, host, () => {
    const scheme = o.tlsCert ? 'https' : 'http';
    const addr = `${scheme}://${host}:${server.address().port}`;
    console.log('\nOpenCrow bridge is running.\n');
    console.log(`  Project folder : ${o.cwd}`);
    console.log(`  Address        : ${addr}`);
    console.log(`  Token          : ${token}`);
    console.log(`  Pair link      : opencrow-remote://${host}:${server.address().port}/?token=${token}&tls=${o.tlsCert ? 1 : 0}\n`);
    console.log('In OpenCrow: Settings > Remote (DSH), enter the address and token.');
    if (!o.tlsCert && host !== '127.0.0.1') console.log('Note: this is plain HTTP. Use it on Wi-Fi you trust or over Tailscale, or add --tls-cert/--tls-key.');
    if (host === '127.0.0.1') console.log('Note: listening on this PC only. Add --lan (same Wi-Fi) or --tailscale to reach it from the phone.');
    console.log('');
  });
  const bye = () => { rt.kill(); server.close(); process.exit(0); };
  process.on('SIGINT', bye); process.on('SIGTERM', bye);
}

if (require.main === module) {
  try { main(); } catch (e) { console.error('Error:', e.message); process.exit(1); }
}
module.exports = { normalize, parseArgs };
