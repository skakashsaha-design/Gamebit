package com.example

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.credentials.CredentialManager
import com.example.audio.ChessSoundType
import com.example.audio.MusicPlayContext
import com.example.audio.MusicPlayerManager
import com.example.audio.SoundAndHapticsManager
import com.example.audio.VoiceCoachManager
import com.example.auth.AuthSession
import com.example.auth.AuthState
import com.example.auth.HttpAuthRepository
import com.example.auth.attemptAutoSignIn
import com.example.auth.authStateFlow
import com.example.auth.deleteFirebaseAccountAndCredentials
import com.example.auth.signOutFromFirebaseAndCredentials
import com.example.chess.ChessBoardState
import com.example.chess.ChessVariant
import com.example.chess.NnueAddonManager
import com.example.chess.NnueImportResult
import com.example.data.local.AnimationMode
import com.example.data.local.AppSettings
import com.example.data.local.ChessHubDatabase
import com.example.data.local.CollectionEntity
import com.example.data.local.LocalChessRepository
import com.example.data.local.PuzzlesAndLessonsCatalog
import com.example.data.local.SettingsRepository
import com.example.data.remote.DailyPuzzleDoc
import com.example.data.remote.ExternalBroadcastItem
import com.example.data.remote.ExternalChessApis
import com.example.data.remote.ExternalPlayerSummary
import com.example.data.remote.ExternalTvChannel
import com.example.data.remote.FirestoreOnlineChessRepository
import com.example.data.remote.NetworkPingReport
import com.example.data.remote.RemoteChessHubOnlineRepository
import com.example.data.remote.WebSocketConnectionState
import com.example.firebase.configureAppCheck
import com.example.ui.components.GamebitSplashScreen
import com.example.ui.screens.AnalyzeScreen
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.ChessNewsScreen
import com.example.ui.screens.CommunityHubScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LearnScreen
import com.example.ui.screens.MusicPlayerScreen
import com.example.ui.screens.PlayScreen
import com.example.ui.screens.SettingsAndAboutScreen
import com.example.ui.theme.ChessHubTheme
import com.example.viewmodel.AnalysisAndReviewViewModel
import com.example.viewmodel.GeminiChessCoachViewModel
import com.example.viewmodel.LocalGameViewModel
import com.example.viewmodel.OnlineViewModel
import com.example.viewmodel.PlayMode
import com.example.viewmodel.PuzzleMode
import com.example.viewmodel.TrainingViewModel
import com.example.viewmodel.UiState
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID

sealed interface AppAuthMode {
    data object Pending : AppAuthMode
    data object Unauthenticated : AppAuthMode
    data object OfflineGuest : AppAuthMode
    data class FirebaseAuthenticated(
        val uid: String,
        val displayName: String,
        val email: String?,
    ) : AppAuthMode
    data class RestAuthenticated(val session: AuthSession) : AppAuthMode
}

sealed interface OnlineBackendMode {
    data object Offline : OnlineBackendMode
    data class FirebaseCloud(
        val uid: String,
        val displayName: String,
        val email: String?,
    ) : OnlineBackendMode
    data class CustomRest(val session: AuthSession) : OnlineBackendMode
}

class MainActivity : ComponentActivity() {
    private var initialSharedPayload by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        configureAppCheck(this, intent)
        enableEdgeToEdge()
        initialSharedPayload = extractIncomingChessPayload(intent)
        setContent {
            ChessHubRoot(
                incomingPayload = initialSharedPayload,
                onConsumeIncomingPayload = { initialSharedPayload = null },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractIncomingChessPayload(intent)?.let { initialSharedPayload = it }
    }

    private fun extractIncomingChessPayload(intent: Intent?): String? {
        if (intent == null) return null
        if (intent.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            return intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
        }
        val uri = intent.data ?: return null
        if (uri.scheme == "chesshub") {
            return uri.getQueryParameter("fen")
                ?: uri.getQueryParameter("pgn")
                ?: uri.path?.trimStart('/')
        }
        return null
    }
}

@Composable
fun ChessHubRoot(
    incomingPayload: String? = null,
    onConsumeIncomingPayload: () -> Unit = {},
) {
    val baseContext = LocalContext.current
    val appContext = baseContext.applicationContext

    val settingsRepo = remember { SettingsRepository(appContext) }
    val db = remember { ChessHubDatabase.getInstance(appContext) }
    val localRepo = remember {
        LocalChessRepository(
            dao = db.chessHubDao(),
            puzzleDao = db.chessPuzzleDao(),
            mediaDao = db.mediaAndNewsDao(),
        )
    }
    val soundManager = remember { SoundAndHapticsManager(appContext) }
    val voiceCoach = remember { VoiceCoachManager(appContext) }
    val musicManager = remember { MusicPlayerManager(appContext) }
    val externalApis = remember { ExternalChessApis() }

    DisposableEffect(Unit) {
        onDispose {
            voiceCoach.shutdown()
            musicManager.release()
        }
    }

    val settings by settingsRepo.settings.collectAsStateWithLifecycle(initialValue = AppSettings())
    val baseConfig = androidx.compose.ui.platform.LocalConfiguration.current
    val localizedConfig = remember(baseConfig, settings.languageCode) {
        Configuration(baseConfig).apply {
            val locale = Locale.forLanguageTag(settings.languageCode)
            setLocale(locale)
        }
    }
    @Suppress("DEPRECATION")
    remember(settings.languageCode) {
        baseContext.resources.updateConfiguration(localizedConfig, baseContext.resources.displayMetrics)
        true
    }

    val credentialManager = remember(baseContext) { CredentialManager.create(baseContext) }
    val firebaseAuth: FirebaseAuth? = remember(appContext) {
        try {
            if (FirebaseApp.getApps(appContext).isEmpty()) {
                FirebaseApp.initializeApp(appContext)
            }
            Firebase.auth
        } catch (_: Exception) {
            null
        }
    }
    val firebaseUser by remember(firebaseAuth) {
        firebaseAuth?.authStateFlow() ?: flowOf(null)
    }.collectAsStateWithLifecycle(initialValue = firebaseAuth?.currentUser)

    val authRepo = remember(appContext) { HttpAuthRepository(appContext) }
    val authState by authRepo.authState.collectAsStateWithLifecycle()
    val defaultServerUrl by authRepo.serverBaseUrl.collectAsStateWithLifecycle()

    var forceOffline by remember { mutableStateOf(false) }
    var showSplash by remember { mutableStateOf(true) }
    var isSigningIn by remember { mutableStateOf(false) }
    var authError by remember { mutableStateOf<String?>(null) }
    val rootScope = rememberCoroutineScope()

    LaunchedEffect(firebaseAuth, showSplash) {
        if (!showSplash && firebaseAuth != null && firebaseAuth.currentUser == null && !forceOffline && authState !is AuthState.Authenticated) {
            attemptAutoSignIn(
                context = baseContext,
                credentialManager = credentialManager,
                onAuthSuccess = {
                    authError = null
                    forceOffline = false
                },
                onUnauthenticated = {},
                scope = rootScope,
            )
        }
    }

    val authMode: AppAuthMode = when {
        forceOffline -> AppAuthMode.OfflineGuest
        firebaseUser != null -> {
            val u = firebaseUser!!
            val resolvedName = u.displayName?.takeIf { it.isNotBlank() }
                ?: u.email?.substringBefore('@')?.takeIf { it.isNotBlank() }
                ?: "Player_${u.uid.take(6)}"
            AppAuthMode.FirebaseAuthenticated(
                uid = u.uid,
                displayName = resolvedName,
                email = u.email,
            )
        }
        else -> when (val state = authState) {
            AuthState.Loading -> AppAuthMode.Pending
            AuthState.Unauthenticated -> AppAuthMode.Unauthenticated
            is AuthState.Authenticated -> AppAuthMode.RestAuthenticated(state.session)
        }
    }

    CompositionLocalProvider(androidx.compose.ui.platform.LocalConfiguration provides localizedConfig) {
        ChessHubTheme(
            darkTheme = settings.darkTheme,
            highContrast = settings.highContrast,
            dynamicColor = settings.dynamicColor,
            fontScale = settings.fontScale,
        ) {
            if (showSplash) {
                GamebitSplashScreen(
                    reducedAnimations = settings.reducedAnimations ||
                        settings.lowMemoryMode ||
                        settings.animationMode != AnimationMode.FULL,
                    onFinished = { showSplash = false },
                )
            } else {
                when (authMode) {
                    AppAuthMode.Pending -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                    AppAuthMode.Unauthenticated -> {
                        AuthScreen(
                            isSigningIn = isSigningIn,
                            defaultServerUrl = defaultServerUrl,
                            errorMessage = authError,
                            onFirebaseGoogleSuccess = {
                                authError = null
                                forceOffline = false
                            },
                            onFirebaseGoogleError = { msg ->
                                authError = msg
                            },
                            onSignInClick = { serverUrl, identifier, password ->
                                isSigningIn = true
                                authError = null
                                rootScope.launch {
                                    authRepo.signInWithCredentials(serverUrl, identifier, password)
                                        .onSuccess {
                                            isSigningIn = false
                                            forceOffline = false
                                        }
                                        .onFailure { err ->
                                            isSigningIn = false
                                            authError = err.localizedMessage ?: "Sign in failed"
                                        }
                                }
                            },
                            onRegisterClick = { serverUrl, username, email, password ->
                                isSigningIn = true
                                authError = null
                                rootScope.launch {
                                    authRepo.registerAccount(
                                        serverUrl = serverUrl,
                                        username = username,
                                        email = email,
                                        password = password,
                                        countryIso = settings.countryIso,
                                        fideFederation = settings.fideFederation,
                                    ).onSuccess {
                                        isSigningIn = false
                                        forceOffline = false
                                    }.onFailure { err ->
                                        isSigningIn = false
                                        authError = err.localizedMessage ?: "Registration failed"
                                    }
                                }
                            },
                            onContinueOfflineClick = { forceOffline = true },
                        )
                    }
                    AppAuthMode.OfflineGuest -> {
                        ChessHubMainShell(
                            onlineBackendMode = OnlineBackendMode.Offline,
                            settings = settings,
                            settingsRepo = settingsRepo,
                            localRepo = localRepo,
                            soundManager = soundManager,
                            voiceCoach = voiceCoach,
                            musicManager = musicManager,
                            externalApis = externalApis,
                            incomingPayload = incomingPayload,
                            onConsumeIncomingPayload = onConsumeIncomingPayload,
                            onSwitchToOnlineSignIn = { forceOffline = false },
                            onSignOut = { forceOffline = false },
                        )
                    }
                    is AppAuthMode.FirebaseAuthenticated -> {
                        key("fb_${authMode.uid}") {
                            ChessHubMainShell(
                                onlineBackendMode = OnlineBackendMode.FirebaseCloud(
                                    uid = authMode.uid,
                                    displayName = authMode.displayName,
                                    email = authMode.email,
                                ),
                                settings = settings,
                                settingsRepo = settingsRepo,
                                localRepo = localRepo,
                                soundManager = soundManager,
                                voiceCoach = voiceCoach,
                                musicManager = musicManager,
                                externalApis = externalApis,
                                incomingPayload = incomingPayload,
                                onConsumeIncomingPayload = onConsumeIncomingPayload,
                                onSwitchToOnlineSignIn = { forceOffline = false },
                                onSignOut = {
                                    signOutFromFirebaseAndCredentials(
                                        credentialManager = credentialManager,
                                        scope = rootScope,
                                        onSignOutComplete = { forceOffline = false },
                                    )
                                },
                                onDeleteAccount = {
                                    deleteFirebaseAccountAndCredentials(credentialManager).onSuccess {
                                        forceOffline = false
                                    }
                                },
                            )
                        }
                    }
                    is AppAuthMode.RestAuthenticated -> {
                        key("rest_${authMode.session.user.uid}") {
                            ChessHubMainShell(
                                onlineBackendMode = OnlineBackendMode.CustomRest(authMode.session),
                                settings = settings,
                                settingsRepo = settingsRepo,
                                localRepo = localRepo,
                                soundManager = soundManager,
                                voiceCoach = voiceCoach,
                                musicManager = musicManager,
                                externalApis = externalApis,
                                incomingPayload = incomingPayload,
                                onConsumeIncomingPayload = onConsumeIncomingPayload,
                                onSwitchToOnlineSignIn = { forceOffline = false },
                                onSignOut = {
                                    rootScope.launch {
                                        authRepo.signOut()
                                        forceOffline = false
                                    }
                                },
                                onDeleteAccount = {
                                    authRepo.deleteAccount().onSuccess {
                                        forceOffline = false
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChessHubMainShell(
    onlineBackendMode: OnlineBackendMode,
    settings: AppSettings,
    settingsRepo: SettingsRepository,
    localRepo: LocalChessRepository,
    soundManager: SoundAndHapticsManager,
    voiceCoach: VoiceCoachManager,
    musicManager: MusicPlayerManager,
    externalApis: ExternalChessApis,
    incomingPayload: String?,
    onConsumeIncomingPayload: () -> Unit,
    onSwitchToOnlineSignIn: () -> Unit,
    onSignOut: () -> Unit,
    onDeleteAccount: suspend () -> Result<Unit> = { Result.success(Unit) },
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val isOnline = onlineBackendMode !is OnlineBackendMode.Offline
    val currentUserId: String? = when (onlineBackendMode) {
        OnlineBackendMode.Offline -> null
        is OnlineBackendMode.FirebaseCloud -> onlineBackendMode.uid
        is OnlineBackendMode.CustomRest -> onlineBackendMode.session.user.uid
    }

    val localGameVm: LocalGameViewModel = viewModel(
        factory = simpleVmFactory { LocalGameViewModel(localRepo, soundManager, voiceCoach, settingsRepo) },
    )
    val analysisVm: AnalysisAndReviewViewModel = viewModel(
        factory = simpleVmFactory { AnalysisAndReviewViewModel(localRepo, externalApis, context.applicationContext) },
    )
    val trainingVm: TrainingViewModel = viewModel(
        factory = simpleVmFactory { TrainingViewModel(localRepo, settingsRepo, externalApis, voiceCoach) },
    )
    val geminiCoachVm: GeminiChessCoachViewModel = viewModel()

    // Modular OnlineViewModel instantiated ONLY after authentication (Firebase Cloud or Custom REST)
    val onlineVm: OnlineViewModel? = when (onlineBackendMode) {
        OnlineBackendMode.Offline -> null
        is OnlineBackendMode.FirebaseCloud -> viewModel(
            key = "firestore_${onlineBackendMode.uid}",
            factory = simpleVmFactory {
                val repo = FirestoreOnlineChessRepository(context.applicationContext)
                OnlineViewModel(
                    repo = repo,
                    externalApis = externalApis,
                    currentUserId = onlineBackendMode.uid,
                    initialDisplayName = onlineBackendMode.displayName.ifBlank { settings.localDisplayName },
                    countryIso = settings.countryIso,
                    fideFederation = settings.fideFederation,
                )
            },
        )
        is OnlineBackendMode.CustomRest -> viewModel(
            key = "rest_${onlineBackendMode.session.user.uid}_${onlineBackendMode.session.serverUrl}",
            factory = simpleVmFactory {
                val repo = RemoteChessHubOnlineRepository(
                    serverUrl = onlineBackendMode.session.serverUrl,
                    accessTokenProvider = { onlineBackendMode.session.accessToken },
                    currentUserId = onlineBackendMode.session.user.uid,
                )
                OnlineViewModel(
                    repo = repo,
                    externalApis = externalApis,
                    currentUserId = onlineBackendMode.session.user.uid,
                    initialDisplayName = onlineBackendMode.session.user.username.ifBlank { settings.localDisplayName },
                    countryIso = settings.countryIso,
                    fideFederation = settings.fideFederation,
                )
            },
        )
    }

    var selectedTab by remember { mutableIntStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }
    var showMusicPlayer by remember { mutableStateOf(false) }
    var showNewsReader by remember { mutableStateOf(false) }

    val userMusicTracks by localRepo.observeMusicTracks().collectAsStateWithLifecycle(initialValue = emptyList())
    val musicState by musicManager.uiState.collectAsStateWithLifecycle()
    val cachedNews by localRepo.observeCachedNews().collectAsStateWithLifecycle(initialValue = emptyList())

    LaunchedEffect(userMusicTracks) {
        musicManager.syncUserTracks(userMusicTracks)
    }

    LaunchedEffect(settings) {
        localGameVm.updateSettings(settings)
        analysisVm.updateSettings(settings)
        trainingVm.updateSettings(settings)
    }

    val musicContext = when (selectedTab) {
        1 -> MusicPlayContext.GAME
        2 -> MusicPlayContext.TRAINING
        else -> MusicPlayContext.MENU
    }
    LaunchedEffect(settings, musicContext) {
        musicManager.applySettings(settings, musicContext)
    }

    LaunchedEffect(incomingPayload) {
        val payload = incomingPayload ?: return@LaunchedEffect
        val loaded = if (payload.contains("[Event ") || payload.contains("1.")) {
            analysisVm.importPgn(payload)
        } else {
            analysisVm.loadFen(payload)
        }
        if (loaded) selectedTab = 3
        onConsumeIncomingPayload()
    }

    val localGameState by localGameVm.uiState.collectAsStateWithLifecycle()
    val analysisState by analysisVm.uiState.collectAsStateWithLifecycle()
    val geminiCoachState by geminiCoachVm.coachState.collectAsStateWithLifecycle()
    val geminiStructuredState by geminiCoachVm.structuredState.collectAsStateWithLifecycle()
    val geminiMessages by geminiCoachVm.messages.collectAsStateWithLifecycle()
    val puzzleState by trainingVm.puzzleState.collectAsStateWithLifecycle()
    val puzzleCollection by trainingVm.puzzleCollection.collectAsStateWithLifecycle()
    val puzzleAttempts by trainingVm.puzzleAttempts.collectAsStateWithLifecycle()
    val lessonProgress by trainingVm.lessonProgress.collectAsStateWithLifecycle()
    val drillState by trainingVm.drillState.collectAsStateWithLifecycle()
    val coordState by trainingVm.coordState.collectAsStateWithLifecycle()
    val endgameState by trainingVm.endgameState.collectAsStateWithLifecycle()

    val savedGames by localRepo.observeGames().collectAsStateWithLifecycle(initialValue = emptyList())
    val studies by localRepo.observeStudies().collectAsStateWithLifecycle(initialValue = emptyList())
    val collections by localRepo.observeCollections().collectAsStateWithLifecycle(initialValue = emptyList())

    // Offline public external watch & daily puzzle fallback state
    var offlineBroadcasts by remember { mutableStateOf<List<ExternalBroadcastItem>>(emptyList()) }
    var offlineTv by remember { mutableStateOf<List<ExternalTvChannel>>(emptyList()) }
    var offlineExtPlayer by remember { mutableStateOf<ExternalPlayerSummary?>(null) }
    var offlineDailyPuzzle by remember { mutableStateOf<DailyPuzzleDoc?>(null) }
    var offlineDailySolved by remember { mutableStateOf(false) }

    // Ping diagnostics state for Settings
    var pingReport by remember { mutableStateOf<NetworkPingReport?>(null) }
    var isPinging by remember { mutableStateOf(false) }

    // Online state subscriptions (when onlineVm != null)
    val onlineConnectionState by (onlineVm?.connectionState ?: MutableStateFlow(WebSocketConnectionState.DISCONNECTED)).collectAsStateWithLifecycle()
    val onlineStatusMsg by (onlineVm?.statusMessage ?: MutableStateFlow(null)).collectAsStateWithLifecycle()
    val onlineIsAdmin by (onlineVm?.isAdmin ?: MutableStateFlow(false)).collectAsStateWithLifecycle()
    val myProfileState by (onlineVm?.myProfile ?: MutableStateFlow(UiState.Loading)).collectAsStateWithLifecycle()
    val myProfile = (myProfileState as? UiState.Success)?.data
    val searchingTicketId by (onlineVm?.searchingTicketId ?: MutableStateFlow(null)).collectAsStateWithLifecycle()
    val activeOnlineGame by (onlineVm?.activeGameDoc ?: MutableStateFlow(null)).collectAsStateWithLifecycle()
    val onlineChat by (onlineVm?.activeGameChat ?: MutableStateFlow(emptyList())).collectAsStateWithLifecycle()
    val onlineRatingDelta by (onlineVm?.lastRatingDelta ?: MutableStateFlow(null)).collectAsStateWithLifecycle()
    val onlineRatingHistory by (onlineVm?.ratingHistory ?: MutableStateFlow(emptyList())).collectAsStateWithLifecycle()
    val playerSearchResults by (onlineVm?.playerSearchResults ?: MutableStateFlow(emptyList())).collectAsStateWithLifecycle()
    val tournamentsState by (onlineVm?.tournaments ?: MutableStateFlow(UiState.Loading)).collectAsStateWithLifecycle()
    val tournamentEntries by (onlineVm?.selectedTournamentEntries ?: MutableStateFlow(emptyList())).collectAsStateWithLifecycle()
    val clubsState by (onlineVm?.clubs ?: MutableStateFlow(UiState.Loading)).collectAsStateWithLifecycle()
    val teamsState by (onlineVm?.teams ?: MutableStateFlow(UiState.Loading)).collectAsStateWithLifecycle()
    val liveWatchState by (onlineVm?.liveWatchGames ?: MutableStateFlow(UiState.Loading)).collectAsStateWithLifecycle()
    val leaderboardState by (onlineVm?.leaderboard ?: MutableStateFlow(UiState.Loading)).collectAsStateWithLifecycle()
    val friendshipsState by (onlineVm?.friendships ?: MutableStateFlow(UiState.Loading)).collectAsStateWithLifecycle()
    val threadsState by (onlineVm?.messageThreads ?: MutableStateFlow(UiState.Loading)).collectAsStateWithLifecycle()
    val directMessages by (onlineVm?.directMessages ?: MutableStateFlow(emptyList())).collectAsStateWithLifecycle()
    val publicStudiesState by (onlineVm?.publicStudies ?: MutableStateFlow(UiState.Loading)).collectAsStateWithLifecycle()
    val onlineBroadcasts by (onlineVm?.broadcasts ?: MutableStateFlow(emptyList())).collectAsStateWithLifecycle()
    val onlineTv by (onlineVm?.tvChannels ?: MutableStateFlow(emptyList())).collectAsStateWithLifecycle()
    val onlineExtPlayer by (onlineVm?.externalPlayerSummary ?: MutableStateFlow(null)).collectAsStateWithLifecycle()
    val adminReports by (onlineVm?.adminReports ?: MutableStateFlow(emptyList())).collectAsStateWithLifecycle()
    val onlineDailyPuzzleState by (onlineVm?.dailyPuzzleState ?: MutableStateFlow(UiState.Loading)).collectAsStateWithLifecycle()
    val onlineDailyPuzzleSolved by (onlineVm?.dailyPuzzleSolvedToday ?: MutableStateFlow(false)).collectAsStateWithLifecycle()

    fun refreshOfflineOrOnlineDailyPuzzle() {
        if (onlineVm != null) {
            onlineVm.refreshDailyPuzzle()
            return
        }
        scope.launch {
            val todayKey = java.text.SimpleDateFormat("yyyy-MM-dd", Locale.US).format(java.util.Date())
            val remote = externalApis.fetchLichessDailyPuzzle().getOrNull()
            if (remote != null) {
                offlineDailyPuzzle = DailyPuzzleDoc(
                    id = remote.id,
                    puzzleDate = todayKey,
                    title = remote.title,
                    fen = remote.fen,
                    solutionUci = remote.solutionUci,
                    rating = remote.rating,
                    themes = remote.themes,
                    hint = remote.hint,
                    explanation = remote.explanation,
                )
            } else {
                val pool = PuzzlesAndLessonsCatalog.OFFLINE_PUZZLES
                val daySeed = (System.currentTimeMillis() / 86_400_000L).toInt().coerceAtLeast(0)
                val fallback = pool[daySeed % pool.size]
                offlineDailyPuzzle = DailyPuzzleDoc(
                    id = fallback.id,
                    puzzleDate = todayKey,
                    title = fallback.title,
                    fen = fallback.fen,
                    solutionUci = fallback.solutionUci,
                    rating = fallback.rating,
                    themes = fallback.themes,
                    hint = fallback.hint,
                    explanation = fallback.explanation,
                )
            }
        }
    }

    LaunchedEffect(onlineVm == null) {
        if (onlineVm == null && offlineDailyPuzzle == null) {
            refreshOfflineOrOnlineDailyPuzzle()
        }
    }

    LaunchedEffect(onlineStatusMsg) {
        val msg = onlineStatusMsg ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        onlineVm?.clearStatusMessage()
    }

    LaunchedEffect(activeOnlineGame?.id) {
        if (activeOnlineGame != null) selectedTab = 1
    }

    BackHandler(enabled = showSettings || showMusicPlayer || showNewsReader || selectedTab != 0) {
        when {
            showMusicPlayer -> showMusicPlayer = false
            showNewsReader -> showNewsReader = false
            showSettings -> showSettings = false
            else -> selectedTab = 0
        }
    }

    if (showMusicPlayer) {
        MusicPlayerScreen(
            musicState = musicState,
            musicManager = musicManager,
            settings = settings,
            onAddPickedTracks = { picked ->
                scope.launch {
                    picked.forEach { track -> localRepo.saveMusicTrack(track) }
                }
            },
            onDeleteTrack = { id ->
                scope.launch { localRepo.deleteMusicTrack(id) }
            },
            onMusicEnabledChange = { scope.launch { settingsRepo.setMusicEnabled(it) } },
            onMusicVolumeChange = { scope.launch { settingsRepo.setMusicVolume(it) } },
            onMusicScopeChange = { sc, en -> scope.launch { settingsRepo.setMusicScope(sc, en) } },
            onLowMemAudioChange = { scope.launch { settingsRepo.setLowMemoryAudioMode(it) } },
            onBack = { showMusicPlayer = false },
        )
        return
    }

    if (showNewsReader) {
        ChessNewsScreen(
            cachedNews = cachedNews,
            externalApis = externalApis,
            onSaveCachedNews = { items -> scope.launch { localRepo.saveCachedNews(items) } },
            onClearNewsCache = { scope.launch { localRepo.clearNewsCache() } },
            onBack = { showNewsReader = false },
        )
        return
    }

    if (showSettings) {
        SettingsAndAboutScreen(
            settings = settings,
            isLowRamDevice = settingsRepo.isDeviceLowRam,
            onBack = { showSettings = false },
            onDarkThemeChange = { scope.launch { settingsRepo.setDarkTheme(it) } },
            onHighContrastChange = { scope.launch { settingsRepo.setHighContrast(it) } },
            onBoardThemeChange = { scope.launch { settingsRepo.setBoardTheme(it) } },
            onPieceStyleChange = { scope.launch { settingsRepo.setPieceStyle(it) } },
            onShowCoordsChange = { scope.launch { settingsRepo.setShowCoordinates(it) } },
            onShowLegalChange = { scope.launch { settingsRepo.setShowLegalMoves(it) } },
            onShowLastMoveChange = { scope.launch { settingsRepo.setShowLastMove(it) } },
            onMoveAnimationChange = { scope.launch { settingsRepo.setMoveAnimation(it) } },
            onReducedAnimationsChange = { scope.launch { settingsRepo.setReducedAnimations(it) } },
            onAnimationSpeedChange = { scope.launch { settingsRepo.setAnimationSpeed(it) } },
            onLowMemoryChange = { scope.launch { settingsRepo.setLowMemoryMode(it) } },
            onAutoQueenChange = { scope.launch { settingsRepo.setAutoQueen(it) } },
            onConfirmMoveChange = { scope.launch { settingsRepo.setConfirmMoves(it) } },
            onPremoveChange = { scope.launch { settingsRepo.setPremoveEnabled(it) } },
            onCoordNotationChange = { scope.launch { settingsRepo.setCoordinateNotation(it) } },
            onSoundChange = { scope.launch { settingsRepo.setSoundEnabled(it) } },
            onSoundVolumeChange = { scope.launch { settingsRepo.setSoundVolume(it) } },
            onSfxFlagChange = { cat, en -> scope.launch { settingsRepo.setSfxFlag(cat, en) } },
            onHapticsChange = { scope.launch { settingsRepo.setHapticsEnabled(it) } },
            onBotVoiceChange = { scope.launch { settingsRepo.setBotVoiceEnabled(it) } },
            onTrainerVoiceChange = { scope.launch { settingsRepo.setTrainerVoiceEnabled(it) } },
            onVoiceVolumeChange = { scope.launch { settingsRepo.setVoiceVolume(it) } },
            onMusicEnabledChange = { scope.launch { settingsRepo.setMusicEnabled(it) } },
            onMusicVolumeChange = { scope.launch { settingsRepo.setMusicVolume(it) } },
            onMusicScopeChange = { sc, en -> scope.launch { settingsRepo.setMusicScope(sc, en) } },
            onLowMemAudioChange = { scope.launch { settingsRepo.setLowMemoryAudioMode(it) } },
            onOpenMusicPlayer = { showMusicPlayer = true },
            onEvalBarChange = { scope.launch { settingsRepo.setShowEvalBar(it) } },
            onBestMoveArrowChange = { scope.launch { settingsRepo.setShowBestMoveArrow(it) } },
            onThreatArrowChange = { scope.launch { settingsRepo.setShowThreatArrow(it) } },
            onAllowBoardArrowsChange = { scope.launch { settingsRepo.setAllowBoardArrows(it) } },
            onEngineDepthChange = { scope.launch { settingsRepo.setEngineDepth(it) } },
            onEngineMultiPvChange = { scope.launch { settingsRepo.setEngineMultiPv(it) } },
            onOpeningBookChange = { scope.launch { settingsRepo.setOpeningRecognitionFlag("book", it) } },
            onOpeningRecogChange = { scope.launch { settingsRepo.setOpeningRecognitionFlag("opening", it) } },
            onGambitRecogChange = { scope.launch { settingsRepo.setOpeningRecognitionFlag("gambit", it) } },
            onEndgameRecogChange = { scope.launch { settingsRepo.setOpeningRecognitionFlag("endgame", it) } },
            onAllowChatChange = { scope.launch { settingsRepo.setAllowChatInGames(it) } },
            onSocialFeedChange = { scope.launch { settingsRepo.setShowSocialFeed(it) } },
            onNotificationsChange = { scope.launch { settingsRepo.setNotificationsEnabled(it) } },
            onFontScaleChange = { scope.launch { settingsRepo.setFontScale(it) } },
            onLanguageChange = { scope.launch { settingsRepo.setLanguage(it) } },
            onClearNewsCache = {
                scope.launch {
                    localRepo.clearNewsCache()
                    snackbarHostState.showSnackbar("Cleared cached chess news articles")
                }
            },
            onAnimationModeChange = { scope.launch { settingsRepo.setAnimationMode(it) } },
            onPerformanceModeChange = { scope.launch { settingsRepo.setPerformanceMode(it) } },
            onVoiceModeChange = { scope.launch { settingsRepo.setVoiceMode(it) } },
            onVoiceSpeedChange = { scope.launch { settingsRepo.setVoiceSpeed(it) } },
            onMoveFeedbackChange = { scope.launch { settingsRepo.setMoveFeedbackEnabled(it) } },
            onPreferredEngineChange = { id -> scope.launch { settingsRepo.setPreferredEngineId(id) } },
            onEngineAddonEnabledChange = { id, en -> scope.launch { settingsRepo.setEngineAddonEnabled(id, en) } },
            onEngineThreadsChange = { th -> scope.launch { settingsRepo.setEngineThreads(th) } },
            onEngineHashMbChange = { mb -> scope.launch { settingsRepo.setEngineHashMb(mb) } },
            onNnueEnabledChange = { en -> scope.launch { settingsRepo.setNnueAddonEnabled(en) } },
            onImportNnueUri = { uri ->
                scope.launch {
                    when (val res = NnueAddonManager.importFromUri(context, uri)) {
                        is NnueImportResult.Success -> {
                            settingsRepo.setNnueAddonProfile(res.profile)
                            snackbarHostState.showSnackbar("Installed NNUE: ${res.profile.fileName}")
                        }
                        is NnueImportResult.Failure -> {
                            snackbarHostState.showSnackbar(res.message)
                        }
                    }
                }
            },
            onRemoveNnueAddon = {
                scope.launch {
                    NnueAddonManager.removeAddon(settings.nnueAddonFilePath)
                    settingsRepo.clearNnueAddon()
                    snackbarHostState.showSnackbar("Removed custom NNUE weights")
                }
            },
            onResetCustomization = {
                scope.launch {
                    settingsRepo.resetBoardAndPieceCustomization()
                    snackbarHostState.showSnackbar("Reset board & piece customization to defaults")
                }
            },
            pingReport = pingReport,
            isPinging = isPinging,
            onRunPingDiagnostics = {
                if (!isPinging) {
                    isPinging = true
                    scope.launch {
                        try {
                            val customUrl = (onlineBackendMode as? OnlineBackendMode.CustomRest)?.session?.serverUrl
                            pingReport = externalApis.measureNetworkPing(customUrl)
                        } finally {
                            isPinging = false
                        }
                    }
                }
            },
        )
        return
    }

    val navItems = listOf(
        Triple(stringResource(R.string.nav_home), Icons.Default.Home, "nav_home"),
        Triple(stringResource(R.string.nav_play), Icons.Default.PlayArrow, "nav_play"),
        Triple(stringResource(R.string.nav_learn), Icons.Default.School, "nav_learn"),
        Triple(stringResource(R.string.nav_analyze), Icons.Default.Assessment, "nav_analyze"),
        Triple(stringResource(R.string.nav_community), Icons.Default.Groups, "nav_hub"),
    )

    fun shareText(title: String, body: String) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title)
            putExtra(Intent.EXTRA_TEXT, body)
        }
        context.startActivity(Intent.createChooser(intent, title))
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        navItems.forEachIndexed { idx, (label, icon, tag) ->
                            NavigationBarItem(
                                selected = selectedTab == idx,
                                onClick = { selectedTab = idx },
                                icon = { Icon(icon, contentDescription = label) },
                                label = { Text(label) },
                                modifier = Modifier.testTag(tag),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                if (useRail) {
                    NavigationRail {
                        navItems.forEachIndexed { idx, (label, icon, tag) ->
                            NavigationRailItem(
                                selected = selectedTab == idx,
                                onClick = { selectedTab = idx },
                                icon = { Icon(icon, contentDescription = label) },
                                label = { Text(label) },
                                modifier = Modifier.testTag(tag),
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    when (selectedTab) {
                        0 -> HomeScreen(
                            isOnline = isOnline,
                            settings = settings,
                            myProfile = myProfile,
                            recentGames = savedGames,
                            activeLocalMoveCount = localGameState.moveHistorySan.size,
                            tournaments = (tournamentsState as? UiState.Success)?.data ?: emptyList(),
                            isMusicPlaying = musicState.isPlaying,
                            onQuickPlayPreset = { tc, variant, mode ->
                                localGameVm.startNewGame(mode, variant, tc, localGameState.humanColor)
                                selectedTab = 1
                            },
                            onNavigateToTab = { selectedTab = it },
                            onOpenPuzzleMode = {
                                trainingVm.selectPuzzleMode(PuzzleMode.DAILY)
                                selectedTab = 2
                            },
                            onOpenReviewForGame = { game ->
                                analysisVm.loadSavedGame(game)
                                selectedTab = 3
                            },
                            onOpenSettings = { showSettings = true },
                            onOpenMusicPlayer = { showMusicPlayer = true },
                            onOpenNewsReader = { showNewsReader = true },
                            onToggleHomeCard = { cardId ->
                                scope.launch { settingsRepo.toggleHomeCard(cardId, settings.hiddenHomeCards) }
                            },
                            onReorderHomeCard = { cardId, delta ->
                                val order = settings.homeCardOrder.toMutableList()
                                val idx = order.indexOf(cardId)
                                val target = idx + delta
                                if (idx >= 0 && target in order.indices) {
                                    order.removeAt(idx)
                                    order.add(target, cardId)
                                    scope.launch { settingsRepo.setHomeCardOrder(order) }
                                }
                            },
                            onSwitchToOnlineSignIn = onSwitchToOnlineSignIn,
                            dailyPuzzle = if (onlineVm != null) (onlineDailyPuzzleState as? UiState.Success)?.data else offlineDailyPuzzle,
                            isDailyPuzzleSolved = if (onlineVm != null) onlineDailyPuzzleSolved else offlineDailySolved,
                            onRefreshDailyPuzzle = { refreshOfflineOrOnlineDailyPuzzle() },
                            onDailyPuzzleAttempted = { date, solved, attempts, secs ->
                                if (onlineVm != null) {
                                    onlineVm.submitDailyPuzzleResult(date, solved, attempts, secs)
                                } else if (solved) {
                                    offlineDailySolved = true
                                }
                                if (solved) {
                                    scope.launch { snackbarHostState.showSnackbar("Daily puzzle solved!") }
                                }
                            },
                            onPlayDailyPuzzleMoveSfx = { isCap, isCheck, isSolved ->
                                val type = when {
                                    isSolved -> ChessSoundType.GAME_END
                                    isCheck -> ChessSoundType.CHECK
                                    isCap -> ChessSoundType.CAPTURE
                                    else -> ChessSoundType.MOVE
                                }
                                soundManager.play(type, settings)
                            },
                        )
                        1 -> PlayScreen(
                            localState = localGameState,
                            settings = settings,
                            isOnline = isOnline,
                            currentUserId = currentUserId,
                            myProfile = myProfile,
                            searchingTicketId = searchingTicketId,
                            activeOnlineGame = activeOnlineGame,
                            onlineChatMessages = onlineChat,
                            onlineRatingDelta = onlineRatingDelta,
                            onlineConnectionState = onlineConnectionState,
                            onReconnectOnline = { onlineVm?.reconnectActiveGame() },
                            onLocalMove = { localGameVm.onUserMove(it) },
                            onQueuePremove = { localGameVm.queuePremove(it) },
                            onClearPremoves = { localGameVm.clearPremoves() },
                            onConfirmMove = { localGameVm.confirmPendingMove() },
                            onCancelConfirmMove = { localGameVm.cancelPendingMove() },
                            onSelectDropPiece = { localGameVm.selectDropPiece(it) },
                            onStartNewLocalGame = { mode, variant, tc, color, bot, botBlack ->
                                localGameVm.startNewGame(mode, variant, tc, color, bot, botBlack)
                            },
                            onToggleBotVsBotPause = { localGameVm.toggleBotVsBotPause() },
                            onStepBotVsBotNext = { localGameVm.stepBotVsBotNext() },
                            onToggleFlip = { localGameVm.toggleFlip() },
                            onToggleClockPause = { localGameVm.toggleClockPause() },
                            onTakeback = { localGameVm.takebackMove() },
                            onRequestHint = { localGameVm.requestHint() },
                            onResignLocal = { localGameVm.resign() },
                            onAgreeDrawLocal = { localGameVm.agreeDraw() },
                            onAnalyzePgn = { pgn ->
                                if (analysisVm.importPgn(pgn)) selectedTab = 3
                            },
                            onShareText = ::shareText,
                            onStartMatchmaking = { v, tc, rated -> onlineVm?.startQuickMatchmaking(v, tc, rated) },
                            onCancelMatchmaking = { onlineVm?.cancelMatchmaking() },
                            onOnlineMove = { m -> onlineVm?.playOnlineMove(m) },
                            onResignOnline = { onlineVm?.resignOnlineGame() },
                            onOfferOnlineDraw = { onlineVm?.offerOnlineDraw() },
                            onSendOnlineChat = { txt -> onlineVm?.sendGameChat(txt) },
                            onCloseOnlineGame = {
                                onlineVm?.clearLastRatingDelta()
                                onlineVm?.closeActiveOnlineGame()
                            },
                            onRequestOnlineSignIn = onSwitchToOnlineSignIn,
                            onJumpToPly = { localGameVm.jumpToPly(it) },
                            onStepFirstMove = { localGameVm.stepFirstMove() },
                            onStepPreviousMove = { localGameVm.stepPreviousMove() },
                            onStepNextMove = { localGameVm.stepNextMove() },
                            onStepLatestMove = { localGameVm.stepLatestMove() },
                            onExportLocalPgn = { localGameVm.exportCurrentPgn() },
                            onImportLocalPgn = { pgn -> localGameVm.importPgnIntoLocalGame(pgn) },
                            onToggleMoveAnimation = { enabled ->
                                scope.launch {
                                    settingsRepo.setMoveAnimation(enabled)
                                    if (enabled && settings.reducedAnimations) {
                                        settingsRepo.setReducedAnimations(false)
                                    }
                                }
                            },
                            onToggleRatedGame = { localGameVm.toggleRatedGame(it) },
                            onToggleMoveFeedback = { scope.launch { settingsRepo.setMoveFeedbackEnabled(it) } },
                            onSaveGameSnapshot = {
                                localGameVm.saveGameSnapshotManually()
                                scope.launch { snackbarHostState.showSnackbar("Saved game snapshot to Archive") }
                            },
                            onSpeakBotDialogue = { localGameVm.speakCurrentBotDialogue() },
                        )
                        2 -> LearnScreen(
                            settings = settings,
                            puzzleState = puzzleState,
                            puzzleCollection = puzzleCollection,
                            puzzleAttempts = puzzleAttempts,
                            lessonProgress = lessonProgress,
                            drillState = drillState,
                            coordState = coordState,
                            endgameState = endgameState,
                            onSelectPuzzleMode = { m, th -> trainingVm.selectPuzzleMode(m, th) },
                            onSelectTheme = { th -> trainingVm.selectThemeFilter(th) },
                            onSelectDifficultyBand = { band -> trainingVm.selectDifficultyBand(band) },
                            onSubmitPuzzleMove = { m -> trainingVm.submitPuzzleMove(m) },
                            onRetryPuzzle = { trainingVm.retryPuzzle() },
                            onNextPuzzle = { trainingVm.nextPuzzle() },
                            onRevealHint = { trainingVm.revealHint() },
                            onRevealSolution = { trainingVm.revealPuzzleSolution() },
                            onToggleBookmarkPuzzle = { trainingVm.toggleBookmarkCurrentPuzzle() },
                            onCreateCustomPuzzle = { title, fen, sol, rating, theme, hint, exp ->
                                trainingVm.createCustomPuzzle(title, fen, sol, rating, theme, hint, exp)
                            },
                            onDeleteCustomPuzzle = { id -> trainingVm.deletePuzzle(id) },
                            onLoadSpecificPuzzle = { pz -> trainingVm.loadSpecificPuzzle(pz) },
                            onCompleteLessonStep = { lesson, step -> trainingVm.markLessonStepCompleted(lesson, step) },
                            onStartDrill = { drill -> trainingVm.startOpeningDrill(drill) },
                            onSubmitDrillMove = { m -> trainingVm.submitDrillMove(m) },
                            onStartCoordTrainer = { fl -> trainingVm.startCoordinateTrainer(fl) },
                            onTapCoordSquare = { sq -> trainingVm.onCoordinateSquareTapped(sq) },
                            onSelectEndgameExercise = { ex -> trainingVm.selectEndgameExercise(ex) },
                            onSubmitEndgameMove = { m -> trainingVm.submitEndgameMove(m) },
                            onUndoEndgameMove = { trainingVm.undoEndgameMove() },
                            onResetEndgameExercise = { trainingVm.resetEndgameExercise() },
                            onToggleEndgameCoach = { en -> trainingVm.toggleEndgameCoachEnabled(en) },
                            onToggleEndgameBestArrow = { trainingVm.toggleEndgameBestMoveArrow() },
                            onAnalyzeEndgameNow = { trainingVm.analyzeEndgamePositionNow() },
                            onToggleMoveAnimation = { enabled ->
                                scope.launch {
                                    settingsRepo.setMoveAnimation(enabled)
                                    if (enabled && settings.reducedAnimations) {
                                        settingsRepo.setReducedAnimations(false)
                                    }
                                }
                            },
                            onPracticeEndgameInPlay = { fen ->
                                val parsedColor = ChessBoardState.fromFen(fen).getOrNull()?.sideToMove
                                    ?: com.example.chess.PieceColor.WHITE
                                localGameVm.startNewGame(
                                    mode = PlayMode.VS_BOT,
                                    variant = ChessVariant.STANDARD,
                                    timeControl = localGameState.timeControl,
                                    humanColor = parsedColor,
                                    customInitialFen = fen,
                                )
                                selectedTab = 1
                            },
                        )
                        3 -> AnalyzeScreen(
                            state = analysisState,
                            settings = settings,
                            isOnline = isOnline,
                            savedGames = savedGames,
                            studies = studies,
                            collections = collections,
                            onPlayMove = { analysisVm.playMove(it) },
                            onToggleEngine = { analysisVm.toggleEngine() },
                            onToggleFlip = { analysisVm.toggleFlip() },
                            onJumpStart = { analysisVm.jumpToStart() },
                            onStepBack = { analysisVm.stepBack() },
                            onStepForward = { analysisVm.stepForward() },
                            onJumpEnd = { analysisVm.jumpToEnd() },
                            onJumpToPly = { analysisVm.jumpToPly(it) },
                            onSelectNode = { analysisVm.selectNode(it) },
                            onToggleAutoplay = { analysisVm.toggleAutoplay() },
                            onSetComment = { analysisVm.setComment(it) },
                            onToggleNag = { analysisVm.toggleNag(it) },
                            onToggleCircleSquare = { analysisVm.toggleUserCircle(it) },
                            onToggleUserArrow = { f, t -> analysisVm.toggleUserArrow(f, t) },
                            onClearAnnotations = { analysisVm.clearUserAnnotations() },
                            onRunUciCommand = { cmd -> analysisVm.runUciCommand(cmd) },
                            onRunUciBenchmark = { analysisVm.runUciBenchmarkHere() },
                            onRestartUciEngine = { analysisVm.restartUciEngine() },
                            onSaveCurrentAsPuzzle = { t, sol, th, r, h ->
                                analysisVm.saveCurrentPositionAsPuzzle(t, sol, th, r, h)
                            },
                            onRunFullReview = { analysisVm.runFullGameReview() },
                            onFetchExplorer = { analysisVm.fetchOnlineExplorer(it) },
                            onQueryTablebase = { analysisVm.queryEndgameTablebase() },
                            onLoadFen = { analysisVm.loadFen(it) },
                            onImportPgn = { analysisVm.importPgn(it) },
                            onExportPgn = { analysisVm.exportPgn() },
                            onSaveStudy = { t, d -> analysisVm.saveAsLocalStudy(t, d) },
                            onPublishStudyCloud = { t, d, pgn -> onlineVm?.publishStudy(t, d, pgn) },
                            onLoadSavedGame = { analysisVm.loadSavedGame(it) },
                            onToggleFavoriteGame = { g ->
                                scope.launch { localRepo.saveGame(g.copy(favorite = !g.favorite)) }
                            },
                            onDeleteGame = { id -> scope.launch { localRepo.deleteGame(id) } },
                            onCreateCollection = { name, desc ->
                                scope.launch { localRepo.saveCollection(CollectionEntity(UUID.randomUUID().toString(), name, desc)) }
                            },
                            onPlayFromPosition = { fen ->
                                localGameVm.startNewGame(
                                    mode = PlayMode.VS_BOT,
                                    variant = ChessVariant.STANDARD,
                                    timeControl = localGameState.timeControl,
                                    humanColor = com.example.chess.PieceColor.WHITE,
                                    customInitialFen = fen,
                                )
                                selectedTab = 1
                            },
                            onShareText = ::shareText,
                            onStopEngine = { analysisVm.stopEngine() },
                            onStopEngineService = { analysisVm.stopEngineServiceProcess() },
                            onFetchCloudStockfish = { analysisVm.fetchCloudStockfishEval() },
                            onSetAutoplaySpeed = { analysisVm.setAutoplaySpeed(it) },
                            geminiCoachState = geminiCoachState,
                            geminiStructuredState = geminiStructuredState,
                            geminiMessages = geminiMessages,
                            onGeminiExplainPosition = {
                                val fen = analysisState.currentNode.state.toFen()
                                val moves = analysisState.rootNode.mainLine().joinToString(" ") { it.san }
                                val evalSummary = analysisState.engineLines.firstOrNull()?.let {
                                    "Eval ${it.formattedScore} (depth ${it.depth}): ${it.pvSan.take(5).joinToString(" ")}"
                                }.orEmpty()
                                geminiCoachVm.explainPositionStream(fen, moves, evalSummary)
                            },
                            onGeminiSuggestBestMove = {
                                val fen = analysisState.currentNode.state.toFen()
                                val moves = analysisState.rootNode.mainLine().joinToString(" ") { it.san }
                                val evalSummary = analysisState.engineLines.firstOrNull()?.let {
                                    "Eval ${it.formattedScore} (depth ${it.depth}): ${it.pvSan.take(5).joinToString(" ")}"
                                }.orEmpty()
                                geminiCoachVm.suggestBestMoveAndPlan(fen, moves, evalSummary)
                            },
                            onGeminiStructuredPlan = {
                                val fen = analysisState.currentNode.state.toFen()
                                val moves = analysisState.rootNode.mainLine().joinToString(" ") { it.san }
                                val evalSummary = analysisState.engineLines.firstOrNull()?.let {
                                    "Eval ${it.formattedScore} (depth ${it.depth}): ${it.pvSan.take(5).joinToString(" ")}"
                                }.orEmpty()
                                geminiCoachVm.generateStructuredPlan(fen, moves, evalSummary)
                            },
                            onGeminiAskQuestion = { question ->
                                val fen = analysisState.currentNode.state.toFen()
                                val moves = analysisState.rootNode.mainLine().joinToString(" ") { it.san }
                                val evalSummary = analysisState.engineLines.firstOrNull()?.let {
                                    "Eval ${it.formattedScore} (depth ${it.depth}): ${it.pvSan.take(5).joinToString(" ")}"
                                }.orEmpty()
                                geminiCoachVm.askFollowUpQuestion(fen, moves, evalSummary, question)
                            },
                            onGeminiReset = { geminiCoachVm.resetSession() },
                        )
                        else -> CommunityHubScreen(
                            isOnline = isOnline,
                            currentUserId = currentUserId,
                            isAdmin = onlineIsAdmin,
                            settings = settings,
                            myProfile = myProfile,
                            leaderboardState = leaderboardState,
                            playerSearchResults = playerSearchResults,
                            tournamentsState = tournamentsState,
                            selectedTournamentEntries = tournamentEntries,
                            clubsState = clubsState,
                            teamsState = teamsState,
                            liveWatchState = liveWatchState,
                            friendshipsState = friendshipsState,
                            threadsState = threadsState,
                            directMessages = directMessages,
                            publicStudiesState = publicStudiesState,
                            broadcasts = if (onlineVm != null) onlineBroadcasts else offlineBroadcasts,
                            tvChannels = if (onlineVm != null) onlineTv else offlineTv,
                            externalPlayerSummary = if (onlineVm != null) onlineExtPlayer else offlineExtPlayer,
                            adminReports = adminReports,
                            onRequestSignIn = onSwitchToOnlineSignIn,
                            onOpenSettings = { showSettings = true },
                            onOpenNewsReader = { showNewsReader = true },
                            onSearchPlayers = { q -> onlineVm?.searchPlayers(q) },
                            onCreateTournament = { n, f, v, tc -> onlineVm?.createTournament(n, f, v, tc) },
                            onJoinTournament = { t -> onlineVm?.joinTournament(t) },
                            onSelectTournamentForStandings = { id -> onlineVm?.observeTournamentStandings(id) },
                            onCreateClub = { n, d, c -> onlineVm?.createClub(n, d, c) },
                            onJoinClub = { c -> onlineVm?.joinClub(c) },
                            onCreateTeam = { n, d -> onlineVm?.createTeam(n, d) },
                            onSpectateGame = { gId ->
                                onlineVm?.openOnlineGame(gId)
                                selectedTab = 1
                            },
                            onLoadBroadcastsAndTv = {
                                if (onlineVm != null) {
                                    onlineVm.loadBroadcastsAndTv()
                                } else {
                                    scope.launch {
                                        externalApis.fetchLichessBroadcasts().onSuccess { offlineBroadcasts = it }
                                        externalApis.fetchLichessTvChannels().onSuccess { offlineTv = it }
                                    }
                                }
                            },
                            onChallengeFriend = { uid, name, tc, v -> onlineVm?.challengeFriend(uid, name, tc, v) },
                            onAddFriend = { uid, name -> onlineVm?.addFriend(uid, name) },
                            onAcceptFriend = { id -> onlineVm?.acceptFriend(id) },
                            onBlockFriend = { id -> onlineVm?.blockFriend(id) },
                            onOpenMessageThread = { tid -> onlineVm?.openMessageThread(tid) },
                            onSendDirectMessage = { uid, txt -> onlineVm?.sendDirectMessage(uid, txt) },
                            onSubmitReport = { uid, cat, det -> onlineVm?.submitReport(uid, cat, det) },
                            onLoadAdminReports = { onlineVm?.loadAdminReports() },
                            onResolveReport = { rid, st -> onlineVm?.resolveReport(rid, st) },
                            onUpdateProfile = { name, bio, iso, fide, pub ->
                                scope.launch { settingsRepo.setCountryAndFide(iso, fide) }
                                onlineVm?.updateProfile(name, bio, iso, fide, pub)
                            },
                            onUpdateLocalIdentity = { name, bio ->
                                scope.launch {
                                    settingsRepo.setLocalIdentity(name, bio)
                                    snackbarHostState.showSnackbar("Saved local player profile")
                                }
                            },
                            onUpdateLocalProfileDetails = { user, first, last, bio ->
                                scope.launch {
                                    settingsRepo.setLocalProfileDetails(user, first, last, bio)
                                    snackbarHostState.showSnackbar("Saved player profile")
                                }
                            },
                            onAvatarSelected = { avatarId ->
                                scope.launch { settingsRepo.setLocalAvatarId(avatarId) }
                            },
                            onLookupExternalPlayer = { platform, user ->
                                if (onlineVm != null) {
                                    onlineVm.lookupExternalPlayer(platform, user)
                                } else {
                                    scope.launch {
                                        val res = if (platform == "Lichess") {
                                            externalApis.fetchLichessProfileAndGames(user)
                                        } else {
                                            externalApis.fetchChessComProfileAndGames(user)
                                        }
                                        res.onSuccess { offlineExtPlayer = it }
                                            .onFailure { snackbarHostState.showSnackbar(it.localizedMessage ?: "Lookup failed") }
                                    }
                                }
                            },
                            onImportExternalPgn = { pgn ->
                                if (analysisVm.importPgn(pgn)) selectedTab = 3
                            },
                            onSignOut = onSignOut,
                            onDeleteAccount = {
                                scope.launch {
                                    onDeleteAccount().onFailure { err ->
                                        snackbarHostState.showSnackbar(err.localizedMessage ?: "Delete account failed")
                                    }
                                }
                            },
                            savedGames = savedGames,
                            onOpenSavedGame = { game ->
                                analysisVm.loadSavedGame(game)
                                selectedTab = 3
                            },
                            ratingHistory = onlineRatingHistory,
                        )
                    }
                }
            }
        }
    }
}

private inline fun <reified VM : ViewModel> simpleVmFactory(
    crossinline create: () -> VM,
): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = create() as T
}
