# Gamebit Architecture

## Layer Breakdown
1. **Pure Kotlin Chess Domain (`com.example.chess`)**
   - `ChessModels.kt`: Immutable board primitives (`Piece`, `Square`, `Move`, `ChessVariant`, `TimeControl`, `BotProfile`, `CountryCatalog`).
   - `ChessBoardState.kt`: Variant-aware FEN parser/serializer, Scharnagl Chess960 back-rank generator (`0..959`), and Board Editor validation (`validateForEditor`).
   - `MoveGenerator.kt`: FIDE + 8 variant legal move generation, SAN parser/formatter, terminal state & draw evaluation (checkmate, stalemate, 3/5-fold repetition, 50/75-move, insufficient material, variant win conditions).
   - `PgnParser.kt` & `VariationTree.kt`: Multi-game PGN import/export supporting nested RAV variations, comments `{...}`, and NAGs (`$1`–`$6`).
   - `ChessEngine.kt`, `ChessEngineInterface.kt`, `ChessEngineService.kt`, `NnueAddonManager.kt`: Asynchronous coroutine `Flow` Multi-PV alpha-beta + quiescence search bounded by `lowMemoryMode`, foreground/bound Android `ChessEngineService`, selectable engine add-ons (`Gamebit Kotlin Standard`, `Stockfish NNUE Hybrid`, `Maia Human-Style`), SAF `.nnue` weights importer, Game Review accuracy/phase/classification analyzer (`Brilliancy` to `Blunder`), and deterministic Chess Coach.
   - `OpeningBook.kt` & `Glicko2Rating.kt`: Local ECO opening book recognizer/stats and Glicko-2 rating updates.

2. **Persistence, Cloud & AI (`com.example.data`, `com.example.ai`)**
   - `local/`: Room database (`ChessHubDatabase.kt`, version 3) for local games (`movesUci`, `moveCount`, `endedAt`, `LocalGameMoveEntity`), studies, collections, puzzles, puzzle attempts, lesson progress, audio tracks, and news cache; DataStore `SettingsRepository` with automatic low-RAM detection.
   - `remote/`: Firebase Auth (`CredentialManager` Google Sign-In + Email/Password), Cloud Firestore (`FirebaseChessRepository` for profiles, daily puzzles, rating history, matchmaking, live games, friends, clubs, teams, tournaments), Lichess/Chess.com read-only external APIs, and optional custom REST/WebSocket server client.
   - `ai/GeminiChessCoach.kt`: Firebase AI Logic (`Firebase.ai` using Gemini 2.5 Flash) chess position analysis, move suggestions, structured plans, and conversational chess assistance with loading, availability, and error handling.

3. **UI & Presentation (`com.example.ui`, `com.example.viewmodel`)**
   - MVVM with `StateFlow` + `collectAsStateWithLifecycle` (`LocalGameViewModel`, `AnalysisViewModel`, `TrainingViewModel`, `OnlineViewModel`, `CommunityViewModel`, `SettingsViewModel`).
   - Adaptive `NavigationBar` (<600dp) / `NavigationRail` (>=600dp) with full edge-to-edge `WindowInsets.safeDrawing`.
   - Custom Jetpack Compose `ChessBoard` / `ChessBoardView` (`ChessBoardComposable.kt`) with 64-square grid, clamped drag-and-drop, spring drop/slide animations, 10 board themes, 9 piece sets, customization manager, and sound effects.
   - Community Hub & Profile (`ProfileAndSettingsScreens.kt`) preserving the exact hierarchy (`PFP > Username > First Name > Last Name > Bio > Fair Play > Country > Player Stats & ELO Progress Chart > Friends > Awards > Achievements > Games`), plus Settings sections for Engine Manager, NNUE File Add-on, and Player Network Ping diagnostics.
