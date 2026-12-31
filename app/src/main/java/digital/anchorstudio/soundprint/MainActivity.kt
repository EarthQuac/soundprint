package digital.anchorstudio.soundprint

import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.expandVertically
import androidx.compose.animation.scaleOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.AnimatedVisibility
import android.os.Bundle
import android.app.Activity
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import java.util.concurrent.atomic.AtomicBoolean
import androidx.lifecycle.lifecycleScope
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.status.SessionStatus
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.view.WindowCompat
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.systemBars
import android.net.Uri
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitCancellation
import androidx.media3.common.Player
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import androidx.work.WorkManager
import androidx.work.WorkInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.Image
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.DateFormat
import java.util.Date

private val soundprintFavoriteRefreshSignal = mutableIntStateOf(0)

internal val SoundprintFontFamily = FontFamily(Font(R.font.inter_tight_variable))
internal val SoundprintShapes = Shapes(
    extraSmall = RoundedCornerShape(14.dp),
    small = RoundedCornerShape(18.dp),
    medium = RoundedCornerShape(24.dp),
    large = RoundedCornerShape(30.dp),
    extraLarge = RoundedCornerShape(34.dp)
)

internal data class SoundprintPalette(
    val background: Color,
    val foreground: Color,
    val surface: Color,
    val surface2: Color,
    val primary: Color,
    val muted: Color,
    val border: Color,
    val onPrimary: Color,
    val card: Color = surface,
    val shadow: Color = primary.copy(alpha = 0.07f),
    val glow: Color = primary.copy(alpha = 0.045f),
    val iconSurface: Color = surface2,
    val proGold: Color = Color(0xFFE2BE68)
)

internal val LocalSoundprintDarkTheme = compositionLocalOf { true }
internal val LocalSoundprintThemeTokens = staticCompositionLocalOf { LavenderDark }

private val AmberLight = SoundprintPalette(
    background = Color(0xFFFBFAF7), foreground = Color(0xFF17130F),
    surface = Color(0xFFFFFFFF), surface2 = Color(0xFFF2F0EC),
    primary = Color(0xFFDF7A32), muted = Color(0xFF6B655F),
    border = Color(0xFFE0DEDA), onPrimary = Color(0xFF160D07)
)
private val AmberDark = SoundprintPalette(
    background = Color(0xFF0C0A07), foreground = Color(0xFFF3F1EF),
    surface = Color(0xFF161310), surface2 = Color(0xFF201C18),
    primary = Color(0xFFFC9E47), muted = Color(0xFF9C9792),
    border = Color(0xFF694321), onPrimary = Color(0xFF160D07)
)
private val BlueLight = SoundprintPalette(
    background = Color(0xFFFAFCFE), foreground = Color(0xFF0C1723),
    surface = Color(0xFFFFFFFF), surface2 = Color(0xFFEEF4FB),
    primary = Color(0xFF156CDD), muted = Color(0xFF5E6A7A),
    border = Color(0xFFD7DFE8), onPrimary = Color.White
)
private val BlueDark = SoundprintPalette(
    background = Color(0xFF090F1A), foreground = Color(0xFFF1F6FA),
    surface = Color(0xFF121B29), surface2 = Color(0xFF1A2435),
    primary = Color(0xFF59AAF8), muted = Color(0xFF99A6B4),
    border = Color(0xFF31557D), onPrimary = Color(0xFF0A121F)
)
private val EmeraldLight = SoundprintPalette(
    background = Color(0xFFF6FCF7), foreground = Color(0xFF0C1F17),
    surface = Color(0xFFFFFFFF), surface2 = Color(0xFFEBF5EE),
    primary = Color(0xFF007852), muted = Color(0xFF5C6E65),
    border = Color(0xFFD7E1DA), onPrimary = Color(0xFFF4FAF5)
)
private val EmeraldDark = SoundprintPalette(
    background = Color(0xFF05130E), foreground = Color(0xFFEDF4EE),
    surface = Color(0xFF0A1C16), surface2 = Color(0xFF10271F),
    primary = Color(0xFF5ACA94), muted = Color(0xFF99AA9E),
    border = Color(0xFF2D6049), onPrimary = Color(0xFF0B1E15)
)
private val MonoLight = SoundprintPalette(
    background = Color(0xFFF8F8F8), foreground = Color(0xFF121212),
    surface = Color.White, surface2 = Color(0xFFF0F0F0),
    primary = Color(0xFF1F1F1F), muted = Color(0xFF696969),
    border = Color(0xFFDBDBDB), onPrimary = Color.White
)
private val MonoDark = SoundprintPalette(
    background = Color(0xFF090909), foreground = Color(0xFFF5F5F5),
    surface = Color(0xFF141414), surface2 = Color(0xFF1D1D1D),
    primary = Color(0xFFE8E8E8), muted = Color(0xFFA4A4A4),
    border = Color(0xFF414141), onPrimary = Color(0xFF141414)
)
private val LavenderLight = SoundprintPalette(
    background = Color(0xFFFAF9FC), foreground = Color(0xFF19171F),
    surface = Color(0xFFFFFFFF), surface2 = Color(0xFFF0EDF6),
    primary = Color(0xFF765CB8), muted = Color(0xFF716C7C),
    border = Color(0xFFE2DDEB), onPrimary = Color.White
)
private val LavenderDark = SoundprintPalette(
    background = Color(0xFF090A0D), foreground = Color(0xFFF5F5F6),
    surface = Color(0xFF14141B), surface2 = Color(0xFF211E2B),
    primary = Color(0xFFC4B5FD), muted = Color(0xFFA5A5B2),
    border = Color(0xFF2A2933), onPrimary = Color(0xFF171321)
)
private val AuroraLight = SoundprintPalette(
    background = Color(0xFFF5FAFA), foreground = Color(0xFF102326),
    surface = Color(0xFFFFFFFF), surface2 = Color(0xFFE5F1F0),
    primary = Color(0xFF087F83), muted = Color(0xFF587174),
    border = Color(0xFFD2E3E1), onPrimary = Color.White
)
private val AuroraDark = SoundprintPalette(
    background = Color(0xFF071719), foreground = Color(0xFFE9FAF7),
    surface = Color(0xFF0E2426), surface2 = Color(0xFF153437),
    primary = Color(0xFF63E0D2), muted = Color(0xFF9AB9B6),
    border = Color(0xFF244548), onPrimary = Color(0xFF06201F)
)
private val SakuraLight = SoundprintPalette(
    background = Color(0xFFFFF8FA), foreground = Color(0xFF2B1721),
    surface = Color(0xFFFFFFFF), surface2 = Color(0xFFF8E8EE),
    primary = Color(0xFFB7436D), muted = Color(0xFF806773),
    border = Color(0xFFEED5DF), onPrimary = Color.White
)
private val SakuraDark = SoundprintPalette(
    background = Color(0xFF1B1018), foreground = Color(0xFFF9EDF3),
    surface = Color(0xFF291824), surface2 = Color(0xFF382333),
    primary = Color(0xFFF29AB8), muted = Color(0xFFC3A8B5),
    border = Color(0xFF4B3345), onPrimary = Color(0xFF29121F)
)

// Vesper pairs deep aubergine with an electric citron accent.
// Its light and dark variants use dedicated tones rather than borrowing another palette.
private val VesperLight = SoundprintPalette(
    background = Color(0xFFF7F8E9), foreground = Color(0xFF241D28),
    surface = Color(0xFFFEFFF6), surface2 = Color(0xFFEEF1D8),
    primary = Color(0xFF657A1D), muted = Color(0xFF6C6E58),
    border = Color(0xFFD9DFC0), onPrimary = Color(0xFFFFFFFF)
)
private val VesperDark = SoundprintPalette(
    background = Color(0xFF100E13), foreground = Color(0xFFF4F2E8),
    surface = Color(0xFF1B1820), surface2 = Color(0xFF28252D),
    primary = Color(0xFFD9F36A), muted = Color(0xFFB4B29F),
    border = Color(0xFF4D5136), onPrimary = Color(0xFF20250D)
)

internal fun soundprintColorScheme(colors: SoundprintPalette, darkTheme: Boolean, selectedPalette: String) =
    (if (darkTheme) darkColorScheme() else lightColorScheme()).copy(
        primary = colors.primary, onPrimary = colors.onPrimary, surfaceTint = colors.primary,
        background = colors.background, onBackground = colors.foreground,
        surface = colors.surface, onSurface = colors.foreground,
        surfaceVariant = colors.surface2, onSurfaceVariant = colors.muted,
        outline = colors.border,
        outlineVariant = if (selectedPalette == "Lavender" && darkTheme) Color(0xFF444746) else colors.border
    )

internal fun palette(name: String, dark: Boolean): SoundprintPalette = when (name) {
    "Blue", "Blue & white" -> if (dark) BlueDark else BlueLight
    "Emerald" -> if (dark) EmeraldDark else EmeraldLight
    "Mono" -> if (dark) MonoDark else MonoLight
    "Lavender" -> if (dark) LavenderDark else LavenderLight
    "Aurora" -> if (dark) AuroraDark else AuroraLight
    "Sakura" -> if (dark) SakuraDark else SakuraLight
    "Vesper" -> if (dark) VesperDark else VesperLight
    else -> if (dark) AmberDark else AmberLight
}

internal enum class HomeLibraryState {
    LOADING, EMPTY, POPULATED;

    companion object {
        fun fromCount(count: Int?) = when (count) {
            null -> LOADING
            0 -> EMPTY
            else -> POPULATED
        }
    }
}

internal fun shouldOfferCustomArtwork(
    trackCount: Int, importing: Boolean, enabled: Boolean, answered: Boolean
): Boolean = trackCount > 0 && !importing && !enabled && !answered

/** Keep a single binding even when Android replaces the Activity while the player is paused. */
internal class SoundprintPlayerViewModel(application: Application) : AndroidViewModel(application) {
    val nowPlayingOpen = mutableStateOf(false)
    val miniPlayerExpanded = mutableStateOf(false)
    val resumeWindowClosed = mutableStateOf(false)
    val connection = SoundprintPlaybackConnection(application, onPlayRequested = {
        miniPlayerExpanded.value = false
        nowPlayingOpen.value = true
    })

    override fun onCleared() {
        connection.close()
    }
}

class MainActivity : ComponentActivity() {
    private companion object {
        // Process-local only. A restored task also consumes the first entry without replaying it.
        val firstEntry = AtomicBoolean(true)
    }

    internal var isColdLaunch = false
        private set

    internal val playerSession by lazy {
        ViewModelProvider(this)[SoundprintPlayerViewModel::class.java]
    }

    private fun cleanupRetiredAudioSeparationData() {
        val app = applicationContext
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO).launch {
            val workManager = WorkManager.getInstance(app)
            runCatching {
                workManager.cancelUniqueWork("soundprint_prime_library_preparation").result.get()
                workManager.cancelAllWorkByTag("soundprint-prime-library").result.get()
            }
            for (attempt in 0 until 20) {
                val active = runCatching { workManager.getWorkInfosByTag("soundprint-prime-library").get() }
                    .getOrDefault(emptyList())
                    .any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.BLOCKED }
                if (!active) break
                delay(250)
            }
            app.getSharedPreferences("soundprint_prime_library", android.content.Context.MODE_PRIVATE)
                .edit().clear().commit()
            java.io.File(app.filesDir, "prime").deleteRecursively()
            app.getSystemService(android.app.NotificationManager::class.java)?.let { manager ->
                manager.cancel(74021)
                manager.cancel(74022)
                manager.cancel(74023)
            }
        }
    }

    private var resultRequest by mutableStateOf<NotificationResultRequest?>(null)
    private var openedResultWorkId: java.util.UUID? = null

    private fun handleResultIntent(intent: Intent) {
        resultRequest = SoundprintNotificationCenter.consumeResultIntent(intent)
        openedResultWorkId = resultRequest?.importWorkId
    }

    private val accountReturnRequestCount = mutableIntStateOf(0)
    private val proCelebrationViewModel by lazy {
        ViewModelProvider(this)[SoundprintProCelebrationViewModel::class.java]
    }

    private fun handleAccountReturnIntent(intent: Intent) {
        if (SoundprintSupabase.callback(intent, "account")) {
            accountReturnRequestCount.intValue += 1
        }
    }

    private fun handleAuthCallback(intent: Intent) {
        val code = SoundprintSupabase.pkceCode(intent) ?: return
        // Do not re-submit or keep the one-time code on Activity recreation.
        intent.setData(null)
        lifecycleScope.launch {
            try {
                SoundprintSupabase.exchangeCode(code)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                SoundprintNotificationCenter.error("Sign-in link unavailable", "Request a new link or use your email code.")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Must run before super.onCreate. The system launch screen is a plain colour with no icon
        // (see Theme.SoundprintStarting), and it hands straight over to SoundprintSplash, so the app
        // icon never flashes before the animation.
        val systemSplash = installSplashScreen()
        systemSplash.setOnExitAnimationListener { it.remove() }
        super.onCreate(savedInstanceState)
        isColdLaunch = firstEntry.getAndSet(false) && savedInstanceState == null
        // Telemetry is strictly opt-in and its exporter runs on the SDK batch worker, never the audio thread.
        SoundprintTelemetry.setEnabled(applicationContext, SoundprintTelemetry.isEnabled(applicationContext))
        // Restore the last server-verified account-bound Pro grant before Compose evaluates gates.
        SoundprintTelemetry.record("app.startup") { SoundprintProGate.restoreCached(applicationContext) }
        SoundprintTimeAwareIntelligence.schedule(applicationContext)
        cleanupRetiredAudioSeparationData()
        handleAccountReturnIntent(intent)
        handleAuthCallback(intent)
        handleResultIntent(intent)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val activityWindow = window
        setContent {
            var showSplash by remember { mutableStateOf(isColdLaunch) }
            Box(Modifier.fillMaxSize().clearOutsideInputFocus()) {
            val preferences = remember { getSharedPreferences("soundprint_native_preferences", MODE_PRIVATE) }
            var backgroundActivityEnabled by remember {
                mutableStateOf(SoundprintListeningPreferences.backgroundActivityEnabled(applicationContext))
            }
            DisposableEffect(applicationContext) {
                val listeningPrefs = SoundprintListeningPreferences.preferences(applicationContext)
                val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    if (key == SoundprintListeningPreferences.KEY_BACKGROUND_ACTIVITY_ENABLED) {
                        backgroundActivityEnabled = SoundprintListeningPreferences.backgroundActivityEnabled(applicationContext)
                    }
                }
                listeningPrefs.registerOnSharedPreferenceChangeListener(listener)
                onDispose { listeningPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
            }
            val themeSettings by SoundprintPreferences.themeSettings(applicationContext).collectAsState(
                initial = SoundprintThemeSettings(
                    preferences.getString("theme", "dark") ?: "dark",
                    preferences.getString("palette", "Lavender") ?: "Lavender"
                )
            )
            val themeMode = themeSettings.themeMode
            val selectedPalette = themeSettings.palette
            var enteredLibrary by rememberSaveable { mutableStateOf(preferences.getBoolean("has_seen_launch_landing", false)) }
            LaunchedEffect(accountReturnRequestCount.intValue) {
                if (accountReturnRequestCount.intValue > 0) {
                    enteredLibrary = true
                    preferences.edit().putBoolean("has_seen_launch_landing", true).apply()
                }
            }
            val libraryRepository = remember { MusicLibraryRepository.getInstance(applicationContext) }
            val libraryManager = remember { MusicLibraryManager.getInstance(applicationContext) }
            LaunchedEffect(preferences, libraryManager) {
                if (!preferences.getBoolean("custom_artwork_pro_migrated_v1", false)) {
                    preferences.edit()
                        .putBoolean("custom_artwork_enabled", false)
                        .putBoolean("custom_artwork_pro_migrated_v1", true)
                        .apply()
                    withContext(Dispatchers.IO) { libraryManager.setCustomArtworkEnabled(false) }
                }
            }
            LaunchedEffect(preferences, libraryManager) {
                if (!preferences.getBoolean("artwork_uri_names_v1", false)) {
                    libraryManager.migrateBundledArtworkUris()
                    preferences.edit().putBoolean("artwork_uri_names_v1", true).apply()
                }
            }
            val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

            fun requestImportNotifications() {
                SoundprintNotificationCenter.requestOnFirstImport(this@MainActivity) { permission ->
                    notificationPermissionLauncher.launch(permission)
                }
            }

            // Only a completed active-track count can determine the Home layout.
            var indexedTrackCount by remember(libraryManager) { mutableStateOf<Int?>(null) }
            val libraryTrackCount = indexedTrackCount ?: 0
            val indexLock = remember(libraryManager) { Mutex() }
            var librarySources by remember { mutableStateOf(emptyList<MusicLibrarySource>()) }
            var libraryStatus by remember { mutableStateOf("Checking your saved music locations…") }
            var watchedFolderUri by remember { mutableStateOf(preferences.getString("watched_folder_uri", null)) }
            var watchedFolderName by remember { mutableStateOf(preferences.getString("watched_folder_name", null)) }
            var folderWatchEnabled by remember { mutableStateOf(preferences.getBoolean("folder_watch_enabled", false)) }
            var folderWatchLastScan by remember { mutableStateOf(preferences.getLong("folder_watch_last_scan", 0L)) }
            var autoAddNewSongs by remember { mutableStateOf(preferences.getBoolean("auto_add_new_songs", false)) }
            var watchedFolderPendingUris by remember {
                mutableStateOf(preferences.getStringSet("watched_folder_pending_uris", emptySet()).orEmpty().toList())
            }
            // Read the shared entitlement state so Founder claims and purchases update
            // the app shell immediately instead of leaving a stale free-tier snapshot.
            val proEntitlementLoaded = SoundprintProGate.isResolved
            val proEntitled = SoundprintProGate.hasPro
            val folderWatchMutex = remember { Mutex() }
            var importUiProgress by remember { mutableStateOf<SoundprintImportUiProgress?>(null) }
            var watchedProgress by remember { mutableStateOf<SoundprintImportUiProgress?>(null) }
            var recoveryProgress by remember { mutableStateOf<SoundprintImportUiProgress?>(null) }
            var linkImportDialogOpen by remember { mutableStateOf(false) }
            LaunchedEffect(resultRequest) {
                val request = resultRequest ?: return@LaunchedEffect
                enteredLibrary = true
                linkImportDialogOpen = false
                if (request.destination == ResultDestination.IMPORT && importUiProgress?.finished == true) {
                    importUiProgress = null
                }
            }
            var homeProAccount by remember { mutableStateOf<String?>(null) }
            var customArtworkOfferOpen by remember(homeProAccount) { mutableStateOf(false) }
            var artworkImportRevision by remember { mutableIntStateOf(0) }
            fun artworkImportCompleted(added: Int) {
                if (added <= 0 || preferences.getBoolean("custom_artwork_enabled", false)) return
                val userId = SoundprintProAccess.currentUserId() ?: return
                if (!SoundprintProGate.hasVerifiedProAccess()) return
                preferences.edit().remove("custom_artwork_offer_seen_$userId").apply()
                artworkImportRevision++
            }
            fun dismissArtworkOffer() {
                homeProAccount?.let { preferences.edit().putBoolean("custom_artwork_offer_seen_$it", true).apply() }
                customArtworkOfferOpen = false
            }
            var queuingImports by remember { mutableIntStateOf(0) }
            val importingMusic = queuingImports > 0 || importUiProgress?.finished == false ||
                watchedProgress != null || recoveryProgress != null
            LaunchedEffect(homeProAccount, libraryTrackCount, importingMusic, artworkImportRevision) {
                val userId = homeProAccount ?: return@LaunchedEffect
                customArtworkOfferOpen = userId == SoundprintProAccess.currentUserId() &&
                    SoundprintProGate.hasVerifiedProAccess() && shouldOfferCustomArtwork(
                        libraryTrackCount, importingMusic,
                        preferences.getBoolean("custom_artwork_enabled", false),
                        preferences.getBoolean("custom_artwork_offer_seen_$userId", false)
                    )
            }
            // Heal songs left without a cover by an interrupted Custom artwork change.
            LaunchedEffect(proEntitlementLoaded, proEntitled, libraryTrackCount) {
                if (proEntitlementLoaded && proEntitled && libraryTrackCount > 0 &&
                    preferences.getBoolean("custom_artwork_enabled", false)
                ) libraryManager.repairMissingArtwork()
            }
            var linkImportText by remember { mutableStateOf("") }
            var pendingUrlImport by remember { mutableStateOf<String?>(null) }
            val scope = rememberCoroutineScope()
            // Serialize startup, worker completions and edits. Keep the last resolved
            // layout visible throughout refreshes, including refreshes of an empty library.
            suspend fun refreshLibraryState(includeSources: Boolean = true) {
                indexLock.withLock {
                    val count = withContext(Dispatchers.IO) { libraryManager.trackCount() }
                    indexedTrackCount = count
                    if (includeSources) {
                        librarySources = withContext(Dispatchers.IO) { libraryRepository.allSources() }
                    }
                }
            }
            LaunchedEffect(libraryManager) {
                // StateFlow emits its current revision immediately, including on a cold start.
                var initial = true
                libraryManager.metadataRevision.collect {
                    refreshLibraryState(includeSources = initial)
                    initial = false
                }
            }
            fun enqueueMusicImport(label: String, enqueue: () -> Unit) {
                queuingImports++
                if (importUiProgress?.finished == true) importUiProgress = null
                scope.launch {
                    try {
                        runCatchingSuspend { withContext(Dispatchers.IO) { enqueue() } }
                            .onSuccess { libraryStatus = "$label queued. Soundprint will keep working if you rotate the phone or leave the app." }
                            .onFailure { libraryStatus = "$label could not be queued. Check the selected file permissions and try again." }
                    } finally {
                        queuingImports--
                    }
                }
                // The worker is independent of the permission result, even on dismissal.
                requestImportNotifications()
            }
            var artworkProgress by remember { mutableStateOf<SoundprintImportUiProgress?>(null) }
            var artworkJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
            fun changeCustomArtwork(enabled: Boolean) {
                if (enabled && !SoundprintProGate.hasVerifiedProAccess()) {
                    SoundprintProGate.lockedFeature = "Custom artwork"
                    return
                }
                preferences.edit().putBoolean("custom_artwork_enabled", enabled).apply()
                artworkJob?.cancel()
                artworkProgress = artworkUiProgress(enabled)
                artworkJob = scope.launch {
                    try {
                        val changed = libraryManager.setCustomArtworkEnabled(enabled) { scan ->
                            // Child updates return to the UI dispatcher and cancel with this request.
                            launch { if (artworkProgress != null) artworkProgress = artworkUiProgress(enabled, scan) }
                        }
                        if (enabled && !SoundprintProGate.hasVerifiedProAccess()) {
                            SoundprintNotificationCenter.warning("Custom artwork requires Pro")
                        } else {
                            SoundprintNotificationCenter.success(
                                if (enabled) "Custom artwork enabled" else "Custom artwork hidden",
                                if (changed == 1) "1 song updated" else "$changed songs updated"
                            )
                        }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        SoundprintNotificationCenter.error("Could not finish updating artwork", "Try again in Settings.")
                    } finally {
                        if (artworkJob === coroutineContext[kotlinx.coroutines.Job]) artworkProgress = null
                    }
                }
            }
            fun startDeviceImport() {
                val artwork = preferences.getBoolean("custom_artwork_enabled", false)
                enqueueMusicImport("Device import") {
                    SoundprintMusicImportQueue.enqueueDevice(applicationContext, artwork)
                }
            }
            val audioLibraryPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                Manifest.permission.READ_MEDIA_AUDIO
            } else {
                Manifest.permission.READ_EXTERNAL_STORAGE
            }
            val audioLibraryPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                if (granted) startDeviceImport()
                else libraryStatus = "Music access was not allowed. You can still add music by choosing a folder or individual audio files."
            }
            suspend fun importPendingWatchedFolderSongs(automatic: Boolean = false): Int = SoundprintTelemetry.recordSuspend("library.import") {
                // A cancelled batch stays available for manual addition, without being
                // silently restarted by the next 30-second watcher tick.
                val excluded = preferences.getStringSet("watch_cancelled_uris", emptySet()).orEmpty()
                val pending = watchedFolderPendingUris.distinct().filterNot { automatic && it in excluded }
                if (pending.isEmpty()) return@recordSuspend 0
                val watchedTreeUri = Uri.parse(watchedFolderUri ?: return@recordSuspend 0)
                var imported = 0
                var updated = 0
                val succeeded = mutableSetOf<String>()
                val cutoffSeconds = SoundprintImportPreferences.importCutoffSeconds(applicationContext)
                val id = java.util.UUID.nameUUIDFromBytes("watch:$watchedTreeUri".toByteArray())
                val gate = MusicImportControl.gate(applicationContext, id)
                var processed = 0
                var cancelled = false
                watchedProgress = preparingImportProgress().copy(workId = id, total = pending.size)
                try {
                    for (batch in pending.asSequence().chunked(SoundprintLimits.BATCH_SIZE)) {
                        if (watchedFolderUri != watchedTreeUri.toString()) break
                        val scan = withContext(Dispatchers.IO + gate) {
                            libraryRepository.importDiscoveredWatchedFolderFiles(watchedTreeUri, batch.map { Uri.parse(it) }, cutoffSeconds) { scan ->
                                watchedProgress = scan.asImportProgress(id).copy(total = pending.size,
                                    visited = processed + scan.visited, imported = imported + scan.imported)
                            }
                        }
                        val failedUris = scan.errors.mapNotNull { it.uri }.toSet()
                        // An unattributed failure must not silently discard pending selections.
                        if (scan.errorCount == scan.errors.size && scan.errors.none { it.uri == null }) {
                            succeeded.addAll(batch.filterNot { it in failedUris })
                        }
                        imported += scan.imported
                        updated += scan.updated
                        processed += batch.size
                    }
                } catch (_: ImportCancelled) {
                    cancelled = true
                    preferences.edit().putStringSet("watch_cancelled_uris", (excluded + pending) - succeeded).apply()
                } finally {
                    watchedProgress = null
                    // Retain a pause across activity recreation, including automatic checks.
                    if (MusicImportControl.current(applicationContext, id) != ImportCommand.PAUSE) {
                        MusicImportControl.clear(applicationContext, id)
                    }
                }
                if (!automatic && !cancelled) preferences.edit().remove("watch_cancelled_uris").apply()
                if (watchedFolderUri == watchedTreeUri.toString()) {
                    val remaining = watchedFolderPendingUris.filterNot { it in succeeded }
                    watchedFolderPendingUris = remaining
                    preferences.edit().putStringSet("watched_folder_pending_uris", remaining.toSet()).apply()
                }
                artworkImportCompleted(imported)
                if (cancelled || imported > 0 || updated > 0) {
                    withContext(Dispatchers.IO) { libraryManager.notifyLibraryImported() }
                }
                refreshLibraryState()
                if (cancelled) SoundprintNotificationCenter.info("Music import was cancelled.")
                if (cancelled) -1 else imported
            }
            fun enqueueAudioLinkImport(url: String, useArtwork: Boolean = false) {
                val allowed = useArtwork && SoundprintProGate.hasVerifiedProAccess()
                if (allowed) preferences.edit().putBoolean("custom_artwork_enabled", true).apply()
                enqueueMusicImport("Link import") {
                    SoundprintMusicImportQueue.enqueueUrl(applicationContext, url, allowed)
                }
            }
            fun requestArtworkImport(enqueue: (Boolean) -> Unit) {
                // Logged-out imports never show an artwork upsell or enable generated covers.
                if (!SoundprintProAccess.hasSession()) {
                    enqueue(false)
                    return
                }
                // Verify the signed-in account for each import. The cached gate can still
                // reflect a previous account/session while auth restoration is completing.
                scope.launch {
                    val status = runCatchingSuspend { SoundprintProAccess.refresh() }.getOrNull()
                    if (!SoundprintProAccess.hasSession()) {
                        enqueue(false)
                    } else if (status != null) {
                        if (SoundprintProAccess.currentUserId() != status.accountId) {
                            enqueue(false)
                            return@launch
                        }
                        SoundprintProGate.updateEntitlement(status)
                        // Import immediately. Home offers missing covers after songs are indexed.
                        enqueue(status.hasPro && preferences.getBoolean("custom_artwork_enabled", false))
                    } else {
                        // Offline or the server is unreachable: keep the last verified state and the
                        // user's saved Custom artwork choice instead of revoking anything.
                        val cachedPro = SoundprintProGate.isResolved && SoundprintProGate.hasPro
                        enqueue(cachedPro && preferences.getBoolean("custom_artwork_enabled", false))
                    }
                }
            }
            val legacyStoragePermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                val url = pendingUrlImport
                pendingUrlImport = null
                if (granted && url != null) requestArtworkImport { useArtwork -> enqueueAudioLinkImport(url, useArtwork) }
                else if (url != null) libraryStatus = "Storage permission is needed to save linked audio on this Android version."
            }
            val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
                if (uri != null) requestArtworkImport { useArtwork ->
                    enqueueMusicImport("Folder import") {
                        SoundprintMusicImportQueue.enqueueFolder(applicationContext, uri, useArtwork)
                    }
                }
            }
            val watchedFolderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
                if (uri != null && proEntitlementLoaded && proEntitled) {
                    runCatching {
                        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    watchedFolderUri = uri.toString()
                    watchedFolderName = DocumentFile.fromTreeUri(applicationContext, uri)?.name ?: "Music folder"
                    folderWatchEnabled = true
                    folderWatchLastScan = 0L
                    preferences.edit()
                        .putString("watched_folder_uri", uri.toString())
                        .putString("watched_folder_name", watchedFolderName)
                        .putBoolean("folder_watch_enabled", true)
                        .putLong("folder_watch_last_scan", 0L)
                        .apply()
                    // Selecting a watched folder must register the source only.
                    // The watcher performs discovery and queues only genuinely new songs.
                    libraryStatus = "Folder watch enabled. Checking for songs that are not already in your library.";
                }
            }
            val singleFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
                if (uri != null) requestArtworkImport { useArtwork ->
                    enqueueMusicImport("File import") {
                        SoundprintMusicImportQueue.enqueueFiles(applicationContext, listOf(uri), useArtwork)
                    }
                }
            }
            val filesPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
                if (uris.isNotEmpty()) requestArtworkImport { useArtwork ->
                    enqueueMusicImport("File import") {
                        SoundprintMusicImportQueue.enqueueFiles(applicationContext, uris, useArtwork)
                    }
                }
            }
            val backupSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
                if (uri != null) scope.launch {
                    val result = runCatchingSuspend {
                        withContext(Dispatchers.IO) {
                            contentResolver.openOutputStream(uri)?.use { libraryManager.writeBackup(it) }
                                ?: error("Android could not create the backup file.")
                        }
                    }
                    libraryStatus = result.fold({ "Library backup saved." }, { "Backup failed: ${it.message ?: "Unknown error"}" })
                }
            }
            var pendingBackupRestoreUri by remember { mutableStateOf<Uri?>(null) }
            val backupOpener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                if (uri != null) pendingBackupRestoreUri = uri
            }
            LaunchedEffect(Unit) {
                WorkManager.getInstance(applicationContext)
                    .getWorkInfosForUniqueWorkFlow("soundprint_music_import_queue")
                    .collect { workInfos ->
                        if (workInfos.isNotEmpty()) {
                            val active = workInfos.lastOrNull { it.state == WorkInfo.State.RUNNING }
                                ?: workInfos.firstOrNull { it.state == WorkInfo.State.ENQUEUED }
                                ?: workInfos.firstOrNull { !it.state.isFinished }
                            if (active != null) {
                                val data = active.progress
                                importUiProgress = SoundprintImportUiProgress(
                                    stage = data.getString(SoundprintMusicImportQueue.PROGRESS_STAGE)
                                        ?: if (active.state == WorkInfo.State.ENQUEUED) "Queued" else "Preparing",
                                    currentTitle = data.getString(SoundprintMusicImportQueue.PROGRESS_TITLE).orEmpty(),
                                    total = data.getInt(SoundprintMusicImportQueue.PROGRESS_TOTAL, 0),
                                    visited = data.getInt(SoundprintMusicImportQueue.PROGRESS_VISITED, 0),
                                    imported = data.getInt(SoundprintMusicImportQueue.PROGRESS_IMPORTED, 0),
                                    updated = data.getInt(SoundprintMusicImportQueue.PROGRESS_UPDATED, 0),
                                    skipped = data.getInt(SoundprintMusicImportQueue.PROGRESS_SKIPPED, 0),
                                    errors = data.getInt(SoundprintMusicImportQueue.PROGRESS_ERRORS, 0),
                                    workId = active.id,
                                    waiting = active.state == WorkInfo.State.ENQUEUED,
                                    fromLink = SoundprintMusicImportQueue.LINK_TAG in active.tags
                                )
                                libraryStatus = "Music import is running in the background. You can safely leave Soundprint."
                            } else {
                                if (importUiProgress?.finished != true) importUiProgress = null
                                // WorkManager does not promise insertion order for unique work chains.
                                val latest = workInfos.asReversed().maxByOrNull { work ->
                                    work.tags.firstOrNull { it.startsWith("import_time:") }
                                        ?.substringAfter(':')?.toLongOrNull() ?: 0L
                                } ?: return@collect
                                val seenBefore = preferences.getString("last_handled_import_work", null) == latest.id.toString()
                                if (!seenBefore) preferences.edit().putString("last_handled_import_work", latest.id.toString()).apply()
                                if (!seenBefore && latest.outputData.getBoolean("cancelled", false)) {
                                    refreshLibraryState()
                                    libraryStatus = "Music import was cancelled."
                                    return@collect
                                }
                                if (!seenBefore && latest.state == WorkInfo.State.SUCCEEDED) {
                                    artworkImportCompleted(latest.outputData.getInt("imported", 0))
                                }
                                // A tapped import has a persistent results card on Songs.
                                if (latest.id == openedResultWorkId) {
                                    refreshLibraryState()
                                    return@collect
                                }
                                when (if (seenBefore) null else latest.state) {
                                    WorkInfo.State.SUCCEEDED -> {
                                        refreshLibraryState()
                                        val output = latest.outputData
                                        libraryStatus = "Import complete: ${output.getInt("imported", 0)} added, ${output.getInt("updated", 0)} updated, ${output.getInt("skipped", 0)} skipped, ${output.getInt("errors", 0)} errors."
                                        importUiProgress = finishedImportProgress(output)
                                    }
                                    WorkInfo.State.FAILED -> libraryStatus = "Music import failed: ${latest.outputData.getString("error") ?: "Open the notification for details."}"
                                    WorkInfo.State.CANCELLED -> libraryStatus = "Music import was cancelled."
                                    else -> Unit
                                }
                            }
                        } else {
                            importUiProgress = null
                        }
                    }
            }
            LaunchedEffect(importUiProgress?.finished) {
                if (importUiProgress?.finished == true) {
                    delay(3_000)
                    if (importUiProgress?.finished == true) importUiProgress = null
                }
            }
            LaunchedEffect(Unit) {
                val queuedImports = WorkManager.getInstance(applicationContext)
                    .getWorkInfosForUniqueWorkFlow("soundprint_music_import_queue")
                    .first()
                if (queuedImports.any { !it.state.isFinished }) {
                    libraryStatus = "Music import is continuing in the background."
                } else {
                    // Opening the app must stay cheap: the database is the library index.
                    // Folder traversal is an explicit user action from Settings/Home > Rescan.
                    SoundprintImportNotifications(applicationContext).dismiss()
                    libraryStatus = "Library ready. Watched folders are checked automatically while Soundprint is open."
                }
            }
            val lifecycleOwner = LocalLifecycleOwner.current
            LaunchedEffect(watchedFolderUri, folderWatchEnabled, autoAddNewSongs, proEntitlementLoaded, proEntitled, backgroundActivityEnabled) {
                if (!proEntitlementLoaded) return@LaunchedEffect
                if (!backgroundActivityEnabled) return@LaunchedEffect
                if (!proEntitled) {
                    if (folderWatchEnabled) {
                        folderWatchEnabled = false
                        preferences.edit().putBoolean("folder_watch_enabled", false).apply()
                    }
                    return@LaunchedEffect
                }
                val watchedUri = watchedFolderUri ?: return@LaunchedEffect
                if (!folderWatchEnabled) return@LaunchedEffect
                while (true) {
                    delay(30_000L)
                    if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) continue
                    if (!SoundprintListeningPreferences.backgroundActivityEnabled(applicationContext)) continue
                    val importsRunning = WorkManager.getInstance(applicationContext)
                        .getWorkInfosForUniqueWorkFlow("soundprint_music_import_queue").first()
                        .any { !it.state.isFinished }
                    if (importsRunning) continue
                    folderWatchMutex.withLock {
                        val result = runCatchingSuspend {
                            withContext(Dispatchers.IO) {
                                libraryRepository.discoverWatchedFolder(Uri.parse(watchedUri))
                            }
                        }
                        result.fold(
                            { scan ->
                                folderWatchLastScan = System.currentTimeMillis()
                                preferences.edit().putLong("folder_watch_last_scan", folderWatchLastScan).apply()
                                val newlyFound = scan.discoveredUris.filterNot { it in watchedFolderPendingUris }
                                if (newlyFound.isNotEmpty()) {
                                    val pending = (watchedFolderPendingUris + newlyFound).distinct()
                                    watchedFolderPendingUris = pending
                                    preferences.edit().putStringSet("watched_folder_pending_uris", pending.toSet()).apply()
                                }
                                if (autoAddNewSongs && watchedFolderPendingUris.isNotEmpty()) {
                                    runCatchingSuspend { importPendingWatchedFolderSongs(automatic = true) }.fold(
                                        { added ->
                                            if (added > 0) libraryStatus = "Folder auto-watch found and auto-added $added new songs."
                                        },
                                        { error ->
                                            libraryStatus = "Auto-add could not import discovered songs: ${error.message ?: "Unknown error"}"
                                        }
                                    )
                                } else if (!autoAddNewSongs && newlyFound.isNotEmpty()) {
                                    libraryStatus = "${newlyFound.size} new songs found in ${watchedFolderName ?: "your watched folder"}. Add them in Settings or turn on Auto-add."
                                }
                            },
                            { error ->
                                libraryStatus = "Folder watch failed: ${error.message ?: "Check folder access."}"
                                if (error is SecurityException) {
                                    folderWatchEnabled = false
                                    preferences.edit().putBoolean("folder_watch_enabled", false).apply()
                                }
                            }
                        )
                    }
                }
            }

            suspend fun scanWatchedFolderNow() {
                if (!proEntitlementLoaded || !proEntitled) return
                val raw = watchedFolderUri ?: return
                val importsRunning = WorkManager.getInstance(applicationContext)
                    .getWorkInfosForUniqueWorkFlow("soundprint_music_import_queue").first()
                    .any { !it.state.isFinished }
                if (importsRunning) {
                    libraryStatus = "A music import is still running. Folder scan will wait until it finishes."
                    return
                }
                folderWatchMutex.withLock {
                    val result = runCatchingSuspend {
                        withContext(Dispatchers.IO) {
                            libraryRepository.discoverWatchedFolder(Uri.parse(raw))
                        }
                    }
                    result.fold(
                        { scan ->
                            folderWatchLastScan = System.currentTimeMillis()
                            preferences.edit().putLong("folder_watch_last_scan", folderWatchLastScan).apply()
                            val newlyFound = scan.discoveredUris.filterNot { it in watchedFolderPendingUris }
                            if (newlyFound.isNotEmpty()) {
                                val pending = (watchedFolderPendingUris + newlyFound).distinct()
                                watchedFolderPendingUris = pending
                                preferences.edit().putStringSet("watched_folder_pending_uris", pending.toSet()).apply()
                            }
                            if (autoAddNewSongs && watchedFolderPendingUris.isNotEmpty()) {
                                runCatchingSuspend { importPendingWatchedFolderSongs(automatic = true) }.fold(
                                    { added -> if (added >= 0) libraryStatus = "Folder scan found and auto-added $added new songs." },
                                    { error -> libraryStatus = "Auto-add could not import discovered songs: ${error.message ?: "Unknown error"}" }
                                )
                            } else {
                                refreshLibraryState()
                                libraryStatus = if (newlyFound.isNotEmpty()) {
                                    "${newlyFound.size} new songs found. Add them here or turn on Auto-add."
                                } else {
                                    "Folder scan complete. No new songs found."
                                }
                            }
                        },
                        { error -> libraryStatus = "Folder scan failed: ${error.message ?: "Unknown error"}" }
                    )
                }
            }

            LaunchedEffect(libraryStatus) {
                val status = libraryStatus.trim()
                if (status.isBlank() ||
                    status.startsWith("Checking your saved music") ||
                    status.startsWith("Library ready") ||
                    status.startsWith("Music import is continuing") ||
                    status.startsWith("Music import is running") ||
                    // The import progress banner already shows "Import queued" at the same spot.
                    status.contains("will keep working if you rotate the phone") ||
                    status.startsWith("Import complete")
                ) return@LaunchedEffect

                val normalized = status.lowercase()
                when {
                    normalized.contains("failed") || normalized.contains("couldn't") ||
                        normalized.contains("could not") || normalized.contains("failure") ->
                        SoundprintNotificationCenter.error(status)
                    normalized.contains("complete") || normalized.contains("saved.") ||
                        normalized.contains("restored") || normalized.contains("removed.") ||
                        normalized.contains("cleared.") ->
                        SoundprintNotificationCenter.success(status)
                    else -> SoundprintNotificationCenter.info(status)
                }
            }

            val darkTheme = when (themeMode) {
                "light" -> false
                "system" -> isSystemInDarkTheme()
                else -> true
            }
            val colors = palette(selectedPalette, darkTheme)
            DisposableEffect(colors.background, darkTheme) {
                val decorView = activityWindow.decorView
                decorView.setBackgroundColor(colors.background.toArgb())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    // Android 15 enforces edge-to-edge for targetSdk 35+. The bars
                    // must be transparent; the window background supplies the color
                    // visible behind the system-bar insets.
                    activityWindow.statusBarColor = android.graphics.Color.TRANSPARENT
                    activityWindow.navigationBarColor = android.graphics.Color.TRANSPARENT
                } else {
                    activityWindow.statusBarColor = colors.background.toArgb()
                    activityWindow.navigationBarColor = colors.background.toArgb()
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    activityWindow.isNavigationBarContrastEnforced = false
                }
                WindowCompat.getInsetsController(activityWindow, decorView).apply {
                    isAppearanceLightStatusBars = !darkTheme
                    isAppearanceLightNavigationBars = !darkTheme
                }
                onDispose { }
            }

            MaterialTheme(
                colorScheme = soundprintColorScheme(colors, darkTheme, selectedPalette),
                shapes = SoundprintShapes
            ) {
                CompositionLocalProvider(
                    LocalSoundprintDarkTheme provides darkTheme,
                    LocalSoundprintThemeTokens provides colors.copy(proGold = if (darkTheme) Color(0xFFE2BE68) else Color(0xFF936200)),
                    LocalTextStyle provides MaterialTheme.typography.bodyMedium.copy(fontFamily = SoundprintFontFamily)
                ) {
                Box(Modifier.fillMaxSize()) {
                SoundprintApp(
                    playerSession = playerSession,
                    libraryManager = libraryManager,
                    accountReturnRequestCount = accountReturnRequestCount.intValue,
                    resultRequest = resultRequest,
                    onResultOpened = { request ->
                        if (request === resultRequest) resultRequest = null
                    },
                    onFounderAccessClaimed = proCelebrationViewModel::onFounderAccessClaimed,
                    onPurchaseAcknowledged = proCelebrationViewModel::onPurchaseAcknowledged,
                    proEntitled = proEntitled,
                    themeMode = themeMode,
                    onThemeModeChange = { mode ->
                        preferences.edit().putString("theme", mode).apply()
                        scope.launch { SoundprintPreferences.setThemeMode(applicationContext, mode) }
                    },
                    selectedPalette = selectedPalette,
                    onPaletteChange = { name ->
                        preferences.edit().putString("palette", name).apply()
                        scope.launch { SoundprintPreferences.setPalette(applicationContext, name) }
                    },
                    enteredLibrary = enteredLibrary,
                    appReady = !showSplash,
                    updatePromptAllowed = !proCelebrationViewModel.showProCelebration &&
                        !customArtworkOfferOpen && !linkImportDialogOpen && pendingBackupRestoreUri == null &&
                        !importingMusic,
                    onEnterLibrary = {
                        enteredLibrary = true
                        preferences.edit().putBoolean("has_seen_launch_landing", true).apply()
                    },
                    indexedTrackCount = indexedTrackCount,
                    onRefreshLibraryIndex = { refreshLibraryState() },
                    librarySources = librarySources,
                    libraryStatus = libraryStatus,
                    watchedFolderName = watchedFolderName,
                    folderWatchEnabled = folderWatchEnabled,
                    folderWatchLastScan = folderWatchLastScan,
                    watchedFolderPendingCount = watchedFolderPendingUris.size,
                    onAddWatchedFolderPending = {
                        if (watchedFolderPendingUris.isNotEmpty()) requestImportNotifications()
                        scope.launch {
                            runCatchingSuspend { folderWatchMutex.withLock { importPendingWatchedFolderSongs() } }.fold(
                                { added -> if (added >= 0) libraryStatus = if (added > 0) "Added $added discovered songs to your library." else "Those discovered songs are already in your library." },
                                { error -> libraryStatus = "Could not add discovered songs: ${error.message ?: "Unknown error"}" }
                            )
                        }
                    },
                    autoAddNewSongs = autoAddNewSongs,
                    onAutoAddNewSongsChange = { enabled ->
                        autoAddNewSongs = enabled
                        preferences.edit().putBoolean("auto_add_new_songs", enabled).apply()
                        if (enabled && watchedFolderPendingUris.isNotEmpty()) {
                            scope.launch {
                                runCatchingSuspend { folderWatchMutex.withLock { importPendingWatchedFolderSongs() } }.fold(
                                    { added -> if (added > 0) libraryStatus = "Auto-add imported $added discovered songs." },
                                    { error -> libraryStatus = "Auto-add could not import discovered songs: ${error.message ?: "Unknown error"}" }
                                )
                            }
                        }
                    },
                    onChooseWatchedFolder = {
                        if (proEntitlementLoaded && proEntitled) watchedFolderPicker.launch(null)
                    },
                    onToggleFolderWatch = { enabled ->
                        if (!enabled || (proEntitlementLoaded && proEntitled)) {
                            folderWatchEnabled = enabled
                            preferences.edit().putBoolean("folder_watch_enabled", enabled).apply()
                        }
                    },
                    onForgetWatchedFolder = {
                        val previousUri = watchedFolderUri
                        val previousName = watchedFolderName
                        val previousEnabled = folderWatchEnabled
                        val previousLastScan = folderWatchLastScan
                        val previousPending = watchedFolderPendingUris
                        watchedFolderUri = null
                        watchedFolderName = null
                        folderWatchEnabled = false
                        folderWatchLastScan = 0L
                        watchedFolderPendingUris = emptyList()
                        preferences.edit().remove("watched_folder_uri").remove("watched_folder_name")
                            .remove("watched_folder_pending_uris")
                            .putBoolean("folder_watch_enabled", false).putLong("folder_watch_last_scan", 0L).apply()
                        SoundprintNotificationCenter.successWithAction("Watched folder forgotten", "Undo") {
                            watchedFolderUri = previousUri
                            watchedFolderName = previousName
                            folderWatchEnabled = previousEnabled
                            folderWatchLastScan = previousLastScan
                            watchedFolderPendingUris = previousPending
                            preferences.edit().apply {
                                if (previousUri == null) remove("watched_folder_uri") else putString("watched_folder_uri", previousUri)
                                if (previousName == null) remove("watched_folder_name") else putString("watched_folder_name", previousName)
                                putBoolean("folder_watch_enabled", previousEnabled)
                                putLong("folder_watch_last_scan", previousLastScan)
                                putStringSet("watched_folder_pending_uris", previousPending.toSet())
                            }.apply()
                            SoundprintNotificationCenter.success("Watched folder restored")
                        }
                    },
                    onScanWatchedFolder = { scope.launch { scanWatchedFolderNow() } },
                    onImportMusic = { folderPicker.launch(null) },
                    // Audio files and ZIP archives only; unrelated documents, images and videos stay hidden.
                    onImportFiles = { filesPicker.launch(arrayOf("audio/*", "application/zip", "application/x-zip-compressed")) },
                    onImportSingle = { singleFilePicker.launch(arrayOf("audio/*", "application/zip", "application/x-zip-compressed")) },
                    onImportLink = { linkImportDialogOpen = true },
                    onChangeCustomArtwork = ::changeCustomArtwork,
                    onRescan = {
                        if (checkSelfPermission(audioLibraryPermission) == PackageManager.PERMISSION_GRANTED) {
                            startDeviceImport()
                        } else {
                            audioLibraryPermissionLauncher.launch(audioLibraryPermission)
                        }
                    },
                    onRemoveSource = { sourceUri ->
                        scope.launch {
                            val snapshot = runCatching {
                                withContext(Dispatchers.IO) { libraryRepository.captureSourceUndoSnapshot(sourceUri) }
                            }.getOrElse {
                                SoundprintNotificationCenter.error("Could not prepare undo", it.message ?: "Music location was not removed.")
                                return@launch
                            }
                            withContext(Dispatchers.IO) { libraryRepository.removeSource(sourceUri, releasePermission = false) }
                            refreshLibraryState()
                            libraryStatus = "Music location removed. Original audio files were not deleted."
                            SoundprintNotificationCenter.successWithAction("Music location removed", "Undo") {
                                scope.launch {
                                    runCatching { withContext(Dispatchers.IO) { libraryRepository.restoreSourceUndoSnapshot(snapshot) } }
                                        .onSuccess {
                                            refreshLibraryState()
                                            SoundprintNotificationCenter.success("Music location restored")
                                        }
                                        .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the music location.") }
                                }
                            }
                        }
                    },
                    onBackup = { backupSaver.launch("soundprint-library-backup.json") },
                    onRestore = { backupOpener.launch(arrayOf("application/json")) },
                    onClearLibrary = {
                        // Keep saved folder/file locations and Android read grants so Rescan can rebuild the library.
                        folderWatchEnabled = false
                        preferences.edit().putBoolean("folder_watch_enabled", false).apply()
                        withContext(Dispatchers.IO) { libraryManager.clearAllLibraryData() }
                        refreshLibraryState()
                        libraryStatus = "Library cleared."
                    },
                    onLibraryRestored = { refreshLibraryState() },
                    onHomeProAccount = { homeProAccount = it }
                )
                // Toast and import progress share one column so they stack instead of overlapping.
                Column(
                    modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SoundprintNotificationHost(showMix = enteredLibrary && proEntitlementLoaded && proEntitled)
                    pendingBackupRestoreUri?.let { backupUri ->
                        SoundprintConfirmationDialog(
                            action = SoundprintConfirmationAction.RESTORE_LIBRARY_BACKUP,
                            itemName = backupUri.lastPathSegment?.substringAfterLast('/') ?: "selected backup",
                            context = SoundprintTabContext.SETTINGS,
                            onDismiss = { pendingBackupRestoreUri = null },
                            onConfirm = {
                                pendingBackupRestoreUri = null
                                scope.launch {
                                    val snapshot = runCatching {
                                        withContext(Dispatchers.IO) { captureSoundprintUndoSnapshot(libraryManager) }
                                    }.getOrElse {
                                        SoundprintNotificationCenter.error("Could not prepare undo", it.message ?: "Backup was not restored.")
                                        return@launch
                                    }
                                    val result = runCatching {
                                        withContext(Dispatchers.IO) {
                                            contentResolver.openInputStream(backupUri)?.use { libraryManager.restoreBackup(it, false) }
                                                ?: error("Android could not open this backup.")
                                        }
                                    }
                                    if (result.isSuccess) {
                                        val scan = runScanWithoutSwallowingCancellation {
                                            val id = java.util.UUID.randomUUID()
                                            recoveryProgress = preparingImportProgress().copy(workId = id)
                                            try {
                                                withContext(Dispatchers.IO + MusicImportControl.gate(applicationContext, id)) {
                                                    libraryRepository.rescanAllSavedSources { recoveryProgress = it.asImportProgress(id) }
                                                }
                                            } catch (_: ImportCancelled) {
                                                null
                                            } finally {
                                                recoveryProgress = null
                                                MusicImportControl.clear(applicationContext, id)
                                            }
                                        }
                                        refreshLibraryState()
                                        libraryStatus = "Backup restored (${result.getOrNull()} records). " +
                                            scan.fold({ if (it == null) "Recovery scan cancelled." else "Recovery scan found ${it.unavailable} unavailable locations." }, { "Recovery scan failed: ${it.message}" })
                                        SoundprintNotificationCenter.successWithAction("Library backup restored", "Undo") {
                                            scope.launch {
                                                runCatching {
                                                    withContext(Dispatchers.IO) { restoreSoundprintUndoSnapshot(libraryManager, snapshot) }
                                                }.onSuccess {
                                                    // The captured snapshot is the complete undo for this restore.
                                                    // Rescanning here could import unrelated device audio and change the library.
                                                    refreshLibraryState()
                                                    SoundprintNotificationCenter.success("Previous library restored")
                                                }.onFailure {
                                                    SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the previous library.")
                                                }
                                            }
                                        }
                                    } else {
                                        libraryStatus = "Restore failed: ${result.exceptionOrNull()?.message ?: "Unknown error"}"
                                        SoundprintNotificationCenter.error("Backup restore failed", result.exceptionOrNull()?.message ?: "Unknown error")
                                    }
                                }
                            }
                        )
                    }
                    val visibleImport = importUiProgress ?: if (queuingImports > 0) preparingImportProgress() else null
                    visibleImport?.takeUnless { it.finished && artworkProgress != null }?.let { progress ->
                        SoundprintImportProgressBanner(
                            progress = progress,
                            onDismiss = { importUiProgress = null },
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                    }
                    watchedProgress?.let { SoundprintImportProgressBanner(it, Modifier.padding(horizontal = 16.dp)) }
                    recoveryProgress?.let { SoundprintImportProgressBanner(it, Modifier.padding(horizontal = 16.dp)) }
                    artworkProgress?.let { progress ->
                        SoundprintImportProgressBanner(progress, Modifier.padding(horizontal = 16.dp))
                    }
                }
                if (linkImportDialogOpen) {
                    SoundprintDialog(
            context = SoundprintTabContext.SETTINGS,
                        title = "Import from link",
                        icon = SoundprintIcons.Link,
                        onDismissRequest = { linkImportDialogOpen = false; linkImportText = "" },
                        subtitle = "Paste a direct link to an audio file. Public MP3, M4A, FLAC, WAV and other supported audio URLs work.",
                        content = {
                            BasicTextField(
                                value = linkImportText,
                                onValueChange = { linkImportText = it },
                                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp))
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.92f), RoundedCornerShape(13.dp))
                                    .padding(14.dp),
                                singleLine = true,
                                textStyle = androidx.compose.ui.text.TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp),
                                decorationBox = { inner ->
                                    Box {
                                        if (linkImportText.isBlank()) Text("https://example.com/song.mp3", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
                                        inner()
                                    }
                                }
                            )
                        },
                        actions = {
                            TextButton(onClick = { linkImportDialogOpen = false; linkImportText = "" }) { Text("Cancel") }
                            TextButton(onClick = {
                                val url = linkImportText.trim()
                                val parsedUrl = Uri.parse(url)
                                if (parsedUrl.scheme != "https" || parsedUrl.host.isNullOrBlank() || parsedUrl.userInfo != null) {
                                    libraryStatus = "Enter a valid HTTPS audio link without credentials."
                                } else if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
                                    checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
                                ) {
                                    pendingUrlImport = url
                                    linkImportDialogOpen = false
                                    linkImportText = ""
                                    legacyStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                                } else {
                                    linkImportDialogOpen = false
                                    linkImportText = ""
                                    requestArtworkImport { useArtwork -> enqueueAudioLinkImport(url, useArtwork) }
                                }
                            }) { Text("Import", fontWeight = FontWeight.SemiBold) }
                        }
                    )
                }
                if (customArtworkOfferOpen && homeProAccount != null && !importingMusic) SoundprintTab(
                    title = "Custom artwork is now available",
                    subtitle = "Your Pro artwork tools are ready",
                    icon = SoundprintIcons.Image,
                    context = SoundprintTabContext.SETTINGS,
                    onDismissRequest = { dismissArtworkOffer() },
                    content = {
                        Text(
                            "Your Pro account includes Soundprint artwork for songs without embedded covers. Enable it for your existing library? Original audio files and embedded covers stay untouched.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                            lineHeight = 19.sp
                        )
                    },
                    actions = listOf(
                        SoundprintTabAction(
                            "Maybe later",
                            onClick = { dismissArtworkOffer() }
                        ),
                        SoundprintTabAction(
                            "Enable artwork",
                            style = SoundprintTabActionStyle.PRIMARY,
                            icon = SoundprintIcons.Image,
                            onClick = {
                                if (homeProAccount == SoundprintProAccess.currentUserId() && SoundprintProGate.hasVerifiedProAccess()) {
                                    dismissArtworkOffer()
                                    changeCustomArtwork(true)
                                } else {
                                    SoundprintProGate.lockedFeature = "Custom artwork"
                                }
                            }
                        )
                    )
                )
                }
                }
            }
            if (proCelebrationViewModel.showProCelebration) {
                SoundprintProCelebration(
                    onContinue = { proCelebrationViewModel.dismiss() },
                    modifier = Modifier.fillMaxSize()
                )
            }
            if (showSplash) SoundprintSplash(onFinished = { showSplash = false })
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAccountReturnIntent(intent)
        handleAuthCallback(intent)
        handleResultIntent(intent)
    }
}

// The result notification can be tapped before the worker has returned Result.success.
// Wait for that exact job, even if a later import has already started.
@Composable
private fun ImportNotificationResult(workId: java.util.UUID, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var progress by remember(workId) { mutableStateOf<SoundprintImportUiProgress?>(null) }
    LaunchedEffect(workId) {
        val work = WorkManager.getInstance(context).getWorkInfoByIdFlow(workId)
            .first { it == null || it.state.isFinished || SoundprintMusicImportQueue.UNIQUE_WORK !in it.tags }
        if (work == null || SoundprintMusicImportQueue.UNIQUE_WORK !in work.tags) {
            onDismiss()
            return@LaunchedEffect
        }
        when (work.state) {
            WorkInfo.State.SUCCEEDED -> progress = finishedImportProgress(work.outputData)
            WorkInfo.State.FAILED -> {
                SoundprintNotificationCenter.error("Music import failed", work.outputData.getString("error"))
                onDismiss()
            }
            else -> onDismiss()
        }
    }
    progress?.let {
        SoundprintImportProgressBanner(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), onDismiss)
    }
}

private fun finishedImportProgress(output: androidx.work.Data) = SoundprintImportUiProgress(
    stage = "Finished",
    fromLink = output.getString("link_title") != null,
    currentTitle = output.getString("link_title").orEmpty(),
    total = 0,
    visited = 0,
    imported = output.getInt("imported", 0),
    updated = output.getInt("updated", 0),
    skipped = output.getInt("skipped", 0),
    errors = output.getInt("errors", 0),
    finished = true
)

private data class TabItem(val label: String, val icon: Int)

private val tabs = listOf(
    TabItem("Home", SoundprintIcons.House),
    TabItem("Songs", SoundprintIcons.EighthNotes),
    TabItem("Albums", SoundprintIcons.Disc3),
    TabItem("Playlists", SoundprintIcons.ListMusic),
    TabItem("Discover", SoundprintIcons.AudioLines)
)

@Composable
private fun SoundprintApp(
    playerSession: SoundprintPlayerViewModel,
    libraryManager: MusicLibraryManager,
    accountReturnRequestCount: Int,
    resultRequest: NotificationResultRequest?,
    onResultOpened: (NotificationResultRequest) -> Unit,
    onFounderAccessClaimed: (String) -> Unit,
    onPurchaseAcknowledged: (String) -> Unit,
    proEntitled: Boolean,
    themeMode: String,
    onThemeModeChange: (String) -> Unit,
    selectedPalette: String,
    onPaletteChange: (String) -> Unit,
    enteredLibrary: Boolean,
    appReady: Boolean,
    updatePromptAllowed: Boolean,
    onEnterLibrary: () -> Unit,
    indexedTrackCount: Int?,
    onRefreshLibraryIndex: suspend () -> Unit,
    librarySources: List<MusicLibrarySource>,
    libraryStatus: String,
    watchedFolderName: String?,
    folderWatchEnabled: Boolean,
    folderWatchLastScan: Long,
    watchedFolderPendingCount: Int,
    onAddWatchedFolderPending: () -> Unit,
    autoAddNewSongs: Boolean,
    onAutoAddNewSongsChange: (Boolean) -> Unit,
    onChooseWatchedFolder: () -> Unit,
    onToggleFolderWatch: (Boolean) -> Unit,
    onForgetWatchedFolder: () -> Unit,
    onScanWatchedFolder: () -> Unit,
    onImportMusic: () -> Unit,
    onImportFiles: () -> Unit,
    onImportSingle: () -> Unit,
    onImportLink: () -> Unit,
    onRescan: () -> Unit,
    onChangeCustomArtwork: (Boolean) -> Unit,
    onRemoveSource: (String) -> Unit,
    onBackup: () -> Unit,
    onRestore: () -> Unit,
    onClearLibrary: suspend () -> Unit,
    onLibraryRestored: suspend () -> Unit,
    onHomeProAccount: (String?) -> Unit
) {
    val appContext = LocalContext.current
    val libraryTrackCount = indexedTrackCount ?: 0
    var nowPlayingOpen by playerSession.nowPlayingOpen
    var miniPlayerExpanded by playerSession.miniPlayerExpanded
    val playbackConnection = playerSession.connection
    var playbackHasMedia by remember { mutableStateOf(playbackConnection.controller?.currentMediaItem != null) }
    // Where the floating player currently sits (fractions of the content area). The full player grows
    // from / shrinks back to this point. A plain array, so updating it never recomposes anything.
    var miniPlayerInset by remember { mutableStateOf(0.dp) }
    val miniAnchor = remember { floatArrayOf(0.9f, 0.92f) }
    val clapScanner = remember { ClapLibraryScanner(appContext, libraryManager) }
    // Root composition scope: survives switching between tabs, Settings and Discover.
    // Long-running app-wide actions must use this, never a page-local rememberCoroutineScope.
    val appScope = rememberCoroutineScope()
    val twinSenseController = remember { TwinSenseScanController(appContext, libraryManager, appScope) }
    DisposableEffect(clapScanner) {
        onDispose { clapScanner.close() }
    }
    LaunchedEffect(enteredLibrary, libraryTrackCount, SoundprintProGate.isResolved, SoundprintProGate.hasPro) {
        if (enteredLibrary && libraryTrackCount > 0 &&
            SoundprintProGate.isResolved && SoundprintProGate.hasPro &&
            clapScanner.autoScanEnabled()
        ) {
            clapScanner.startScanAutomatically()
        } else if (SoundprintProGate.isResolved && !SoundprintProGate.hasPro) {
            // Loading and transient auth/network failures are not revocations.
            clapScanner.pause()
        }
    }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var settingsOpen by remember { mutableStateOf(false) }
    var manageDataOpen by remember { mutableStateOf(false) }
    var accountOpen by remember { mutableStateOf(false) }
    var accountReturnToSignInKey by remember { mutableIntStateOf(0) }
    var accountReturnToPro by remember { mutableStateOf(false) }
    LaunchedEffect(accountReturnRequestCount) {
        if (accountReturnRequestCount > 0) {
            accountReturnToPro = false
            accountOpen = true
            accountReturnToSignInKey += 1
        }
    }
    var reviewListening by rememberSaveable { mutableStateOf(false) }
    var statsOpen by remember { mutableStateOf(false) }
    var recapOpen by remember { mutableStateOf(false) }
    var proOpen by remember { mutableStateOf(false) }
    var proFocusFeature by remember { mutableStateOf<String?>(null) }
    var openSongsRecycleBin by remember { mutableStateOf(false) }
    var returnToSettingsAfterRecycleBin by remember { mutableStateOf(false) }
    val settingsScrollState = rememberScrollState()
    val screenStateHolder = rememberSaveableStateHolder()
    var addMusicDialogOpen by remember { mutableStateOf(false) }
    var proStatus by remember { mutableStateOf(SoundprintProStatus()) }
    var founderAvailability by remember { mutableStateOf<FounderAvailability?>(null) }
    var founderClaimPending by remember { mutableStateOf(false) }
    var proMessage by remember { mutableStateOf<String?>(null) }
    val authSessionState by SoundprintSupabase.client.auth.sessionStatus.collectAsState()

    if (addMusicDialogOpen) SoundprintAddMusicDialog(
        onDismiss = { addMusicDialogOpen = false },
        onChooseFiles = { addMusicDialogOpen = false; onImportFiles() },
        onChooseSingle = { addMusicDialogOpen = false; onImportSingle() },
        onChooseFolder = { addMusicDialogOpen = false; onImportMusic() },
        onImportLink = { addMusicDialogOpen = false; onImportLink() },
        onRescan = { addMusicDialogOpen = false; onRescan() }
    )

    fun enforceFreeTierRestrictions() {
        synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
            SoundprintTimeAwareIntelligence.clearPrivateRecommendations(appContext)
        }
        disableProPlaybackOptions(appContext)
        if (selectedPalette != "Amber" && selectedPalette != "Lavender") onPaletteChange("Lavender")
        if (folderWatchEnabled) onToggleFolderWatch(false)
        // Pro lapsed or signed out: hide generated covers but KEEP the saved "Custom artwork" choice,
        // so it comes back by itself if Pro is active again. Only the user turning it off clears it.
        appContext.getSharedPreferences("soundprint_native_preferences", android.content.Context.MODE_PRIVATE)
            .edit().putBoolean("custom_artwork_stripped", true).apply()
        appScope.launch {
            withContext(Dispatchers.IO) { libraryManager.setCustomArtworkEnabled(false) }
        }
        // Preserve the user's scan preference. The entitlement effect pauses only after Free is confirmed.
    }
    fun rememberVerifiedPro() {
        val nativePrefs = appContext.getSharedPreferences("soundprint_native_preferences", android.content.Context.MODE_PRIVATE)
        // If covers were hidden while Pro was off and the user's choice is still on, put them back.
        if (nativePrefs.getBoolean("custom_artwork_stripped", false)) {
            nativePrefs.edit().putBoolean("custom_artwork_stripped", false).apply()
            if (nativePrefs.getBoolean("custom_artwork_enabled", false)) {
                appScope.launch {
                    withContext(Dispatchers.IO) { libraryManager.setCustomArtworkEnabled(true) }
                }
            }
        }
    }
    suspend fun applyVerifiedPro(status: SoundprintProStatus) {
        if (!SoundprintProAccess.isCurrent(status)) return
        withContext(Dispatchers.IO) { SoundprintProGate.updateEntitlement(status) }
        if (!SoundprintProAccess.isCurrent(status)) return
        proStatus = status
        if (status.hasPro) rememberVerifiedPro() else enforceFreeTierRestrictions()
    }

    val playBilling = rememberPlayBilling(
        (authSessionState as? SessionStatus.Authenticated)?.session?.user?.id,
        proOpen,
        onPurchaseAcknowledged
    ) { applyVerifiedPro(it) }

    suspend fun clearSignedOutPro() {
        withContext(Dispatchers.IO) { SoundprintProGate.updateEntitlement(false) }
        if (SoundprintSupabase.client.auth.sessionStatus.value is SessionStatus.NotAuthenticated) {
            proStatus = SoundprintProStatus()
            enforceFreeTierRestrictions()
        }
    }

    LaunchedEffect(authSessionState) {
        // Bind newly recorded history only after Supabase confirms the authenticated user.
        // Never migrate unowned/offline events across accounts.
        when (val sessionState = authSessionState) {
            is SessionStatus.Authenticated -> {
                val userId = sessionState.session.user?.id
                if (userId.isNullOrBlank()) ListeningStatsSync.onSignedOut(appContext)
                else {
                    ListeningStatsSync.onAuthenticatedAccount(appContext, userId)
                    // A web reset must reach this device even if automatic uploads are disabled.
                    try {
                        SoundprintDataPrivacy.reconcile(appContext, userId)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        // Keep offline playback available. Sync workers check again before uploading.
                    }
                }
            }
            is SessionStatus.NotAuthenticated -> ListeningStatsSync.onSignedOut(appContext)
            // The SDK also enters Initializing on process backgrounding. Preserve
            // the last authenticated history owner and configured background sync.
            else -> Unit
        }
    }
    LaunchedEffect(authSessionState) {
        // Keep the account-bound cached grant while Supabase restores or refreshes auth.
        // A refresh failure is transient and must never be treated as subscription revocation.
        if (authSessionState.isRestoringOrRetrying()) {
            SoundprintProGate.beginVerification()
            return@LaunchedEffect
        }
        if (SoundprintProAccess.hasSession()) {
            val userId = SoundprintProAccess.currentUserId()
            val verifiedUser = SoundprintProGate.cachedAccountId
            if (proStatus.accountId != userId) proStatus = SoundprintProStatus()
            if (verifiedUser != null && userId != null && verifiedUser != userId) {
                // Drop only the previous account's grant. A worker may already have verified the new one.
                withContext(Dispatchers.IO) { SoundprintProGate.clearForAccountChange(verifiedUser) }
            }
            runCatchingSuspend { SoundprintProAccess.refresh() }
                .onSuccess {
                    applyVerifiedPro(it)
                }
                .onFailure {
                    // A network/service failure does not prove expiry. Preserve the complete
                    // same-account cached grant, including Founder/Lifetime artwork permission.
                    SoundprintProGate.beginVerification()
                }
        } else if (SoundprintSupabase.client.auth.sessionStatus.value is SessionStatus.NotAuthenticated) {
            clearSignedOutPro()
        }
    }
    // If the app stayed open through an outage, revalidate quietly when Android
    // reports that internet connectivity has returned. A failed check never clears cache.
    DisposableEffect(appContext) {
        val connectivity = appContext.getSystemService(android.content.Context.CONNECTIVITY_SERVICE)
            as? android.net.ConnectivityManager
        var hadValidatedInternet = connectivity?.activeNetwork?.let { network ->
            connectivity.getNetworkCapabilities(network)?.let { capabilities ->
                capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
        } == true
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(
                network: android.net.Network,
                capabilities: android.net.NetworkCapabilities
            ) {
                val validated = capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                val justReconnected = validated && !hadValidatedInternet
                hadValidatedInternet = validated
                if (justReconnected) {
                    appScope.launch {
                        if (!SoundprintProAccess.hasSession()) return@launch
                        runCatchingSuspend { SoundprintProAccess.refresh() }
                            .onSuccess { status ->
                                applyVerifiedPro(status)
                            }
                            .onFailure {
                                // Connectivity can return before Supabase is reachable.
                                // Preserve the last verified account-bound entitlement.
                                SoundprintProGate.beginVerification()
                            }
                    }
                }
            }

            override fun onLost(network: android.net.Network) {
                hadValidatedInternet = false
            }
        }
        if (connectivity != null) {
            runCatching { connectivity.registerDefaultNetworkCallback(callback) }
        }
        onDispose {
            if (connectivity != null) runCatching { connectivity.unregisterNetworkCallback(callback) }
        }
    }

    LaunchedEffect(proOpen) {
        if (proOpen) {
            proMessage = "Checking spots left..."
            runCatchingSuspend { SoundprintProAccess.refreshFounderAvailability() }
                .onSuccess { availability ->
                    founderAvailability = availability
                    proMessage = null
                }
                .onFailure {
                    proMessage = (it as? ProServiceFailure)?.message ?: "Could not check Founder Access spots. Try again."
                }

            if (SoundprintProAccess.hasSession()) {
                runCatchingSuspend { SoundprintProAccess.refresh() }
                    .onSuccess {
                        applyVerifiedPro(it)
                    }
                    .onFailure {
                        proMessage = (it as? ProServiceFailure)?.message ?: "Could not verify Pro access. Try again."
                    }
            } else if (SoundprintSupabase.client.auth.sessionStatus.value is SessionStatus.NotAuthenticated) {
                clearSignedOutPro()
            }
        }
    }
    // Each Now Playing exit action sets the intended mini-player presentation explicitly.
    var tagEditorOpen by remember { mutableStateOf(false) }
    var tagEditorTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var tagEditorReturnToSettings by remember { mutableStateOf(true) }
    var tagEditorReturnToNowPlaying by remember { mutableStateOf(false) }
    var proReturnDestination by remember { mutableStateOf<String?>(null) }
    var resumePrompt by remember { mutableStateOf<PlaybackResumePrompt?>(null) }
    val playbackQueueStore = remember { PlaybackQueueStore(appContext) }
    var resumeWindowClosed by playerSession.resumeWindowClosed
    fun dismissResumePrompt() {
        resumeWindowClosed = true
        resumePrompt = null
        playbackQueueStore.clearPendingResumePrompt()
    }
    fun acceptResumePrompt(prompt: PlaybackResumePrompt, restart: Boolean) {
        val player = playbackConnection.controller
        resumeWindowClosed = true
        resumePrompt = null
        if (player == null || !player.isConnected || !playbackQueueStore.consumeResumePrompt(prompt, player)) return
        if (restart) player.seekTo(0L)
        player.play()
        nowPlayingOpen = true
    }
    var homeAlbumToOpen by remember { mutableStateOf<String?>(null) }
    // Detail destinations must outlive AnimatedContent replacing a tab with Now Playing.
    var activeAlbumDetailId by remember { mutableStateOf<String?>(null) }
    var activePlaylistDetailId by remember { mutableStateOf<String?>(null) }
    // Smart mixes and smart-playlist detail must survive Now Playing replacing this tab.
    var activeSmartDetailId by remember { mutableStateOf<String?>(null) }
    var activeSmartDetailIntelligence by remember { mutableStateOf(false) }
    var albumsOpenedFromHome by remember { mutableStateOf(false) }

    var scanResultRequest by rememberSaveable { mutableIntStateOf(0) }
    var openedImportId by rememberSaveable { mutableStateOf<java.util.UUID?>(null) }
    fun selectTab(index: Int) {
        // Selecting a destination must dismiss every full-screen overlay.
        manageDataOpen = false
        proOpen = false
        settingsOpen = false
        accountOpen = false
        accountReturnToPro = false
        statsOpen = false
        recapOpen = false
        tagEditorOpen = false
        nowPlayingOpen = false
        if (index == 2) albumsOpenedFromHome = false
        activeAlbumDetailId = null
        activePlaylistDetailId = null
        activeSmartDetailId = null
        activeSmartDetailIntelligence = false
        selectedTab = index
        scanResultRequest = 0
        openedImportId = null
        twinSenseController.resultsRequested = false
    }

    LaunchedEffect(resultRequest, appReady, enteredLibrary) {
        val request = resultRequest ?: return@LaunchedEffect
        if (!appReady || !enteredLibrary) return@LaunchedEffect
        dismissResumePrompt()
        val nextScanRequest = scanResultRequest + 1
        // The full player overlays the current tab. Keep its navigation stack for Back.
        if (request.destination != ResultDestination.NOW_PLAYING) selectTab(request.destination.tab)
        miniPlayerExpanded = false
        addMusicDialogOpen = false
        openSongsRecycleBin = false
        returnToSettingsAfterRecycleBin = false
        when (request.destination) {
            ResultDestination.TWIN_SENSE -> twinSenseController.resultsRequested = true
            ResultDestination.MOOD_SCAN -> scanResultRequest = nextScanRequest
            ResultDestination.IMPORT -> openedImportId = request.importWorkId
            ResultDestination.NOW_PLAYING -> nowPlayingOpen = true
        }
        onResultOpened(request)
    }

    // Modal destinations remember where they came from. This prevents an upsell or
    // editor from discarding Now Playing while the media session keeps running.
    fun openPro(feature: String? = null) {
        proReturnDestination = when {
            nowPlayingOpen -> "now-playing"
            tagEditorOpen -> "tag-editor"
            settingsOpen -> "settings"
            accountOpen -> "account"
            statsOpen -> "stats"
            recapOpen -> "recap"
            else -> null
        }
        proFocusFeature = feature
        miniPlayerExpanded = false
        nowPlayingOpen = false
        tagEditorOpen = false
        settingsOpen = false
        accountOpen = false
        statsOpen = false
        recapOpen = false
        proOpen = true
    }

    fun closePro() {
        proOpen = false
        proFocusFeature = null
        when (proReturnDestination) {
            "now-playing" -> nowPlayingOpen = true
            "tag-editor" -> tagEditorOpen = true
            "settings" -> settingsOpen = true
            "account" -> accountOpen = true
            "stats" -> statsOpen = true
            "recap" -> recapOpen = true
        }
        proReturnDestination = null
    }

    fun closeTagEditor() {
        tagEditorOpen = false
        tagEditorTrack = null
        settingsOpen = tagEditorReturnToSettings
        nowPlayingOpen = tagEditorReturnToNowPlaying
        tagEditorReturnToSettings = false
        tagEditorReturnToNowPlaying = false
    }

    fun closeAccount() {
        accountOpen = false
        if (accountReturnToPro) {
            accountReturnToPro = false
            proOpen = true
        }
    }

    // Keep Android system Back aligned with the app's own screen hierarchy.
    // A nested screen always unwinds first; only the Home/root screen exits.
    BackHandler {
        when {
            // System Back must follow the same path as the Now Playing back button.
            // Opening playback directly does not make the mini-player visible, so restore it
            // explicitly before dismissing the full-screen player.
            nowPlayingOpen -> {
                miniPlayerExpanded = true
                nowPlayingOpen = false
            }
            miniPlayerExpanded -> miniPlayerExpanded = false
            tagEditorOpen -> closeTagEditor()
            proOpen -> closePro()
            recapOpen -> recapOpen = false
            statsOpen -> statsOpen = false
            manageDataOpen -> manageDataOpen = false
            settingsOpen -> settingsOpen = false
            accountOpen -> closeAccount()
            selectedTab != 0 -> selectTab(0)
            else -> (appContext as? Activity)?.finish()
        }
    }

    LaunchedEffect(playbackConnection) {
        while (playbackConnection.controller == null) delay(100)
        val activePlayer = playbackConnection.controller ?: return@LaunchedEffect
        fun syncPlaybackPresence() {
            val hasMedia = activePlayer.currentMediaItem != null && activePlayer.mediaItemCount > 0
            playbackHasMedia = hasMedia
            if (!hasMedia) miniPlayerExpanded = false
        }
        fun syncResumePrompt() {
            if (resumeWindowClosed) {
                playbackQueueStore.clearPendingResumePrompt()
            } else {
                resumePrompt = playbackQueueStore.resumePromptFor(activePlayer)
            }
        }
        syncPlaybackPresence()
        syncResumePrompt()
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(
                        Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_PLAYBACK_STATE_CHANGED
                    )
                ) syncResumePrompt()
            }

            override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
                syncPlaybackPresence()
                // Starting a newly selected queue item opens Now Playing once. Subsequent
                // playback state changes never steal the user's current navigation destination.
                if (mediaItem != null && reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                    nowPlayingOpen = true
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                syncPlaybackPresence()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // Keep the player surface available while paused as long as a current track exists.
                syncPlaybackPresence()
            }

            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                syncPlaybackPresence()
            }
        }
        activePlayer.addListener(listener)
        try { awaitCancellation() } finally { activePlayer.removeListener(listener) }
    }

    CompositionLocalProvider(
        LocalSongActions provides remember(appScope) { SoundprintSongActions(appScope) },
        LocalSoundprintProUiAccess provides SoundprintProUiAccess(
            entitled = SoundprintProGate.isResolved && SoundprintProGate.hasPro,
            canWriteSoundprintArtworkToFile = SoundprintProGate.isResolved && SoundprintProGate.hasPro && SoundprintProGate.canWriteSoundprintArtworkToFile && proStatus.canWriteSoundprintArtworkToFile,
            accessLabel = when {
                proStatus.isFounder -> "Founder"
                proStatus.isLifetime -> "Lifetime"
                proStatus.hasPro -> "Pro"
                else -> "Free"
            }
        ) {
            openPro()
        },
        LocalSoundprintTagEditorNavigation provides SoundprintTagEditorNavigation { track ->
            tagEditorTrack = track
            tagEditorReturnToSettings = false
            tagEditorReturnToNowPlaying = nowPlayingOpen
            settingsOpen = false
            nowPlayingOpen = false
            tagEditorOpen = true
        }
    ) {
    // Once the user starts browsing, a slow restore must not interrupt them.
    // Observe the first touch without consuming it or delaying the underlying control.
    val resumeInput = if (appReady && enteredLibrary && !resumeWindowClosed) {
        Modifier.pointerInput(Unit) {
            awaitPointerEventScope { awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial) }
            dismissResumePrompt()
        }
    } else Modifier
    Surface(modifier = Modifier.fillMaxSize().then(resumeInput).windowInsetsPadding(WindowInsets.systemBars), color = MaterialTheme.colorScheme.background) {
        if (!enteredLibrary) {
            PublicHomeScreen(onContinue = onEnterLibrary)
        } else Column(modifier = Modifier.fillMaxSize()) {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val activeScreen = when {
                    nowPlayingOpen -> "now-playing"
                    tagEditorOpen -> "tag-editor"
                    proOpen -> "pro"
                    recapOpen -> "recap"
                    statsOpen -> "stats"
                    manageDataOpen -> "manage-data"
                    settingsOpen -> "settings"
                    accountOpen -> "account"
                    else -> "tab-$selectedTab"
                }
                fun openListeningOptions() {
                    statsOpen = false
                    accountOpen = false
                    accountReturnToPro = false
                    reviewListening = true
                    settingsOpen = true
                }
                val signedInId = (authSessionState as? SessionStatus.Authenticated)?.session?.user?.id
                var offerListening by remember(signedInId) {
                    mutableStateOf(!signedInId.isNullOrBlank() &&
                        SoundprintListeningPreferences.shouldOfferListeningOptions(appContext))
                }
                val showListeningOptions = offerListening && SoundprintListeningPreferences.shouldOfferListeningOptions(appContext) &&
                    appReady && resumePrompt == null && !addMusicDialogOpen &&
                    (activeScreen == "account" || activeScreen == "tab-0") && resultRequest == null &&
                    openedImportId == null && scanResultRequest == 0 && !twinSenseController.resultsRequested
                if (showListeningOptions) {
                    ListeningOptionsPrompt(
                        onDismiss = {
                            SoundprintListeningPreferences.dismissListeningOptions(appContext)
                            offerListening = false
                        },
                        onReview = { openListeningOptions() }
                    )
                }
                SoundprintAppUpdate(
                    canPrompt = appReady && updatePromptAllowed && activeScreen == "tab-0" &&
                        resultRequest == null && !showListeningOptions && resumePrompt == null &&
                        !addMusicDialogOpen && !miniPlayerExpanded && SoundprintProGate.lockedFeature == null &&
                        !SoundprintRediscoveryHomeState.mixOpen.value
                )
                val homeAccount = SoundprintProGate.cachedAccountId?.takeIf {
                    activeScreen == "tab-0" && resultRequest == null && !addMusicDialogOpen &&
                        !SoundprintRediscoveryHomeState.mixOpen.value && proEntitled &&
                        it == SoundprintProAccess.currentUserId() && SoundprintProAccess.hasSession()
                }
                DisposableEffect(homeAccount) {
                    onHomeProAccount(homeAccount)
                    onDispose { onHomeProAccount(null) }
                }
                AnimatedContent(
                    targetState = activeScreen,
                    transitionSpec = {
                        val opening = targetState == "now-playing"
                        val closing = initialState == "now-playing"
                        val origin = TransformOrigin(miniAnchor[0], miniAnchor[1])
                        val transform = when {
                            // Keep player entry/exit lightweight: the full player is a large,
                            // artwork-heavy surface, so scaling both composed screens during
                            // the transition causes avoidable frame work on mid-range devices.
                            opening -> fadeIn(tween(180, easing = FastOutSlowInEasing)) togetherWith
                                fadeOut(tween(120))
                            closing -> fadeIn(tween(180, easing = FastOutSlowInEasing)) togetherWith
                                fadeOut(tween(140))
                            else -> (fadeIn(tween(220)) + slideInHorizontally(
                                animationSpec = tween(260, easing = FastOutSlowInEasing)
                            ) { it / 18 }) togetherWith
                                (fadeOut(tween(160)) + slideOutHorizontally(
                                    animationSpec = tween(200, easing = FastOutSlowInEasing)
                                ) { -it / 24 }) using SizeTransform(clip = false)
                        }
                        // The full player stays on top while it grows in and while it shrinks out.
                        transform.targetContentZIndex = if (opening) 1f else 0f
                        transform
                    },
                    label = "soundprint-screen-transition"
                ) { screen ->
                    screenStateHolder.SaveableStateProvider(screen) {
                    when (screen) {
                        "now-playing" -> SoundprintNowPlayingScreen(
                            controller = playbackConnection.controller,
                            library = libraryManager,
                            scanner = clapScanner,
                            playback = playbackConnection,
                            onBack = {
                                // Back from full Now Playing returns to the rectangular mini-player.
                                miniPlayerExpanded = true
                                nowPlayingOpen = false
                            },
                            onMinimize = {
                                // The X action is the explicit "turn into mini-player" action.
                                miniPlayerExpanded = false
                                nowPlayingOpen = false
                            },
                            onFavoriteChanged = { soundprintFavoriteRefreshSignal.intValue++ }
                        )
                        "tag-editor" -> SoundprintTagEditorScreen(
                            library = libraryManager,
                            onBack = { closeTagEditor() },
                            initialTrack = tagEditorTrack
                        )
                        "pro" -> ProScreen(
                            onBack = { closePro() },
                            focusFeature = proFocusFeature,
                            entitled = SoundprintProGate.hasPro,
                            entitlementSource = proStatus.source,
                            founderRemaining = founderAvailability?.founderRemaining ?: 0,
                            founderCapacity = founderAvailability?.founderCapacity ?: 100,
                            founderOfferEnabled = founderAvailability?.founderOfferEnabled == true,
                            founderAvailabilityKnown = founderAvailability != null,
                            founderClaimPending = founderClaimPending || playBilling?.busy == true,
                            lifetimePrice = playBilling?.price,
                            onLifetime = playBilling?.let { billing ->
                                { if (billing.price == null) billing.loadPrice() else billing.buy() }
                            },
                            onRestorePurchase = playBilling?.let { billing -> { billing.restore(true) } },
                            founderMessage = proMessage,
                            signedIn = SoundprintProAccess.hasSession(),
                            onSignIn = {
                                proOpen = false
                                accountReturnToPro = true
                                accountOpen = true
                                accountReturnToSignInKey += 1
                            },
                            onClaimFounder = {
                                appScope.launch {
                                    if (founderClaimPending) return@launch
                                    val claimAccountId = SoundprintProAccess.currentUserId()
                                    if (claimAccountId.isNullOrBlank()) {
                                        proMessage = "Sign in to your verified Soundprint account to continue."
                                        return@launch
                                    }
                                    proMessage = "Checking eligibility and claiming your founder spot…"
                                    founderClaimPending = true
                                    val claim = try {
                                        runCatchingSuspend { SoundprintProAccess.claimFounder(claimAccountId) }
                                    } finally {
                                        founderClaimPending = false
                                    }
                                    claim
                                        .onSuccess { result ->
                                            if (SoundprintProAccess.currentUserId() != claimAccountId) return@onSuccess
                                            founderAvailability = founderAvailability?.afterClaim(result)
                                            if (result.opt("claimed") == true || result.opt("already_entitled") == true) {
                                                val source = result.optString("source").takeUnless { it == "null" }
                                                proStatus = SoundprintProStatus(accountId = claimAccountId, hasPro = true, source = source, isFounder = source == "founder", isLifetime = source == "lifetime")
                                                withContext(Dispatchers.IO) {
                                                    SoundprintProGate.updateEntitlement(
                                                        entitled = true,
                                                        canWriteSoundprintArtwork = source == "founder" || source == "lifetime",
                                                        verifiedAccountId = claimAccountId,
                                                        expiresAtMillis = ProGrantPolicy.expiryMillis(
                                                            result.optString("ends_at"), System.currentTimeMillis()
                                                        )
                                                    )
                                                }
                                                if (SoundprintProAccess.currentUserId() != claimAccountId) return@onSuccess
                                                // Celebrate only a newly completed Founder claim, never a retry
                                                // that reports this account was already entitled.
                                                if (result.optBoolean("claimed") && !result.optBoolean("already_entitled")) {
                                                    val claimedUserId = SoundprintProAccess.currentUserId()
                                                    if (claimedUserId != null) {
                                                        onFounderAccessClaimed(claimedUserId)
                                                    }
                                                }
                                            }
                                            runCatchingSuspend { SoundprintProAccess.refresh() }
                                                .onSuccess {
                                                    applyVerifiedPro(it)
                                                }
                                                .onFailure {
                                                    // Claim response is authoritative even if revalidation fails.
                                                    SoundprintProGate.beginVerification()
                                                }
                                            if (SoundprintProAccess.currentUserId() != claimAccountId) return@onSuccess
                                            proMessage = when {
                                                result.optBoolean("already_entitled") -> "This account already has active Pro access."
                                                result.optBoolean("claimed") -> "Founder Access claimed. Lifetime Pro is now active on this account."
                                                result.optString("reason") == "sold_out" -> "All founder spots have been claimed."
                                                else -> "Founder Access could not be claimed. Please check eligibility and try again."
                                            }
                                        }
                                        .onFailure { proMessage = (it as? ProServiceFailure)?.message ?: "Founder Access could not be claimed. Please try again." }
                                }
                            }
                        )
                        "recap" -> SoundprintRecapScreen(libraryManager = libraryManager, onBack = { recapOpen = false })
                        "stats" -> ListeningStatsScreen(libraryManager = libraryManager, onReviewListening = { openListeningOptions() }, onBack = { statsOpen = false }, onOpenRecaps = { recapOpen = true })
                        "manage-data" -> SoundprintManageDataScreen(
                            scanner = clapScanner, appScope = appScope,
                            playerInset = if (playbackHasMedia) miniPlayerInset else 0.dp,
                            onBack = { manageDataOpen = false },
                            onAccount = { manageDataOpen = false; settingsOpen = false; accountReturnToPro = false; accountOpen = true }
                        )
                        "account" -> SoundprintAccountScreen(
                            onManageData = { manageDataOpen = true },
                            onBack = { closeAccount() },
                            resetToSignInKey = accountReturnToSignInKey
                        )
                        "settings" -> SettingsScreen(
                            previewTrackId = playbackConnection.controller?.currentMediaItem?.mediaId,
                            reviewListening = reviewListening,
                            onListeningReviewOpened = { reviewListening = false },
                            onManageData = { manageDataOpen = true },
                            onAccount = { settingsOpen = false; accountReturnToPro = false; accountOpen = true },
                            playerInset = if (playbackHasMedia) miniPlayerInset else 0.dp,
                            libraryManager = libraryManager,
                            scanner = clapScanner,
                            appScope = appScope,
                            themeMode = themeMode,
                            onThemeModeChange = onThemeModeChange,
                            selectedPalette = selectedPalette,
                            onPaletteChange = { name -> if (name == "Amber" || name == "Lavender" || SoundprintProGate.require("$name theme")) onPaletteChange(name) },
                            onBack = { settingsOpen = false },
                            onOpenPro = { openPro() },
                            scrollState = settingsScrollState,
                            onOpenRecycleBin = {
                                returnToSettingsAfterRecycleBin = true
                                settingsOpen = false
                                selectedTab = 1
                                openSongsRecycleBin = true
                            },
                            libraryTrackCount = libraryTrackCount,
                            librarySources = librarySources,
                            libraryStatus = libraryStatus,
                            watchedFolderName = watchedFolderName,
                            folderWatchEnabled = folderWatchEnabled,
                            folderWatchLastScan = folderWatchLastScan,
                            watchedFolderPendingCount = watchedFolderPendingCount,
                            onAddWatchedFolderPending = onAddWatchedFolderPending,
                            autoAddNewSongs = autoAddNewSongs,
                            onAutoAddNewSongsChange = { enabled -> if (!enabled || SoundprintProGate.require("Auto-add newly discovered songs")) onAutoAddNewSongsChange(enabled) },
                            onChooseWatchedFolder = { if (SoundprintProGate.require("Folder auto-watch")) onChooseWatchedFolder() },
                            onToggleFolderWatch = { enabled -> if (!enabled || SoundprintProGate.require("Folder auto-watch")) onToggleFolderWatch(enabled) },
                            onForgetWatchedFolder = onForgetWatchedFolder,
                            onScanWatchedFolder = { if (SoundprintProGate.require("Folder auto-watch")) onScanWatchedFolder() },
                            onOpenTagEditor = { tagEditorTrack = null; tagEditorReturnToSettings = true; tagEditorReturnToNowPlaying = false; settingsOpen = false; tagEditorOpen = true },
                            onImportMusic = onImportMusic,
                            onImportFiles = { addMusicDialogOpen = true },
                            onRescan = onRescan,
                            onChangeCustomArtwork = onChangeCustomArtwork,
                            onRemoveSource = onRemoveSource,
                            onBackup = onBackup,
                            onRestore = onRestore,
                            onClearLibrary = {
                                clapScanner.clearLibraryState()
                                playbackConnection.clearQueue()
                                onClearLibrary()
                            },
                            onLibraryRestored = onLibraryRestored,
                            onClearHistory = {
                                withContext(Dispatchers.IO) { libraryManager.clearListeningHistory() }
                            },
                        )
                        else -> when (screen.removePrefix("tab-").toIntOrNull() ?: 0) {
                            0 -> HomeScreen(
                                libraryManager = libraryManager,
                                playback = playbackConnection,
                                favoriteRefreshSignal = soundprintFavoriteRefreshSignal.intValue,
                                indexedTrackCount = indexedTrackCount,
                                onRefreshLibraryIndex = onRefreshLibraryIndex,
                                onSettings = { settingsOpen = true },
                                onAddMusic = { addMusicDialogOpen = true },
                                onListeningStats = { statsOpen = true },
                                onAccount = { accountReturnToPro = false; accountOpen = true },
                                onOpenPro = { openPro() },
                                onOpenSongs = { selectedTab = 1 },
                                onOpenTab = { tab -> albumsOpenedFromHome = tab == 2; selectedTab = tab },
                                onOpenAlbum = { albumId -> albumsOpenedFromHome = true; homeAlbumToOpen = albumId; selectedTab = 2 }
                            )
                            1 -> Column(Modifier.fillMaxSize()) {
                                openedImportId?.let { workId ->
                                    ImportNotificationResult(workId) { openedImportId = null }
                                }
                                LibraryScreen(
                                    "Songs", "Your music, all in one place.", SoundprintIcons.EighthNotes,
                                    libraryManager, playbackConnection, { addMusicDialogOpen = true },
                                    initialRecycleBinOpen = openSongsRecycleBin,
                                    onInitialRecycleBinConsumed = { openSongsRecycleBin = false },
                                    onBack = { selectTab(0) },
                                    onRecycleBinBack = if (returnToSettingsAfterRecycleBin) ({
                                        returnToSettingsAfterRecycleBin = false
                                        openSongsRecycleBin = false
                                        settingsOpen = true
                                    }) else null,
                                    twinSenseController = twinSenseController
                                )
                            }
                            2 -> SoundprintAlbumsScreen(
                                libraryManager, playbackConnection, { addMusicDialogOpen = true }, libraryTrackCount,
                                initialAlbumId = homeAlbumToOpen,
                                onInitialAlbumConsumed = { homeAlbumToOpen = null },
                                onBackToHome = if (albumsOpenedFromHome) ({ albumsOpenedFromHome = false; homeAlbumToOpen = null; selectedTab = 0 }) else null,
                                selectedAlbumId = activeAlbumDetailId,
                                onSelectedAlbumIdChange = { activeAlbumDetailId = it }
                            )
                            3 -> SoundprintPlaylistsScreen(
                                libraryManager, playbackConnection, clapScanner,
                                selectedPlaylistId = activePlaylistDetailId,
                                onSelectedPlaylistIdChange = { activePlaylistDetailId = it },
                                selectedSmartId = activeSmartDetailId,
                                onSelectedSmartIdChange = { activeSmartDetailId = it },
                                selectedSmartIntelligence = activeSmartDetailIntelligence,
                                onSelectedSmartIntelligenceChange = { activeSmartDetailIntelligence = it }
                            )
                            else -> ClapDiscoverScreen(
                                libraryManager, clapScanner, playbackConnection, appScope,
                                resultRequest = scanResultRequest
                            ) { selectTab(0) }
                        }
                    }
                    }
                }
                // Float the mini player over the content viewport. Keeping this overlay
                // inside the weighted screen Box prevents fillMaxSize() from consuming
                // the parent Column's height and pushing the navigation/content off-screen.
                Row(modifier = Modifier.fillMaxSize()) {
                AnimatedVisibility(
                    visible = !nowPlayingOpen && playbackHasMedia,
                    modifier = Modifier.fillMaxSize(),
                    enter = fadeIn(tween(260, delayMillis = 90)) + scaleIn(
                        initialScale = 0.86f,
                        transformOrigin = TransformOrigin(miniAnchor[0], miniAnchor[1]),
                        animationSpec = tween(320, easing = FastOutSlowInEasing)
                    ),
                    exit = fadeOut(tween(180)) + scaleOut(
                        targetScale = 0.9f,
                        transformOrigin = TransformOrigin(miniAnchor[0], miniAnchor[1]),
                        animationSpec = tween(220, easing = FastOutSlowInEasing)
                    )
                ) {
                    SoundprintMiniPlayer(
                        controller = playbackConnection.controller,
                        library = libraryManager,
                        onOpen = { miniPlayerExpanded = false; nowPlayingOpen = true },
                        onExpand = { miniPlayerExpanded = true },
                        onToggle = { playbackConnection.toggle() },
                        onNext = { playbackConnection.next() },
                        onClear = { playbackConnection.clearQueue(); miniPlayerExpanded = false },
                        expanded = miniPlayerExpanded,
                        onCollapse = { miniPlayerExpanded = false },
                        onBottomInset = { miniPlayerInset = it },
                        onAnchorChanged = { x, y -> miniAnchor[0] = x; miniAnchor[1] = y }
                    )
                }
                }
            }

            this.AnimatedVisibility(
                visible = !nowPlayingOpen && !tagEditorOpen,
                enter = expandVertically(tween(300, easing = FastOutSlowInEasing), expandFrom = Alignment.Bottom) + fadeIn(tween(260)),
                exit = shrinkVertically(tween(260, easing = FastOutSlowInEasing), shrinkTowards = Alignment.Bottom) + fadeOut(tween(160))
            ) { Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background.copy(alpha = 0.96f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 672.dp)
                        .align(Alignment.CenterHorizontally)
                        .padding(
                            start = 4.dp, end = 4.dp, top = 0.dp,
                            bottom = 6.dp
                        ),
                    horizontalArrangement = Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    tabs.forEachIndexed { index, item ->
                        val selected = selectedTab == index
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .clickable { selectTab(index) }
                                .padding(vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .height(32.dp)
                                    .widthIn(min = 56.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (!settingsOpen && !statsOpen && selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                        else Color.Transparent
                                    )
                                    .padding(horizontal = 16.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                SoundprintIcon(item.icon, contentDescription = item.label, modifier = Modifier.size(20.dp), tint = if (!settingsOpen && !statsOpen && selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    item.label,
                                    fontSize = 11.sp,
                                    lineHeight = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    softWrap = false,
                                    color = if (!settingsOpen && selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            } }
        }
        SoundprintProGate.lockedFeature?.let { feature ->
            SoundprintUpgradePrompt(
                feature = feature,
                onExplore = {
                    SoundprintProGate.lockedFeature = null
                    openPro(feature)
                },
                onDismiss = { SoundprintProGate.lockedFeature = null }
            )
        }
        if (appReady && enteredLibrary && resultRequest == null && openedImportId == null && scanResultRequest == 0 && !twinSenseController.resultsRequested) {
            resumePrompt?.let { prompt ->
                SoundprintTab(
                    title = "Pick up where you left off?",
                    subtitle = "Your last session is ready when you are.",
                    icon = SoundprintIcons.Play,
                    context = SoundprintTabContext.NOW_PLAYING,
                    onDismissRequest = { dismissResumePrompt() },
                    content = {
                        Column(
                            modifier = Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f))
                                .padding(horizontal = 15.dp, vertical = 14.dp)
                        ) {
                            Text(
                                prompt.title,
                                fontSize = 15.sp,
                                lineHeight = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                prompt.artist,
                                modifier = Modifier.padding(top = 3.dp),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(top = 13.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "STOPPED AT",
                                    fontSize = 10.sp,
                                    letterSpacing = 1.1.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    formatPlaybackResumeTime(prompt.positionMs),
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    },
                    actions = listOf(
                        SoundprintTabAction(
                            "Restart",
                            { acceptResumePrompt(prompt, restart = true) },
                            SoundprintTabActionStyle.SECONDARY
                        ),
                        SoundprintTabAction(
                            "Continue",
                            { acceptResumePrompt(prompt, restart = false) },
                            SoundprintTabActionStyle.PRIMARY,
                            weight = 1.35f
                        )
                    )
                )
            }
        }
    }
    }
}

private fun formatPlaybackResumeTime(positionMs: Long): String {
    val totalSeconds = (positionMs.coerceAtLeast(0L) / 1000L).toInt()
    return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
}

@Composable
private fun PublicHomeScreen(onContinue: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    top = 24.dp,
                    start = 20.dp,
                    end = 20.dp
                ),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Image(
                painter = painterResource(R.drawable.soundprint_icon),
                contentDescription = null,
                modifier = Modifier.size(40.dp).clip(RoundedCornerShape(12.dp))
            )
            Spacer(Modifier.width(12.dp))
            Text(
                "Soundprint",
                fontSize = 24.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.6).sp,
                color = MaterialTheme.colorScheme.onBackground
            )
        }

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .padding(
                    bottom = 32.dp
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                "Your music.",
                fontSize = 38.sp,
                lineHeight = 44.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-1.1).sp,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                "Your rhythm.",
                fontSize = 38.sp,
                lineHeight = 44.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-1.1).sp,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(28.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 320.dp)
                    .height(48.dp)
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.primary)
                    .clickable(onClick = onContinue),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    "Continue to Soundprint",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onPrimary
                )
            }
        }
    }
}

@Composable
private fun HomeScreen(
    libraryManager: MusicLibraryManager,
    playback: SoundprintPlaybackConnection,
    favoriteRefreshSignal: Int,
    indexedTrackCount: Int?,
    onRefreshLibraryIndex: suspend () -> Unit,
    onSettings: () -> Unit,
    onAddMusic: () -> Unit,
    onListeningStats: () -> Unit,
    onAccount: () -> Unit,
    onOpenPro: () -> Unit,
    onOpenSongs: () -> Unit,
    onOpenTab: (Int) -> Unit,
    onOpenAlbum: (String) -> Unit
) {
    val darkTheme = LocalSoundprintDarkTheme.current
    val colors = LocalSoundprintThemeTokens.current
    val context = androidx.compose.ui.platform.LocalContext.current
    var historyPreferenceVersion by remember { mutableIntStateOf(0) }
    var rediscoveryEnabled by remember { mutableStateOf(SoundprintListeningPreferences.rediscoveryEnabled(context)) }
    DisposableEffect(context) {
        val prefs = SoundprintListeningPreferences.preferences(context)
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == SoundprintListeningPreferences.KEY_HISTORY_ENABLED) historyPreferenceVersion++
            if (key == SoundprintListeningPreferences.KEY_REDISCOVERY_ENABLED) {
                rediscoveryEnabled = SoundprintListeningPreferences.rediscoveryEnabled(context)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var editGenreSuggestions by remember { mutableStateOf(emptyList<SoundprintGenreSuggestion>()) }
    var searchOpen by remember { mutableStateOf(false) }
    var refreshVersion by remember { mutableIntStateOf(0) }
    val artworkRevision by libraryManager.artworkRevision.collectAsState()
    val metadataRevision by libraryManager.metadataRevision.collectAsState()
    var playlistTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var pendingPlaylistAddition by remember { mutableStateOf<Pair<MusicTrack, ManagedPlaylist>?>(null) }
    var pendingCreatePlaylist by remember { mutableStateOf<Pair<MusicTrack, String>?>(null) }
    var playlistChoices by remember { mutableStateOf(emptyList<ManagedPlaylist>()) }
    val homeScope = rememberCoroutineScope()
    var newPlaylistName by remember { mutableStateOf("") }
    var editTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var pendingSongInfoSave by remember { mutableStateOf<Pair<MusicTrack, MusicTrack>?>(null) }
    var editSaving by remember { mutableStateOf(false) }
    var editTitle by remember { mutableStateOf("") }
    var editArtist by remember { mutableStateOf("") }
    var editAlbum by remember { mutableStateOf("") }
    var editGenre by remember { mutableStateOf("") }
    LaunchedEffect(editTrack?.id) {
        val selected = editTrack
        editGenreSuggestions = if (selected == null) emptyList() else withContext(Dispatchers.IO) {
            val lyrics = context.getSharedPreferences("soundprint_now_playing", 0)
                .getString("lyrics:${selected.id}", "").orEmpty()
            SoundprintGenreInference.suggest(libraryManager.clapMoodProfile(selected), lyrics)
        }
    }
    var recycleConfirmationTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var selectedArtist by remember { mutableStateOf<String?>(null) }
    if (searchOpen) {
        HomeSearchScreen(libraryManager, playback) { searchOpen = false }
        return
    }
    val openArtist = selectedArtist
    if (openArtist != null) {
        // Reading the whole library is a database job; keep it off the UI thread.
        val artistTracks by androidx.compose.runtime.produceState(initialValue = emptyList<MusicTrack>(), openArtist) {
            value = withContext(Dispatchers.IO) { libraryManager.artistTracks(openArtist) }
        }
        ArtistHomeScreen(
            artist = openArtist,
            tracks = artistTracks,
            libraryManager = libraryManager,
            playback = playback,
            onBack = { selectedArtist = null },
            onOpenArtist = { selectedArtist = it }
        )
        return
    }
    val libraryState = HomeLibraryState.fromCount(indexedTrackCount)
    val populated = libraryState == HomeLibraryState.POPULATED
    // The lists supply content only. An unfinished detail query never decides which page to show.
    var libraryTracks by remember(populated) { mutableStateOf(emptyList<MusicTrack>()) }
    var recentlyPlayedTracks by remember(populated) { mutableStateOf(emptyList<MusicTrack>()) }
    var homeAlbums by remember(populated) { mutableStateOf(emptyList<LibraryAlbum>()) }
    // Held outside HomeScreen so the open mix page survives Now Playing and coming back.
    var rediscoverySession by SoundprintRediscoveryHomeState.session
    var rediscoveryTracks by SoundprintRediscoveryHomeState.tracks
    var rediscoveryMixOpen by SoundprintRediscoveryHomeState.mixOpen
    val rediscoveryArtUri = remember(rediscoverySession?.id) {
        rediscoverySession?.let { SoundprintRediscoveryArt.uriFor(context, it.id) }
    }
    var rediscoveryCollapsed by remember(rediscoverySession?.id) {
        mutableStateOf(rediscoverySession?.let { SoundprintRediscoveryHomeState.isCollapsed(context, it.id) } ?: false)
    }
    val rediscoveryRevision by libraryManager.rediscoveryRevision.collectAsState()
    var selectedShortcut by remember { mutableStateOf<String?>(null) }
    // A completed local import is the trigger. This keeps rediscovery out of the
    // ordinary cold-launch path while allowing a pending import to surface after restart.
    LaunchedEffect(artworkRevision, metadataRevision, indexedTrackCount, rediscoveryEnabled) {
        if (libraryState == HomeLibraryState.LOADING) return@LaunchedEffect
        if (!populated || !rediscoveryEnabled) {
            rediscoverySession = null
            rediscoveryTracks = emptyList()
            rediscoveryMixOpen = false
            return@LaunchedEffect
        }
        val lastImportAt = withContext(Dispatchers.IO) { libraryManager.lastLibraryImportAt() }
        if (lastImportAt <= 0L) return@LaunchedEffect
        val now = System.currentTimeMillis()
        // Today's mix stays on Home for the rest of the day, even if the library changes meanwhile.
        val shownToday = withContext(Dispatchers.IO) { libraryManager.rediscoverySessionShownToday(now) }
        if (shownToday != null) {
            val byId = withContext(Dispatchers.IO) { libraryManager.activeTracksByIds(shownToday.trackIds) }
            rediscoverySession = shownToday
            rediscoveryTracks = shownToday.trackIds.mapNotNull { byId[it] }.filter { it.isAvailable }
            return@LaunchedEffect
        }
        val candidateSnapshot = withContext(Dispatchers.IO) {
            val tracks = libraryManager.allSongs(sort = TrackSort.DATE_ADDED, ascending = false)
            val eligible = SoundprintRediscoveryEngine.candidates(
                tracks = tracks,
                stats = libraryManager.listeningStats(),
                now = now,
                previewMode = SoundprintRediscoveryEngine.PREVIEW_MODE
            )
            eligible to libraryManager.rediscoveryMoodLabels(eligible)
        }
        val session = withContext(Dispatchers.IO) {
            libraryManager.getOrCreateRediscoverySession(
                trackIds = candidateSnapshot.first.map { it.id },
                moodLabels = candidateSnapshot.second,
                previewMode = SoundprintRediscoveryEngine.PREVIEW_MODE,
                now = now
            )
        }
        if (session == null) {
            rediscoverySession = null
            rediscoveryTracks = emptyList()
            rediscoveryMixOpen = false
            return@LaunchedEffect
        }
        val shouldShow = session.completedAt == null &&
            withContext(Dispatchers.IO) { libraryManager.markRediscoveryShown(session.id, now, previewMode = SoundprintRediscoveryEngine.PREVIEW_MODE) }
        if (shouldShow) {
            rediscoverySession = session
            rediscoveryTracks = if (session.startedAt != null) {
                withContext(Dispatchers.IO) {
                    val byId = libraryManager.activeTracksByIds(session.trackIds)
                    session.trackIds.mapNotNull(byId::get)
                }
            } else {
                candidateSnapshot.first
            }
        } else {
            rediscoverySession = null
            rediscoveryTracks = emptyList()
            rediscoveryMixOpen = false
        }
    }
    LaunchedEffect(rediscoveryRevision) {
        val sessionId = rediscoverySession?.id ?: return@LaunchedEffect
        val latest = withContext(Dispatchers.IO) { libraryManager.rediscoverySession(sessionId) }
        if (latest?.completedAt != null) {
            rediscoverySession = null
            rediscoveryTracks = emptyList()
            rediscoveryMixOpen = false
        } else if (latest != null) {
            rediscoverySession = latest
        }
    }
    suspend fun refreshHomeContent() {
        if (!populated) return
        val refreshed = withContext(Dispatchers.IO) {
            Triple(
                libraryManager.allSongs(sort = TrackSort.DATE_ADDED, ascending = false),
                if (SoundprintListeningPreferences.historyEnabled(context)) libraryManager.recentlyPlayed(8) else emptyList<MusicTrack>(),
                libraryManager.albums().take(10)
            )
        }
        libraryTracks = refreshed.first
        recentlyPlayedTracks = refreshed.second
        homeAlbums = refreshed.third
    }
    LaunchedEffect(indexedTrackCount, artworkRevision, metadataRevision, favoriteRefreshSignal, refreshVersion, historyPreferenceVersion) {
        refreshHomeContent()
    }
    selectedShortcut?.let { shortcut ->
        SoundprintHomeShortcutScreen(
            title = shortcut,
            libraryManager = libraryManager,
            playback = playback,
            onBack = { selectedShortcut = null }
        )
        return
    }
    val openMixSession = rediscoverySession
    if (populated && rediscoveryMixOpen && openMixSession != null && rediscoveryTracks.isNotEmpty()) {
        SoundprintRediscoveryMixScreen(
            tracks = rediscoveryTracks,
            artworkUri = rediscoveryArtUri,
            libraryManager = libraryManager,
            playback = playback,
            onBack = { rediscoveryMixOpen = false },
            onPlay = { shuffle ->
                val tracksToPlay = rediscoveryTracks
                homeScope.launch {
                    withContext(Dispatchers.IO) { libraryManager.startRediscovery(openMixSession.id) }
                    rediscoverySession = withContext(Dispatchers.IO) { libraryManager.rediscoverySession(openMixSession.id) }
                    if (shuffle) playback.playTracks(tracksToPlay, shuffle = true, randomStart = true, replaceQueue = true)
                    else playback.playTracks(tracksToPlay, replaceQueue = true)
                }
            }
        )
        return
    }
    val recentAddedTracks = libraryTracks.take(6)
    val shortcutTiles = listOf(
        Triple("Songs", SoundprintIcons.EighthNotes, 1),
        Triple("Albums", SoundprintIcons.Disc3, 2),
        Triple("Artists", SoundprintIcons.User, -1),
        Triple("Genres", SoundprintIcons.Tags, -1),
        Triple("Playlists", SoundprintIcons.ListMusic, 3),
        Triple("Folders", SoundprintIcons.FolderPlus, -1),
        Triple("Favorites", SoundprintIcons.Heart, -1)
    )
    SoundprintPullToRefresh(
        hintKey = "home",
        tracks = libraryTracks,
        modifier = Modifier.fillMaxSize(),
        onRefresh = {
            onRefreshLibraryIndex()
            refreshHomeContent()
        }
    ) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 20.dp, bottom = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Image(painterResource(R.drawable.soundprint_icon), "Soundprint", Modifier.size(28.dp).clip(RoundedCornerShape(8.dp)))
                Spacer(Modifier.width(10.dp))
                Column {
                    Text("YOUR LIBRARY", fontSize = 10.sp, letterSpacing = 1.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Medium)
                    Text("Soundprint", fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp, color = MaterialTheme.colorScheme.onBackground)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                HeaderAction(SoundprintIcons.UserRound, "Account", onClick = onAccount)
                HeaderAction(SoundprintIcons.ChartNoAxesColumnIncreasing, "Listening stats", onClick = onListeningStats)
                ProHeaderAction(onClick = onOpenPro)
                HeaderAction(SoundprintIcons.Search, "Search", onClick = { searchOpen = true })
                HeaderAction(SoundprintIcons.Settings, "Settings", onClick = onSettings)
            }
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Keep only the existing fixed header until the local index has answered.
            if (libraryState == HomeLibraryState.LOADING) return@LazyColumn
            if (populated && rediscoveryEnabled && rediscoverySession != null && rediscoveryTracks.size >= SoundprintRediscoveryEngine.MINIMUM_TRACKS) item {
                val session = rediscoverySession!!
                SoundprintRediscoveryCard(
                    songCount = rediscoveryTracks.size,
                    moodLabels = session.moodLabels,
                    started = session.startedAt != null,
                    collapsed = rediscoveryCollapsed,
                    artworkUri = rediscoveryArtUri,
                    onOpen = { rediscoveryMixOpen = true },
                    onPlay = {
                        val selectedSession = rediscoverySession
                        val tracksToPlay = rediscoveryTracks
                        if (selectedSession != null && tracksToPlay.isNotEmpty()) {
                            homeScope.launch {
                                withContext(Dispatchers.IO) { libraryManager.startRediscovery(selectedSession.id) }
                                rediscoverySession = withContext(Dispatchers.IO) {
                                    libraryManager.rediscoverySession(selectedSession.id)
                                }
                                playback.playTracks(tracksToPlay, replaceQueue = true)
                            }
                        }
                    },
                    onNotNow = {
                        // "Not now" means "maybe later": shrink the card into a small panel instead of removing it.
                        rediscoverySession?.let { SoundprintRediscoveryHomeState.setCollapsed(context, it.id, true) }
                        rediscoveryCollapsed = true
                    }
                )
            }
            if (libraryState == HomeLibraryState.EMPTY) item {
                val importCardShape = RoundedCornerShape(28.dp)
                Column(
                    Modifier.fillMaxWidth()
                        .then(
                            if (darkTheme) {
                                Modifier.shadow(12.dp, importCardShape, ambientColor = Color.Black.copy(alpha = .12f))
                            } else {
                                Modifier.shadow(18.dp, importCardShape, ambientColor = colors.shadow, spotColor = colors.shadow)
                            }
                        )
                        .clip(importCardShape)
                        .background(
                            if (darkTheme) Brush.linearGradient(listOf(
                                MaterialTheme.colorScheme.primary.copy(alpha = .10f),
                                MaterialTheme.colorScheme.surface,
                                MaterialTheme.colorScheme.surface
                            )) else Brush.linearGradient(listOf(colors.glow, colors.card, colors.card))
                        )
                        .then(
                            if (darkTheme) Modifier.border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = .62f), importCardShape)
                            else Modifier.border(1.dp, colors.border.copy(alpha = .82f), importCardShape)
                        )
                        .padding(22.dp)
                ) {
                    Box(
                        Modifier.size(52.dp).clip(RoundedCornerShape(18.dp))
                            .background(if (darkTheme) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else colors.iconSurface)
                            .then(if (darkTheme) Modifier.border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = .24f), RoundedCornerShape(18.dp)) else Modifier),
                        contentAlignment = Alignment.Center
                    ) {
                        SoundprintIcon(SoundprintIcons.AddMusic, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                    Spacer(Modifier.height(22.dp))
                    Text("IMPORT YOUR MUSIC", fontSize = 10.sp, letterSpacing = 1.6.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Text("Make it yours.", fontSize = 30.sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.8).sp, color = MaterialTheme.colorScheme.onSurface)
                    Spacer(Modifier.height(9.dp))
                    Text("Bring in the music you already love. Your files stay on this device, ready for albums, playlists and favourites.", fontSize = 14.sp, lineHeight = 22.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(18.dp))
                    AddMusicMenuButton(
                        modifier = Modifier.fillMaxWidth().height(44.dp),
                        onClick = onAddMusic
                    )
                    Spacer(Modifier.height(20.dp))
                    Spacer(Modifier.height(16.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FeatureLabel(SoundprintIcons.Music, "Your own music")
                        FeatureLabel(SoundprintIcons.ListMusic, "Playlists that fit")
                        FeatureLabel(SoundprintIcons.Headphones, "Listen offline")
                    }
                }
            } else {
                item {
                    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        repeat(4) { rowIndex ->
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                                repeat(2) { columnIndex ->
                                    val tileIndex = rowIndex * 2 + columnIndex
                                    if (tileIndex < shortcutTiles.size) {
                                        val tile = shortcutTiles[tileIndex]
                                        Row(
                                            Modifier.weight(1f).height(56.dp)
                                                .clip(RoundedCornerShape(22.dp))
                                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.52f))
                                                .clickable {
                                                    if (tile.third >= 0) onOpenTab(tile.third) else selectedShortcut = tile.first
                                                }
                                                .padding(horizontal = 16.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            SoundprintIcon(tile.second, null, Modifier.size(if (tile.first == "Songs") 22.dp else 18.dp), tint = MaterialTheme.colorScheme.primary)
                                            Spacer(Modifier.width(12.dp))
                                            Text(tile.first, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface)
                                        }
                                    } else {
                                        Spacer(Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }
                item {
                    AddMusicMenuButton(
                        modifier = Modifier.fillMaxWidth().height(52.dp).padding(bottom = 4.dp),
                        secondary = true,
                        onClick = onAddMusic
                    )
                }
                if (recentlyPlayedTracks.isNotEmpty()) item {
                    Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        HomeSectionHeader("Recently played")
                        androidx.compose.foundation.lazy.LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 0.dp)
                        ) {
                            items(recentlyPlayedTracks, key = { it.id }) { track ->
                                Column(
                                    Modifier.width(128.dp).clickable {
                                        playback.playTracks(listOf(track) + libraryTracks.filterNot { it.id == track.id }, openNowPlayingIfSameTrackIsPlaying = true)
                                    }
                                ) {
                                    NativeArtwork(track.artworkUri, track.id, Modifier.size(128.dp), 16)
                                    Text(track.title, Modifier.padding(top = 8.dp), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface)
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(track.artist, modifier = Modifier.weight(1f), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        SoundprintFavoriteIcon(filled = track.isFavorite, modifier = Modifier.size(13.dp), tint = MaterialTheme.colorScheme.primary, hideWhenEmpty = true)

                                    }
                                }
                            }
                        }
                    }
                }
                if (homeAlbums.isNotEmpty()) item {
                    Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        HomeSectionHeader("Albums", onSeeAll = { onOpenTab(2) })
                        androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(homeAlbums, key = { "${it.name}:${it.artist}" }) { album ->
                                Column(
                                    Modifier.width(128.dp).clickable { onOpenAlbum(album.id) }
                                ) {
                                    NativeArtwork(album.artworkUri, "${album.name}:${album.artist}", Modifier.size(128.dp), 16)
                                    Text(album.name, Modifier.padding(top = 8.dp), fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface)
                                    Text(album.artist, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
                if (recentAddedTracks.isNotEmpty()) item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        HomeSectionHeader("Recently added", onSeeAll = onOpenSongs)
                        recentAddedTracks.forEachIndexed { index, track ->
                            HomeRecentlyAddedRow(
                                track = track,
                                onClick = { playback.playTracks(listOf(track) + libraryTracks.filterNot { it.id == track.id }, openNowPlayingIfSameTrackIsPlaying = true) },
                                onAction = { action ->
                                    when (action) {
                                        "Play next" -> playback.enqueue(listOf(track), next = true)
                                        "Add to queue" -> playback.enqueue(listOf(track))
                                        "Favorite" -> { libraryManager.toggleFavorite(track.id); refreshVersion++ }
                                        "Playlist" -> homeScope.launch {
                                            playlistChoices = withContext(Dispatchers.IO) { libraryManager.playlists() }
                                            newPlaylistName = ""
                                            playlistTrack = track
                                        }
                                        "Edit" -> {
                                            editTitle = track.title
                                            editArtist = track.artist
                                            editAlbum = track.album
                                            editGenre = track.genre
                                            editTrack = track
                                        }
                                        "Artist" -> selectedArtist = track.artist.ifBlank { "Unknown artist" }
                                        "Recycle" -> recycleConfirmationTrack = track
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
    }

    playlistTrack?.let { track ->
        SoundprintDialog(
            context = SoundprintTabContext.SETTINGS,
            title = "Add to playlist",
            icon = SoundprintIcons.ListMusic,
            onDismissRequest = { playlistTrack = null },
            content = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (playlistChoices.isEmpty()) {
                        Text("You don't have a playlist yet. Create one below to add this song.")
                    } else {
                        playlistChoices.forEach { playlist ->
                            TextButton(
                                onClick = {
                                    pendingPlaylistAddition = track to playlist
                                    playlistTrack = null
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                SoundprintIcon(SoundprintIcons.ListMusic, null)
                                Spacer(Modifier.width(10.dp))
                                Text(playlist.name, modifier = Modifier.weight(1f))
                            }
                        }
                    }
                    androidx.compose.material3.OutlinedTextField(
                        value = newPlaylistName,
                        onValueChange = { newPlaylistName = it },
                        label = { Text("New playlist name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    ,
                        colors = soundprintOutlinedFieldColors()
                    )
                }
            },
            actions = {
                TextButton(onClick = { playlistTrack = null }) { Text("Cancel") }
                TextButton(
                    enabled = newPlaylistName.isNotBlank(),
                    onClick = {
                        pendingCreatePlaylist = track to newPlaylistName.trim()
                        playlistTrack = null
                    }
                ) { Text("Create and add", fontWeight = FontWeight.SemiBold) }
            }
        )
    }

    pendingPlaylistAddition?.let { (track, playlist) ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.ADD_TRACK_TO_PLAYLIST,
            itemName = track.title,
            context = SoundprintTabContext.SETTINGS,
            onDismiss = { pendingPlaylistAddition = null },
            onConfirm = {
                pendingPlaylistAddition = null
                homeScope.launch {
                    if (track.id in playlist.trackIds) {
                        SoundprintNotificationCenter.info("This song is already in that playlist")
                        return@launch
                    }
                    runCatching { withContext(Dispatchers.IO) { libraryManager.addToPlaylist(playlist.id, listOf(track.id)) } }
                        .onSuccess {
                            refreshVersion++
                            SoundprintNotificationCenter.successWithAction("Added to " + playlist.name, "Undo") {
                                runCatching { libraryManager.removeFromPlaylist(playlist.id, track.id) }
                                    .onSuccess { refreshVersion++; SoundprintNotificationCenter.success("Song removed from playlist") }
                                    .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not undo the addition.") }
                            }
                        }
                        .onFailure { SoundprintNotificationCenter.error("Could not add song to playlist", it.message ?: "Please try again.") }
                }
            }
        )
    }
    pendingCreatePlaylist?.let { (track, name) ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.CREATE_PLAYLIST_WITH_TRACK,
            itemName = track.title,
            context = SoundprintTabContext.SETTINGS,
            onDismiss = { pendingCreatePlaylist = null },
            onConfirm = {
                pendingCreatePlaylist = null
                homeScope.launch {
                    runCatching { withContext(Dispatchers.IO) { libraryManager.createPlaylist(name, listOf(track.id)) } }
                        .onSuccess { id ->
                            refreshVersion++
                            SoundprintNotificationCenter.successWithAction("Playlist created", "Undo") {
                                runCatching { libraryManager.deletePlaylist(id) }
                                    .onSuccess { refreshVersion++; SoundprintNotificationCenter.success("Playlist creation undone") }
                                    .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not remove the playlist.") }
                            }
                        }
                        .onFailure { SoundprintNotificationCenter.error("Could not create playlist", it.message ?: "Please try again.") }
                }
            }
        )
    }
    pendingSongInfoSave?.let { (previous, updated) ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.SAVE_SONG_METADATA,
            itemName = previous.title,
            context = SoundprintTabContext.SETTINGS,
            onDismiss = { pendingSongInfoSave = null },
            onConfirm = {
                pendingSongInfoSave = null
                homeScope.launch {
                    editSaving = true
                    runCatching { withContext(Dispatchers.IO) { libraryManager.updateSongMetadata(updated) } }
                        .onSuccess {
                            editTrack = null
                            refreshVersion++
                            SoundprintNotificationCenter.successWithAction("Song information updated", "Undo") {
                                homeScope.launch {
                                    runCatching { withContext(Dispatchers.IO) { libraryManager.updateSongMetadata(previous) } }
                                        .onSuccess { refreshVersion++; SoundprintNotificationCenter.success("Previous song information restored") }
                                        .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore song information.") }
                                }
                            }
                        }
                        .onFailure { SoundprintNotificationCenter.error(it.message ?: "Could not save song information.") }
                    editSaving = false
                }
            }
        )
    }
    editTrack?.let { track ->
        SoundprintEditSongInfoPanel(
            track = track,
            busy = editSaving,
            suggestions = editGenreSuggestions,
            onDismiss = { if (!editSaving) editTrack = null },
            onSave = { updated -> pendingSongInfoSave = track to updated }
        )
    }

    recycleConfirmationTrack?.let { track ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.MOVE_TRACK_TO_RECYCLE_BIN,
            itemName = track.title,
            context = SoundprintTabContext.SETTINGS,
            onDismiss = { recycleConfirmationTrack = null },
            onConfirm = {
                libraryManager.moveToRecycleBin(track.id)
                playback.removeTrackFromQueue(track.id)
                recycleConfirmationTrack = null
                refreshVersion++
                SoundprintNotificationCenter.successWithAction("Moved to Recycle Bin", "Undo") {
                    runCatching { libraryManager.restoreFromRecycleBin(track.id) }
                        .onSuccess { refreshVersion++; SoundprintNotificationCenter.success("Song restored") }
                        .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the song.") }
                }
            }
        )
    }
}

@Composable
private fun HomeSectionHeader(title: String, onSeeAll: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 0.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, Modifier.weight(1f), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp, color = MaterialTheme.colorScheme.onSurface)
        if (onSeeAll != null) {
            Row(Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onSeeAll).padding(vertical = 4.dp, horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("See all", fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                SoundprintIcon(SoundprintIcons.ChevronRight, null, Modifier.size(15.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun HomeRecentlyAddedRow(
    track: MusicTrack,
    onClick: () -> Unit,
    onAction: (String) -> Unit
) {
    var menuExpanded by remember(track.id) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        NativeArtwork(track.artworkUri, track.id, Modifier.size(48.dp), 10)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(track.title, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface)
            Text(
                track.artist + if (track.album.isNotBlank() && track.album != "Unknown album") " · ${track.album}" else "",
                fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        SoundprintFavoriteIcon(filled = track.isFavorite, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary, hideWhenEmpty = true)
if (track.isFavorite) Spacer(Modifier.width(8.dp))
        val duration = (track.durationMs.coerceAtLeast(0L) / 1000L).toInt()
        Text("${duration / 60}:${(duration % 60).toString().padStart(2, '0')}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SoundprintThreeDotMenu(track = track, onAction = onAction)
    }
}

@Composable
private fun SoundprintCompactTrackMenu(
    track: MusicTrack,
    onAction: (String) -> Unit
) {
    SoundprintThreeDotMenu(track = track, onAction = onAction)
}

@Composable
private fun SoundprintHomeShortcutScreen(
    title: String,
    libraryManager: MusicLibraryManager,
    playback: SoundprintPlaybackConnection,
    onBack: () -> Unit
) {
    val groups by androidx.compose.runtime.produceState(initialValue = emptyList<Pair<String, List<MusicTrack>>>(), title) {
        value = withContext(Dispatchers.IO) {
            val tracks = when (title) {
                "Favorites" -> libraryManager.favorites()
                else -> libraryManager.allSongs()
            }
            when (title) {
                "Artists" -> tracks.groupBy { it.artist.ifBlank { "Unknown artist" } }.toList().sortedBy { it.first.lowercase() }
                "Genres" -> tracks.filter { it.genre.isNotBlank() }.groupBy { it.genre.trim() }.toList().sortedBy { it.first.lowercase() }
                "Folders" -> tracks.groupBy { it.folder.ifBlank { "Music" } }.toList().sortedBy { it.first.lowercase() }
                else -> listOf(title to tracks)
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            HeaderAction(SoundprintIcons.ArrowLeft, "Back", onClick = onBack)
            Spacer(Modifier.width(8.dp))
            Text(title, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        }
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            items(groups, key = { it.first }) { (name, tracks) ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
                        if (tracks.isNotEmpty()) playback.playTracks(tracks)
                    }.padding(horizontal = 8.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    NativeArtwork(tracks.firstOrNull()?.artworkUri, name, Modifier.size(44.dp), if (title == "Artists") 22 else 9)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(name, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${tracks.size} ${if (tracks.size == 1) "song" else "songs"}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    SoundprintIcon(SoundprintIcons.Play, null, tint = MaterialTheme.colorScheme.primary)
                }
            }
            if (groups.isEmpty()) item {
                Text("Nothing here yet.", Modifier.fillMaxWidth().padding(24.dp), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ArtistHomeScreen(
    artist: String,
    tracks: List<MusicTrack>,
    libraryManager: MusicLibraryManager,
    playback: SoundprintPlaybackConnection,
    onBack: () -> Unit,
    onOpenArtist: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var refreshVersion by remember(artist) { mutableIntStateOf(0) }
    var currentTracks by remember(artist) { mutableStateOf(tracks) }
    var playlistTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var pendingPlaylistAddition by remember { mutableStateOf<Pair<MusicTrack, ManagedPlaylist>?>(null) }
    var pendingCreatePlaylist by remember { mutableStateOf<Pair<MusicTrack, String>?>(null) }
    var playlistChoices by remember { mutableStateOf(emptyList<ManagedPlaylist>()) }
    var newPlaylistName by remember { mutableStateOf("") }
    var albumTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var pendingAlbumAddition by remember { mutableStateOf<Pair<MusicTrack, LibraryAlbum>?>(null) }
    var albumChoices by remember { mutableStateOf(emptyList<LibraryAlbum>()) }
    var editTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var pendingSongInfoSave by remember { mutableStateOf<Pair<MusicTrack, MusicTrack>?>(null) }
    var recycleTrack by remember { mutableStateOf<MusicTrack?>(null) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(artist, refreshVersion) {
        currentTracks = withContext(Dispatchers.IO) {
            libraryManager.artistTracks(artist)
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            androidx.compose.material3.IconButton(onClick = onBack) {
                SoundprintIcon(SoundprintIcons.ChevronLeft, contentDescription = "Back")
            }
            Column(Modifier.weight(1f)) {
                Text("ARTIST", fontSize = 10.sp, letterSpacing = 1.4.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(artist, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${currentTracks.size} songs", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (currentTracks.isEmpty()) {
            Text("No songs by this artist are currently in your library.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(currentTracks, key = { it.id }) { track ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .clickable { playback.playTracks(currentTracks, currentTracks.indexOf(track), openNowPlayingIfSameTrackIsPlaying = true) }
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        NativeArtwork(track.artworkUri, track.id, Modifier.size(42.dp), 9)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(track.title, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(track.album, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        SoundprintFavoriteIcon(filled = track.isFavorite, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary, hideWhenEmpty = true)
if (track.isFavorite) Spacer(Modifier.width(6.dp))
                        SoundprintThreeDotMenu(track = track, context = SoundprintSongMenuContext.ARTIST) { action ->
                            when (action) {
                                "Play next" -> playback.enqueue(listOf(track), next = true)
                                "Add to queue" -> playback.enqueue(listOf(track))
                                "Favorite" -> scope.launch {
                                    busy = true
                                    runCatching { withContext(Dispatchers.IO) { libraryManager.toggleFavorite(track.id) } }
                                        .onSuccess { refreshVersion++; SoundprintNotificationCenter.success(if (track.isFavorite) "Removed from favorites" else "Added to favorites") }
                                        .onFailure { actionError = it.message ?: "Could not update favorite." }
                                    busy = false
                                }
                                "Playlist" -> scope.launch {
                                    runCatching { withContext(Dispatchers.IO) { libraryManager.playlists() } }
                                        .onSuccess { playlistChoices = it; newPlaylistName = ""; playlistTrack = track }
                                        .onFailure { actionError = it.message ?: "Could not load playlists." }
                                }
                                "Add to album" -> scope.launch {
                                    runCatching { withContext(Dispatchers.IO) { libraryManager.albums() } }
                                        .onSuccess { albumChoices = it; albumTrack = track }
                                        .onFailure { actionError = it.message ?: "Could not load albums." }
                                }
                                "Edit" -> editTrack = track
                                "Artist" -> onOpenArtist(track.artist.ifBlank { "Unknown artist" })
                                "Recycle" -> recycleTrack = track
                            }
                        }
                    }
                }
            }
        }
    }

    playlistTrack?.let { target ->
        SoundprintDialog(
            context = SoundprintTabContext.LIBRARY,
            title = "Add to playlist",
            icon = SoundprintIcons.ListMusic,
            onDismissRequest = { if (!busy) playlistTrack = null },
            subtitle = "Choose a playlist or create a new one.",
            content = {
                Column(Modifier.fillMaxWidth()) {
                    if (playlistChoices.isEmpty()) {
                        Text("No playlists yet. Create one below.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    playlistChoices.forEach { playlist ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                                .clickable(enabled = !busy) {
                                    pendingPlaylistAddition = target to playlist
                                    playlistTrack = null
                                }.padding(horizontal = 10.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SoundprintIcon(SoundprintIcons.ListMusic, null, tint = MaterialTheme.colorScheme.primary)
                            Text(playlist.name, Modifier.weight(1f).padding(start = 10.dp), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
                            Text(playlist.trackIds.size.toString(), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    androidx.compose.material3.OutlinedTextField(
                        value = newPlaylistName,
                        onValueChange = { newPlaylistName = it },
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                        singleLine = true,
                        label = { Text("New playlist name") },
                        colors = soundprintOutlinedFieldColors()
                    )
                }
            },
            actions = {
                androidx.compose.material3.TextButton(enabled = !busy, onClick = { playlistTrack = null }) { Text("Cancel") }
                androidx.compose.material3.TextButton(enabled = !busy && newPlaylistName.isNotBlank(), onClick = {
                    pendingCreatePlaylist = target to newPlaylistName.trim()
                    playlistTrack = null
                }) { Text(if (busy) "Working…" else "Create", fontWeight = FontWeight.SemiBold) }
            }
        )
    }

    albumTrack?.let { target ->
        SoundprintDialog(
            context = SoundprintTabContext.LIBRARY,
            title = "Add to album",
            icon = SoundprintIcons.Disc3,
            onDismissRequest = { if (!busy) albumTrack = null },
            subtitle = "Choose an album for “${target.title}”. This updates its album tags; the audio file is unchanged.",
            content = {
                Column(Modifier.fillMaxWidth().heightIn(max = 340.dp).verticalScroll(rememberScrollState())) {
                    if (albumChoices.isEmpty()) {
                        Text("No albums exist yet. Add another song to your library first.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    albumChoices.forEach { album ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(11.dp))
                                .clickable(enabled = !busy) {
                                    pendingAlbumAddition = target to album
                                    albumTrack = null
                                }.padding(horizontal = 9.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            NativeArtwork(album.artworkUri, album.id, Modifier.size(38.dp), 8)
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Text(album.name, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface)
                                Text(album.artist, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            },
            actions = {
                androidx.compose.material3.TextButton(enabled = !busy, onClick = { albumTrack = null }) { Text("Cancel") }
            }
        )
    }

    pendingPlaylistAddition?.let { (track, playlist) ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.ADD_TRACK_TO_PLAYLIST,
            itemName = track.title,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { pendingPlaylistAddition = null },
            onConfirm = {
                pendingPlaylistAddition = null
                scope.launch {
                    if (track.id in playlist.trackIds) {
                        SoundprintNotificationCenter.info("This song is already in that playlist")
                        return@launch
                    }
                    runCatching { withContext(Dispatchers.IO) { libraryManager.addToPlaylist(playlist.id, listOf(track.id)) } }
                        .onSuccess {
                            refreshVersion++
                            SoundprintNotificationCenter.successWithAction("Added to " + playlist.name, "Undo") {
                                runCatching { libraryManager.removeFromPlaylist(playlist.id, track.id) }
                                    .onSuccess { refreshVersion++; SoundprintNotificationCenter.success("Song removed from playlist") }
                                    .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not undo the addition.") }
                            }
                        }
                        .onFailure { actionError = it.message ?: "Could not add song to playlist." }
                }
            }
        )
    }
    pendingCreatePlaylist?.let { (track, name) ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.CREATE_PLAYLIST_WITH_TRACK,
            itemName = track.title,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { pendingCreatePlaylist = null },
            onConfirm = {
                pendingCreatePlaylist = null
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { libraryManager.createPlaylist(name, listOf(track.id)) } }
                        .onSuccess { id ->
                            refreshVersion++
                            SoundprintNotificationCenter.successWithAction("Playlist created", "Undo") {
                                runCatching { libraryManager.deletePlaylist(id) }
                                    .onSuccess { refreshVersion++; SoundprintNotificationCenter.success("Playlist creation undone") }
                                    .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not remove the playlist.") }
                            }
                        }
                        .onFailure { actionError = it.message ?: "Could not create playlist." }
                }
            }
        )
    }
    pendingAlbumAddition?.let { (track, album) ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.ADD_TRACK_TO_ALBUM,
            itemName = track.title,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { pendingAlbumAddition = null },
            onConfirm = {
                pendingAlbumAddition = null
                val updated = track.copy(album = album.name, albumArtist = album.artist)
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { libraryManager.updateSongMetadata(updated) } }
                        .onSuccess {
                            refreshVersion++
                            SoundprintNotificationCenter.successWithAction("Added to " + album.name, "Undo") {
                                scope.launch {
                                    runCatching { withContext(Dispatchers.IO) { libraryManager.updateSongMetadata(track) } }
                                        .onSuccess { refreshVersion++; SoundprintNotificationCenter.success("Previous album restored") }
                                        .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the previous album.") }
                                }
                            }
                        }
                        .onFailure { actionError = it.message ?: "Could not add song to album." }
                }
            }
        )
    }
    pendingSongInfoSave?.let { (previous, updated) ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.SAVE_SONG_METADATA,
            itemName = previous.title,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { pendingSongInfoSave = null },
            onConfirm = {
                pendingSongInfoSave = null
                scope.launch {
                    busy = true
                    runCatching { withContext(Dispatchers.IO) { libraryManager.updateSongMetadata(updated) } }
                        .onSuccess {
                            editTrack = null
                            refreshVersion++
                            SoundprintNotificationCenter.successWithAction("Song information updated", "Undo") {
                                scope.launch {
                                    runCatching { withContext(Dispatchers.IO) { libraryManager.updateSongMetadata(previous) } }
                                        .onSuccess { refreshVersion++; SoundprintNotificationCenter.success("Previous song information restored") }
                                        .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore song information.") }
                                }
                            }
                        }
                        .onFailure { actionError = it.message ?: "Could not save song information." }
                    busy = false
                }
            }
        )
    }
    editTrack?.let { target ->
        SoundprintEditSongInfoPanel(
            track = target,
            busy = busy,
            onDismiss = { if (!busy) editTrack = null },
            onSave = { updated -> pendingSongInfoSave = target to updated }
        )
    }

    recycleTrack?.let { target ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.MOVE_TRACK_TO_RECYCLE_BIN,
            itemName = target.title,
            context = SoundprintTabContext.LIBRARY,
            onDismiss = { if (!busy) recycleTrack = null },
            confirmEnabled = !busy,
            busy = busy,
            onConfirm = {
                scope.launch {
                    busy = true
                    runCatching { withContext(Dispatchers.IO) { libraryManager.moveToRecycleBin(target.id, "Removed from artist view") } }
                        .onSuccess {
                            playback.removeTrackFromQueue(target.id)
                            recycleTrack = null
                            refreshVersion++
                            SoundprintNotificationCenter.successWithAction("Moved to Recycle Bin", "Undo") {
                                scope.launch {
                                    runCatching { withContext(Dispatchers.IO) { libraryManager.restoreFromRecycleBin(target.id) } }
                                        .onSuccess { refreshVersion++; SoundprintNotificationCenter.success("Song restored") }
                                        .onFailure { SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the song.") }
                                }
                            }
                        }
                        .onFailure { actionError = it.message ?: "Could not move song to Recycle Bin." }
                    busy = false
                }
            }
        )
    }

    actionError?.let { message ->
        SoundprintDialog(
            context = SoundprintTabContext.LIBRARY,
            title = "Could not complete that action",
            icon = SoundprintIcons.CircleAlert,
            onDismissRequest = { actionError = null },
            subtitle = message,
            content = { Spacer(Modifier.height(1.dp)) },
            actions = {
                androidx.compose.material3.TextButton(onClick = { actionError = null }) {
                    Text("OK", fontWeight = FontWeight.SemiBold)
                }
            }
        )
    }
}

@Composable
private fun HomeSearchScreen(library: MusicLibraryManager, playback: SoundprintPlaybackConnection, onBack: () -> Unit) {
    val context = LocalContext.current
    val playlistPresetStore = remember(context) { PlaylistPlaybackPresetStore(context) }
    var query by remember { mutableStateOf("") }
    var favoriteRefresh by remember { mutableIntStateOf(0) }
    var songs by remember { mutableStateOf(emptyList<MusicTrack>()) }
    var albums by remember { mutableStateOf(emptyList<LibraryAlbum>()) }
    var artists by remember { mutableStateOf(emptyList<LibraryArtist>()) }
    var playlists by remember { mutableStateOf(emptyList<ManagedPlaylist>()) }
    var loading by remember { mutableStateOf(false) }
    LaunchedEffect(query, favoriteRefresh) {
        val term = query.trim()
        if (term.isBlank()) {
            songs = emptyList(); albums = emptyList(); artists = emptyList(); playlists = emptyList()
        } else {
            loading = true
            val result = withContext(Dispatchers.IO) {
                Triple(
                    library.searchSongs(term),
                    library.albums().filter { soundprintSearchMatches(term, it.name, it.artist) }.take(8),
                    Pair(
                        library.artists().filter { soundprintSearchMatches(term, it.name) }.take(8),
                        library.playlists().filter { soundprintSearchMatches(term, it.name) }.take(8)
                    )
                )
            }
            songs = result.first
            albums = result.second
            artists = result.third.first
            playlists = result.third.second
            loading = false
        }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            HeaderAction(SoundprintIcons.ArrowLeft, "Back", onClick = onBack)
            Spacer(Modifier.width(8.dp))
            Text("Search your music", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
        }
        SearchBox(query, { query = it }, "Songs, artists, albums or playlists…")
        when {
            query.isBlank() -> Text("Search songs, artists, albums and playlists in your library.", Modifier.padding(20.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            loading -> Text("Searching…", Modifier.padding(20.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            songs.isEmpty() && albums.isEmpty() && artists.isEmpty() && playlists.isEmpty() ->
                Text("No matches found.", Modifier.padding(20.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (songs.isNotEmpty()) {
                    item { Text("SONGS · ${songs.size}", Modifier.padding(start = 4.dp, top = 8.dp), fontSize = 10.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    items(songs, key = { it.id }) { track ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { playback.playTracks(songs, songs.indexOfFirst { it.id == track.id }, openNowPlayingIfSameTrackIsPlaying = true) }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            NativeArtwork(track.artworkUri, track.id, Modifier.size(42.dp), 9)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(track.title, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${track.artist} · ${track.album}", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            SoundprintFavoriteIcon(filled = track.isFavorite, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary, hideWhenEmpty = true)
if (track.isFavorite) Spacer(Modifier.width(6.dp))
                            SoundprintCompactTrackMenu(track) { action ->
                                when (action) {
                                    "Play next" -> playback.enqueue(listOf(track), next = true)
                                    "Add to queue" -> playback.enqueue(listOf(track))
                                    "Favorite" -> {
                                        library.toggleFavorite(track.id)
                                        favoriteRefresh++
                                    }
                                }
                            }
                        }
                    }
                }
                if (albums.isNotEmpty()) {
                    item { Text("ALBUMS", Modifier.padding(start = 4.dp, top = 12.dp), fontSize = 10.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    items(albums, key = { it.id }) { album ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { playback.playTracks(album.tracks) }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            NativeArtwork(album.artworkUri, album.id, Modifier.size(42.dp), 9)
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(album.name, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                                Text("${album.artist} · ${album.tracks.size} songs", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            SoundprintIcon(SoundprintIcons.Play, null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                if (artists.isNotEmpty()) {
                    item { Text("ARTISTS", Modifier.padding(start = 4.dp, top = 12.dp), fontSize = 10.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    items(artists, key = { it.name }) { artist ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
                            val artistTracks = library.artistTracks(artist.name)
                            playback.playTracks(artistTracks)
                        }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            SoundprintIcon(SoundprintIcons.Music2, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(32.dp))
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(artist.name, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                                Text("${artist.tracks.size} songs", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            SoundprintIcon(SoundprintIcons.Play, null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                if (playlists.isNotEmpty()) {
                    item { Text("PLAYLISTS", Modifier.padding(start = 4.dp, top = 12.dp), fontSize = 10.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    items(playlists, key = { it.id }) { playlist ->
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
                            val preset = playlistPresetStore.get(playlist.id)
                            val playlistTracks = library.playlistTracks(playlist.id)
                            val hasPro = SoundprintProGate.isResolved && SoundprintProGate.hasPro
                            if (preset.enabled && hasPro) playback.playTracks(playlistTracks, playlistPreset = preset)
                            else playback.playTracks(playlistTracks)
                        }.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            SoundprintIcon(SoundprintIcons.ListMusic, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(30.dp))
                            Spacer(Modifier.width(10.dp))
                            Text(playlist.name, Modifier.weight(1f), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                            SoundprintIcon(SoundprintIcons.Play, null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddMusicMenuButton(
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    secondary: Boolean = false
) {
    Box(modifier) {
        Row(
            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(if (secondary) 18.dp else 50.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f))
                .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.32f), RoundedCornerShape(if (secondary) 18.dp else 50.dp))
                .clickable(onClick = onClick).padding(horizontal = 18.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SoundprintIcon(SoundprintIcons.AddMusic, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(10.dp))
            Text("Add music", color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun HeaderAction(icon: Int, description: String, tint: Color = MaterialTheme.colorScheme.onSurface, onClick: () -> Unit = {}) {
    Box(
        modifier = Modifier.size(36.dp).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        SoundprintIcon(icon, description, Modifier.size(20.dp), tint = tint)
    }
}

@Composable
private fun ProHeaderAction(onClick: () -> Unit) {
    Box(
        modifier = Modifier.size(36.dp).clip(CircleShape).clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        // The Pro entry point is permanent navigation, not a gated feature badge.
        // Keep the canonical marker visible for both Free and Pro accounts.
        SoundprintProSparkle(
            modifier = Modifier.size(16.dp),
            contentDescription = "Soundprint Pro"
        )
    }
}

@Composable
private fun FeatureLabel(icon: Int, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SoundprintIcon(icon, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
    }
}

@Composable
private fun LibraryScreen(
    title: String,
    subtitle: String,
    icon: Int,
    libraryManager: MusicLibraryManager,
    playback: SoundprintPlaybackConnection,
    onImportFiles: () -> Unit,
    onBack: () -> Unit,
    initialRecycleBinOpen: Boolean = false,
    onInitialRecycleBinConsumed: () -> Unit = {},
    onRecycleBinBack: (() -> Unit)? = null,
    twinSenseController: TwinSenseScanController
) {
    when (title) {
        "Songs" -> SongsScreen(libraryManager, playback, onImportFiles, onBack, twinSenseController, initialRecycleBinOpen, onInitialRecycleBinConsumed, onRecycleBinBack)
        "Albums" -> AlbumsScreen(onBack)
        else -> PlaylistsScreen(onBack)
    }
}

@Composable
private fun SongsScreen(
    libraryManager: MusicLibraryManager,
    playback: SoundprintPlaybackConnection,
    onImportFiles: () -> Unit,
    onBack: () -> Unit,
    twinSenseController: TwinSenseScanController,
    initialRecycleBinOpen: Boolean = false,
    onInitialRecycleBinConsumed: () -> Unit = {},
    onRecycleBinBack: (() -> Unit)? = null
) {
    SoundprintSongsLibraryScreen(
        library = libraryManager, playback = playback, onImport = onImportFiles, onBack = onBack,
        twinSenseController = twinSenseController, initialRecycleBinOpen = initialRecycleBinOpen,
        onInitialRecycleBinConsumed = onInitialRecycleBinConsumed, onRecycleBinBack = onRecycleBinBack
    )
}

@Composable
private fun AlbumsScreen(onBack: () -> Unit) {
    Column(modifier = Modifier.fillMaxSize()) {
        PageTitle("Albums", "0 albums", onBack)
        EmptyLibraryState(
            icon = SoundprintIcons.Disc3,
            title = "No albums yet",
            description = "Add music to your device and scan your library — albums are grouped from your files' tags."
        )
    }
}

@Composable
private fun PlaylistsScreen(onBack: () -> Unit) {
    var query by remember { mutableStateOf("") }
    var createOpen by remember { mutableStateOf(false) }
    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier.fillMaxWidth()
                
                .padding(
                    start = 12.dp, end = 12.dp,
                    top = 12.dp,
                    bottom = 12.dp
                ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(36.dp).clip(CircleShape).clickable(onClick = onBack).padding(8.dp), contentAlignment = Alignment.Center) {
                SoundprintIcon(SoundprintIcons.ArrowLeft, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface)
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text("Playlists", fontSize = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp, color = MaterialTheme.colorScheme.onBackground)
                Text("0 playlists", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Box(
                Modifier.size(36.dp).clip(CircleShape).clickable { createOpen = !createOpen },
                contentAlignment = Alignment.Center
            ) { SoundprintIcon(SoundprintIcons.Plus, "New playlist", tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(20.dp)) }
        }
        Spacer(Modifier.height(0.dp))
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(19.dp)
        ) {
            SearchBox(query, { query = it }, "Search playlists…")
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("SMART MIXES", fontSize = 12.sp, letterSpacing = 1.4.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                PlaylistMix(SoundprintIcons.Heart, "Liked Songs", "0 songs")
                PlaylistMix(SoundprintIcons.Clock, "Recently Played", "0 songs")
                PlaylistMix(SoundprintIcons.ListMusic, "Recently Added", "0 songs")
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Smart playlists", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                        Text("Automatically updated from your listening and library", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Box(
                        Modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary)
                            .clickable { createOpen = !createOpen }.padding(horizontal = 12.dp, vertical = 9.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            SoundprintIcon(SoundprintIcons.Plus, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(15.dp))
                            Text("New smart playlist", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimary)
                        }
                    }
                }
                AnimatedVisibility(
                    visible = createOpen,
                    enter = expandVertically(tween(240)) + fadeIn(tween(220)),
                    exit = shrinkVertically(tween(200)) + fadeOut(tween(140))
                ) {
                    Text("Playlist creation will be connected to your local music library in the next implementation pass.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (query.isNotBlank()) {
                Text("No playlists match your search.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                EmptyLibraryState(
                    icon = SoundprintIcons.ListMusic,
                    title = "No playlists yet",
                    description = "Create a playlist to collect songs, or build a smart playlist that updates automatically."
                )
            }
        }
    }
}

@Composable
private fun SearchBox(value: String, onValueChange: (String) -> Unit, placeholder: String) {
    SoundprintSearchField(value, onValueChange, placeholder, compact = true)
}

@Composable
private fun SoundprintActionButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Box(
        modifier = modifier.clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary)
            .clickable(onClick = onClick).padding(horizontal = 17.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center
    ) { Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onPrimary) }
}

@Composable
private fun EmptyLibraryState(icon: Int, title: String, description: String) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 64.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(Modifier.size(64.dp).clip(RoundedCornerShape(22.dp)).background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            SoundprintIcon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(28.dp))
        }
        Text(title, modifier = Modifier.padding(top = 15.dp), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
        Text(description, modifier = Modifier.padding(top = 5.dp), fontSize = 12.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SoundprintActionButton("Add music", Modifier.padding(top = 16.dp)) {}
    }
}

@Composable
private fun PlaylistMix(icon: Int, title: String, subtitle: String) {
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surface).clickable { }.padding(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
            SoundprintIcon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        SoundprintIcon(SoundprintIcons.ChevronRight, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(17.dp))
    }
}

@Composable
internal fun PageTitle(title: String, subtitle: String, onBack: () -> Unit, showDivider: Boolean = true) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(
                start = 12.dp, end = 12.dp,
                top = 12.dp,
                bottom = 12.dp
            ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier.size(36.dp).clip(CircleShape).clickable(onClick = onBack)
                    .padding(8.dp),
                contentAlignment = Alignment.Center
            ) {
                SoundprintIcon(SoundprintIcons.ArrowLeft, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface)
            }
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.3).sp, color = MaterialTheme.colorScheme.onBackground)
                if (subtitle.isNotBlank()) Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (showDivider) Spacer(Modifier.height(0.dp))
    }
}

@Composable
private fun ListeningOptionsPrompt(onDismiss: () -> Unit, onReview: () -> Unit) {
    val context = LocalContext.current
    val off = listOfNotNull(
        "Listening history".takeUnless { SoundprintListeningPreferences.historyEnabled(context) },
        "Routine learning".takeUnless { SoundprintListeningPreferences.routineLearningEnabled(context) },
        "Cloud sync".takeUnless { SoundprintListeningPreferences.cloudSyncEnabled(context) }
    )
    SoundprintTab(
        title = "Optional listening features",
        subtitle = "Settings → Listening & personalization",
        context = SoundprintTabContext.SETTINGS,
        icon = SoundprintIcons.ShieldCheck,
        onDismissRequest = onDismiss,
        content = {
            Text(off.joinToString(" · "), color = MaterialTheme.colorScheme.onSurface,
                fontSize = 15.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
            Text("Currently off. Choose what to enable, or keep listening as you are.",
                Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp, lineHeight = 19.sp)
        },
        actions = listOf(
            SoundprintTabAction("Not now", onDismiss, SoundprintTabActionStyle.SECONDARY),
            SoundprintTabAction("Review", { onDismiss(); onReview() }, SoundprintTabActionStyle.PRIMARY)
        )
    )
}

@Composable
private fun SettingsScreen(
    previewTrackId: String?,
    reviewListening: Boolean,
    onListeningReviewOpened: () -> Unit,
    onManageData: () -> Unit,
    onAccount: () -> Unit,
    playerInset: androidx.compose.ui.unit.Dp,
    libraryManager: MusicLibraryManager,
    scanner: ClapLibraryScanner,
    appScope: CoroutineScope,
    themeMode: String,
    onThemeModeChange: (String) -> Unit,
    selectedPalette: String,
    onPaletteChange: (String) -> Unit,
    onBack: () -> Unit,
    onOpenPro: () -> Unit,
    onOpenRecycleBin: () -> Unit,
    scrollState: androidx.compose.foundation.ScrollState,
    libraryTrackCount: Int,
    librarySources: List<MusicLibrarySource>,
    libraryStatus: String,
    onImportMusic: () -> Unit,
    onImportFiles: () -> Unit,
    onRescan: () -> Unit,
    onChangeCustomArtwork: (Boolean) -> Unit,
    onRemoveSource: (String) -> Unit,
    onBackup: () -> Unit,
    onRestore: () -> Unit,
    onClearLibrary: suspend () -> Unit,
    onLibraryRestored: suspend () -> Unit,
    onClearHistory: suspend () -> Unit,
    watchedFolderName: String?,
    folderWatchEnabled: Boolean,
    folderWatchLastScan: Long,
    watchedFolderPendingCount: Int,
    onAddWatchedFolderPending: () -> Unit,
    autoAddNewSongs: Boolean,
    onAutoAddNewSongsChange: (Boolean) -> Unit,
    onChooseWatchedFolder: () -> Unit,
    onToggleFolderWatch: (Boolean) -> Unit,
    onForgetWatchedFolder: () -> Unit,
    onScanWatchedFolder: () -> Unit,
    onOpenTagEditor: () -> Unit
) {
    val proAccess = LocalSoundprintProUiAccess.current
    fun selectPalette(name: String) {
        if (name == "Amber" || name == "Lavender" || proAccess.entitled) {
            onPaletteChange(name)
        } else {
            proAccess.onOpenPro()
        }
    }
    var query by remember { mutableStateOf("") }
    val settingsContext = LocalContext.current
    val playerStyle = rememberPlayerStyle()
    var stylesOpen by rememberSaveable { mutableStateOf(false) }
    if (stylesOpen) {
        val preview by androidx.compose.runtime.produceState<MusicTrack?>(null, previewTrackId) {
            value = withContext(Dispatchers.IO) {
                previewTrackId?.let { libraryManager.song(it) } ?: libraryManager.trackPage(null, 1).firstOrNull()
            }
        }
        PlayerStylePicker(playerStyle, preview) { stylesOpen = false }
    }
    val lockScreenPrefs by SoundprintPreferences.themeSettings(settingsContext).collectAsState(
        initial = SoundprintThemeSettings(lockScreenPlayerEnabled = false)
    )
    var telemetryEnabled by remember(settingsContext) {
        mutableStateOf(SoundprintTelemetry.isEnabled(settingsContext))
    }
    val artworkPreferences = remember(settingsContext) { settingsContext.getSharedPreferences("soundprint_native_preferences", 0) }
    val playbackPrefs = remember(settingsContext) { settingsContext.getSharedPreferences("soundprint_playback_options", 0) }
    var gapless by remember { mutableStateOf(playbackPrefs.getBoolean("gapless_enabled", false)) }
    var fadeOnPause by remember { mutableStateOf(playbackPrefs.getBoolean("fade_on_pause", false)) }
    var loudness by remember { mutableStateOf(playbackPrefs.getBoolean("loudness_leveling", false)) }
    var crossfade by remember { mutableIntStateOf(playbackPrefs.getInt("crossfade_seconds", 0).coerceIn(0, 8)) }
    var resume by remember { mutableStateOf(playbackPrefs.getBoolean("resume_playback", true)) }
    var rememberPosition by remember { mutableStateOf(playbackPrefs.getBoolean("remember_position", true)) }
    var seekSeconds by remember { mutableIntStateOf(playbackPrefs.getInt("double_tap_seek_seconds", 10).coerceIn(5, 60)) }
    var replaceQueue by remember { mutableStateOf(playbackPrefs.getBoolean("replace_queue_on_play", false)) }
    var customArtwork by remember { mutableStateOf(artworkPreferences.getBoolean("custom_artwork_enabled", false)) }
    var lyricsAutofillEnabled by remember {
        mutableStateOf(artworkPreferences.getBoolean("lyrics_metadata_autofill_enabled", true))
    }
    var policiesOpen by remember { mutableStateOf(false) }
    val listeningPreferences = remember(settingsContext) { SoundprintListeningPreferences.preferences(settingsContext) }
    var cloudSyncEnabled by remember { mutableStateOf(SoundprintListeningPreferences.cloudSyncEnabled(settingsContext)) }
    var historyEnabled by remember { mutableStateOf(SoundprintListeningPreferences.historyEnabled(settingsContext)) }
    var musicRecommendationsEnabled by remember { mutableStateOf(SoundprintListeningPreferences.musicRecommendationsEnabled(settingsContext)) }
    var playlistRecommendationsEnabled by remember { mutableStateOf(SoundprintListeningPreferences.playlistRecommendationsEnabled(settingsContext)) }
    var automaticPlaylistsEnabled by remember { mutableStateOf(SoundprintListeningPreferences.automaticPlaylistsEnabled(settingsContext)) }
    var backgroundActivityEnabled by remember { mutableStateOf(SoundprintListeningPreferences.backgroundActivityEnabled(settingsContext)) }
    var routineLearningEnabled by remember { mutableStateOf(SoundprintListeningPreferences.routineLearningEnabled(settingsContext)) }
    var routineRecommendationsEnabled by remember { mutableStateOf(SoundprintListeningPreferences.routineRecommendationsEnabled(settingsContext)) }
    var routineLeadTimeMinutes by remember { mutableIntStateOf(SoundprintListeningPreferences.routineLeadTimeMinutes(settingsContext)) }
    var recommendationNotificationsEnabled by remember { mutableStateOf(SoundprintListeningPreferences.recommendationNotificationsEnabled(settingsContext)) }
    var rediscoveryEnabled by remember { mutableStateOf(SoundprintListeningPreferences.rediscoveryEnabled(settingsContext)) }
    val scanState by scanner.state.collectAsState()
    var backgroundMoodScan by remember { mutableStateOf(scanner.autoScanEnabled()) }
    LaunchedEffect(scanner) { scanner.refreshSummary() }
    DisposableEffect(artworkPreferences) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (key) {
                "custom_artwork_enabled" -> {
                    customArtwork = artworkPreferences.getBoolean("custom_artwork_enabled", false)
                }
                "lyrics_metadata_autofill_enabled" -> {
                    lyricsAutofillEnabled = artworkPreferences.getBoolean("lyrics_metadata_autofill_enabled", true)
                }
            }
        }
        artworkPreferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { artworkPreferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    var clearDialog by remember { mutableStateOf(false) }
    var historyDialog by remember { mutableStateOf(false) }
    var pendingRemoveSource by remember { mutableStateOf<MusicLibrarySource?>(null) }
    var confirmForgetWatchedFolder by remember { mutableStateOf(false) }
    var helpDialog by remember { mutableStateOf(false) }
    val needle = query.trim().lowercase()
    fun matches(vararg words: String): Boolean =
        soundprintSearchMatches(needle, *words)
    val history = remember(settingsContext) { SettingsSearchHistory(settingsContext) }
    var recentTerms by remember(history) { mutableStateOf(history.recent()) }
    var searchFocused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    fun commitSearch(term: String) {
        recentTerms = history.commit(term)
        focusManager.clearFocus()
    }
    val paidSettings = remember {
        setOf("gapless", "loudness", "crossfade", "lyrics-autofill", "mood-scan",
            "routine-recommendations", "recommendation-notifications", "routine-lead-time",
            "auto-add", "folder-watch", "custom-artwork")
    }
    val settingSearchEntries = remember { listOf(
        Triple("Player Styles", "player-styles", PLAYER_STYLE_SEARCH),
        Triple("Theme", "theme", "appearance light dark system"),
        Triple("Colour palette", "palette", "appearance colors colours amber blue emerald mono lavender purple aurora teal turquoise sakura rose pink cherry blossom vesper aubergine citron lime"),
        Triple("Lock screen player", "lock-screen-player", "lockscreen display notification preview artwork sleep"),
        Triple("Gapless playback", "gapless", "audio seamless track transitions"),
        Triple("Fade on pause", "fade", "audio pause stop fade"),
        Triple("Loudness leveling", "loudness", "audio volume consistent"),
        Triple("Crossfade", "crossfade", "audio transition seconds cross fade overlap"),
        Triple("Song info autofill", "lyrics-autofill", "lyrics automatic auto-fill autofill metadata title artist album song details pro"),
        Triple("Background mood scan", "mood-scan", "music intelligence background offline mood scanner analysis progress"),
        Triple("Cloud sync", "cloud-sync", "sync listening history routines upload account"),
        Triple("Listening history", "history-enabled", "history recently played play count listening stats tracking privacy"),
        Triple("Music recommendations", "music-recommendations", "discover recommendations personalized music suggestions disable"),
        Triple("Playlist recommendations", "playlist-recommendations", "smart mixes playlist suggestions disable"),
        Triple("Automatic playlists", "automatic-playlists", "smart playlist rules automatic refresh updates pause"),
        Triple("Background activity", "background-activity", "allow disable background scans folder watch auto add automation battery"),
        Triple("Music rediscovery", "rediscovery", "rediscover forgotten songs old music not listened to in a while home banner offline"),
        Triple("Learn my listening routines", "routine-learning", "personal intelligence routine learning listening habits"),
        Triple("Routine recommendations", "routine-recommendations", "personal intelligence personalised recommendations routine patterns pro"),
        Triple("Recommendation notifications", "recommendation-notifications", "personal intelligence proactive alerts notifications pro"),
        Triple("Suggestion lead time", "routine-lead-time", "personal intelligence activity routine minutes before suggestion notification"),
        Triple("Resume playback", "resume", "playback startup launch restore last song"),
        Triple("Remember position", "remember-position", "playback continue progress position"),
        Triple("Double-tap to seek", "double-tap", "playback skip seconds now playing"),
        Triple("Replace queue on play", "replace-queue", "queue playlist clear append"),
        Triple("Auto-add newly discovered songs", "auto-add", "queue import newly found audio"),
        Triple("Folder auto-watch", "folder-watch", "queue folder monitor scan"),
        Triple("Custom artwork", "custom-artwork", "library covers artwork"),
        Triple("Your music", "your-music", "library add folder import audio"),
        Triple("Import audio files", "import-files", "library add individual songs music files"),
        Triple("Recycle Bin", "recycle-bin", "library trash deleted removed restore songs"),
        Triple("Rescan folders", "rescan", "library scan saved locations"),
        Triple("Audio tag editor", "tag-editor", "library edit title artist album genre metadata"),
        Triple("Playback history", "history", "library recently played listening statistics clear"),
        Triple("Backup library", "backup", "library export save json"),
        Triple("Restore backup", "restore", "library import json recover"),
        Triple("Skip short tracks", "ignore-clips", "library ignore clips import playback ringtones notifications seconds 5 10 15 20 25 30"),
        Triple("Manage your data", "manage-data", "sensitive privacy delete synced data account favourites routines history"),
        Triple("Delete account", "delete-account", "sensitive privacy account deletion"),
        Triple("Clear library", "clear-library", "library remove delete music"),
        Triple("Replay tutorial", "replay-tutorial", "tutorial walkthrough"),
        Triple("Help & Info", "help-info", "about help guide answers"),
        Triple("Soundprint Pro", "pro", "about premium features"),
        Triple("About & Legal", "policies", "privacy policy terms refunds copyright"),
        Triple("Share anonymous diagnostics", "telemetry", "telemetry performance error reports privacy"),
        Triple("Version", "version", "about app build")
    ) }
    val settingRequesters = remember { settingSearchEntries.associate { it.second to BringIntoViewRequester() } }
    var pendingSettingNavigation by remember { mutableStateOf<String?>(null) }
    val reviewTarget = "listening-review"
    val reviewing = pendingSettingNavigation == reviewTarget
    var contentOrigin by remember(reviewing) { mutableStateOf<LayoutCoordinates?>(null) }
    var historyBounds by remember(reviewing) { mutableStateOf<LayoutCoordinates?>(null) }
    var sectionBounds by remember(reviewing) { mutableStateOf<LayoutCoordinates?>(null) }
    var cloudBounds by remember(reviewing) { mutableStateOf<LayoutCoordinates?>(null) }
    val reviewPulse = remember { Animatable(0f) }
    val accent = MaterialTheme.colorScheme.primary
    val reviewHighlight = if (reviewing) Modifier.drawBehind {
        drawRect(accent.copy(alpha = reviewPulse.value))
    } else Modifier

    LaunchedEffect(reviewListening) {
        if (reviewListening) {
            focusManager.clearFocus()
            query = ""
            pendingSettingNavigation = reviewTarget
        }
    }
    LaunchedEffect(pendingSettingNavigation) {
        val target = pendingSettingNavigation ?: return@LaunchedEffect
        if (target != reviewTarget) {
            query = ""
            delay(120L)
            settingRequesters[target]?.bringIntoView()
            pendingSettingNavigation = null
            return@LaunchedEffect
        }

        try {
            // Measure both edges in scroll-content coordinates, independent of the saved scroll.
            val destination = snapshotFlow {
                val section = sectionBounds?.takeIf { it.isAttached } ?: return@snapshotFlow null
                val cloud = cloudBounds?.takeIf { it.isAttached } ?: return@snapshotFlow null
                val history = historyBounds?.takeIf { it.isAttached } ?: return@snapshotFlow null
                val content = contentOrigin?.takeIf { it.isAttached } ?: return@snapshotFlow null
                val viewport = scrollState.viewportSize.takeIf { it > 0 } ?: return@snapshotFlow null
                val historyTop = content.localPositionOf(history, Offset.Zero).y.toInt()
                val cloudTop = content.localPositionOf(cloud, Offset.Zero).y.toInt()
                val top = content.localPositionOf(section, Offset.Zero).y.toInt()
                val bottom = cloudTop + cloud.size.height
                // Prefer the heading, but keep Cloud sync visible above the mini player on short screens.
                when {
                    bottom - historyTop <= viewport -> maxOf(top, bottom - viewport)
                    !historyEnabled -> historyTop
                    else -> cloudTop
                }
            }.filterNotNull().first()
            scrollState.scrollTo(destination)
            onListeningReviewOpened()
            repeat(3) {
                reviewPulse.animateTo(0.18f, tween(320))
                reviewPulse.animateTo(0f, tween(480))
            }
        } finally {
            if (pendingSettingNavigation == reviewTarget) pendingSettingNavigation = null
        }
    }
    val suggestions = remember {
        settingSearchEntries.filter { it.second in setOf("theme", "crossfade", "lock-screen-player", "background-activity", "history-enabled") }
    }
    val showSuggestions = searchFocused && needle.isBlank()
    val settingSearchResults = when {
        showSuggestions -> suggestions
        needle.isBlank() -> emptyList()
        else -> settingSearchEntries.filter { (label, _, keywords) -> soundprintSearchMatches(needle, label, keywords) }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        PageTitle("Settings", "", onBack, showDivider = false)
        // Keep bringIntoView's viewport above the floating playback controls.
        Column(modifier = Modifier.fillMaxSize().padding(bottom = playerInset).verticalScroll(scrollState).padding(bottom = 24.dp)) {
            // A sibling at the start of the content gives a stable origin even after restoring scroll.
            if (reviewing) Spacer(Modifier.height(0.dp).onGloballyPositioned { contentOrigin = it })
            SettingsSearchBox(query, { query = it }, { searchFocused = it }, { commitSearch(query) })
            if (showSuggestions || needle.isNotBlank()) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surface)
                        
                ) {
                    if (showSuggestions) {
                        if (recentTerms.isNotEmpty()) {
                            Row(Modifier.fillMaxWidth().padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Recent searches", Modifier.weight(1f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                TextButton(onClick = { history.clear(); recentTerms = emptyList() }) {
                                    Text("Clear history", fontSize = 12.sp)
                                }
                            }
                            recentTerms.forEach { term ->
                                Text(term, Modifier.fillMaxWidth().clickable {
                                    query = term
                                    commitSearch(term)
                                }.padding(horizontal = 14.dp, vertical = 12.dp),
                                    fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            SettingsDivider()
                        }
                        Text("Suggested settings", Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    if (settingSearchResults.isEmpty()) {
                        Text("No settings found. Try another search.", Modifier.padding(14.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        settingSearchResults.forEach { (label, key, _) ->
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    commitSearch(query)
                                    pendingSettingNavigation = key
                                }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(label, Modifier.weight(1f), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                                if (key in paidSettings) ProFeatureBadge(Modifier.padding(end = 4.dp))
                                Text(
                                    when (key) {
                                        "theme", "palette", "lock-screen-player", "player-styles" -> "Appearance"
                                        "manage-data", "delete-account" -> "Sensitive"
                                        "telemetry" -> "Diagnostics"
                                        "gapless", "fade", "loudness", "crossfade" -> "Audio"
                                        "lyrics-autofill" -> "Lyrics"
                                        "mood-scan" -> "Music intelligence"
                                        "history-enabled", "cloud-sync", "routine-learning", "music-recommendations", "playlist-recommendations", "automatic-playlists", "background-activity", "rediscovery" -> "Listening & personalization"
                                        "routine-recommendations", "recommendation-notifications", "routine-lead-time" -> "Personal Intelligence"
                                        "resume", "remember-position", "double-tap" -> "Playback"
                                        "replace-queue", "auto-add", "folder-watch" -> "Queue"
                                        "custom-artwork", "your-music", "import-files", "recycle-bin", "rescan", "tag-editor", "history", "backup", "restore", "ignore-clips", "clear-library" -> "Library"
                                        "replay-tutorial" -> "Tutorial"
                                        else -> "About"
                                    },
                                    fontSize = 10.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            SettingsDivider()
                        }
                    }
                }
            }
            if (matches("appearance theme colour palette amber blue emerald mono lavender purple aurora sakura vesper citron lime lock screen player", PLAYER_STYLE_SEARCH)) {
                SettingsSection("APPEARANCE") {
                    Column(Modifier.fillMaxWidth().bringIntoViewRequester(settingRequesters.getValue("theme")).padding(horizontal = 16.dp, vertical = 14.dp)) {
                        Text("Theme", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ThemeChoice(Modifier.weight(1f), "System", SoundprintIcons.SunMoon, themeMode == "system") { onThemeModeChange("system") }
                            ThemeChoice(Modifier.weight(1f), "Light", SoundprintIcons.Sun, themeMode == "light") { onThemeModeChange("light") }
                            ThemeChoice(Modifier.weight(1f), "Dark", SoundprintIcons.Moon, themeMode == "dark") { onThemeModeChange("dark") }
                        }
                        Spacer(Modifier.height(16.dp))
                        Text("Colour palette", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                        Spacer(Modifier.height(8.dp))
                        Column(Modifier.bringIntoViewRequester(settingRequesters.getValue("palette")), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PaletteChoice("Lavender", selectedPalette == "Lavender", Modifier.weight(1f)) { selectPalette("Lavender") }
                                PaletteChoice("Amber", selectedPalette == "Amber", Modifier.weight(1f)) { selectPalette("Amber") }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PaletteChoice("Emerald", selectedPalette == "Emerald", Modifier.weight(1f)) { selectPalette("Emerald") }
                                PaletteChoice("Mono", selectedPalette == "Mono", Modifier.weight(1f)) { selectPalette("Mono") }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PaletteChoice("Aurora", selectedPalette == "Aurora", Modifier.weight(1f)) { selectPalette("Aurora") }
                                PaletteChoice("Sakura", selectedPalette == "Sakura", Modifier.weight(1f)) { selectPalette("Sakura") }
                            }
                            // Two-colour signature palettes are intentionally grouped at the bottom.
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                PaletteChoice("Blue & white", selectedPalette == "Blue", Modifier.weight(1f)) { selectPalette("Blue") }
                                PaletteChoice("Vesper", selectedPalette == "Vesper", Modifier.weight(1f)) { selectPalette("Vesper") }
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        SettingsActionRow(
                            "Player Styles", "Now Playing · ${playerStyle.label}", "Preview",
                            modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("player-styles"))
                        ) { stylesOpen = true }
                        SettingsToggleRow(
                            "Lock screen player",
                            "Tap the playback notification to open Soundprint's themed player while music plays",
                            lockScreenPrefs.lockScreenPlayerEnabled,
                            modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("lock-screen-player"))
                        ) { enabled -> appScope.launch { SoundprintPreferences.setLockScreenPlayerEnabled(settingsContext, enabled) } }
                        if (lockScreenPrefs.lockScreenPlayerEnabled) {
                            SettingsActionRow(
                                "Open lock screen player",
                                "Preview the player while music is playing",
                                "Open",
                                onClick = {
                                    settingsContext.startActivity(android.content.Intent(settingsContext, LockScreenPlayerActivity::class.java)
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                                }
                            )
                        }
                    }
                }
            }
            if (matches("audio gapless playback fade pause loudness leveling crossfade")) {
                SettingsSection("AUDIO") {
                    SettingsToggleRow("Gapless playback", "Seamless transitions between queued tracks",
                        SoundprintProGate.isResolved && SoundprintProGate.hasPro && gapless,
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("gapless")),
                        proFeature = true
                    ) {
                        if (SoundprintProGate.require("Gapless playback")) {
                            gapless = it
                            playbackPrefs.edit().putBoolean("gapless_enabled", it).apply()
                        }
                    }
                    SettingsToggleRow("Fade on pause", "Short fade instead of an abrupt stop", fadeOnPause, modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("fade"))) {
                        fadeOnPause = it
                        playbackPrefs.edit().putBoolean("fade_on_pause", it).apply()
                    }
                    SettingsToggleRow("Loudness leveling", "Keep playback volume more consistent",
                        SoundprintProGate.isResolved && SoundprintProGate.hasPro && loudness,
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("loudness")),
                        proFeature = true
                    ) {
                        if (SoundprintProGate.require("Loudness leveling")) {
                            loudness = it
                            playbackPrefs.edit().putBoolean("loudness_leveling", it).apply()
                        }
                    }
                    SettingsValueRow(
                        "Crossfade",
                        "Choose how tracks transition between songs",
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("crossfade")),
                        proFeature = true,
                        controlBelow = true
                    ) {
                        SoundprintTimeChoices(
                            options = listOf(0, 2, 4, 6, 8),
                            selectedSeconds = if (crossfade == 0 || (SoundprintProGate.isResolved && SoundprintProGate.hasPro)) crossfade else null
                        ) { seconds ->
                            if (seconds == 0 || SoundprintProGate.require("Gapless playback & crossfade")) {
                                crossfade = seconds
                                playbackPrefs.edit().putInt("crossfade_seconds", seconds).apply()
                            }
                        }
                    }
                }
            }
            if (matches("lyrics song info metadata autofill auto fill")) {
                SettingsSection("LYRICS") {
                    SettingsToggleRow(
                        "Song info autofill",
                        "Automatically fill in the title, artist and album after you select a lyrics match",
                        SoundprintProGate.isResolved && SoundprintProGate.hasPro && lyricsAutofillEnabled,
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("lyrics-autofill")),
                        proFeature = true
                    ) { enabled ->
                        if (SoundprintProGate.require("Automatic song-info autofill")) {
                            lyricsAutofillEnabled = enabled
                            artworkPreferences.edit()
                                .putBoolean("lyrics_metadata_autofill_enabled", enabled)
                                .apply()
                        }
                    }
                }
            }
            if (matches("playback resume position double tap seek skip seconds")) {
                SettingsSection("PLAYBACK") {
                    SettingsToggleRow("Resume playback", "Restore the last song when Soundprint opens", resume, modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("resume"))) {
                        resume = it
                        playbackPrefs.edit().putBoolean("resume_playback", it).apply()
                    }
                    SettingsToggleRow("Remember position", "Continue from where you stopped", rememberPosition, modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("remember-position"))) {
                        rememberPosition = it
                        playbackPrefs.edit().putBoolean("remember_position", it).apply()
                    }
                    Column(Modifier.fillMaxWidth().bringIntoViewRequester(settingRequesters.getValue("double-tap")).padding(horizontal = 16.dp, vertical = 16.dp)) {
                        Text("Double-tap to seek", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                        Text("Choose how far to skip when you double-tap the Now Playing artwork.", modifier = Modifier.padding(top = 3.dp), fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(10.dp))
                        val seekOptions = listOf(5, 10, 15, 20, 30, 45, 60)
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.42f)).padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            seekOptions.chunked(4).forEach { rowOptions ->
                                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                    rowOptions.forEach { seconds ->
                                        val selected = seekSeconds == seconds
                                        Box(
                                            Modifier.weight(1f).height(36.dp).clip(RoundedCornerShape(12.dp))
                                                .background(if (seekSeconds == seconds) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f) else MaterialTheme.colorScheme.surface)
                                                .clickable { seekSeconds = seconds; playbackPrefs.edit().putInt("double_tap_seek_seconds", seconds).apply() },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text("$seconds s", fontSize = 12.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                    repeat(4 - rowOptions.size) { Spacer(Modifier.weight(1f)) }
                                }
                            }
                        }
                        Text("Current: $seekSeconds seconds", modifier = Modifier.padding(top = 8.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (matches("cloud sync routines learn habits personal intelligence listening history recommendations music playlist automatic background activity personalize privacy smart mixes rediscovery forgotten music free")) {
                SettingsSection(
                    "LISTENING & PERSONALIZATION",
                    modifier = if (reviewing) Modifier.onGloballyPositioned { sectionBounds = it } else Modifier
                ) {
                    SettingsToggleRow(
                        "Listening history",
                        "Record recently played songs, play counts, listening time and streaks. Turning this off stops new history; it does not erase existing history.",
                        historyEnabled,
                        modifier = reviewHighlight.bringIntoViewRequester(settingRequesters.getValue("history-enabled"))
                            .then(if (reviewing) Modifier.onGloballyPositioned { historyBounds = it } else Modifier)
                    ) { enabled ->
                        historyEnabled = enabled
                        synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
                            listeningPreferences.edit().putBoolean(SoundprintListeningPreferences.KEY_HISTORY_ENABLED, enabled).commit()
                            if (!enabled) SoundprintTimeAwareIntelligence.clearPersonalRoutineRecommendations(settingsContext)
                        }
                        ListeningStatsSync.onHistoryPreferenceChanged(settingsContext, enabled)
                        SoundprintTimeAwareIntelligence.schedule(settingsContext)
                    }
                    SettingsToggleRow(
                        "Learn my listening routines",
                        "Learn when you listen for routine suggestions. Turning this off forgets learned routines.",
                        routineLearningEnabled,
                        enabled = historyEnabled,
                        modifier = reviewHighlight.bringIntoViewRequester(settingRequesters.getValue("routine-learning"))
                    ) { enabled ->
                        synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
                            routineLearningEnabled = enabled
                            listeningPreferences.edit()
                                .putBoolean(SoundprintListeningPreferences.KEY_ROUTINE_LEARNING_ENABLED, enabled)
                                .apply()
                            if (!enabled) {
                                SoundprintTimeAwareIntelligence.clearPersonalRoutineRecommendations(settingsContext)
                                RoutineIntelligenceSync.forgetEverything(settingsContext)
                            } else if (SoundprintProGate.hasVerifiedProAccess()) {
                                RoutineIntelligenceSync.enqueueSync(settingsContext)
                            }
                            SoundprintTimeAwareIntelligence.schedule(settingsContext)
                        }
                    }
                    SettingsToggleRow(
                        "Cloud sync",
                        "With history on, sync plays and learned routines in the background with your account via Supabase in London, UK.",
                        cloudSyncEnabled,
                        enabled = historyEnabled,
                        modifier = reviewHighlight.bringIntoViewRequester(settingRequesters.getValue("cloud-sync"))
                            .then(if (reviewing) Modifier.onGloballyPositioned { cloudBounds = it } else Modifier)
                    ) { enabled ->
                        if (listeningPreferences.edit().putBoolean(SoundprintListeningPreferences.KEY_CLOUD_SYNC_ENABLED, enabled).commit()) {
                            cloudSyncEnabled = enabled
                            ListeningStatsSync.onCloudSyncPreferenceChanged(settingsContext, enabled)
                        }
                    }
                    SettingsToggleRow(
                        "Music recommendations",
                        "Turn off personalized music suggestions and mood-based Discover results.",
                        musicRecommendationsEnabled,
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("music-recommendations"))
                    ) { enabled ->
                        musicRecommendationsEnabled = enabled
                        synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
                            listeningPreferences.edit().putBoolean(SoundprintListeningPreferences.KEY_MUSIC_RECOMMENDATIONS_ENABLED, enabled).commit()
                            if (!enabled) SoundprintTimeAwareIntelligence.clearPrivateRecommendations(settingsContext)
                        }
                        SoundprintTimeAwareIntelligence.schedule(settingsContext)
                        if (!enabled) {
                            scanner.pause()
                        } else {
                            if (backgroundActivityEnabled && scanner.autoScanEnabled()) scanner.startScan()
                        }
                    }
                    SettingsToggleRow(
                        "Playlist recommendations",
                        "Show or hide Soundprint's automatic smart mixes, such as Recently Played and Recently Added.",
                        playlistRecommendationsEnabled,
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("playlist-recommendations"))
                    ) { enabled ->
                        playlistRecommendationsEnabled = enabled
                        listeningPreferences.edit().putBoolean(SoundprintListeningPreferences.KEY_PLAYLIST_RECOMMENDATIONS_ENABLED, enabled).apply()
                    }
                    SettingsToggleRow(
                        "Music rediscovery",
                        "Show a Home banner for music you haven't listened to in a while. Works offline and never interrupts playback.",
                        rediscoveryEnabled,
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("rediscovery"))
                    ) { enabled ->
                        rediscoveryEnabled = enabled
                        listeningPreferences.edit()
                            .putBoolean(SoundprintListeningPreferences.KEY_REDISCOVERY_ENABLED, enabled)
                            .apply()
                    }
                    SettingsToggleRow(
                        "Automatic playlists",
                        "Pause rule-based smart playlist updates. Your saved playlists and rules are kept.",
                        automaticPlaylistsEnabled,
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("automatic-playlists"))
                    ) { enabled ->
                        automaticPlaylistsEnabled = enabled
                        listeningPreferences.edit().putBoolean(SoundprintListeningPreferences.KEY_AUTOMATIC_PLAYLISTS_ENABLED, enabled).apply()
                    }
                    SettingsToggleRow(
                        "Background activity",
                        "Controls automatic mood scans, folder watching and auto-add. Turning this off pauses the current mood scan. Playback and sync are separate.",
                        backgroundActivityEnabled,
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("background-activity"))
                    ) { enabled ->
                        backgroundActivityEnabled = enabled
                        listeningPreferences.edit().putBoolean(SoundprintListeningPreferences.KEY_BACKGROUND_ACTIVITY_ENABLED, enabled).apply()
                        if (!enabled) scanner.pause()
                        else if (musicRecommendationsEnabled && scanner.autoScanEnabled()) scanner.startScan()
                    }
                }
            }
            if (matches("personal intelligence routine routines learn listening habits time aware personalised personalized recommendations notifications alerts lead time minutes before pro")) {
                SettingsSection("PERSONAL INTELLIGENCE") {
                    SettingsToggleRow(
                        "Routine recommendations",
                        "Use the routines SoundPrint has learned to recommend music that fits your usual moments, such as a morning run or evening wind-down.",
                        SoundprintProGate.hasPro && routineRecommendationsEnabled,
                        enabled = historyEnabled && routineLearningEnabled,
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("routine-recommendations")),
                        proFeature = true
                    ) { enabled ->
                        if (SoundprintProGate.require("Personal Intelligence")) {
                            synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
                                routineRecommendationsEnabled = enabled
                                listeningPreferences.edit()
                                    .putBoolean(SoundprintListeningPreferences.KEY_ROUTINE_RECOMMENDATIONS_ENABLED, enabled)
                                    .apply()
                                if (!enabled) SoundprintTimeAwareIntelligence.clearPersonalRoutineRecommendations(settingsContext)
                                else SoundprintTimeAwareIntelligence.schedule(settingsContext)
                            }
                        }
                    }
                    SettingsToggleRow(
                        "Recommendation notifications",
                        "Choose whether SoundPrint proactively notifies you when a time-aware or personal routine mix is ready.",
                        SoundprintProGate.hasPro && recommendationNotificationsEnabled,
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("recommendation-notifications")),
                        proFeature = true
                    ) { enabled ->
                        if (SoundprintProGate.require("Personal Intelligence")) {
                            synchronized(SoundprintTimeAwareIntelligence.deliveryLock) {
                                recommendationNotificationsEnabled = enabled
                                listeningPreferences.edit()
                                    .putBoolean(SoundprintListeningPreferences.KEY_RECOMMENDATION_NOTIFICATIONS_ENABLED, enabled)
                                    .apply()
                                if (!enabled) SoundprintTimeAwareIntelligence.cancelPendingNotification(settingsContext)
                                else SoundprintTimeAwareIntelligence.schedule(settingsContext)
                            }
                        }
                    }
                    SettingsValueRow(
                        "Suggestion lead time",
                        "Choose how early SoundPrint prepares a learned routine suggestion.",
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("routine-lead-time")),
                        proFeature = true,
                        controlBelow = true
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            listOf(5, 10, 15, 20, 30).forEach { minutes ->
                                val selected = routineLeadTimeMinutes == minutes
                                Box(
                                    Modifier.width(31.dp).height(30.dp).clip(RoundedCornerShape(9.dp))
                                        .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                                        .clickable {
                                            if (SoundprintProGate.require("Personal Intelligence")) {
                                                routineLeadTimeMinutes = minutes
                                                listeningPreferences.edit()
                                                    .putInt(SoundprintListeningPreferences.KEY_ROUTINE_LEAD_TIME_MINUTES, minutes)
                                                    .apply()
                                                SoundprintTimeAwareIntelligence.schedule(settingsContext)
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        "${minutes}m",
                                        fontSize = 9.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (matches("queue replace auto add newly discovered songs folder auto watch scan")) {
                SettingsSection("QUEUE") {
                    SettingsToggleRow("Replace queue on play", "Playing a list clears the previous queue", replaceQueue, modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("replace-queue"))) {
                        replaceQueue = it
                        playbackPrefs.edit().putBoolean("replace_queue_on_play", it).apply()
                    }
                    SettingsToggleRow(
                        "Auto-add newly discovered songs",
                        "Automatically import songs discovered by Folder auto-watch. Turn this off to review and add them yourself.",
                        autoAddNewSongs,
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("auto-add")),
                        proFeature = true
                    ) {
                        onAutoAddNewSongsChange(it)
                    }
                    FolderAutoWatchSettingsRow(
                        folderName = watchedFolderName,
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("folder-watch")),
                        enabled = proAccess.entitled && folderWatchEnabled,
                        lastScan = folderWatchLastScan,
                        pendingCount = watchedFolderPendingCount,
                        autoAddEnabled = autoAddNewSongs,
                        notice = libraryStatus.takeIf {
                            it.startsWith("Folder") || it.contains("discovered songs", ignoreCase = true)
                        },
                        onAddFound = onAddWatchedFolderPending,
                        onChoose = { if (!proAccess.entitled) proAccess.onOpenPro() else onChooseWatchedFolder() },
                        onToggle = { enabled ->
                            if (enabled && !proAccess.entitled) proAccess.onOpenPro() else onToggleFolderWatch(enabled)
                        },
                        onForget = onForgetWatchedFolder,
                        onScan = { if (!proAccess.entitled) proAccess.onOpenPro() else onScanWatchedFolder() }
                    )
                }
            }
            if (matches("music intelligence background mood scan offline clap2 analysis")) {
                SettingsSection("MUSIC INTELLIGENCE") {
                    if (SoundprintProGate.hasPro) {
                        SettingsToggleRow(
                            "Scan entire library in background",
                            "Build offline mood profiles for personalized Discover recommendations",
                            backgroundMoodScan,
                            modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("mood-scan")),
                            proFeature = true
                        ) { enabled ->
                            if (!enabled || SoundprintProGate.require("Discover music for your mood")) {
                                backgroundMoodScan = enabled
                                scanner.setAutoScanEnabled(enabled)
                            }
                        }
                        ClapScanProgress(scanner, scanState)
                    } else {
                        SettingsActionRow(
                            "Mood discovery",
                            "Analyze your library and discover songs by mood and activity",
                            "",
                            modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("mood-scan")),
                            proFeature = true,
                            onClick = { SoundprintProGate.require("Discover music for your mood") }
                        )
                    }
                }
            }
            if (matches("library custom artwork add music your music rescan folders audio tag editor playback history backup restore ignore clips skip short tracks seconds import ringtones notifications clear library recycle bin")) {
                SettingsSection("LIBRARY") {
                    SettingsToggleRow(
                        "Custom artwork",
                        "Show Soundprint artwork inside the app for songs without embedded cover art. This setting does not modify audio files.",
                        proAccess.entitled && customArtwork,
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("custom-artwork")),
                        proFeature = true
                    ) { enabled ->
                        if (!proAccess.entitled) {
                            proAccess.onOpenPro()
                        } else {
                            onChangeCustomArtwork(enabled)
                        }
                    }
                    SettingsActionRow("Your music", "$libraryTrackCount songs stored on this device", "Add folder", modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("your-music")), onClick = onImportMusic)
                    SettingsActionRow("Import audio files", "Choose individual audio files from your device", "Import", modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("import-files")), onClick = onImportFiles)
                    SettingsActionRow("Rescan folders", "Recover saved locations and check for new or changed songs", "Rescan", modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("rescan")), onClick = onRescan)
                    if (libraryStatus.isNotBlank()) Text(libraryStatus, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (librarySources.isNotEmpty()) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                            Text("IMPORTED LOCATIONS", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            librarySources.forEach { source ->
                                Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text(source.displayName, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(if (source.lastScannedAt > 0L) "Saved music location" else "Individual audio file", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    TextButton(onClick = { pendingRemoveSource = source }) { Text("Remove", color = MaterialTheme.colorScheme.error, fontSize = 11.sp) }
                                }
                            }
                        }
                        SettingsDivider()
                    }
                    SettingsActionRow("Recycle Bin", "Restore songs removed from your library within 30 days", "Open", modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("recycle-bin")), onClick = onOpenRecycleBin)
                    SettingsActionRow("Audio tag editor", "Edit metadata in the original audio file or save a separate copy. The song audio is not re-encoded.", "Open", modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("tag-editor")), onClick = onOpenTagEditor)
                    SettingsActionRow("Playback history", "Clear recently played songs, play counts, listening time and streaks", "Clear", modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("history"))) { historyDialog = true }
                    SettingsActionRow("Backup library", "Export your library records, playlists, favourites and listening stats", "Backup", modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("backup")), onClick = onBackup)
                    SettingsActionRow("Restore backup", "Restore a Soundprint library backup from your device", "Restore", modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("restore")), onClick = onRestore)
                    SettingsValueRow(
                        "Skip short tracks",
                        "Skip tracks shorter than this when importing music or building a playback queue.",
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("ignore-clips")),
                        controlBelow = true
                    ) {
                        ShortTrackChoices()
                    }
                    SettingsActionRow("Clear library", "Removes imported tracks, playlists, favourites and listening history; original audio files stay untouched", "Clear", destructive = true, modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("clear-library"))) { clearDialog = true }
                }
            }
            if (matches("sensitive manage your data privacy delete synced account favourites routines history deletion")) {
                SettingsSection("SENSITIVE") {
                    SettingsActionRow("Manage your data", "Delete selected data and keep your account", "Manage",
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("manage-data")), onClick = onManageData)
                    SettingsActionRow("Delete account", "Review permanent account deletion", "Review", destructive = true,
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("delete-account")), onClick = onAccount)
                }
            }
            if (matches("tutorial replay tutorial")) {
                SettingsSection("TUTORIAL") {
                    SettingsActionRow("Replay tutorial", "Walk through the main Soundprint controls again", "Replay tutorial", modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("replay-tutorial")))
                }
            }
            if (matches("about help info soundprint pro about legal version privacy terms")) {
                SettingsSection("ABOUT") {
                    SettingsActionRow("Help & Info", "Learn how local playback, stats and backups work", "Open", modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("help-info"))) { helpDialog = true }
                    SettingsActionRow("Soundprint Pro", "Explore Pro features", "View Pro", modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("pro")), onClick = onOpenPro)
                    SettingsActionRow("About & Legal", "Privacy, Terms, Pro terms, refunds and copyright", "View policies", modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("policies")), onClick = { policiesOpen = true })
                    SettingsActionRow("Version", "Soundprint 1.0 · offline-first player", "1.0.0", modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("version")))
                }
            }
            if (matches("diagnostics telemetry anonymous performance error reports privacy")) {
                SettingsSection("DIAGNOSTICS") {
                    SettingsToggleRow(
                        "Share anonymous diagnostics",
                        "Send limited app operation timings and error status to help improve Soundprint. No song titles, file paths, account details, device identifiers or listening history are sent.",
                        telemetryEnabled,
                        modifier = Modifier.bringIntoViewRequester(settingRequesters.getValue("telemetry"))
                    ) { enabled ->
                        telemetryEnabled = enabled
                        SoundprintTelemetry.setEnabled(settingsContext, enabled)
                    }
                }
            }
        }
    }
    if (clearDialog) SoundprintConfirmationDialog(
        action = SoundprintConfirmationAction.CLEAR_LIBRARY,
        context = SoundprintTabContext.SETTINGS,
        onDismiss = { clearDialog = false },
        onConfirm = {
            clearDialog = false
            appScope.launch {
                val hasLibraryData = runCatching {
                    withContext(Dispatchers.IO) { libraryManager.hasLibraryDataToClear() }
                }.getOrElse {
                    SoundprintNotificationCenter.error("Could not check library", it.message ?: "Library was not cleared.")
                    return@launch
                }
                if (!hasLibraryData) {
                    SoundprintNotificationCenter.info("Library already empty", "There is nothing to clear.")
                    return@launch
                }
                val snapshot = runCatching {
                    withContext(Dispatchers.IO) { captureSoundprintUndoSnapshot(libraryManager) }
                }.getOrElse {
                    SoundprintNotificationCenter.error("Could not prepare undo", it.message ?: "Library was not cleared.")
                    return@launch
                }
                runCatching { onClearLibrary() }
                    .onSuccess {
                        SoundprintNotificationCenter.successWithAction("Library cleared", "Undo") {
                            appScope.launch {
                                runCatching {
                                    withContext(Dispatchers.IO) { restoreSoundprintUndoSnapshot(libraryManager, snapshot) }
                                }.onSuccess {
                                    // The snapshot is the exact library state from immediately before
                                    // Clear Library. Never rescan device storage here: that would import
                                    // every audio file Android can see, not just the user's old library.
                                    onLibraryRestored()
                                    SoundprintNotificationCenter.success("Library restored")
                                }.onFailure {
                                    SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore the library.")
                                }
                            }
                        }
                    }
                    .onFailure { SoundprintNotificationCenter.error("Could not clear library", it.message ?: "Please try again.") }
            }
        }
    )
    if (historyDialog) SoundprintConfirmationDialog(
        action = SoundprintConfirmationAction.CLEAR_HISTORY,
        context = SoundprintTabContext.SETTINGS,
        onDismiss = { historyDialog = false },
        onConfirm = {
            historyDialog = false
            appScope.launch {
                val snapshot = runCatching {
                    withContext(Dispatchers.IO) { captureSoundprintHistoryUndoSnapshot(libraryManager) }
                }.getOrElse {
                    SoundprintNotificationCenter.error("Could not prepare undo", it.message ?: "History was not cleared.")
                    return@launch
                }
                runCatching { onClearHistory() }
                    .onSuccess {
                        SoundprintNotificationCenter.successWithAction("Playback history cleared", "Undo") {
                            appScope.launch {
                                runCatching {
                                    withContext(Dispatchers.IO) { restoreSoundprintHistoryUndoSnapshot(libraryManager, snapshot) }
                                }.onSuccess {
                                    SoundprintNotificationCenter.success("Playback history restored")
                                }.onFailure {
                                    SoundprintNotificationCenter.error("Undo failed", it.message ?: "Could not restore playback history.")
                                }
                            }
                        }
                    }
                    .onFailure { SoundprintNotificationCenter.error("Could not clear playback history", it.message ?: "Please try again.") }
            }
        }
    )
    if (confirmForgetWatchedFolder) {
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.FORGET_WATCHED_FOLDER,
            itemName = watchedFolderName,
            context = SoundprintTabContext.SETTINGS,
            onDismiss = { confirmForgetWatchedFolder = false },
            onConfirm = {
                confirmForgetWatchedFolder = false
                onForgetWatchedFolder()
            }
        )
    }
    pendingRemoveSource?.let { source ->
        SoundprintConfirmationDialog(
            action = SoundprintConfirmationAction.REMOVE_MUSIC_LOCATION,
            itemName = source.displayName,
            context = SoundprintTabContext.SETTINGS,
            onDismiss = { pendingRemoveSource = null },
            onConfirm = {
                pendingRemoveSource = null
                onRemoveSource(source.uri)
            }
        )
    }
    if (helpDialog) SoundprintTab(
        title = "Help & Info",
        subtitle = "Practical answers for using Soundprint.",
        context = SoundprintTabContext.SETTINGS,
        onDismissRequest = { helpDialog = false },
        content = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                HelpInfoTopic("Add or find your music", "Settings → Library → Your music → Add folder or Import audio files. To find music in folders you have already allowed Soundprint to access, use Rescan folders. Soundprint plays your local library; adding a file does not upload it to a music service.")
                HelpInfoTopic("Song artwork", "Custom artwork is a Pro feature for Soundprint’s in-app library display. Images you choose yourself in Edit Song Info stay inside Soundprint and are never embedded by the Audio Tag Editor. Pro can display Soundprint-generated artwork in the app but cannot write it into audio files. Founder Access and Lifetime access can choose to embed Soundprint-generated artwork into a supported audio file. Existing embedded covers are preserved unless you explicitly enable eligible Soundprint artwork embedding.")
                HelpInfoTopic("Audio Tag Editor", "Open Audio Tag Editor from Settings → Library, or choose Edit File Tags from a song’s three-dot menu. Edit title, artist, album, album artist, release year and genre. When you save, choose Replace original to write the new metadata into the actual audio file on your phone, or Save a copy to create a separate file with Copy in its filename while leaving the original untouched. Replacing tags does not replace, re-record or re-encode the song: its sound, beat, duration and audio content remain unchanged. Soundprint stages a private backup and verifies every edited tag and cover before completing an overwrite. If Android interrupts a write and rollback fails, the editor offers an exportable recovery backup so you can restore the original file. Supported formats include MP3, FLAC, OGG, M4A/M4B/M4P/MP4, WMA, WAV and AIFF (.aif/.aiff); unsupported formats are rejected rather than converted. Founder Access and Lifetime access can embed Soundprint-generated cover artwork. Pro artwork and images you personally select in Edit Song Info remain in Soundprint only. Existing embedded artwork is preserved when Soundprint artwork embedding is not selected. Android may ask you to grant permission to modify the original file.")
                HelpInfoTopic("Back up your library", "Settings → Library → Backup library. Soundprint creates a .json backup containing your library’s song details, playlists, favourites, listening statistics and supported analysis data. The backup does not include your original audio files, so keep those backed up separately. Large libraries create larger files; wait for the success message and keep the backup somewhere safe, preferably another device or drive.")
                HelpInfoTopic("Restore a backup", "Settings → Library → Restore backup → select your Soundprint backup .json file → confirm. Soundprint restores the saved library records, playlists, favourites and supported analysis data. Original audio files are not included, so restored tracks may need their original folders or files to be selected again. Back up your current library first if you want to keep it. Only restore a backup you trust.")
                HelpInfoTopic("Do I need internet?", "No internet is needed to play audio already saved in your library, browse local songs, or use most playback controls. Internet is needed for online lyric lookup and other features that fetch information from online services. Offline, a lookup may fail or show no result; try again when connected. Your local audio stays on your device during normal playback.")
                HelpInfoTopic("Lyrics not showing?", "Open Now Playing → Lyrics. Check the song title and artist are correct, then retry lookup while connected to the internet. Incorrect metadata can return lyrics for the wrong version. Lyrics may not be available for every song.")
                HelpInfoTopic("Edit song info", "Open a song’s three-dot menu and choose Edit song info. This changes only the information Soundprint stores and displays in its own library: title, artist, album, album artist, release year, genre and your selected artwork. It does not change metadata or artwork inside the original audio file. Use Edit File Tags when you want to write metadata into the actual audio file on your phone. Mood analysis can take time; a mood you set manually is saved on this device and takes priority over automatic suggestions.")
                HelpInfoTopic("Listening stats", "Home → Listening Stats (chart icon) to review your listening history. Stats are based on listening activity recorded by Soundprint on this device; restoring a backup can restore the stats included in that backup.")
                HelpInfoTopic("Playback volume", "The volume slider inside Soundprint adjusts player volume. Your device’s hardware/system volume is controlled separately.")
                HelpInfoTopic("Still stuck?", "Try closing and reopening Soundprint, check that the song file is still available, and retry online features with a stable connection. Keep a recent backup before restoring or clearing your library.")
            }
        },
        actions = listOf(SoundprintTabAction("Got it", { helpDialog = false }, SoundprintTabActionStyle.PRIMARY))
    )
    if (policiesOpen) SoundprintPolicyCenter(onDismissRequest = { policiesOpen = false })
}

@Composable
internal fun SettingsSearchBox(
    value: String,
    onValueChange: (String) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    onSearch: () -> Unit
) {
    SoundprintSearchField(
        value = value,
        onValueChange = onValueChange,
        placeholder = "Search settings…",
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 12.dp, bottom = 2.dp)
            .onFocusChanged { onFocusChange(it.hasFocus) },
        onSearch = onSearch
    )
}

@Composable
internal fun SettingsToggleRow(
    label: String,
    description: String,
    checked: Boolean,
    modifier: Modifier = Modifier,
    proFeature: Boolean = false,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    ProFeatureGate(modifier = modifier, enabled = proFeature, featureKey = "settings:$label") {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 10.dp).alpha(if (enabled) 1f else 0.55f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(label, Modifier.weight(1f, fill = false), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface, lineHeight = 18.sp)
                        if (proFeature) ProFeatureBadge()
                    }
                    Text(description, modifier = Modifier.padding(top = 4.dp), fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                SoundprintSwitch(
                    checked = enabled && checked,
                    enabled = enabled,
                    onCheckedChange = { if (enabled) onCheckedChange(it) }
                )
            }
            SettingsDivider()
        }
    }
}

@Composable
private fun FolderAutoWatchSettingsRow(
    folderName: String?,
    enabled: Boolean,
    lastScan: Long,
    pendingCount: Int,
    autoAddEnabled: Boolean,
    notice: String?,
    onAddFound: () -> Unit,
    modifier: Modifier = Modifier,
    onChoose: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onForget: () -> Unit,
    onScan: () -> Unit
) {
    ProFeatureGate(modifier = modifier, featureKey = "folder_auto_watch") {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Folder auto-watch", fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                        ProFeatureBadge()
                    }
                    val detail = if (folderName.isNullOrBlank()) "Choose a folder to check every 30 seconds while Soundprint is open."
                    else "${folderName} · ${if (enabled) "Watching" else "Paused"}" +
                        if (lastScan > 0L) " · Last scan ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(lastScan))}" else " · Not scanned yet"
                    Text(detail, modifier = Modifier.padding(top = 4.dp), fontSize = 11.sp, lineHeight = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (folderName.isNullOrBlank()) TextButton(onClick = onChoose) { ProFeatureBadge(); Text("Choose", fontSize = 12.sp) }
                else Column(horizontalAlignment = Alignment.End) {
                    Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                        TextButton(onClick = onScan) { ProFeatureBadge(); Text("Scan", fontSize = 10.sp) }
                        TextButton(onClick = { onToggle(!enabled) }) { ProFeatureBadge(); Text(if (enabled) "Pause" else "Resume", fontSize = 10.sp) }
                    }
                    TextButton(onClick = onForget) { Text("Forget folder", fontSize = 10.sp, color = MaterialTheme.colorScheme.error) }
                }
            }
            if (pendingCount > 0) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        if (autoAddEnabled) "$pendingCount songs waiting for automatic import" else "$pendingCount new songs found · Add them yourself or enable Auto-add",
                        Modifier.weight(1f),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    TextButton(onClick = onAddFound) { Text("Add found", fontSize = 11.sp) }
                }
            }
            if (!notice.isNullOrBlank()) {
                Text(
                    notice,
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = if (notice.contains("failed", true) || notice.contains("could not", true))
                        MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                )
            }
            SettingsDivider()
        }
    }
}

@Composable
private fun SettingsActionRow(
    label: String,
    description: String,
    action: String,
    destructive: Boolean = false,
    modifier: Modifier = Modifier,
    proFeature: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    ProFeatureGate(modifier = modifier, enabled = proFeature, featureKey = "settings:$label") {
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(label, Modifier.weight(1f, fill = false), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface, lineHeight = 18.sp)
                        if (proFeature) ProFeatureBadge()
                    }
                    Text(description, modifier = Modifier.padding(top = 4.dp), fontSize = 12.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (action.isNotBlank()) Text(action, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary, maxLines = 1)
            }
            SettingsDivider()
        }
    }
}

@Composable
private fun SettingsValueRow(
    label: String,
    description: String,
    modifier: Modifier = Modifier,
    proFeature: Boolean = false,
    controlBelow: Boolean = false,
    control: @Composable () -> Unit
) {
    ProFeatureGate(modifier = modifier, enabled = proFeature, featureKey = "settings:$label") {
        Column(Modifier.fillMaxWidth()) {
            if (controlBelow) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(label, Modifier.weight(1f, fill = false), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                        if (proFeature) ProFeatureBadge()
                    }
                    Text(description, modifier = Modifier.padding(top = 4.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(12.dp))
                    control()
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(label, Modifier.weight(1f, fill = false), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                            if (proFeature) ProFeatureBadge()
                        }
                        Text(description, modifier = Modifier.padding(top = 4.dp), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    control()
                }
            }
            SettingsDivider()
        }
    }
}

@Composable
private fun HelpInfoTopic(title: String, body: String) {
    Column {
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        Text(body, modifier = Modifier.padding(top = 4.dp), fontSize = 12.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SettingsSection(title: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(title, fontSize = 11.sp, letterSpacing = 1.6.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp, bottom = 10.dp))
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                .background(MaterialTheme.colorScheme.surface)
        ) { content() }
    }
}

@Composable
private fun SettingsDivider() {
    Spacer(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.34f))
    )
}

@Composable
private fun ThemeChoice(modifier: Modifier, label: String, icon: Int?, selected: Boolean, onClick: () -> Unit) {
    Column(
        modifier = modifier.height(76.dp).clip(RoundedCornerShape(16.dp))
            .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f) else MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick).padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (icon != null) SoundprintIcon(icon, null, Modifier.size(20.dp), tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, modifier = Modifier.padding(top = if (icon == null) 0.dp else 6.dp), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun PaletteChoice(name: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val locked = name != "Amber" && name != "Lavender"
    val proAccess = LocalSoundprintProUiAccess.current
    val colors = when (name) {
        "Blue & white" -> listOf(Color(0xFFFFFFFF), Color(0xFF527FE2))
        "Emerald" -> listOf(Color(0xFF10271F), Color(0xFF5ACA94))
        "Mono" -> listOf(Color(0xFF141414), Color(0xFFE8E8E8))
        "Lavender" -> listOf(Color(0xFF14141B), Color(0xFFC4B5FD))
        "Aurora" -> listOf(Color(0xFF0E2426), Color(0xFF63E0D2))
        "Sakura" -> listOf(Color(0xFF291824), Color(0xFFF29AB8))
        "Vesper" -> listOf(Color(0xFF241D28), Color(0xFFD9F36A))
        else -> listOf(Color(0xFF24211E), Color(0xFFE6A15D))
    }
    ProFeatureGate(modifier = modifier, enabled = locked, featureKey = "custom_theme_palette") {
    Row(
        modifier = Modifier.fillMaxWidth().height(76.dp).clip(RoundedCornerShape(16.dp))
            .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.10f) else MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy((-6).dp)) {
            colors.forEach { color -> Box(Modifier.size(20.dp).clip(CircleShape).background(color)) }
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(name, modifier = Modifier.weight(1f), fontSize = 12.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                if (locked && !proAccess.entitled) ProFeatureBadge()
            }
            Text(
                when {
                    locked && !proAccess.entitled -> "Included with Pro"
                    name == "Amber" -> "Original warm dark theme"
                    name == "Lavender" -> "Charcoal with soft lavender accents"
                    name == "Blue & white" -> "Cool blue on clean white"
                    name == "Emerald" -> "Deep green with emerald accents"
                    name == "Mono" -> "Minimal monochrome palette"
                    name == "Aurora" -> "Midnight teal with aurora glow"
                    name == "Sakura" -> "Soft cherry blossom rose"
                    name == "Vesper" -> "Aubergine with electric citron"
                    else -> "Original Soundprint palette"
                },
                fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis
            )
        }
    }
    }
}

private suspend fun <T> runScanWithoutSwallowingCancellation(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    Result.failure(error)
}

private fun disableProPlaybackOptions(context: android.content.Context) {
    context.getSharedPreferences("soundprint_playback_options", 0).edit()
        .putBoolean("gapless_enabled", false)
        .putBoolean("loudness_leveling", false)
        .putBoolean("stop_after_current", false)
        .putInt("crossfade_seconds", 0)
        
        .apply()
}
