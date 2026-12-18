// A tiny stand-in for `dsh --profile sdk`: just enough JSON-RPC to test the bridge.
const rl = require('readline').createInterface({ input: process.stdin });
const out = (o) => process.stdout.write(JSON.stringify(o) + '\n');
const ev = (sessionId, type, data, seq) => out({ jsonrpc: '2.0', method: 'session.event', params: { sessionId, event: { type, seq, time: Date.now(), data } } });
const waiting = new Map();
rl.on('line', async (line) => {
  const m = JSON.parse(line);
  if (m.method === undefined) { const w = waiting.get(m.id); if (w) { waiting.delete(m.id); w(m.result); } return; }
  if (m.method === 'initialize') return out({ jsonrpc: '2.0', id: m.id, result: { serverInfo: { name: 'mock', version: '0' } } });
  if (m.method === 'session/resume') return out({ jsonrpc: '2.0', id: m.id, result: {} });
  if (m.method !== 'session/prompt') return out({ jsonrpc: '2.0', id: m.id, result: {} });
  const sid = m.params.sessionId; const text = m.params.contentBlocks[0].text;
  out({ jsonrpc: '2.0', id: m.id, result: { messageId: 'm1' } });
  out({ jsonrpc: '2.0', method: 'session.status', params: { sessionId: sid, status: 'running' } });
  ev(sid, 'user/message', { content: [{ type: 'text', text }], source: { kind: 'user' }, id: 'm1' }, 1);
  ev(sid, 'user/message', { content: [{ type: 'text', text: '<system-reminder>hidden</system-reminder>' }], source: { kind: 'time-context' } }, 2);
  let ok = 'yes';
  if (text === 'ask') {
    out({ jsonrpc: '2.0', id: 'req_1', method: 'approval/request', params: { sessionId: sid, toolName: 'bash', callId: 'c1', reason: 'needs more access' } });
    ok = (await new Promise((r) => waiting.set('req_1', r))).outcome;
  }
  if (text === 'hang') return; // never finishes: used to test stop
  ev(sid, 'assistant/message', { step: 1, message: { content: [{ type: 'reasoning', text: 'hmm' }, { type: 'text', text: 'answer:' + ok }] }, usage: { inputTokens: 5, outputTokens: 2, cacheReadTokens: 1 } }, 3);
  ev(sid, 'turn/end', { reason: { kind: 'completed' } }, 4);
  out({ jsonrpc: '2.0', method: 'session.status', params: { sessionId: sid, status: 'idle' } });
});
