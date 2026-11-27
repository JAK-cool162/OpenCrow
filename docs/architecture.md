# Architecture

```
OpenCrow/
├── app/              Android app (Kotlin + Jetpack Compose): screens, settings, key storage
├── core/
│   ├── agent/        Agent loop, DeepSeek client, tools, conversation store. Plain Kotlin/JVM.
│   └── cost/         Usage, PriceTable, CostLedger, BudgetGuard. Plain Kotlin/JVM.
├── .github/workflows Builds and tests the APK on every push
└── docs/
```

## Agent

`core/agent` is OpenCrow's own agent. It borrows DeepSeek Harness's caching rules
(see [cost-and-caching.md](cost-and-caching.md)) but no code, so it runs natively
on Android: no Linux userspace, no Node.js.

- `Agent`: send history → stream reply → run tool calls → append results → repeat
  (max 50 steps per message). The budget is checked before every request.
- `DeepSeekClient`: OpenAI-compatible `/chat/completions` with SSE streaming over
  `HttpURLConnection`. Reads `prompt_cache_hit_tokens` / `prompt_cache_miss_tokens`.
- `Workspace`: `read_file`, `write_file`, `edit_file`, `list_dir`, `search`,
  `run_shell`. Every path is confined to the project folder. Output is capped at 20k chars.
- `ConversationStore`: append-only `conversation.jsonl` + `session-id` per project.

## App

- Projects live in the app's external files folder
  (`Android/data/dev.opencrow.app/files/projects/<name>`); conversations live in
  private storage.
- The API key is encrypted with an Android Keystore AES-GCM key.
- File reads never ask. Writes and edits inside the project run without asking by default;
  writes outside the project always ask; shell commands ask unless turned off.
- With all-files access and the storage setting on, the agent can also reach `/storage`
  (phone storage and USB drives).
- `AgentService` is a foreground service that runs while the agent works, so Android
  doesn't cut the connection in the background. Dropped requests are retried with the
  identical body, so the retry still hits the cache.
- Updates: CI publishes each build as a GitHub Release tagged `build-<versionCode>`.
  `Updater` checks the latest release and installs it with `PackageInstaller`. All builds
  are signed with the same key (`app/debug.keystore`), so updates keep app data.

## Why the core is plain Kotlin

Everything that decides cost can be tested on any JDK 17+ machine with
`./gradlew test`. `settings.gradle.kts` only includes `:app` when an Android SDK
is present.

## Not built yet

- Compaction for very long chats.
- git, Python or Node inside projects (the Android shell only has toybox tools).
