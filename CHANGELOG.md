# ✧ GHOST — Changelog & Release Notes

## v4.40 — *The Offline Engine & Static Cartridge Update*

> **Highlights:** 1-tap ungated **Gecko-110M** embedding sidecar, on-device **PDF + Local Wiki RAG**, **Echo Mode** zero-LLM reflex layer, **universal smartwatch direct reply**, **always-instant `<10 ms` app launching**, **YouTube Music / YouTube / Spotify / Sensor Lab** skills, zero-key **Google News RSS**, tightened **AI Phonebook**, unified corner HUD, and SHA-256 tamper-sealed `identity.md`.

### 🦎 Neural Embedding Sidecar & Hybrid Memory Recall
- **Gecko-110M (Apache 2.0, ungated, 109 MB):** 1-tap download & live hot-mount in **Α·Ω · Inference Engine** (~11 ms init, ~126 MB RSS on CPU XNNPACK, 768-dim embeddings, zero Hugging Face login required — F-Droid & Tester Rail ready).
- **Zero-MB Fallback & Power-User Auto-Mount:** Runs on deterministic 0 MB `Hash-256` out of the box and auto-mounts `EmbeddingGemma-300M` if manually staged in `models/embeddings/`.
- **Hybrid FTS5 + Cosine Recall (Room DB v8):** `MemoryEmbedding` table scoped by `modelTag` blends keyword search with semantic vector similarity so paraphrases still pull the right memories.
- **Prompt Self-Awareness:** `ContextManager.buildHardwareBundle` dynamically surfaces the active sidecar and actually installed/configured AI peers in Gemma's hardware manifest.

### 📚 On-Device PDF Reader & Local Wiki / Static Cartridges
- **PDF & Long File Support (`pdfbox-android`, Apache 2.0):** Upgraded `read_file_text(filePath, startOffset)` to read PDFs page-by-page (3 pages/window) and long text/markdown/code files line-by-line (100 lines/window) instead of truncating at line 100.
- **Needle-in-a-Haystack Document RAG (`search_document`):** Chunks long PDFs/files with overlap, LRU-caches Gecko-110M vectors by `(path, lastModified, size, modelTag)`, and returns only the top matching passages with `[file.pdf p.X]` / `[file.md L10-L30]` citations without overflowing Gemma 4's context window.
- **Local Offline Wiki & Static Cartridges (`Documents/GHOST/wiki/` + `search_wiki`):** Drop `.md`, `.txt`, `.pdf`, or reference files into `Documents/GHOST/wiki/` for clean separation between read-only reference material and mutable Room memory.

### ⚡ Echo Mode, Instant App Launch & Daily-Driver Tools
- **Echo Mode (`< 5.5 GB` Tier & Zero-LLM Reflex Layer):** Sub-millisecond offline mode (`EchoSpineEngine`) combining `IntentBagger` reflexes, offline QR generation, Gecko/Hash semantic intent routing, and state-aware replies with zero LLM RAM usage.
- **Always-Instant `<10 ms` App Launching:** Replaced the stubbed empty app list in `IntentBagger` with a 60s cached `PackageManager` lookup so bare `open <app>` commands launch instantaneously without waiting on the LLM.
- **Daily-Driver & Search Tools:** Added fail-loudly `dial`, `draft_sms`, `clipboard`, and `calculate` (zero-dep math evaluator), direct `@Tool` access for `search_files` (MediaStore + storage), and zero-key **Google News RSS** headlines for news queries (falling back to DuckDuckGo Lite).
- **Tightened AI Phonebook:** Clearly splits headless **✦ Gemini** API briefings (opt-in key) from clipboard + app handoffs for actually installed peer AI apps, with a `✦ Gemini`-first `@` autocomplete bar.

### 🎵 Plug-and-Play Skills Pack (`Documents/GHOST/skills/`)
- **Safe `play_media(query, service)` Tool:** Fires Android `MEDIA_PLAY_FROM_SEARCH` directly to YouTube Music, YouTube, or Spotify (with deep-link fallback and honest not-installed checks), backed by ellipsis-safe `IntentBagger` hints and app-launch negation guards (`"I don't use Spotify"`).
- **Auto-Seeded Skills:** `youtube-music`, `youtube`, `spotify`, `local-wiki`, and **`sensor-lab`** (live HTML5 Canvas spirit level, pitch/roll, compass heading, peak G-force, and 3-axis accelerometer oscilloscope).

### 🎛️ Smartwatch Replies, Unified HUD & Settings Polish
- **Universal Smartwatch Direct Reply:** Added Android `RemoteInput` + `WearableExtender` reply actions to both response notifications and the persistent GHOST notification — works natively on Garmin, Wear OS, Pebble, and Fitbit watches with no companion app.
- **Multi-Step ReAct Chat Bubbles & Persistent Cards:** Intermediate tool steps flush cleanly and persist to Room DB; QR and skill WebView cards survive minimize/resume (Room DB v7).
- **Inline Notification QR Cards:** Notification shade renders `data:image/` QR payloads with quiet-zone padding via `BigPictureStyle`.
- **Unified Corner HUD & GPP Voice Cues:** Replaced legacy Android toasts across 15 files with `GhostHudDispatcher` (with TalkBack announcements), renamed voice alerts to **GPP Voice Cues**, and added debounced `👋` unlock and `👁️` screen-capture cues.
- **Solved Alignment:** Removed the legacy `15dp` upward vertical offset from `OverlayManager` and all 4 live wallpapers in `AvatarWallpaperService` so the input pill and wallpapers lock dead-on true physical screen center.

### 🛡️ Security, Robustness & Stability
- **Critical RAM-Valve & Pipeline Fixes:** Fixed `TRIM_MEMORY_UI_HIDDEN` unloading Gemma 4 on every app switch, fixed the double tool-continuation pass on `search`/`consult_peer`, tuned the 4-bit Gemma 4 sampler to `0.65 / 0.90 / 45`, and hardened output sanitization.
- **SHA-256 Tamper-Sealed `identity.md`:** Portable `Documents/GHOST/identity.md` hash-chained into Room `agent_state` with private `.bak` rollback and startup integrity verification.
- **Empirical Per-Turn Joule Telemetry:** Logs per-turn `mWh`, `Wh`, and `Joules` (via `BATTERY_PROPERTY_CHARGE_COUNTER` × voltage) to `Documents/GHOST/energy_log.jsonl`.
- **Scoped Storage Resilience & Thermal/Battery Calibration:** Automatic app-scoped fallback for `memory_log.txt` on Android 11+ ownership mismatches, `Worried` state calibrated to `≤ 20%` enter / `25%` exit hysteresis, and notification heat indicator gated at `≥ 54°C` (sysfs critical threshold remains `65°C`).
- **Trust-Boundary Hardening:** Strict `IntentHandler` action/scheme allowlist, SSRF loopback/LAN blocking on `fetch_webpage`, canonical-path sandboxing in `FileToolSet`, expanded `ToolPolicy` risk checks, `[Context]` & peer-reply untrusted-data guards, and debug-only `Timber.DebugTree()`.
