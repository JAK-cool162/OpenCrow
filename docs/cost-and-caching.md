# Cost and caching

OpenCrow's main goal is to spend about what DeepSeek Harness spends on a desktop,
not 10–14× more.

## What went wrong in Mobile-Harness

Mobile-Harness (`techjarves/Mobile-Harness`) runs `dsh` inside PRoot, but its
`DshRuntimeBridge` breaks DeepSeek's prompt cache on every message:

1. **A new session for every message.** `startSession()` does
   `UUID.randomUUID()` for each user message. In the DSH SDK protocol, `session/prompt`
   with an unknown `sessionId` *lazily creates a new session*, so each message
   starts with no cached context.
2. **A new `dsh` process for every message.** The process is started, sent
   `initialize` and one `session/prompt`, then shut down.
3. **History pasted into the prompt.** `buildContextPrompt()` puts up to
   160,000 characters of prior chat into a `<conversation_history>` block inside
   the *user message*. That text is new to the cache each time, and the
   sliding window shifts each turn, so even the earlier part of the prompt rarely matches.
4. **Lost tool context.** The pasted history is plain `User:` / `Assistant:` text.
   File reads and command output are gone, so the agent re-reads files and
   reruns commands, which costs more tokens.

As a result, almost all input tokens on every turn are billed at the cache-miss
price, and there are more of them each turn.

## What OpenCrow does instead

| Rule | Where it is enforced |
| --- | --- |
| One long-lived `dsh` process per project; `initialize` once | `DshSession` |
| One stable session id per project, kept across messages and app restarts | `SessionRegistry` + `SessionStore` |
| After a process restart, `session/resume` the saved session | `DshSession.onProcessRestarted()` |
| A prompt is only the user's new message; pasted history is rejected | `PromptPolicy` |
| Fixed time zone, so the request envelope doesn't change between turns | `DshSession.Config.timeZone` |
| A new session starts only when the user picks "New chat" | `SessionRegistry.startFresh()` |

## Seeing it, and stopping it

- `CostLedger` records cache-hit, cache-miss and output tokens separately for
  every request, plus what the same tokens would have cost without caching.
- `BudgetGuard` is checked before each request:
  - `Warn` at 80% of the user's spending limit (configurable),
  - `Stop` at the limit (the prompt is not sent),
  - `CacheBroken` when a session's later turns have a cache hit rate below 50%,
    which is the Mobile-Harness failure pattern, flagged early instead of found on the bill.

Prices are **not hardcoded**. The user enters them from DeepSeek's current
price page (`PriceTable`), because they change.
