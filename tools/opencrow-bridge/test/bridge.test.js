'use strict';
const { test, before, after } = require('node:test');
const assert = require('node:assert');
const { spawn } = require('child_process');
const fs = require('fs'), os = require('os'), path = require('path');
const { normalize } = require('../opencrow-bridge.js');

let proc, base, token, state;
const api = (p, o = {}) => fetch(base + p, { ...o, headers: { authorization: 'Bearer ' + token, ...(o.headers || {}) } });
const post = (p, body) => api(p, { method: 'POST', body: JSON.stringify(body || {}) }).then((r) => r.json());

/** Collects events of one chat until `until(events)` is true. */
async function collect(id, until, after = 0, onEvent = () => {}) {
  const ctrl = new AbortController();
  const res = await api(`/v1/sessions/${id}/events?after=${after}`, { signal: ctrl.signal });
  const events = []; let buf = '';
  const dec = new TextDecoder();
  const timer = setTimeout(() => ctrl.abort(), 8000);
  try {
    for await (const chunk of res.body) {
      buf += dec.decode(chunk);
      let i;
      while ((i = buf.indexOf('\n\n')) >= 0) {
        const block = buf.slice(0, i); buf = buf.slice(i + 2);
        const d = block.split('\n').find((l) => l.startsWith('data: '));
        if (d) { const e = JSON.parse(d.slice(6)); events.push(e); onEvent(e); }
      }
      if (until(events)) break;
    }
  } catch { /* aborted */ }
  clearTimeout(timer); ctrl.abort();
  return events;
}

before(async () => {
  state = fs.mkdtempSync(path.join(os.tmpdir(), 'bridge-'));
  proc = spawn(process.execPath, [path.join(__dirname, '../opencrow-bridge.js'), '--cwd', state, '--state', state, '--port', '0',
    '--dsh', `"${process.execPath}" "${path.join(__dirname, 'mock-dsh.js')}"`]);
  let out = '';
  await new Promise((resolve, reject) => {
    proc.stdout.on('data', (d) => { out += d; if (out.includes('Pair link')) resolve(); });
    proc.on('exit', () => reject(new Error('bridge exited: ' + out)));
    setTimeout(() => reject(new Error('bridge did not start: ' + out)), 8000);
  });
  base = out.match(/Address\s*:\s*(\S+)/)[1];
  token = out.match(/Token\s*:\s*(\S+)/)[1];
});
after(() => proc && proc.kill());

test('requires the token', async () => {
  assert.strictEqual((await fetch(base + '/v1/info')).status, 401);
  assert.strictEqual((await fetch(base + '/v1/info', { headers: { authorization: 'Bearer wrong' } })).status, 401);
  assert.strictEqual((await api('/v1/info')).status, 200);
});

test('a message produces user, assistant and turn_end events (hidden reminders dropped)', async () => {
  const { id } = await post('/v1/sessions');
  const got = collect(id, (e) => e.some((x) => x.type === 'turn_end'));
  assert.ok((await post(`/v1/sessions/${id}/prompt`, { text: 'hello' })).messageId);
  const events = await got;
  const types = events.filter((e) => e.type !== 'status').map((e) => e.type);
  assert.deepStrictEqual(types, ['user', 'assistant', 'turn_end']);
  const a = events.find((e) => e.type === 'assistant');
  assert.strictEqual(a.text, 'answer:yes'); assert.strictEqual(a.reasoning, 'hmm');
  assert.deepStrictEqual(a.usage, { input: 5, output: 2, cached: 1 });
  // Replay after a seq number returns only the newer events.
  const replay = await collect(id, (e) => e.some((x) => x.type === 'status'), 1);
  assert.deepStrictEqual(replay.filter((e) => e.seq).map((e) => e.type), ['assistant', 'turn_end']);
});

test('approval round trip (also after reconnecting)', async () => {
  const { id } = await post('/v1/sessions');
  await post(`/v1/sessions/${id}/prompt`, { text: 'ask' });
  await new Promise((r) => setTimeout(r, 400));
  // Connect only now, as a phone coming back would: the waiting request is shown in full.
  let answered = false;
  const events = await collect(id, (e) => e.some((x) => x.type === 'turn_end'), 0, async (e) => {
    if (e.type === 'approval' && !answered) {
      answered = true;
      assert.strictEqual(e.toolName, 'bash'); assert.strictEqual(e.reason, 'needs more access');
      assert.strictEqual((await post(`/v1/sessions/${id}/approval`, { requestId: e.requestId, outcome: 'rejected' })).ok, true);
    }
  });
  assert.strictEqual(events.find((e) => e.type === 'assistant').text, 'answer:rejected');
});

test('a busy chat refuses a second message, and stop ends the turn', async () => {
  const { id } = await post('/v1/sessions');
  await post(`/v1/sessions/${id}/prompt`, { text: 'hang' });
  await new Promise((r) => setTimeout(r, 300));
  assert.strictEqual((await api(`/v1/sessions/${id}/prompt`, { method: 'POST', body: '{"text":"again"}' })).status, 409);
  const got = collect(id, (e) => e.some((x) => x.type === 'turn_end'));
  await post(`/v1/sessions/${id}/stop`);
  assert.strictEqual((await got).find((e) => e.type === 'turn_end').reason, 'stopped');
});

test('settings are validated; odd chat ids are refused', async () => {
  assert.strictEqual((await api('/v1/settings', { method: 'PUT', body: '{"effort":"bogus"}' })).status, 400);
  assert.strictEqual((await api('/v1/settings', { method: 'PUT', body: '{"effort":"max"}' })).status, 200);
  assert.strictEqual((await api('/v1/sessions/a%20b/events')).status, 404);
});

test('normalize ignores events the phone does not need', () => {
  assert.deepStrictEqual(normalize({ type: 'step/start', data: {} }), []);
  assert.deepStrictEqual(normalize({ type: 'tool/result', data: { message: { toolCallId: 'x', content: [{ type: 'text', text: 'ok' }], isError: false } } }),
    [{ type: 'tool_result', callId: 'x', text: 'ok', isError: false }]);
});
