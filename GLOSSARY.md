# ✧ GHOST Glossary & Multi-Agent Formatting (UCF)

Quick reference for the **Universal Context Format (UCF)**, the **`Δ 👾 ∇` turn delimiter**, and the **Peer Callsign Roster** used across GHOST.

---

## 1. Multi-Agent Formatting Standard (UCF)

When copying transcripts between GHOST and external cloud AIs (or calling `consult_peer`), each message uses a consistent speaker header and ISO-8601 timestamp so neither humans nor local models lose track of who said what or when:

```text
<Glyph> <Name>:
[Response content]
[ISO 8601 timestamp]
```

**Example:**
```text
✦ Gemini:
Here is the breakdown.
[2026-11-12T21:46:30Z]
```

- **Local device (`✧`):** Speaks as the on-device Gemma 4 instance running on your phone.
- **External peers:** Answer as external cloud services; GHOST wraps headless peer replies as untrusted external data so they cannot hijack local tool execution.

---

## 2. The `Δ 👾 ∇` Delimiter

Across the GHOST UI, Calendar Diary (`Δ 👾 ∇`), and response feedback flags (`Δ 👾 ∇ 🚩`), **`Δ 👾 ∇`** acts as a compact turn separator and status marker:

- **`Δ` (Delta):** Start of turn / latency marker (e.g. `Δ 2.5s`).
- **`👾` (Space Invader):** Active GHOST runtime.
- **`∇` (Nabla):** End of turn / return to idle.

---

## 3. Peer Callsign Roster

Monochrome geometric Unicode glyphs are preferred where possible so they inherit HUD and wallpaper tint colors cleanly across Android skins; brand-matching emojis are used where no crisp geometric symbol fits.

| Glyph | Unicode / Type | Peer / System | Mode & Notes |
| :--- | :--- | :--- | :--- |
| **`✧`** | `U+2727` (White Four Pointed Star) | **Gemma / Local Device** | On-device Gemma 4 instance (e.g. *Carolina*, *Church*). Default HUD glyph. |
| **`✦`** | `U+2726` (Black Four Pointed Star) | **Gemini** | Google peer. **Headless API** when API key is configured, or app handoff. |
| **`✴️`** | `U+2734` (Eight Pointed Star) | **Claude** | Anthropic peer. Clipboard + app handoff when installed. |
| **`✳️`** | `U+2733` (Eight Spoked Asterisk) | **ChatGPT** | OpenAI peer. Clipboard + app handoff when installed. |
| **`∅`** | `U+2205` (Empty Set) | **Grok** | xAI peer. Clipboard + app handoff when installed. |
| **`🐋`** | Emoji (Whale) | **DeepSeek** | DeepSeek peer. Clipboard + app handoff when installed. |
| **`🔵`** | Emoji (Blue Circle) | **Kimi** | Moonshot AI peer. Clipboard + app handoff when installed. |
| **`🟣`** | Emoji (Purple Circle) | **Qwen** | Alibaba Qwen peer. Clipboard + app handoff when installed. |
| **`🟧`** | Emoji (Orange Square) | **Mistral** | Mistral / Le Chat peer. Clipboard + app handoff when installed. |
| **`📖`** | Emoji (Open Book) | **Perplexity** | Perplexity peer. Clipboard + app handoff when installed. |
| **`⊞`** | `U+229E` (Squared Plus) | **Copilot** | Microsoft Copilot peer. Clipboard + app handoff when installed. |
| **`❂`** | `U+2742` (Circled Open Centre Star) | **Meta AI** | Visualizer / TTS stripping only (not in `AiPhonebook` handoff list). |

---

## 4. Where These Glyphs Are Used in Code

- **[`AiPhonebook.kt`](app/src/main/kotlin/com/ghost/api/logic/AiPhonebook.kt):** Stores each peer's callsign, package names, aliases, and delivery mode (headless Gemini API vs. installed-app clipboard handoff).
- **[`SystemVisualizer.kt`](app/src/main/kotlin/com/ghost/api/audio/SystemVisualizer.kt):** Maps foreground AI apps and audio streams to their color palettes and active wallpaper glyph.
- **[`TTSManager.kt`](app/src/main/kotlin/com/ghost/api/services/TTSManager.kt):** Strips all roster glyphs (`✧`, `✦`, `✴️`, `✳️`, `∅`, `❂`, `🐋`, `🔵`, `🟣`, `🟧`, `📖`, `⊞`, `Δ`, `👾`, `∇`) before speaking so TTS reads clean prose.
