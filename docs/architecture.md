# Architecture

```
OpenCrow/
├── app/              Android shell (Kotlin + Jetpack Compose). UI only.
├── core/
│   ├── cost/         Usage, PriceTable, CostLedger, BudgetGuard. Plain Kotlin/JVM.
│   └── runtime/      dsh SDK protocol, session reuse, prompt policy. Plain Kotlin/JVM.
├── runtime/
│   └── dsh.version   Pinned DeepSeek Harness (npm @deepseek-ai/dsh) version.
└── docs/
```

## Base: DeepSeek Harness

OpenCrow uses [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)
(`dsh`, MIT) as its agent engine. It isn't forked or copied: the app runs a pinned
`dsh` release in `--profile sdk` mode and talks to it with JSON-RPC over stdio.
That keeps upstream improvements easy to adopt, while the Android side is our own
work.

OpenCrow's own parts:

- **Session lifecycle** that keeps DeepSeek's prompt cache warm (see
  [cost-and-caching.md](cost-and-caching.md)).
- **Spend control**: cost ledger, hard budget stop, cache-health alarm.
- **Android app**: UI, project storage, runtime install.

## Why the core is plain Kotlin

`core/*` has no Android dependencies, so the logic that decides cost (session
reuse, prompt checks, budget) can be tested on any JDK 17+ machine with
`./gradlew test`, without an emulator or Android SDK. `settings.gradle.kts` only
includes `:app` when an Android SDK is configured.

## Not built yet

- Linux userspace on the device for running `dsh` (Node.js runtime + install).
- Process transport: a `LineTransport` over the `dsh` process's stdin/stdout,
  and parsing `session.event` / `session.status` notifications, including
  provider usage, into `CostLedger`.
- Persistent `SessionStore` (e.g. DataStore) and API key storage (Android Keystore).
- Agent chat UI, cost display, budget settings.
