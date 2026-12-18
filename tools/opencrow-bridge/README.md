# OpenCrow bridge for DeepSeek Harness

Lets the OpenCrow phone app use [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) (`dsh`) running on your PC or a server.
You chat in OpenCrow; `dsh` does the work on the PC, in your project folder.

```
phone (OpenCrow)  --HTTP + token-->  this bridge  --JSON-RPC over stdio-->  dsh --profile sdk
```

`dsh` can't be reached over the network by itself, so the bridge starts it, adds a login token, and turns its internal events into a few
simple ones (`user`, `assistant`, `tool_result`, `turn_end`, `title`). If `dsh` changes, only this file needs fixing.

## Run it

You need Node 18+ and your DeepSeek key. `dsh` is fetched with `npx` if it isn't installed.

```
# macOS / Linux
DEEPSEEK_API_KEY=sk-... node opencrow-bridge.js --cwd ~/myproject --lan

# Windows (PowerShell)
$env:DEEPSEEK_API_KEY="sk-..."; node opencrow-bridge.js --cwd C:\work\myproject --lan
```

- `--lan` listens on the PC's Wi-Fi address (phone on the same network). `--tailscale` uses the Tailscale address (works from anywhere).
  Without either it only listens on the PC itself.
- It prints an **address**, a **token** and a **pair link**. In OpenCrow: Settings > Misc > Your PC (DeepSeek Harness), paste the pair link (or the address and token) and tap Connect. The PC then appears under Projects in the side menu.
- The token is saved in `~/.opencrow-bridge/token`, so pairing survives restarts. `--new-token` replaces it.

## Safety

Whoever has the token can make `dsh` run commands on this PC (inside dsh's own sandbox and approval rules, which OpenCrow shows you).
Plain HTTP is fine on Tailscale or Wi-Fi you trust. Otherwise pass `--tls-cert` and `--tls-key`. The bridge refuses to listen on every address.

## Limits (because of dsh)

- dsh sends each model step as one finished message, so text appears per step rather than word by word.
- dsh has no "cancel" call, so **Stop restarts dsh** (chats keep their history; other running chats stop too).
- One project folder per bridge. Run a second bridge on another `--port` for another project.
- Chats started in dsh itself are listed. Their history is imported when opened if your Node can read zstd (Node 22.15+); otherwise they open empty.
- dsh is a developer preview. Its protocol can change.

## API (all need `Authorization: Bearer <token>`)

| | |
|---|---|
| `GET /v1/info` | bridge, folder, model, thinking level |
| `GET/PUT /v1/settings` | `{model, effort}`, effort is `off`, `low`, `high` or `max` |
| `GET /v1/sessions`, `POST /v1/sessions` | list chats, start one |
| `GET /v1/sessions/:id/events?after=N` | server-sent events: replays everything after `seq` N, then live |
| `POST /v1/sessions/:id/prompt` | `{text, images:[{data (base64), mimeType}]}` |
| `POST /v1/sessions/:id/approval` | `{requestId, outcome: allowed-once \| rejected \| cancelled}` |
| `POST /v1/sessions/:id/stop` | stop by restarting dsh |

Test: `node --test test/bridge.test.js` (uses a mock dsh, needs nothing else).
