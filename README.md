<div align="center">

# ♟️ Gamebit (`v2.0.0`)

**Modern Android chess platform built with Kotlin, Jetpack Compose, Material 3, Room v3, Firebase Auth & Cloud Firestore, and Gemini AI Chess Coaching.**

[![Kotlin](https://img.shields.io/badge/Kotlin-2.2.10-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack_Compose-Material_3-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white)](https://developer.android.com/compose)
[![Android](https://img.shields.io/badge/Android-minSdk_24_%7C_targetSdk_36-3DDC84?style=for-the-badge&logo=android&logoColor=white)](https://developer.android.com)
[![Room DB](https://img.shields.io/badge/Room-v3_Offline_History-0F9D58?style=for-the-badge)](DATABASE_SCHEMA.md)
[![Firebase](https://img.shields.io/badge/Firebase-Auth_%2B_Firestore_%2B_Gemini-FFCA28?style=for-the-badge&logo=firebase&logoColor=black)](firebase-blueprint.json)
[![CI](https://img.shields.io/badge/Gamebit_APK_CI-GitHub_Actions-2088FF?style=for-the-badge&logo=githubactions&logoColor=white)](.github/workflows/gamebit-universal-apk.yml)

> *Gamebit is an independent chess platform and is not affiliated with or endorsed by Lichess or Chess.com.*

</div>

---

## ✨ Key Features

### ♟️ Interactive Board, Customization & Variants
- **`ChessBoard` / `ChessBoardView` Composable** — 64-square responsive 8×8 grid with tap-to-select + legal-move highlights, boundary-clamped drag-and-drop (off-board releases cancel cleanly), smooth `animateOffsetAsState` piece drop/slide transitions, promotion selector, premoves, and board arrows.
- **Board & Piece Customization Manager** — Live interactive board preview with **10 board themes** (including Obsidian Gold, Rose Marble, Nordic Frost, Amber Atelier, High Contrast, and Colorblind Safe), **9 Staunton/custom piece sets** (including Gothic Steel, Neon Cyber, and Royal Marble), and one-tap **Reset Defaults**.
- **9 Complete Chess Variants** — Standard FIDE (accurate insufficient material & pinned en-passant repetition keys), Chess960 (`0..959`), Three-Check, King of the Hill, Antichess, Atomic, Horde, Racing Kings, and Crazyhouse.
- **18 Bot Personalities & Voice** — Distinct ~250–3000 ELO bots with unique avatars, contextual match dialogue, and per-bot TTS voice profiles.

### 🧠 Chess Engines & Separate NNUE Weights Manager
- **Chess Engine Manager (`ChessEngine` / `UciChessEngine` / `ChessEngineService`)** — Dedicated background foreground-capable `Service` running iterative deepening Alpha-Beta + PVS + Null-Move Pruning + LMR + Delta-Pruned Quiescence across selectable profiles:
  - **Gamebit Kotlin Standard** (balanced classical)
  - **Stockfish NNUE Hybrid** (high-ELO tactical precision)
  - **Maia Human-Style** (natural human move policy)
- **Independent NNUE Weights File Manager (`.nnue`)** — Separate Settings section using zero-permission Storage Access Framework (`OpenDocument`) via `NnueAddonManager` to import, validate, enable/disable, or remove `.nnue` weights independently of which chess engine backend is active.
- **Tuned Search Controls** — Adjustable search threads (`1–4`), transposition hash (`4–64 MB`), depth (`1–5`), Multi-PV (`1–3`), and automatic low-RAM `1GB` protection.

### 📊 Analysis, Gemini AI Coach & Daily Puzzle
- **Pro Chess Evaluation Graph** — Full-width smooth centipawn & mate (`M1`, `M2`, …) curve with zero line, win/loss shading, move cursor, tap-to-jump sync, `1x / 2x / 4x` zoom, and optional 11-tier move-quality feedback icons (`Book`, `Forced`, `Brilliant`, `Great`, `Best`, `Excellent`, `Good`, `Inaccuracy`, `Mistake`, `Miss`, `Blunder`).
- **Gemini AI Chess Coach** — Powered by Firebase AI Logic (`Firebase.ai`) with structured tactical breakdowns, move suggestions (`Suggest Best Move & Plan`), streaming Q&A, and clear offline/timeout/quota/App Check error handling.
- **Interactive Daily Puzzle on Home** — Syncs from Cloud Firestore (`daily_puzzles/{date}`), falls back cleanly to Lichess Daily API or curated offline puzzles, plays sound effects, and records solve stats (`daily_puzzle_solves`).

### 👤 Offline & Online Profiles, ELO Chart & Diagnostics
- **Structured Player Profile Hierarchy**:
  `Profile` → `PFP` → `Username` → `First Name` → `Last Name` → `Bio` → `Fair Play` → `Country` → `Player Stats & Interactive ELO Progress Chart` → `Friends` → `Awards` → `Achievements` → `Games`
- **Google Sign-In & Email Auth** — Jetpack `CredentialManager` Google Sign-In (`findActivity()` ContextWrapper unwrapping) plus Email/Password and Guest Offline mode.
- **Player Network Ping Diagnostics** — Live HTTP latency test in Settings measuring Firebase Cloud, Lichess API, and optional custom server latency with connection quality classification.
- **Room v3 Offline Persistence** — Local SQLite archive via Room (`version = 3`, `MIGRATION_1_2`, `MIGRATION_2_3`) storing games (`local_games` with `movesUci`, `moveCount`, `result`, `createdAt`, `endedAt`) and normalized per-ply moves (`local_game_moves`), puzzles, studies, music tracks, and cached news.

---

## 🏗️ Architecture Stack

| Layer | Technologies |
|---|---|
| **UI & Canvas** | Jetpack Compose, Material 3 (Edge-to-Edge, Adaptive Window Size Classes), Custom `Canvas` ChessBoard, Evaluation Graph & ELO Chart |
| **ViewModels & State** | MVVM (`LocalGameViewModel`, `AnalysisViewModel`, `AnalysisAndReviewViewModel`, `TrainingViewModel`, `OnlineViewModel`, `GeminiChessCoachViewModel`) + `StateFlow` |
| **Offline Database** | Room v3 (`10` entities, `3` DAOs, KSP, `MIGRATION_1_2`, `MIGRATION_2_3`) + Preferences DataStore |
| **Cloud & AI** | Firebase Auth (`CredentialManager`), Cloud Firestore, Firebase App Check, Firebase AI Logic (Gemini) |
| **External Public APIs** | Read-only Lichess Opening Explorer, Tablebase, Daily Puzzle, Broadcasts, TV & Chess.com Public Profile/Games + OkHttp Ping |

---

## 🚀 Build & Run

> **Important:** Always invoke `gradle` directly (`9.3.1`). Never use `./gradlew` or create a `local.properties` file.

```bash
# Run Unit & Robolectric Tests
gradle :app:testDebugUnitTest --no-daemon

# Build Universal Debug APK
gradle :app:assembleDebug --no-daemon
# Output: app/build/outputs/apk/debug/app-debug.apk
```

### GitHub Actions CI/CD
Workflow: [`.github/workflows/gamebit-universal-apk.yml`](.github/workflows/gamebit-universal-apk.yml) builds fresh universal debug APKs on JDK 21 + Android SDK 36 with `apksigner verify` validation and test/lint reporting.
