# OpenCrow
A coding agent harness for Android devices, built on
[DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) and designed
around one constraint: **keep the prompt cache warm and API costs low.**

## Why

Existing Android harnesses start a new agent session for every message and paste
the chat history back into the prompt, so nearly every token is billed at the
cache-miss price. OpenCrow keeps one long-lived session per project, resumes it
after restarts, and refuses to send once your budget is reached.
Details: [docs/cost-and-caching.md](docs/cost-and-caching.md).

## Layout

| Path | What |
| --- | --- |
| `app/` | Android app (Kotlin, Jetpack Compose) |
| `core/cost/` | Token ledger, budget limit, cache-health check |
| `core/runtime/` | DeepSeek Harness SDK protocol and session reuse |
| `runtime/dsh.version` | Pinned DeepSeek Harness version |
| `docs/` | [Architecture](docs/architecture.md), [cost and caching](docs/cost-and-caching.md) |

## Build

Requires JDK 17+.

```sh
./gradlew test               # core logic, no Android SDK needed
./gradlew :app:assembleDebug # needs an Android SDK (ANDROID_HOME or local.properties)
```

## Status

Early scaffold. The core session and cost logic is in place and tested; the on-device
runtime and UI are not built yet.

## License

Apache 2.0, see [LICENSE](LICENSE). Third-party notices: [NOTICE](NOTICE).
