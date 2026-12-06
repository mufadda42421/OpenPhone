# Reverse engineering OpenCode Desktop → OpenPhone

Prepared 2026-12-06. Target: **OpenCode Desktop 2.4.5** (`%LOCALAPPDATA%\Programs\ai.opencode.desktop`),
Electron-packaged build of the MIT-licensed OpenCode project (https://opencode.ai, github.com/sst/opencode).

## Method

- Static analysis only; no dynamic instrumentation of the installed app was performed.
- REA (reverse-engineer-anything) CLI used as the analysis harness:
  - MCP registration for the `opencode` client was **not** configured (doctor reports `config_drift` in
    `C:\Users\Husain\.config\opencode\opencode.json`). Per policy, no config was modified without approval.
  - The documented CLI fallback was used instead:
    `npx -y rea-agents@6.7.0 analyze-javascript-application <app.asar> --integrity-policy record-and-continue --json`
- Direct structural inspection of the ASAR archive (`@electron/asar`), extracted package metadata,
  and targeted reads of the bundled main-process code.

## Target identity (observed)

| Field | Value |
|---|---|
| Package | `@opencode/desktop` 2.4.5, MIT, homepage https://opencode.ai |
| Main entry | `./out/main/index.js` (Electron main, ESM, hashed chunks) |
| ASAR SHA-256 | `82a6a68fbe6e334d804bbf5aaf95352ab2e34c3b4a8ab5c9b91f07b57cc2b63d` |
| Renderer | Vite/Rolldown bundle, SolidJS (file patterns, `out/renderer/`), assets incl. Shiki languages, KaTeX, theme fonts |
| Bundled CLI | `resources/opencode-cli.exe` (Bun-compiled, ~274 MB), `opencode-cli.version` = `2.4.5` |
| Updater | `app-update.yml`: generic provider → `https://opencode.ai/update/api/latest/desktop/opencode/` |

Evidence: `package.json` (inside ASAR), `app-update.yml`, `opencode-cli.version` (on disk),
REA evidence `ev_e4ee21748d4be0de1c8bc533daec7d595e1d66e44a0ecf94c2a668b619bc2b7b`
(record-and-continue analysis; full record retained at
`D:\opencode-mobile-evidence\opencode-asar-analysis.json`, ~757 MB — too large to inline here).

## Architecture (observed)

1. **Electron main** (`out/main/index.js` + `desktop-*.js`): single-instance window management,
   theme/IPC bridging, auto-update, window state persistence via `node:sqlite` (`DatabaseSync`),
   context isolation with contextBridge preload (`out/preload/index.cjs`) exposing `window.electron`
   (`windowID`, `bootstrap`, `storageSnapshot`, `plugins`, `getPathForFile`).
2. **The agent is NOT in the Electron shell.** The main process spawns the bundled CLI
   (`opencode-cli.exe`) as a background service: `opencode serve --service`
   (optionally with `--hostname 0.0.0.0 --port 3084` when "isolated"). It waits for the service
   and receives **listen URL + HTTP Basic-auth password** (`auth: { type: "basic", password }`).
3. **Renderer ↔ agent**: the SolidJS renderer talks to the local `opencode serve` HTTP API
   (SSE/HTTP) with Basic auth; the shell only brokers windowing, deep links (`/settings` deep-link
   handling observed), storage snapshots and updates. Main-process webRequest rules only rewrite
   `http://127.0.0.1/*` / `http://localhost/*` headers (adds Authorization for the local service).
4. **Updates**: electron-updater against a generic provider (see `app-update.yml`).
5. **Storage**: renderer `localStorage` (theme), main-process SQLite via `node:sqlite` for window
   snapshots; the agent's real state (sessions/messages) lives in the CLI's own store, not in Electron.

### Integrity note (observed, unresolved)

Four **unpacked** native binaries contradict the ASAR's declared integrity
(`conpty.node`, `conpty/OpenConsole.exe`, `conpty_console_list.node`, `ffi-rs.win32-x64-msvc.node`).
REA recorded these as `observed-untrusted`. Declared-vs-observed mismatch is consistent with
post-packaging signing/strip steps; it does **not** by itself prove tampering, and we did not execute
or further trust these binaries. Do not treat the installed tree as matching the ASAR manifest.

## What the port does and does not do

**Port (openphone)** is a **clean-room reimplementation in Kotlin/Jetpack Compose** of the *product*
(the agentic coding assistant), targeting Android:

- Native agent loop: LLM ↔ tools until done (max 30 iterations), streaming SSE responses.
- Tool set mirrors the desktop agent's public tool surface: `read_file`, `write_file`, `edit_file`,
  `list_dir`, `glob`, `grep`, `bash`, `todo_write` — scoped to the project directory.
- Permission gate for side-effecting tools (deny / allow once / always-allow per session).
- Sessions + messages persisted locally (SQLite), per-project workspaces.
- Providers: Anthropic Messages API and any OpenAI-compatible `/chat/completions` endpoint
  (OpenAI, OpenRouter, vLLM, Ollama…). API keys stored in encrypted prefs.

**Not ported / known gaps** (explicitly out of scope for v0.1):

- The OpenCode plugin system, MCP servers, LSP integration, custom providers file, `opencode.jsonc` config,
  share URLs, GitHub integration, `@`-mentions, and the web UI bundle itself.
- Subagents, `plan`/`build` agent modes, AGENTS.md ingestion, diff review UI, snapshots/undo.
- Windows/macOS-only behaviors (ConPTY, named pipes) obviously do not exist on Android.
- `/system/bin/sh` is toybox — far fewer utilities than desktop `bash`. No `git` unless the user
  installs one (e.g. via a proot/Termux environment). File watching/LSP-class features are absent.
- No background service: agent runs while the app process is alive.

## Legality & attribution

OpenCode is MIT-licensed open source. OpenPhone is an independent reimplementation that shares no
code with the distributed bundle; it reproduces the *product concept* and a compatible tool vocabulary.
Upstream attribution: https://github.com/sst/opencode.

## Verification status

- `:app:assembleDebug` — **builds successfully** (`app-debug.apk`, ~11 MB).
- `aapt2 dump badging` — package `ai.openphone.app`, minSdk 26, targetSdk 36, INTERNET permission, label OpenPhone. ✔
- Emulator smoke test — **blocked on this machine**: no x86_64 hypervisor (Windows Hypervisor Platform /
  HAXM) is installed and the check requires elevation; installing/enabling it means admin rights and a
  reboot, which was not done. No AVD was left behind (the system image and AVD were removed during disk cleanup; reinstall with `sdkmanager "system-images;android-36;google_apis;x86_64"  (SDK now lives at D:\Android\Sdk)`). A prebuilt APK is at
  `app/build/outputs/apk/debug/app-debug.apk` — sideload it onto any Android 8.0+ device to run.
- REA static analysis reached resource-exhaustion limits (`parent_result_budget_bytes` exhausted);
  semantic projection of most files was not expanded. Inventory- and parse-level facts were still
  recorded. Any claim above is limited to the observations listed here; nothing else is inferred.
