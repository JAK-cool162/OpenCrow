# OpenCrow
A coding agent for Android phones, using DeepSeek. It follows the caching rules of
[DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) and is built
around one goal: **keep the prompt cache warm and API costs low.**

## Why

Existing Android harnesses start a new agent session for every message and paste
the chat history back into the prompt, so nearly every token is billed at the
cache-miss price. OpenCrow only ever adds to a project's history, keeps the
system prompt and tools fixed, and refuses to send once your budget is reached.
Details: [docs/cost-and-caching.md](docs/cost-and-caching.md).

## Layout

| Path | What |
| --- | --- |
| `app/` | Android app (Kotlin, Jetpack Compose) |
| `core/agent/` | Agent loop, DeepSeek client, file and shell tools |
| `core/cost/` | Token ledger, budget limit, cache-health check |
| `docs/` | [Architecture](docs/architecture.md), [cost and caching](docs/cost-and-caching.md) |

## Build

Requires JDK 17+.

```sh
./gradlew test               # core logic, no Android SDK needed
./gradlew :app:assembleDebug # needs an Android SDK (ANDROID_HOME or local.properties)
```

## Install

Download the latest `OpenCrow-*.apk` from the repository's **Releases** page and open it
on your phone. After that the app updates itself: Settings → Updates, or the banner in the
project drawer. Updates keep your API key, projects and chats.

First launch: paste your DeepSeek API key and tap **Start**. The other setup items are optional:
- **Files and USB drives**: all-files access, so the agent can read phone storage and flash drives
  (turn on "Let the agent use phone storage" in Settings).
- **Notifications**: progress and "done" while the app is in the background.
- **Install updates**: lets OpenCrow update itself.
- **Run in background**: stops the phone from cutting the connection mid-task.

## Status

Early version. Works: chat with streaming and Markdown, file and shell tools, approvals,
phone storage and USB access, background runs, automatic retry on dropped connections,
cost and cache display, spending limit, in-app updates. Not yet: compaction for very long chats.

## License

Apache 2.0, see [LICENSE](LICENSE). Third-party notices: [NOTICE](NOTICE).
