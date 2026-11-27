# Cost and caching

OpenCrow's main goal is to cost about what DeepSeek Harness costs, not 10–14× more.

## How DeepSeek's prompt cache bills

DeepSeek bills input tokens at two prices. When the start of a request matches
text it saw recently, that matching part is a **cache hit** and costs a small
fraction of the normal price. Everything from the first changed byte onward is a
**cache miss** at the full price. An agent is cheap only if every request is
*the previous request plus new text at the end*.

## Why DeepSeek Harness is cheap

From its source (`deepseek-ai/deepseek-harness`):

1. **Append-only history.** Earlier messages are never rewritten. Every package
   README must declare its "KV Cache effect": does it only add, or does it rewrite?
2. **Fixed system prompt.** Instruction, skill or project-file changes are added
   as new messages later in the history ("in-history system updates"). The top
   prompt never changes.
3. **Changing details go at the end.** The clock and elapsed time are added as
   small messages per step, never written into the system prompt.
4. **One durable session.** It's saved to disk, and a restart rebuilds the exact same bytes.
5. **Session id header** `x-deepseek-harness-session-id` on every request.
6. **Compaction that reuses the cache.** The summary request resends the
   identical prefix plus one instruction. Old tool output and images are trimmed
   in large, infrequent steps, not a little every turn.
7. **One model per session.** A different model means a different, empty cache.

## Why Mobile-Harness is expensive

It runs the same DSH with the same DeepSeek adapter, but around it
(`DshRuntimeBridge.kt`):

- It creates a **new random session id and a new `dsh` process for every
  message**, so nothing is cached (breaks rules 4 and 5).
- It **pastes up to 160,000 characters of old chat into each new message**,
  which breaks rule 1. That text is new to the cache every time, and the sliding
  window shifts its start each turn.
- **Tool output is lost** between turns, so the agent re-reads files and reruns
  commands.

## What OpenCrow does

OpenCrow has its own Kotlin agent (`core/agent`) that follows the same rules:

| Rule | Code |
| --- | --- |
| History is an append-only JSONL file per project | `ConversationStore` |
| System prompt written once, first, never changed; no dates in it | `Agent.defaultSystemPrompt` |
| Tool list is one constant literal | `Workspace.DEFINITIONS` |
| Request JSON built by hand in fixed field order | `RequestBody` |
| Every assistant message is sent back exactly as generated, `reasoning_content` included (DeepSeek concatenates past reasoning when tools are present and caches up to the end of the model's output) | `RequestBody.wireMessage` |
| Stable session id per project, sent as a header | `ConversationStore.sessionId`, `DeepSeekClient` |
| An interrupted tool round is fixed by *appending* results | `Agent.repairInterruptedToolRound` |
| A new session only on "New chat" | `ConversationStore.reset` |

`AgentTest.everyRequestIsAPrefixExtensionOfTheLast` and `prefixSurvivesAppRestart`
check that each request contains the previous one unchanged at its start.

## Seeing it, and stopping it

- `CostLedger` stores cache-hit, cache-miss and output tokens for every request,
  plus what they would have cost without the cache.
- `BudgetGuard` is checked before every request: `Warn` at 80% of the limit,
  `Stop` at the limit (nothing is sent), and `CacheBroken` when later turns of a
  chat have a cache hit rate below 50%.
- Prices are built in (`DeepSeekPricing`), copied from
  https://api-docs.deepseek.com/quick_start/pricing on 2026-11-27, including the
  half-price off-peak hours. Each request is priced for its own model and time.
  Unknown models and Chinese public holidays are charged at the higher price, so
  the counter may overestimate but never underestimates. Update the table if DeepSeek changes prices.

## Where the money goes

DeepSeek Flash peak prices per million tokens: cached input $0.006, uncached input $0.30,
output $1.20 (thinking counts as output). Off-peak is half. With the cache working
(90%+ hit rate), output dominates: writing a whole file or long thinking costs far more
than re-reading a long history. Levers: thinking level (High / Low / Off), off-peak hours,
and edits instead of rewrites.

DSH's trimming and summarising only start near 80% of the context window (~800K tokens on
a 1M-token model), so they don't affect the cost of normal chats.

## Tools that save output

New chats get DeepSeek Harness's tool set, with the same names, parameters and result
formats (`read`, `write`, `edit`, `apply_patch`, `glob`, `grep`, `bash`, `web_fetch`,
`read_image`) and the same one-line guidance per tool. `apply_patch` changes several files
and separated places in one call, sending only the changed lines plus context; `grep` and
`glob` replace exploratory shell commands. Older chats keep the tools they started with
so their cache stays warm.

## Very long chats

`Compaction` follows DeepSeek Harness: at ~800K tokens (80% of the 1M window), or after a
"too long" error, oversized old tool results are trimmed (head 4,096 + tail 1,024 chars).
If that isn't enough, the older part is summarised by a request that replays the history
exactly and adds one instruction, so almost all of it is a cache hit. The newest ~160K
tokens stay word for word, starting at a user message. The full history is archived in the
chat folder; the chat shows an expandable "Earlier conversation summarized" row.
