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

Every push builds a debug APK on GitHub Actions. Open the repository's **Actions** tab,
pick the latest **Build APK** run, download `opencrow-debug-apk`, unzip it and install
`app-debug.apk` (allow "install unknown apps" for your browser or file manager).

First launch: paste your DeepSeek API key and tap **Start**. That's it. The model
(`deepseek-flash` by default), DeepSeek's prices and a $1 spending limit are built in;
you can change the model and limit in Settings.

## Status

Early version. Works: chat, streaming, file and shell tools, approvals, cost and cache display,
spending limit. Not yet: background runs, compaction for very long chats.

## License

Apache 2.0, see [LICENSE](LICENSE). Third-party notices: [NOTICE](NOTICE).
