# Gamebit Database Schema & Persistence Architecture

Gamebit separates local device persistence (**Room v3 + Jetpack DataStore**) from authenticated cloud persistence (**Firebase Auth + Cloud Firestore**, plus optional custom REST/WebSocket server). Offline Mode runs locally without cloud listeners.

---

## 1. Local SQLite Database (`ChessHubDatabase`, Room `version = 3`)
Database file: `chesshub_local.db` (`com.example.data.local.ChessHubDatabase`).

### 1.1 Entities & Tables (10 Tables)

| Table Name | Entity Class | Primary Key | Indices | Purpose |
|---|---|---|---|---|
| `local_games` | `LocalGameEntity` | `id: String` | `createdAt`, `variant`, `openingEco`, `favorite` | Completed OTB, Bot, Online, and PGN-imported games including `result`, `movesUci`, `moveCount`, `endedAt`, `createdAt`, player names/ratings, ECO opening, FENs, PGN, tags, notes, and white/black accuracy. |
| `local_game_moves` | `LocalGameMoveEntity` | `id: Long` (autoGenerate) | `gameId, ply`, `timestampMs` (FK -> `local_games.id` `CASCADE`) | Per-ply normalized move history (`ply`, `san`, `uci`, `fenAfter`, `timestampMs`). |
| `chess_puzzles` | `ChessPuzzleEntity` | `id: String` | `difficultyRating`, `source`, `isCheckmatePattern`, `bookmarked` | Built-in, custom, mistake-drill, and Daily Puzzle records with FEN, UCI solution sequence, rating, themes, hints, and attempt stats. |
| `local_studies` | `LocalStudyEntity` | `id: String` | `updatedAt` | Multi-chapter studies (`chaptersJson`), tags, visibility, optional `syncedCloudId`. |
| `game_collections` | `CollectionEntity` | `id: String` | `createdAt` | User-created game collections/folders. |
| `puzzle_attempts` | `PuzzleAttemptEntity` | `id: String` | `attemptedAt`, `theme` | Historical puzzle solve/fail attempts (`rated`, `daily`, `streak`, `storm`, `racer`, `mistake_drill`). |
| `custom_puzzles` | `CustomPuzzleEntity` | `id: String` | `createdAt` | Legacy v1 & quick-saved user/mistake puzzles. |
| `lesson_progress` | `LessonProgressEntity` | `lessonId: String` | — | Per-lesson step completion (`completedSteps`, `totalSteps`, `completed`, `downloadedOffline`). |
| `music_tracks` | `MusicTrackEntity` | `id: String` | `addedAt` | SAF device audio tracks (`content://` URIs) and built-in Focus Synth tracks. |
| `cached_news` | `CachedNewsEntity` | `id: String` | `fetchedAt` | Offline-cached official Lichess Atom/Blog news items. |

### 1.2 Safe Database Migrations (`MIGRATION_1_2`, `MIGRATION_2_3`)
- **`MIGRATION_1_2` (v1 -> v2)**: Creates `chess_puzzles`, `music_tracks`, and `cached_news`, and backfills legacy `custom_puzzles` rows into `chess_puzzles`.
- **`MIGRATION_2_3` (v2 -> v3)**: Adds `movesUci`, `moveCount`, and `endedAt` columns to `local_games` and creates the `local_game_moves` table with foreign-key cascade and `(gameId, ply)` indices.

---

## 2. Preferences DataStore (`chesshub_prefs` via `SettingsRepository`)
Persists typed preferences (`AppSettings`):
- **Appearance & Board**: 10 board themes (`board_theme`), 9 piece sets (`piece_style`), coordinates, legal move hints, last-move highlight, move animations (`animation_mode`, `animation_speed`, `reduced_animations`), font/board scale, dark/dynamic color.
- **Engine & NNUE Add-on**: `preferred_engine_id` (`gamebit_standard`, `stockfish_nnue_hybrid`, `maia_human_style`), `enabled_engine_addons`, `engine_depth`, `engine_multipv`, `engine_threads`, `engine_hash_mb`, `nnue_addon_enabled`, `nnue_addon_name`, `nnue_addon_path`, `nnue_addon_size_bytes`.
- **Audio, Music & Voice**: SFX volume + 8 independent SFX toggles, haptics, Bot & Trainer TTS voice controls, ambient Focus Synth & local music toggles.
- **Profile & Diagnostics**: Local avatar URI, name, first/last name, bio, country ISO, FIDE federation, offline puzzle/rating stats, custom card layout.

---

## 3. Cloud Persistence (`Firebase Firestore` + `Firebase Auth`)
- Authenticated via `CredentialManager` Google Sign-In or Email/Password (`FirebaseAuthRepository`).
- Firestore collections defined in `firebase-blueprint.json` and secured via `firestore.rules`: user profiles (including `firstName`, `lastName`, `bio`, `fairPlayStatus`, `countryIso`, `ratingHistory`, awards/achievements), daily puzzles, online games, matchmaking, friendships, DMs, clubs, teams, tournaments, and cloud studies.
