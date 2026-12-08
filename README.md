# OpenPhone

**OpenCode, in your pocket.** An open-source, on-device AI coding agent for Android — a native Kotlin
port of the [OpenCode](https://opencode.ai) desktop agentic workflow.

Chat with a coding agent that can read, write and edit files, run shell commands, search your code,
and keep a todo list — all inside a sandboxed project folder on your phone. Bring your own API key
(Anthropic or any OpenAI-compatible endpoint: OpenAI, OpenRouter, vLLM, Ollama…).

> Status: **v0.7.1** — early. Core agent loop works, ~35 providers, live model discovery,
> picker in the chat prompt box, and **Termux-style background execution**: runs continue after
> Home, screen-off or swiping the app from Recents, with an ongoing notification that deep-links
> back to the running session. Supports Android 8.0+ including Android 11/12. UI/theme ported
> from mobile-agent (MIT); see "Not yet supported" below.
> See [docs/REVERSE-ENGINEERING.md](docs/REVERSE-ENGINEERING.md) for how the desktop app was analyzed
> and what was and wasn't carried over.

## Features

- **On-device agent loop** — streaming (SSE) LLM ↔ tool-call loop, persisted per session.
- **Background execution (v0.7.0)** — agent jobs live in an application-level `AgentRunManager`,
  not `viewModelScope`, so leaving/recreating the UI does not cancel them. `AgentForegroundService`
  holds a partial wake lock and posts an ongoing, non-swipeable notification. Tap it to reopen the
  exact project/session with streaming text, todos, errors and pending approvals restored. Supports
  Android 11/12 (no notification runtime prompt needed there) through current Android; Android 13+
  asks for notification permission. Stopping still works via the chat's ■ button; Android force-stop
  necessarily kills the process and cannot be bypassed.
- **Tools** (project-scoped, cannot escape the project dir):
  `read_file`, `write_file`, `edit_file` (exact-string replace), `list_dir`, `glob`, `grep`,
  `bash` (`/system/bin/sh`), `todo_write` (live todo tray in the UI).
- **Permission gate** — writes/edits/shell require approval (once or always per session).
- **Sessions** — multiple named sessions per project, stored in local SQLite.
- **Projects** — one folder per project under app-private storage, with in-app file browser + viewer.
- **Providers** (v0.4.0, registry ported from [mobile-agent](https://github.com/TecnicalBot/mobile-agent),
  MIT) — Anthropic, OpenAI, Google Gemini, OpenRouter, xAI, local **Ollama** (chat via `{host}/v1`,
  discovery via `/api/tags`), plus 26 OpenAI-compatible endpoints: Baseten, Cerebras, DeepInfra,
  DeepSeek, Fireworks, Groq, OpenCode Zen, Together, Vercel AI Gateway, Mistral, NVIDIA NIM, Z.AI,
  Zhipu, Moonshot (Kimi), MiniMax, Ollama Cloud, LM Studio, Hugging Face, Nebius, SiliconFlow,
  Requesty, Kilo, Poe, Venice, 302.AI, Novita. Streaming `/chat/completions` for compatibles,
  Messages API for Anthropic, Generative Language API for Google. Keys are stored in encrypted
  shared preferences and only sent to the endpoint you configure. NVIDIA bare StarCoder ids are
  normalized to `bigcode/starcoder2-*` and routed through its legacy `/completions` API (v0.7.1).
- **Model picker in the chat prompt box (v0.6.0)** — the composer has a `🤖 provider ▸ model ▾`
  chip above the text field (top bar is clean). The sheet lists **only configured providers**
  (API key saved; keyless ones like Ollama/LM Studio always shown — add keys in ⚙ Settings).
  Model list = **two live sources fetched in parallel, each capped at 20 s**: the provider's own
  API (`GET /models`, Anthropic `/v1/models`, Gemini `/models`, Ollama `/api/tags`) **and** the
  [models.dev](https://models.dev/api.json) catalog (5-min cache, matched by provider id or base
  URL), which adds labels, context window, capability badges (🛠 tools / 🧠 reasoning / 🖼 vision /
  🎨 image-gen / free) and pricing. Whichever source succeeds is **authoritative**: if the saved
  model is blank/placeholder/not offered, a real model is auto-selected **and saved** — no manual
  model id entry needed. Hand-typed custom ids are respected. Search box, refresh button, labeled
  offline fallback only when both sources fail. Changes apply to the running session immediately.
- **UI/theme (v0.4.0, ported from mobile-agent)** — dark gray palette (`#141618` bg, `#212225` cards,
  `#2E3135` secondary, `#3A3F46` borders, 16/24/32 px radii, 800 px content column), greeting +
  starter-prompt empty state, white user bubble / bordered card assistant bubble, card composer with
  circular send button, secondary code blocks. OpenPhone keeps an orange accent on the model chip.
  mobile-agent's **tools were deliberately not ported** — OpenPhone keeps its own sandboxed tool set.
- **UI** — dark native Compose UI, markdown rendering, tool-call cards, session drawer.

## Build & run

Requirements: JDK 17, Android SDK at `D:\Android\Sdk` (platform android-36; `ANDROID_HOME`,
`ANDROID_SDK_ROOT` and `GRADLE_USER_HOME` user env vars already point there on the dev machine —
adjust `local.properties` / env if your layout differs).

```bash
./gradlew :app:assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk  (also copied to the project root as OpenPhone-<ver>-debug.apk)
```

Install on a device/emulator:

```bash
D:\Android\Sdk\platform-tools\adb install -r OpenPhone-0.7.1-debug.apk
```

On first launch:
1. Tap ⚙ → pick a provider → paste API key (not needed for Ollama) → Save.
2. Create a project, then start a session. Use the `🤖 provider ▸ model ▾` chip inside the chat
   prompt box to switch provider/model mid-session (models load live from the API automatically).

### Notes on the Android shell

`/system/bin/sh` is Android's toybox shell: `ls`, `cat`, `grep`, `sed` etc. exist, but GNU extensions,
`git`, `node`, `python` etc. do **not** unless you install them (e.g. via a proot/Termux setup).
Project files live in the app-private directory (`/sdcard/Android/data/ai.openphone.app/files/projects/…`),
so adopting existing codebases means copying them there.

## Architecture

```
app/src/main/java/ai/openphone/app/
  MainActivity.kt          NavHost (projects → project/{id} → settings)
  data/                    SQLite (projects/sessions/messages), encrypted prefs, models
  llm/                     LlmClient interface, AnthropicClient, OpenAiClient (SSE streaming)
  agent/                   AgentEngine (loop), AgentRunManager (app-scoped jobs),
                           AgentForegroundService (wake lock + ongoing notification),
                           ToolExecutor (sandboxed tools), SystemPrompt
  ui/                      Compose screens: projects, chat, settings, markdown renderer
```

## Not yet supported

- Upstream OpenCode config (`opencode.jsonc`), plugins, MCP servers, subagents, LSP, plan/build modes,
  diff review, snapshots/undo, share links, @-mentions.
- Background execution when the app is closed.
- Release signing (debug builds only).

## License & attribution

OpenCode is MIT © SST and contributors. OpenPhone is an independent reimplementation that shares no
code with the distributed desktop bundle; it reproduces the *product* design. Reverse-engineering
notes live in `docs/`. This project is provided as-is, no warranty.
