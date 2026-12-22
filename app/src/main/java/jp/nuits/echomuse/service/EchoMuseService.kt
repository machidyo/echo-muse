package jp.nuits.echomuse.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioRecord
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import jp.nuits.echomuse.audio.AndroidMic24kCapture
import jp.nuits.echomuse.board.ActiveWarnings
import jp.nuits.echomuse.board.AreaMaster
import jp.nuits.echomuse.board.BOARD_STALE_MS
import jp.nuits.echomuse.board.BoardRegion
import jp.nuits.echomuse.board.BoardSnapshot
import jp.nuits.echomuse.board.BoardUrls
import jp.nuits.echomuse.board.CalEvent
import jp.nuits.echomuse.board.CalendarFetchStatus
import jp.nuits.echomuse.board.IcsFeedPolicy
import jp.nuits.echomuse.board.IcsUrlsValidation
import jp.nuits.echomuse.board.checkIcsUrl
import jp.nuits.echomuse.board.isPublicInetAddress
import jp.nuits.echomuse.board.validateCalendarUrlsText
import jp.nuits.echomuse.board.RegionOption
import jp.nuits.echomuse.board.applyBoardStaleness
import jp.nuits.echomuse.board.boardHttpGet
import jp.nuits.echomuse.board.buildPrecipText
import jp.nuits.echomuse.board.infoIntervalMs
import jp.nuits.echomuse.board.parseActiveWarnings
import jp.nuits.echomuse.board.parseCurrentTemp
import jp.nuits.echomuse.board.parseIcsEvents
import jp.nuits.echomuse.board.parseAreaMaster
import jp.nuits.echomuse.board.parseForecastAreas
import jp.nuits.echomuse.board.parseGeocode
import jp.nuits.echomuse.board.parseTempPoint
import jp.nuits.echomuse.board.parseWarningCityCodes
import jp.nuits.echomuse.board.parseWeeklyForecast
import jp.nuits.echomuse.audio.AndroidPcm24kTrack
import jp.nuits.echomuse.audio.EarconPlayer
import jp.nuits.echomuse.ble.AndroidBlePairingServer
import jp.nuits.echomuse.protocol.AuthRejectionGate
import jp.nuits.echomuse.protocol.AvatarAssets
import jp.nuits.echomuse.protocol.AvatarSync
import jp.nuits.echomuse.protocol.CallSilenceTimer
import jp.nuits.echomuse.protocol.DeviceDescription
import jp.nuits.echomuse.protocol.GadgetIdentity
import jp.nuits.echomuse.protocol.GadgetStateStore
import jp.nuits.echomuse.protocol.LinkOutcome
import jp.nuits.echomuse.protocol.LinkSession
import jp.nuits.echomuse.protocol.WakeGate
import jp.nuits.echomuse.protocol.RotationGate
import jp.nuits.echomuse.protocol.MuseApi
import jp.nuits.echomuse.protocol.MuseVmEntry
import jp.nuits.echomuse.protocol.NoiseHeader
import jp.nuits.echomuse.protocol.RealtimeVoiceCall
import jp.nuits.echomuse.protocol.SavedPairing
import jp.nuits.echomuse.protocol.ServerHosts
import jp.nuits.echomuse.protocol.VoiceCallEvent
import jp.nuits.echomuse.protocol.VoicePcmSource
import jp.nuits.echomuse.rtc.RealtimeVideoCall
import jp.nuits.echomuse.rtc.VideoCallEvent
import jp.nuits.echomuse.video.AndroidH264SurfaceDecoder
import jp.nuits.echomuse.ui.MainActivity
import jp.nuits.echomuse.wakeword.PreRollFrameBuffer
import jp.nuits.echomuse.wakeword.WakeSensitivity
import jp.nuits.echomuse.web.WebSetupCore
import jp.nuits.echomuse.web.WebSetupPolicy
import jp.nuits.echomuse.web.WebSetupServer
import jp.nuits.echomuse.web.WebSetupSession
import jp.nuits.echomuse.web.pickLanIpv4
import jp.nuits.echomuse.wakeword.WakeWordDetector
import org.json.JSONObject
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

enum class ScreenStage {
    SETUP,
    STANDBY,
    CALL,
}

enum class CallPhase {
    IDLE,
    CONNECTING,
    WAKING_VM,
    LISTENING,
    THINKING,
    SPEAKING,
}

enum class ErrorSeverity {
    NONE,
    NETWORK_WARNING,
    AUTH_REQUIRED,
}

data class EchoMuseUiState(
    val initialized: Boolean = false,
    val hasMicPermission: Boolean = false,
    val bleName: String = "MuseGadget------",
    val nodeId: String = "gadget-------",
    val hasSdkToken: Boolean = false,
    val sdkTokenFingerprint: String = "未設定",
    val sdkTokenMasked: String = "",
    val isPaired: Boolean = false,
    val pairedOwnerKey: String = "",
    val pairedUsername: String = "",
    val museName: String = "Muse",
    val linkConnected: Boolean = false,
    val linkStatusText: String = "未ペアリング",
    val pairingWindowOpen: Boolean = false,
    val pairingRemainingSec: Int = 0,
    val pairingStatusText: String = "",
    val wakeWordEnabled: Boolean = true,
    val wakeSensitivity: WakeSensitivity = WakeSensitivity.DEFAULT,
    val wakeListeningActive: Boolean = false,
    val hardwareMicMuted: Boolean = false,
    val softwareMicMuted: Boolean = false,
    val micRms: Int = 0,
    val lastWakeScore: Float = 0f,
    val callPhase: CallPhase = CallPhase.IDLE,
    val transcriptText: String = "",
    val hangupSeconds: Int = 0,
    val sessionLimitSec: Int = 300,
    val callEndsAtElapsedMs: Long = 0L,
    val pinnedNotice: String = "",
    /** Muse の残り利用枠（VM が書き出す usage.txt）。まだ読めていなければ null。 */
    val usage: jp.nuits.echomuse.protocol.MuseUsage? = null,
    /** [usage] を読んだときのペアリング。別アカウントの値を出さないために持つ。 */
    val usageOwnerKey: String = "",
    val nightDimEnabled: Boolean = false,
    val kioskEnabled: Boolean = true,
    val wakeDiagLogEnabled: Boolean = true,
    val boardEnabled: Boolean = true,
    /** Selected board region; null = not selected (board stays empty). */
    val boardRegion: BoardRegion? = null,
    val boardPrefOptions: List<RegionOption> = emptyList(),
    val boardAreaOptions: List<RegionOption> = emptyList(),
    val boardCityOptions: List<RegionOption> = emptyList(),
    val board: BoardSnapshot = BoardSnapshot(),
    /** True when at least one calendar ICS address is configured. */
    val calendarIcsSet: Boolean = false,
    /** Events parsed from the configured ICS feeds (display window:
     *  today and tomorrow). Cleared when unconfigured, and when the
     *  fetch state turns FAILED (never succeeded, or the last
     *  success is over BOARD_STALE_MS old) so stale events are
     *  never shown next to the 取得失敗 row. */
    val calendarEvents: List<CalEvent> = emptyList(),
    /** Fetch state of the calendar feeds; drives the card's
     *  four-way display (hidden when NOT_CONFIGURED or PENDING,
     *  取得失敗 when FAILED, 今日の予定無し or the events when OK).
     *  PENDING lasts only until the first refresh after start or
     *  a settings change resolves to OK or FAILED. */
    val calendarFetchStatus: CalendarFetchStatus = CalendarFetchStatus.NOT_CONFIGURED,
    /** Phone mode (set by MainActivity on portrait phones): the
     *  foreground gate below applies and kiosk pinning is skipped. */
    val phoneMode: Boolean = false,
    /** Whether MainActivity is currently in the foreground. Only
     *  gates wake-word detection in phone mode. */
    val appForeground: Boolean = true,
    /** Wake-word detection suspended via the adb admin broadcast
     *  (ACTION_PAUSE_WAKE). In-memory only; not persisted. */
    val wakeAdminSuspended: Boolean = false,
    /** Web setup page session (see WebSetupServer): active only
     *  while the settings screen's Web設定ページ is open. The PIN
     *  is shown only on that screen — never on the standby — and
     *  is never logged. */
    val webSetupActive: Boolean = false,
    val webSetupPin: String = "",
    val webSetupUrl: String = "",
    val webSetupRemainingSec: Int = 0,
    /** Last web setup outcome for the settings row / setup screen
     *  (保存されました etc.); empty while nothing has happened. */
    val webSetupStatusText: String = "",
    val videoCallEnabled: Boolean = false,
    val avatarAssets: AvatarAssets = AvatarAssets(),
    val liveVideoActive: Boolean = false,
    val liveVideoWidth: Int = 0,
    val liveVideoHeight: Int = 0,
    val videoTransport: String = "",
    val errorSeverity: ErrorSeverity = ErrorSeverity.NONE,
    val errorMessage: String = "",
    val setupOverrideStep: Int? = null, // null = automatic, 1 = Token step, 2 = BLE Pairing step
    val postHangupGuardUntilElapsedMs: Long = 0L,
) {
    val effectiveStage: ScreenStage
        get() = when {
            callPhase != CallPhase.IDLE -> ScreenStage.CALL
            setupOverrideStep != null -> ScreenStage.SETUP
            !hasSdkToken || !isPaired -> ScreenStage.SETUP
            else -> ScreenStage.STANDBY
        }

    val effectiveSetupStep: Int
        get() = setupOverrideStep ?: if (!hasSdkToken) 1 else if (!isPaired) 2 else 3
}

@SuppressLint("StaticFieldLeak")
object EchoMuseRuntime {
    private const val TAG = "EchoMuse"
    private val runtimeExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e(TAG, "Unhandled background coroutine exception", throwable)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + runtimeExceptionHandler)
    private val _state = MutableStateFlow(EchoMuseUiState())
    val state: StateFlow<EchoMuseUiState> = _state.asStateFlow()

    private var appContext: Context? = null
    private var store: GadgetStateStore? = null
    private var bleServer: AndroidBlePairingServer? = null
    private var pairingCountdownJob: Job? = null
    private var webSetupServer: WebSetupServer? = null
    private var webSetupCountdownJob: Job? = null
    private data class OwnedControlSession(
        val ownerKey: String,
        val session: LinkSession,
    )

    private var linkLoopJob: Job? = null
    private var linkStopDeferred: CompletableDeferred<Unit>? = null
    private val activeControlLink = AtomicReference<OwnedControlSession?>(null)
    @Volatile
    private var activeLinkOwnerKey: String = ""
    @Volatile
    private var avatarSyncOwnerKey: String = ""
    private var tokenRotateJob: Job? = null
    private var audioLoopJob: Job? = null
    private var diagWatchJob: Job? = null
    private var boardJob: Job? = null
    private var boardRefreshJob: Job? = null
    private var calendarRefreshJob: Job? = null
    @Volatile
    private var calendarLastTryMs: Long = 0L
    @Volatile
    private var calendarLastOkMs: Long = 0L

    /** Warning result currently published on the board (mirrors the
     *  warning fields of the state snapshot) and the differing raw
     *  result seen once, awaiting a confirming second sighting
     *  (hysteresis against band flapping). */
    private var publishedWarnings: ActiveWarnings = ActiveWarnings()
    private var pendingWarningSig: String? = null
    @Volatile
    private var areaMasterCache: AreaMaster? = null
    @Volatile
    private var lastRegionOptionsLog: String? = null

    private val callLock = Any()
    private var nextCallGen: Long = 0L
    @Volatile
    private var activeCallGen: Long = 0L
    @Volatile
    private var activeCallOwnerKey: String = ""
    private var activeCallJob: Job? = null
    private var activeCallTrack: AndroidPcm24kTrack? = null

    private data class PendingEndCall(
        val ownerKey: String,
        val callId: String,
        val bodyBytes: ByteArray,
        val createdAtElapsedMs: Long,
        var attempts: Int = 0,
    )
    private val pendingEndCallsLock = Any()
    private val pendingEndCalls = ArrayDeque<PendingEndCall>()
    private val endCallFlushMutex = Mutex()

    private data class CachedVmTarget(
        val ownerKey: String,
        val vmId: String,
        val vmAuthToken: String,
        val noiseHost: String,
        val apiRoot: String,
        val cachedAtElapsedMs: Long,
    )

    private class PrewarmedVoiceLink(
        val target: CachedVmTarget,
        val session: LinkSession,
        val stopSignal: CompletableDeferred<Unit>,
        val job: Job,
        val createdAtElapsedMs: Long,
    )

    private const val VM_CACHE_MAX_AGE_MS = 25 * 60_000L
    private const val PREWARM_MAX_AGE_MS = 25 * 60_000L
    private const val POST_HANGUP_GUARD_MS = 1_000L
    private const val WAKE_CHIME_MUTE_MS = 340L
    private const val READY_CHIME_MUTE_MS = 190L
    private const val PENDING_END_CALL_TTL_MS = 10 * 60_000L
    private const val AVATAR_SYNC_INTERVAL_MS = 10_000L
    private const val CALL_AVATAR_SYNC_INTERVAL_MS = 2_000L
    private const val USAGE_REFRESH_INTERVAL_MS = 60_000L

    private val prewarmLock = Any()
    @Volatile
    private var cachedVmTarget: CachedVmTarget? = null
    private var prewarmedVoiceLink: PrewarmedVoiceLink? = null
    private var prewarmLauncherJob: Job? = null

    @Volatile
    private var currentVoiceCall: RealtimeVoiceCall? = null
    @Volatile
    private var currentVideoCall: RealtimeVideoCall? = null
    private var avatarSyncJob: Job? = null
    private var avatarSyncLoopJob: Job? = null
    private var usageLoopJob: Job? = null
    private val h264Decoder = AndroidH264SurfaceDecoder(
        onFirstFrameRendered = { w, h ->
            Log.i(TAG, "First live H.264 character frame rendered (${w}x${h})")
            _state.update { s ->
                if (isCallActive && s.callPhase != CallPhase.IDLE) {
                    s.copy(liveVideoActive = true, liveVideoWidth = w, liveVideoHeight = h)
                } else s
            }
        },
        onVideoSizeChanged = { w, h ->
            _state.update { s ->
                if (isCallActive && s.callPhase != CallPhase.IDLE) {
                    s.copy(liveVideoWidth = w, liveVideoHeight = h)
                } else s
            }
        },
    )
    private val preRollBuffer = PreRollFrameBuffer()
    private val detectorResetRequested = AtomicBoolean(false)

    private val isCallActive: Boolean
        get() = activeCallGen != 0L

    private fun isCallGenActive(gen: Long): Boolean =
        gen != 0L && activeCallGen == gen

    private const val DEVICE_GUIDE_MD = """# Amazon Echo Show 5 (2nd Gen)

A bedside and desk smart display running Echo Muse on LineageOS 18.1 with a 960x480 touchscreen, dual-microphone array, speaker, and local Hey Muse wake-word detection.

- Supports hands-free realtime voice conversations and live captions on screen.
- Supports `device.health` to inspect uptime, memory, Wi-Fi and wake-word status.
- Supports `display.card` to pin or clear a short reminder or status note on the ambient clock screen."""

    fun initialize(context: Context) {
        val ctx = context.applicationContext
        synchronized(this) {
            if (appContext == null) {
                appContext = ctx
                store = GadgetStateStore(File(ctx.filesDir, "musegadget"))
            }
        }
        refreshStateFromDisk()
        loadPersistedPrefs()
        ensureBackgroundLoops()
    }

    // Small persisted UI preferences (session limit / wake sensitivity / kiosk),
    // stored in SharedPreferences so they survive process restarts without a rebuild.
    private const val PREFS_NAME = "echomuse_ui_prefs"
    private const val KEY_SESSION_LIMIT_SEC = "session_limit_sec"
    private const val KEY_WAKE_SENSITIVITY = "wake_sensitivity"
    private const val KEY_KIOSK_ENABLED = "kiosk_enabled"
    private const val KEY_DIAG_LOG_ENABLED = "diag_log_enabled"
    private const val KEY_BOARD_ENABLED = "board_enabled"
    private const val KEY_BOARD_PREF_CODE = "board_pref_code"
    private const val KEY_BOARD_PREF_NAME = "board_pref_name"
    private const val KEY_BOARD_AREA_CODE = "board_area_code"
    private const val KEY_BOARD_AREA_NAME = "board_area_name"
    private const val KEY_BOARD_CITY_CODE = "board_city_code"
    private const val KEY_BOARD_CITY_NAME = "board_city_name"
    private const val KEY_BOARD_TEMP_CODE = "board_temp_code"
    private const val KEY_BOARD_TEMP_NAME = "board_temp_name"
    private const val KEY_BOARD_LAT = "board_lat"
    private const val KEY_BOARD_LON = "board_lon"
    private const val KEY_BOARD_GEO_CITY = "board_geo_city"
    private const val KEY_CALENDAR_ICS_URLS = "calendar_ics_urls"
    private const val AREA_MASTER_FILE = "jma_area_master.json"
    private val SESSION_LIMIT_CHOICES_SEC = listOf(300, 600, 900, 1800, 3600)

    private fun prefs() = appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun loadPersistedPrefs() {
        val p = prefs() ?: return
        val limit = p.getInt(KEY_SESSION_LIMIT_SEC, 300)
            .takeIf { it in SESSION_LIMIT_CHOICES_SEC } ?: 300
        val sensitivity = try {
            WakeSensitivity.valueOf(p.getString(KEY_WAKE_SENSITIVITY, null) ?: WakeSensitivity.DEFAULT.name)
        } catch (_: Exception) {
            WakeSensitivity.DEFAULT
        }
        val kiosk = p.getBoolean(KEY_KIOSK_ENABLED, true)
        val diagLog = p.getBoolean(KEY_DIAG_LOG_ENABLED, true)
        val board = p.getBoolean(KEY_BOARD_ENABLED, true)
        // Board region: absent keys mean "not selected" (the default);
        // the board shows nothing until the user picks a region.
        val prefCode = p.getString(KEY_BOARD_PREF_CODE, null)
        val region = if (prefCode.isNullOrEmpty()) {
            null
        } else {
            BoardRegion(
                prefCode = prefCode,
                prefName = p.getString(KEY_BOARD_PREF_NAME, "") ?: "",
                areaCode = p.getString(KEY_BOARD_AREA_CODE, "") ?: "",
                areaName = p.getString(KEY_BOARD_AREA_NAME, "") ?: "",
                cityCode = p.getString(KEY_BOARD_CITY_CODE, "") ?: "",
                cityName = p.getString(KEY_BOARD_CITY_NAME, "") ?: "",
                tempPointCode = p.getString(KEY_BOARD_TEMP_CODE, "") ?: "",
                tempPointName = p.getString(KEY_BOARD_TEMP_NAME, "") ?: "",
                lat = p.getString(KEY_BOARD_LAT, null)?.toDoubleOrNull() ?: 0.0,
                lon = p.getString(KEY_BOARD_LON, null)?.toDoubleOrNull() ?: 0.0,
            )
        }
        val calendarSet = !p.getString(KEY_CALENDAR_ICS_URLS, null).isNullOrBlank()
        _state.update {
            it.copy(sessionLimitSec = limit, wakeSensitivity = sensitivity, kioskEnabled = kiosk, wakeDiagLogEnabled = diagLog, boardEnabled = board, boardRegion = region, calendarIcsSet = calendarSet,
                calendarFetchStatus = if (calendarSet) CalendarFetchStatus.PENDING else CalendarFetchStatus.NOT_CONFIGURED)
        }
        diagLog(
            "Diag: Board region loaded: " + (region?.let {
                "pref=${it.prefCode}(${it.prefName}) area=${it.areaCode}(${it.areaName}) " +
                    "city=${it.cityCode}(${it.cityName})"
            } ?: "not selected")
        )
    }

    private fun persistBoardRegion(region: BoardRegion?) {
        val e = prefs()?.edit() ?: return
        if (region == null) {
            e.remove(KEY_BOARD_PREF_CODE).remove(KEY_BOARD_PREF_NAME)
                .remove(KEY_BOARD_AREA_CODE).remove(KEY_BOARD_AREA_NAME)
                .remove(KEY_BOARD_CITY_CODE).remove(KEY_BOARD_CITY_NAME)
                .remove(KEY_BOARD_TEMP_CODE).remove(KEY_BOARD_TEMP_NAME)
                .remove(KEY_BOARD_LAT).remove(KEY_BOARD_LON)
                .remove(KEY_BOARD_GEO_CITY)
        } else {
            e.putString(KEY_BOARD_PREF_CODE, region.prefCode)
                .putString(KEY_BOARD_PREF_NAME, region.prefName)
                .putString(KEY_BOARD_AREA_CODE, region.areaCode)
                .putString(KEY_BOARD_AREA_NAME, region.areaName)
                .putString(KEY_BOARD_CITY_CODE, region.cityCode)
                .putString(KEY_BOARD_CITY_NAME, region.cityName)
                .putString(KEY_BOARD_TEMP_CODE, region.tempPointCode)
                .putString(KEY_BOARD_TEMP_NAME, region.tempPointName)
                .putString(KEY_BOARD_LAT, region.lat.toString())
                .putString(KEY_BOARD_LON, region.lon.toString())
        }
        e.apply()
    }

    fun refreshPermissions() {
        val ctx = appContext ?: return
        val hasMic = ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        _state.update { it.copy(hasMicPermission = hasMic) }
        if (hasMic) {
            ensureAudioLoop()
        }
    }

    fun attachVideoSurface(surface: Surface?) {
        h264Decoder.attachSurface(surface)
        if (surface != null) {
            currentVideoCall?.requestKeyframe()
        }
    }

    fun toggleVideoCallMode() {
        _state.update { it.copy(videoCallEnabled = !it.videoCallEnabled) }
    }

    internal fun attachStoreForTest(testStore: GadgetStateStore?, initialState: EchoMuseUiState? = null) {
        linkStopDeferred?.complete(Unit)
        linkLoopJob?.cancel()
        linkLoopJob = null
        avatarSyncJob?.cancel()
        avatarSyncJob = null
        clearPrewarmedVoiceLink(clearVmCache = true)
        clearPendingEndCalls()
        activeControlLink.set(null)
        activeLinkOwnerKey = ""
        avatarSyncOwnerKey = ""
        activeCallOwnerKey = ""
        store = testStore
        if (initialState != null) {
            _state.value = initialState
        }
    }

    fun refreshStateFromDisk() = refreshStateFromDiskInternal(null)

    internal fun refreshStateFromDiskInternal(
        onDuringDiskLoadForTest: (() -> Unit)? = null,
        onBeforeAvatarReconcileForTest: (() -> Unit)? = null,
    ) {
        val st = store ?: return
        val baseDir = st.dir
        val ident = st.loadOrCreateIdentity()
        val token = try { st.loadSdkToken() } catch (_: Exception) { null }
        val initialPairing = st.loadPairing()
        onBeforeAvatarReconcileForTest?.invoke()
        val (reconciledOwner, cachedAvatar) = AvatarSync.reconcileAndLoadCache(baseDir) {
            st.loadPairing()?.ownerKey() ?: ""
        }
        val pairing = if ((initialPairing?.ownerKey() ?: "") == reconciledOwner) {
            initialPairing
        } else {
            st.loadPairing()
        }
        val ownerKey = pairing?.ownerKey() ?: ""
        val effectiveCachedAvatar = if (cachedAvatar.ownerKey == ownerKey) cachedAvatar else AvatarAssets()
        val hasMic = appContext?.let {
            it.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        } ?: _state.value.hasMicPermission
        val masked = if (!token.isNullOrBlank() && token.length >= 16) {
            "${token.take(9)}••••${token.takeLast(4)}"
        } else {
            ""
        }
        onDuringDiskLoadForTest?.invoke()

        _state.update { prev ->
            if ((st.loadPairing()?.ownerKey() ?: "") != ownerKey) {
                return@update prev
            }
            val sameOwner = ownerKey.isNotEmpty() && prev.pairedOwnerKey == ownerKey
            val hasLiveSession = ownerKey.isNotEmpty() && hasLiveControlSession(ownerKey)
            val effectiveConnected = sameOwner && hasLiveSession && prev.linkConnected
            val effectiveName = if (sameOwner) prev.museName else "Muse"
            prev.copy(
                initialized = true,
                hasMicPermission = hasMic,
                bleName = ident.bleName,
                nodeId = ident.nodeId,
                hasSdkToken = !token.isNullOrBlank(),
                sdkTokenFingerprint = GadgetStateStore.sdkTokenFingerprint(token),
                sdkTokenMasked = masked,
                isPaired = pairing != null,
                pairedOwnerKey = ownerKey,
                pairedUsername = pairing?.username ?: "",
                museName = effectiveName,
                linkConnected = effectiveConnected,
                avatarAssets = if (!sameOwner) {
                    effectiveCachedAvatar
                } else if (prev.avatarAssets.ownerKey == ownerKey && prev.avatarAssets.hasAnyMedia) {
                    prev.avatarAssets
                } else if (effectiveCachedAvatar.hasAnyMedia) {
                    effectiveCachedAvatar
                } else {
                    prev.avatarAssets
                },
                pinnedNotice = if (sameOwner) prev.pinnedNotice else "",
                transcriptText = if (sameOwner) prev.transcriptText else "",
                linkStatusText = if (pairing == null) {
                    "未ペアリング"
                } else if (effectiveConnected) {
                    "$effectiveName 接続済み"
                } else {
                    "$effectiveName 接続待機中"
                },
                errorSeverity = if (pairing != null && prev.errorSeverity == ErrorSeverity.AUTH_REQUIRED) ErrorSeverity.NONE else prev.errorSeverity,
                errorMessage = if (pairing != null && prev.errorSeverity == ErrorSeverity.AUTH_REQUIRED) "" else prev.errorMessage,
            )
        }
    }

    fun setSdkToken(rawToken: String): Result<Unit> {
        val st = store ?: return Result.failure(IllegalStateException("Not initialized"))
        return try {
            st.saveSdkToken(rawToken)
            refreshStateFromDisk()
            _state.update {
                it.copy(
                    setupOverrideStep = if (!it.isPaired) 2 else it.setupOverrideStep,
                    errorSeverity = ErrorSeverity.NONE,
                    errorMessage = "",
                )
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun openSetupStep(step: Int?) {
        _state.update { it.copy(setupOverrideStep = step) }
        if (step == null && _state.value.pairingWindowOpen) {
            stopBlePairing()
        }
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        _state.update { it.copy(wakeWordEnabled = enabled) }
        detectorResetRequested.set(true)
    }

    /** Phone mode is declared by MainActivity when it builds the
     *  portrait (phone) layout. In phone mode the app never pins
     *  itself (no kiosk) and wake-word detection runs only while the
     *  activity is in the foreground, so using the phone normally —
     *  or driving it over adb with the app backgrounded — is never
     *  disturbed by a stray wake-up. On the Echo (landscape) the
     *  activity is resident, so neither gate ever engages there. */
    fun setPhoneMode(enabled: Boolean) {
        if (_state.value.phoneMode == enabled) return
        _state.update { it.copy(phoneMode = enabled) }
        diagLog("Diag: phoneMode -> " + enabled)
    }

    fun setAppForeground(foreground: Boolean) {
        if (_state.value.appForeground == foreground) return
        _state.update { it.copy(appForeground = foreground) }
        diagLog("Diag: appForeground -> " + foreground)
    }

    /** Suspends / resumes wake-word detection from the adb admin
     *  broadcast (ACTION_PAUSE_WAKE / ACTION_RESUME_WAKE), e.g. while
     *  the phone is being driven remotely. In-memory only. */
    fun setWakeAdminSuspended(suspended: Boolean) {
        if (_state.value.wakeAdminSuspended == suspended) return
        _state.update { it.copy(wakeAdminSuspended = suspended) }
        diagLog("Diag: wakeAdminSuspended -> " + suspended)
    }

    // ---- Calendar card (ICS feeds) ----

    /** The configured ICS addresses (one per line in the settings
     *  dialog). The addresses are secrets (anyone holding one can
     *  read that calendar), so they live only in the on-device
     *  preferences and are never logged. Stored values were
     *  validated on the way in; they are re-checked here so an
     *  entry written by an older version (e.g. an http:// address)
     *  is dropped rather than fetched. */
    fun calendarIcsUrls(): List<String> {
        val raw = prefs()?.getString(KEY_CALENDAR_ICS_URLS, null) ?: return emptyList()
        return raw.split('\n').map { it.trim() }
            .filter { it.isNotEmpty() && checkIcsUrl(it) == null }
    }

    /** Raw multi-line text for the settings dialog's editor. */
    fun calendarIcsUrlsText(): String =
        prefs()?.getString(KEY_CALENDAR_ICS_URLS, "") ?: ""

    /**
     * Replaces the configured ICS addresses after validating the
     * whole input against IcsFeedPolicy (count/size limits, https
     * only, no embedded credentials, no non-public literal hosts).
     * An invalid input is rejected as a whole — the stored
     * addresses are left untouched and false is returned; nothing
     * is ever truncated into compliance. An empty input is valid
     * and clears the configuration. Both the settings dialog and
     * the adb broadcast go through here, so the rules cannot drift.
     */
    fun setCalendarIcsUrls(raw: String): Boolean {
        val urls = when (val v = validateCalendarUrlsText(raw)) {
            is IcsUrlsValidation.Ok -> v.urls
            is IcsUrlsValidation.Ng -> {
                diagLog("Diag: Calendar ICS urls rejected: " + v.reason.name)
                return false
            }
        }
        prefs()?.edit()?.putString(KEY_CALENDAR_ICS_URLS, urls.joinToString("\n"))?.apply()
        calendarLastOkMs = 0L
        calendarLastTryMs = 0L
        _state.update {
            it.copy(
                calendarIcsSet = urls.isNotEmpty(),
                calendarEvents = emptyList(),
                calendarFetchStatus = if (urls.isEmpty()) {
                    CalendarFetchStatus.NOT_CONFIGURED
                } else {
                    CalendarFetchStatus.PENDING
                },
            )
        }
        diagLog("Diag: Calendar ICS urls -> " + urls.size + " feed(s)")
        launchCalendarRefresh()
        return true
    }

    private fun launchCalendarRefresh() {
        calendarRefreshJob?.cancel()
        calendarRefreshJob = scope.launch {
            try {
                refreshCalendar(force = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Calendar refresh failed", e)
            }
        }
    }

    // ---- Web setup page (ICS addresses over the LAN) ----

    /**
     * Starts the short-lived web setup page (see WebSetupServer):
     * a fresh PIN and session are generated, the server listens
     * on the LAN for at most WebSetupPolicy.SESSION_MS, and the
     * state carries the PIN/URL/remaining seconds for the setup
     * screen. The PIN is never written to the log. Saving through
     * the page goes through setCalendarIcsUrls, so the IcsFeedPolicy
     * validation applies exactly as for the dialog and adb paths.
     */
    fun startWebSetup() {
        stopWebSetup()
        val session = WebSetupSession.create(System.currentTimeMillis())
        val url = "http://" + pickLanIpv4Address() + ":" + WebSetupPolicy.PORT + "/"
        val core = WebSetupCore(
            session = session,
            nowMs = { System.currentTimeMillis() },
            currentUrlsText = { calendarIcsUrlsText() },
            saveUrls = { raw -> setCalendarIcsUrls(raw) },
        )
        val server = WebSetupServer(core) { reason -> onWebSetupClosed(reason) }
        webSetupServer = server
        _state.update {
            it.copy(
                webSetupActive = true,
                webSetupPin = session.pin,
                webSetupUrl = url,
                webSetupRemainingSec = (WebSetupPolicy.SESSION_MS / 1000L).toInt(),
                webSetupStatusText = "受付中",
            )
        }
        server.start()
        webSetupCountdownJob?.cancel()
        webSetupCountdownJob = scope.launch {
            var rem = (WebSetupPolicy.SESSION_MS / 1000L).toInt()
            while (rem > 0 && isActive && _state.value.webSetupActive) {
                delay(1000L)
                rem -= 1
                _state.update { s ->
                    if (s.webSetupActive) s.copy(webSetupRemainingSec = rem) else s
                }
            }
            if (rem <= 0 && _state.value.webSetupActive) stopWebSetup()
        }
        diagLog("Diag: WebSetup started (port " + WebSetupPolicy.PORT + ")")
    }

    /** Stops the web setup page now (screen closed, or the
     *  countdown reached zero). The server thread's onClosed also
     *  fires; both paths are idempotent. */
    fun stopWebSetup() {
        webSetupCountdownJob?.cancel()
        val server = webSetupServer
        webSetupServer = null
        server?.stop()
        _state.update {
            if (it.webSetupActive) {
                it.copy(
                    webSetupActive = false,
                    webSetupRemainingSec = 0,
                    webSetupStatusText = "",
                )
            } else {
                it
            }
        }
    }

    private fun onWebSetupClosed(reason: String) {
        webSetupCountdownJob?.cancel()
        webSetupServer = null
        val text = when (reason) {
            "saved" -> "保存されました"
            "expired" -> "時間切れで終了しました"
            "attempts" -> "PINの試行上限で終了しました"
            "error" -> "開始できませんでした"
            else -> null
        }
        _state.update {
            it.copy(
                webSetupActive = false,
                webSetupRemainingSec = 0,
                webSetupStatusText = text ?: it.webSetupStatusText,
            )
        }
        diagLog("Diag: WebSetup closed: " + reason)
    }

    /** The device's LAN IPv4 address for the setup page URL:
     *  wlan interfaces win; loopback and public addresses are
     *  never used (see pickLanIpv4). */
    private fun pickLanIpv4Address(): String {
        val candidates = ArrayList<Pair<String, String>>()
        try {
            val ifaces = java.net.NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is java.net.Inet4Address && !addr.isLoopbackAddress) {
                        addr.hostAddress?.let { candidates += iface.name to it }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "WebSetup address enumeration failed", e)
        }
        return pickLanIpv4(candidates) ?: "127.0.0.1"
    }

    /**
     * Fetches and re-parses the configured ICS feeds. Runs on the
     * board loop's cadence (and on demand after a settings change).
     * A successful fetch replaces the event list even when it is
     * empty and marks the state OK. On failure the previous list
     * and the OK state are kept only while the last success is
     * within BOARD_STALE_MS; past that — or when no fetch has ever
     * succeeded — the state becomes FAILED and the list is cleared,
     * so the card shows 取得失敗 instead of stale events (unlike
     * the weather board, whose fail-safe is to hide). With no feeds
     * configured the state is NOT_CONFIGURED and nothing is fetched.
     */
    /**
     * Fetches one ICS feed under the IcsFeedPolicy safety rules:
     * the address is re-validated, the host's resolved addresses
     * must all be public (a feed must never steer the fetch at the
     * home LAN or the device itself), redirects are followed
     * manually with the scheme and the resolved addresses
     * re-checked at every hop, and the body is capped at
     * IcsFeedPolicy.MAX_BODY_BYTES. Returns null on any failure.
     * Kept separate from boardHttpGet: the weather board's public
     * endpoints do not need this treatment, the user-supplied
     * calendar addresses do.
     */
    private fun fetchIcsBody(initialUrl: String): String? {
        var current = initialUrl
        var redirects = 0
        while (true) {
            if (checkIcsUrl(current) != null) return null
            val uri = try {
                java.net.URI(current)
            } catch (e: Exception) {
                return null
            }
            val host = uri.host ?: return null
            val addresses = try {
                java.net.InetAddress.getAllByName(host)
            } catch (e: Exception) {
                return null
            }
            if (addresses.isEmpty() || addresses.any { !isPublicInetAddress(it) }) {
                diagLog("Diag: Calendar fetch blocked: non-public resolution")
                return null
            }
            val conn = try {
                (java.net.URL(current).openConnection() as java.net.HttpURLConnection).apply {
                    connectTimeout = IcsFeedPolicy.CONNECT_TIMEOUT_MS
                    readTimeout = IcsFeedPolicy.READ_TIMEOUT_MS
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", BoardUrls.BOARD_UA)
                }
            } catch (e: Exception) {
                return null
            }
            try {
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location") ?: return null
                    redirects++
                    if (redirects > IcsFeedPolicy.MAX_REDIRECTS) {
                        diagLog("Diag: Calendar fetch failed: too many redirects")
                        return null
                    }
                    current = try {
                        uri.resolve(location).toString()
                    } catch (e: Exception) {
                        return null
                    }
                    continue
                }
                if (code != 200) return null
                return conn.inputStream.use { input ->
                    val buf = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    var total = 0
                    var overflow = false
                    while (true) {
                        val n = input.read(chunk)
                        if (n < 0) break
                        total += n
                        if (total > IcsFeedPolicy.MAX_BODY_BYTES) {
                            overflow = true
                            break
                        }
                        buf.write(chunk, 0, n)
                    }
                    if (overflow) null else String(buf.toByteArray(), Charsets.UTF_8)
                }
            } catch (e: Exception) {
                return null
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun refreshCalendar(force: Boolean = false) {
        val urls = calendarIcsUrls()
        if (urls.isEmpty()) {
            if (_state.value.calendarEvents.isNotEmpty() || _state.value.calendarIcsSet ||
                _state.value.calendarFetchStatus != CalendarFetchStatus.NOT_CONFIGURED
            ) {
                _state.update {
                    it.copy(
                        calendarEvents = emptyList(),
                        calendarIcsSet = false,
                        calendarFetchStatus = CalendarFetchStatus.NOT_CONFIGURED,
                    )
                }
            }
            return
        }
        val nowMs = System.currentTimeMillis()
        if (!force && nowMs - calendarLastTryMs < 10 * 60_000L) return
        calendarLastTryMs = nowMs
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val windowStart = today.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val windowEnd = today.plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
        val merged = ArrayList<CalEvent>()
        var anyOk = false
        for (url in urls) {
            val body = fetchIcsBody(url) ?: continue
            if (!body.contains("BEGIN:VCALENDAR")) {
                // Not an ICS payload (an error page, a login wall,
                // ...): counts as a failed fetch for this feed.
                diagLog("Diag: Calendar fetch failed: not an ICS body")
                continue
            }
            try {
                merged += parseIcsEvents(body, windowStart, windowEnd, zone)
                anyOk = true
            } catch (e: Exception) {
                Log.w(TAG, "Calendar ICS parse failed", e)
            }
        }
        if (anyOk) {
            calendarLastOkMs = nowMs
            val sorted = merged.sortedWith(compareBy({ it.startMs }, { it.summary }))
            if (sorted != _state.value.calendarEvents ||
                _state.value.calendarFetchStatus != CalendarFetchStatus.OK
            ) {
                _state.update {
                    it.copy(calendarEvents = sorted, calendarFetchStatus = CalendarFetchStatus.OK)
                }
            }
            diagLog("Diag: Calendar updated events=" + sorted.size)
        } else if (calendarLastOkMs == 0L ||
            nowMs - calendarLastOkMs > BOARD_STALE_MS
        ) {
            if (_state.value.calendarEvents.isNotEmpty() ||
                _state.value.calendarFetchStatus != CalendarFetchStatus.FAILED
            ) {
                _state.update {
                    it.copy(
                        calendarEvents = emptyList(),
                        calendarFetchStatus = CalendarFetchStatus.FAILED,
                    )
                }
            }
            diagLog("Diag: Calendar fetch failed: card shows failure")
        }
    }

    fun setWakeSensitivity(next: WakeSensitivity) {
        if (_state.value.wakeSensitivity == next) return
        _state.update { it.copy(wakeSensitivity = next) }
        prefs()?.edit()?.putString(KEY_WAKE_SENSITIVITY, next.name)?.apply()
        restartAudioLoop()
    }

    fun setSessionLimitSec(sec: Int) {
        if (sec !in SESSION_LIMIT_CHOICES_SEC) return
        if (_state.value.sessionLimitSec == sec) return
        _state.update { it.copy(sessionLimitSec = sec) }
        prefs()?.edit()?.putInt(KEY_SESSION_LIMIT_SEC, sec)?.apply()
    }

    fun toggleSoftwareMicMuted() {
        _state.update { it.copy(softwareMicMuted = !it.softwareMicMuted) }
        diagLog("Diag: softwareMicMuted -> " + _state.value.softwareMicMuted)
    }

    fun setKioskEnabled(enabled: Boolean) {
        if (_state.value.kioskEnabled == enabled) return
        _state.update { it.copy(kioskEnabled = enabled) }
        prefs()?.edit()?.putBoolean(KEY_KIOSK_ENABLED, enabled)?.apply()
    }

    fun setWakeDiagLogEnabled(enabled: Boolean) {
        if (_state.value.wakeDiagLogEnabled == enabled) return
        _state.update { it.copy(wakeDiagLogEnabled = enabled) }
        prefs()?.edit()?.putBoolean(KEY_DIAG_LOG_ENABLED, enabled)?.apply()
    }

    fun setBoardEnabled(enabled: Boolean) {
        if (_state.value.boardEnabled == enabled) return
        _state.update { it.copy(boardEnabled = enabled) }
        prefs()?.edit()?.putBoolean(KEY_BOARD_ENABLED, enabled)?.apply()
        diagLog("Diag: Board enabled -> " + enabled)
        if (enabled) {
            launchBoardRefresh()
        }
    }

    /** One-shot board refresh (cancels any in-flight event refresh). */
    private fun launchBoardRefresh() {
        boardRefreshJob?.cancel()
        boardRefreshJob = scope.launch {
            try {
                refreshBoard()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Board refresh failed", e)
            }
        }
    }

    // ---- Board region selection (settings cycles) ----

    /** Applies a new region: persist, drop the old region's data, refresh. */
    private fun applyBoardRegion(region: BoardRegion?) {
        _state.update { it.copy(boardRegion = region, board = BoardSnapshot()) }
        publishedWarnings = ActiveWarnings()
        pendingWarningSig = null
        persistBoardRegion(region)
        diagLog(
            "Diag: Board region -> " + (region?.let {
                "pref=${it.prefCode}(${it.prefName}) area=${it.areaCode}(${it.areaName}) " +
                    "city=${it.cityCode}(${it.cityName})"
            } ?: "not selected")
        )
        launchBoardRefresh()
    }

    fun cycleBoardRegionPref() {
        val options = _state.value.boardPrefOptions
        if (options.isEmpty()) {
            diagLog("Diag: Board region pref cycle ignored (options not loaded)")
            launchBoardRefresh()
            return
        }
        val current = _state.value.boardRegion
        val idx = options.indexOfFirst { it.code == current?.prefCode }
        // Cycle order: not selected -> options[0] -> ... -> last -> not selected.
        val next: RegionOption? = when {
            idx < 0 && current == null -> options.first()
            idx < 0 -> options.first()
            idx + 1 < options.size -> options[idx + 1]
            else -> null
        }
        if (next == null) {
            if (current != null) applyBoardRegion(null)
            return
        }
        val master = areaMasterCache
        val areas = master?.officeAreas?.get(next.code).orEmpty()
        val area = areas.firstOrNull() ?: RegionOption(next.code, next.name)
        val cities = master?.areaCities?.get(area.code).orEmpty()
        val city = cities.firstOrNull() ?: RegionOption("", "")
        applyBoardRegion(
            BoardRegion(
                prefCode = next.code,
                prefName = next.name,
                areaCode = area.code,
                areaName = area.name,
                cityCode = city.code,
                cityName = city.name,
            )
        )
    }

    fun cycleBoardRegionArea() {
        val current = _state.value.boardRegion ?: return
        val options = _state.value.boardAreaOptions.ifEmpty {
            areaMasterCache?.officeAreas?.get(current.prefCode).orEmpty()
        }
        if (options.size < 2) return
        val idx = options.indexOfFirst { it.code == current.areaCode }
        val next = options[(idx + 1) % options.size]
        val cities = areaMasterCache?.areaCities?.get(next.code).orEmpty()
        val city = cities.firstOrNull() ?: RegionOption("", "")
        applyBoardRegion(
            current.copy(
                areaCode = next.code,
                areaName = next.name,
                cityCode = city.code,
                cityName = city.name,
                lat = 0.0,
                lon = 0.0,
            )
        )
    }

    fun cycleBoardRegionCity() {
        val current = _state.value.boardRegion ?: return
        val options = _state.value.boardCityOptions
        if (options.size < 2) return
        val idx = options.indexOfFirst { it.code == current.cityCode }
        val next = options[(idx + 1) % options.size]
        applyBoardRegion(
            current.copy(
                cityCode = next.code,
                cityName = next.name,
                lat = 0.0,
                lon = 0.0,
            )
        )
    }

    // Diagnostic logging helper (settings toggle: 診断ログ). Event/transition
    // points only; unconditional error logs do not go through here.
    fun diagLog(message: String) {
        if (!_state.value.wakeDiagLogEnabled) return
        try {
            Log.i(TAG, message)
        } catch (_: Exception) {
        }
    }

    fun toggleNightDim() {
        _state.update { it.copy(nightDimEnabled = !it.nightDimEnabled) }
    }

    fun startBlePairing(timeoutSec: Int = 600) {
        val ctx = appContext ?: return
        val st = store ?: return
        stopBlePairing()

        val server = AndroidBlePairingServer(
            context = ctx,
            store = st,
            onStatusUpdate = { msg ->
                _state.update { it.copy(pairingStatusText = msg) }
            },
            onProvisionCommitted = {
                handleProvisionCommitted()
            },
            onPairedSuccess = { saved ->
                handlePairingCompleted(expectedOwnerKey = saved.ownerKey())
            },
            onClosed = ::handleBleServerClosed,
        )
        try {
            val ident: GadgetIdentity = server.start(timeoutSec)
            bleServer = server
            _state.update {
                it.copy(
                    bleName = ident.bleName,
                    pairingWindowOpen = true,
                    pairingRemainingSec = timeoutSec,
                    pairingStatusText = "BLEアドバタイズ開始中...",
                )
            }
            pairingCountdownJob?.cancel()
            pairingCountdownJob = scope.launch {
                var rem = timeoutSec
                while (rem > 0 && isActive && _state.value.pairingWindowOpen) {
                    delay(1000L)
                    rem -= 1
                    _state.update { s -> if (s.pairingWindowOpen) s.copy(pairingRemainingSec = rem) else s }
                }
            }
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    pairingWindowOpen = false,
                    pairingStatusText = "BLE開始エラー: ${e.message}",
                )
            }
        }
    }

    internal fun handleBleServerClosed(reason: String) {
        pairingCountdownJob?.cancel()
        _state.update {
            it.copy(
                pairingWindowOpen = false,
                pairingRemainingSec = 0,
                pairingStatusText = if (reason.isNotEmpty()) reason else it.pairingStatusText,
            )
        }
    }

    fun stopBlePairing() {
        pairingCountdownJob?.cancel()
        bleServer?.stop()
        bleServer = null
        _state.update { it.copy(pairingWindowOpen = false, pairingRemainingSec = 0) }
    }

    private fun prunePendingEndCallsLocked(now: Long = SystemClock.elapsedRealtime()): String {
        val st = store
        if (st != null) {
            val liveOwner = st.loadPairing()?.ownerKey() ?: ""
            if (liveOwner.isEmpty()) {
                pendingEndCalls.clear()
            } else {
                pendingEndCalls.removeIf {
                    now - it.createdAtElapsedMs > PENDING_END_CALL_TTL_MS || it.ownerKey != liveOwner
                }
            }
            return liveOwner
        }
        pendingEndCalls.removeIf { now - it.createdAtElapsedMs > PENDING_END_CALL_TTL_MS }
        return ""
    }

    internal fun pendingEndCallCountForTest(ownerKey: String? = null): Int =
        synchronized(pendingEndCallsLock) {
            if (ownerKey == null) pendingEndCalls.size
            else pendingEndCalls.count { it.ownerKey == ownerKey }
        }

    private fun evictStaleOwnerResources(newOwnerKey: String) {
        if (newOwnerKey.isEmpty() || (avatarSyncOwnerKey.isNotEmpty() && avatarSyncOwnerKey != newOwnerKey)) {
            avatarSyncJob?.cancel()
            avatarSyncJob = null
            avatarSyncOwnerKey = ""
        }
        if (isCallActive && activeCallOwnerKey != newOwnerKey) {
            hangupCall("owner_switched")
        }
        synchronized(pendingEndCallsLock) {
            if (store != null) {
                prunePendingEndCallsLocked()
            } else if (newOwnerKey.isEmpty()) {
                pendingEndCalls.clear()
            } else {
                pendingEndCalls.removeIf { it.ownerKey != newOwnerKey }
            }
        }
        val liveOwner = store?.loadPairing()?.ownerKey() ?: newOwnerKey
        val cachedOwner = cachedVmTarget?.ownerKey
        val prewarmOwner = synchronized(prewarmLock) { prewarmedVoiceLink?.target?.ownerKey }
        if (liveOwner.isEmpty() ||
            (cachedOwner != null && cachedOwner != liveOwner) ||
            (prewarmOwner != null && prewarmOwner != liveOwner)
        ) {
            clearPrewarmedVoiceLink(clearVmCache = true)
        }
    }

    private fun hasLiveControlSession(ownerKey: String? = null): Boolean {
        val cur = activeControlLink.get() ?: return false
        if (!cur.session.isReadyAndOpen) {
            activeControlLink.compareAndSet(cur, null)
            return false
        }
        return ownerKey == null || cur.ownerKey == ownerKey
    }

    internal fun handleProvisionCommitted() {
        val ownerKey = store?.loadPairing()?.ownerKey() ?: return
        evictStaleOwnerResources(ownerKey)
        activeControlLink.updateAndGet { cur ->
            val liveOwner = store?.loadPairing()?.ownerKey() ?: ""
            if (liveOwner.isNotEmpty() && cur?.ownerKey == liveOwner && cur.session.isReadyAndOpen) cur else null
        }
        refreshStateFromDisk()
        if (store?.pairingMatchesOwner(ownerKey) != true) return
        val alreadyConnected = hasLiveControlSession(ownerKey)
        if (!alreadyConnected && (activeLinkOwnerKey != ownerKey || linkLoopJob?.isActive != true)) {
            restartLinkLoop(forOwnerKey = ownerKey, clearVmCache = cachedVmTarget?.ownerKey != ownerKey)
        }
    }

    internal fun handlePairingCompleted(
        expectedOwnerKey: String? = null,
        onDuringDiskLoadForTest: (() -> Unit)? = null,
    ) {
        val st = store
        val current = st?.loadPairing() ?: return
        val ownerKey = current.ownerKey()
        if (ownerKey.isEmpty() || (expectedOwnerKey != null && expectedOwnerKey != ownerKey)) return
        evictStaleOwnerResources(ownerKey)
        activeControlLink.updateAndGet { cur ->
            val liveOwner = st.loadPairing()?.ownerKey() ?: ""
            if (liveOwner.isNotEmpty() && cur?.ownerKey == liveOwner && cur.session.isReadyAndOpen) cur else null
        }
        refreshStateFromDiskInternal(onDuringDiskLoadForTest)
        if (!st.pairingMatchesOwner(ownerKey)) return
        _state.update { prev ->
            if (!prev.isPaired || prev.pairedOwnerKey != ownerKey || !st.pairingMatchesOwner(ownerKey)) {
                prev
            } else {
                prev.copy(
                    pairingWindowOpen = false,
                    pairingRemainingSec = 0,
                    setupOverrideStep = 3,
                    errorSeverity = ErrorSeverity.NONE,
                    errorMessage = "",
                )
            }
        }
        if (!st.pairingMatchesOwner(ownerKey)) return
        val alreadyConnected = hasLiveControlSession(ownerKey)
        if (!alreadyConnected && (activeLinkOwnerKey != ownerKey || linkLoopJob?.isActive != true)) {
            restartLinkLoop(forOwnerKey = ownerKey, clearVmCache = cachedVmTarget?.ownerKey != ownerKey)
        }
    }

    fun unpairDevice() {
        hangupCall("unpair")
        stopBlePairing()
        activeControlLink.set(null)
        activeLinkOwnerKey = ""
        linkStopDeferred?.complete(Unit)
        linkLoopJob?.cancel()
        linkLoopJob = null
        avatarSyncJob?.cancel()
        avatarSyncJob = null
        avatarSyncOwnerKey = ""
        val st = store
        st?.unpair()
        if (st != null) {
            synchronized(pendingEndCallsLock) { prunePendingEndCallsLocked() }
            AvatarSync.reconcileAndLoadCache(st.dir) { st.loadPairing()?.ownerKey() ?: "" }
        } else {
            clearPendingEndCalls()
            appContext?.let { AvatarSync.clearCache(File(it.filesDir, "musegadget")) }
        }
        clearPrewarmedVoiceLink(clearVmCache = true)
        refreshStateFromDisk()
        _state.update { prev ->
            if (st != null && st.loadPairing() != null) prev
            else prev.copy(
                isPaired = false,
                pairedOwnerKey = "",
                pairedUsername = "",
                linkConnected = false,
                linkStatusText = "未ペアリング",
                museName = "Muse",
                avatarAssets = AvatarAssets(),
                pinnedNotice = "",
                transcriptText = "",
                setupOverrideStep = 2,
            )
        }
    }

    fun reconnectNow() {
        _state.update { it.copy(errorSeverity = ErrorSeverity.NONE, errorMessage = "") }
        restartLinkLoop()
    }

    fun applyUiPreview(mode: String) {
        when (mode) {
            "standby" -> {
                hangupCall("ui_preview")
                _state.update {
                    it.copy(
                        hasSdkToken = true,
                        isPaired = true,
                        linkConnected = true,
                        linkStatusText = "Muse 接続済み",
                        wakeWordEnabled = true,
                        callPhase = CallPhase.IDLE,
                        hangupSeconds = 0,
                        setupOverrideStep = null,
                        errorSeverity = ErrorSeverity.NONE,
                    )
                }
            }
            "speaking" -> _state.update {
                it.copy(
                    callPhase = CallPhase.SPEAKING,
                    transcriptText = "おはようございます。今日の東京は晴れで最高気温は14度です。午前10時から設計レビューの予定が入っています。準備しておきたい資料や確認事項はありますか？",
                )
            }
            "listening" -> _state.update {
                it.copy(
                    callPhase = CallPhase.LISTENING,
                    transcriptText = "",
                    micRms = 1100,
                )
            }
            "reset" -> {
                hangupCall("ui_preview")
                _state.update {
                    it.copy(
                        callPhase = CallPhase.IDLE,
                        hangupSeconds = 0,
                        transcriptText = "",
                        setupOverrideStep = null,
                        errorSeverity = ErrorSeverity.NONE,
                        errorMessage = "",
                    )
                }
                refreshStateFromDisk()
            }
        }
    }

    fun startVoiceCall() {
        val nowElapsed = SystemClock.elapsedRealtime()
        if (nowElapsed < _state.value.postHangupGuardUntilElapsedMs) {
            return
        }
        val st = store ?: return
        val pairing = st.loadPairing()
        if (pairing == null) {
            _state.update { it.copy(setupOverrideStep = if (it.hasSdkToken) 2 else 1) }
            return
        }
        if (!_state.value.hasMicPermission) {
            _state.update {
                it.copy(
                    errorSeverity = ErrorSeverity.NETWORK_WARNING,
                    errorMessage = "マイク権限が許可されていません",
                )
            }
            return
        }

        val callGen: Long
        synchronized(callLock) {
            if (activeCallGen != 0L) {
                return
            }
            if (SystemClock.elapsedRealtime() < _state.value.postHangupGuardUntilElapsedMs) {
                return
            }
            callGen = ++nextCallGen
            activeCallGen = callGen
            activeCallOwnerKey = pairing.ownerKey()
        }

        // Discard pre-wake audio so the spoken "Hey Muse" wake phrase (and local wake chime)
        // is never transmitted to Muse as a user chat utterance.
        preRollBuffer.startCapture(
            includePreRoll = false,
            muteUntilElapsedMs = SystemClock.elapsedRealtime() + WAKE_CHIME_MUTE_MS,
        )
        detectorResetRequested.set(true)
        wakeDisplayAndBringToFront()
        EarconPlayer.playWakeChime()

        _state.update { s ->
            if (isCallGenActive(callGen)) {
                s.copy(
                    callPhase = CallPhase.CONNECTING,
                    hangupSeconds = 0,
                    callEndsAtElapsedMs = SystemClock.elapsedRealtime() + s.sessionLimitSec * 1000L,
                    transcriptText = "",
                    liveVideoActive = false,
                    videoTransport = "",
                    errorSeverity = ErrorSeverity.NONE,
                    errorMessage = "",
                )
            } else s
        }
        diagLog("Diag: Call start sessionLimitSec=" + _state.value.sessionLimitSec)

        val launchedJob = scope.launch {
            val pm = appContext?.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val wl = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "echomuse:voicecall")?.apply {
                acquire()
            }
            @Suppress("DEPRECATION")
            val screenWl = pm?.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "echomuse:callscreen",
            )?.apply {
                acquire()
            }
            var track: AndroidPcm24kTrack? = null
            var voiceLinkStop: CompletableDeferred<Unit>? = null
            val callStartMs = SystemClock.elapsedRealtime()
            try {
                val ownerKey = pairing.ownerKey()
                val apiRoot = ServerHosts.apiRoot(pairing.apiUrlV2)
                flushPendingEndCalls(ownerKey)

                suspend fun openFreshVoiceSession(allowCache: Boolean): Pair<LinkSession, CompletableDeferred<Unit>>? {
                    if (!isCallGenActive(callGen)) return null
                    var targetVmId = ""
                    var targetToken = ""
                    var targetNoiseHost = ServerHosts.noiseHost(pairing.noiseHost)

                    val cached = cachedVmTarget
                    if (allowCache &&
                        cached != null &&
                        cached.ownerKey == ownerKey &&
                        (SystemClock.elapsedRealtime() - cached.cachedAtElapsedMs) < VM_CACHE_MAX_AGE_MS
                    ) {
                        targetVmId = cached.vmId
                        targetToken = cached.vmAuthToken
                        targetNoiseHost = cached.noiseHost
                        Log.i(TAG, "startVoiceCall: using cached VM target $targetVmId (skip GET /vms)")
                    } else {
                        var (vms, status) = MuseApi.fetchVmsWithStatus(pairing.accessToken, apiRoot)
                        if (!isCallGenActive(callGen)) return null
                        if (status == 401) {
                            val (updated, _) = rotateDeviceTokenWithStatus(pairing)
                            if (!isCallGenActive(callGen) || !st.pairingMatchesOwner(ownerKey)) return null
                            if (!updated) {
                                _state.update { s ->
                                    if (isCallGenActive(callGen)) s.copy(
                                        errorSeverity = ErrorSeverity.NETWORK_WARNING,
                                        errorMessage = "トークンを更新できませんでした。しばらくして再試行してください。",
                                    ) else s
                                }
                                return null
                            }
                            val refreshed = st.loadPairing()?.takeIf { it.ownerKey() == ownerKey } ?: return null
                            val retry = MuseApi.fetchVmsWithStatus(refreshed.accessToken, apiRoot)
                            vms = retry.first
                            status = retry.second
                        }
                        if (!isCallGenActive(callGen)) return null
                        if (vms.isEmpty()) {
                            _state.update { s ->
                                if (isCallGenActive(callGen)) {
                                    s.copy(
                                        errorSeverity = ErrorSeverity.NETWORK_WARNING,
                                        errorMessage = if (isNetworkOnline()) "Muse VM一覧を取得できませんでした (HTTP ${status ?: "接続失敗"})" else "Wi-Fiが切断されています",
                                    )
                                } else s
                            }
                            return null
                        }
                        val targetVm: MuseVmEntry = MuseApi.selectVm(vms, pairing.preferredVmId) ?: vms.first()
                        targetVmId = MuseApi.vmSessionId(targetVm)
                        targetToken = targetVm.vmAuthToken
                        if (targetVmId.isEmpty()) {
                            _state.update { s ->
                                if (isCallGenActive(callGen)) {
                                    s.copy(
                                        errorSeverity = ErrorSeverity.NETWORK_WARNING,
                                        errorMessage = "接続先Muse VM IDが解決できませんでした",
                                    )
                                } else s
                            }
                            return null
                        }
                        cacheVmTarget(ownerKey, targetVmId, targetToken, targetNoiseHost, apiRoot)
                    }

                    val dummyDesc = buildDeviceDescription(pairing.nodeId)
                    for (attempt in 1..2) {
                        if (!isCallGenActive(callGen)) return null
                        val stopDef = CompletableDeferred<Unit>()
                        val candidate = LinkSession(
                            noiseHost = targetNoiseHost,
                            vmId = targetVmId,
                            vmAuthToken = targetToken,
                            device = dummyDesc,
                            registerDevice = false,
                            appId = "hatch-web",
                            ownerGuard = { st.pairingMatchesOwner(ownerKey) },
                        )
                        val sessJob = launch {
                            val outcome = candidate.run(stopDef)
                            if (outcome == LinkOutcome.UNREACHABLE && attempt == 1 && isCallGenActive(callGen)) {
                                _state.update { s ->
                                    if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                        s.copy(callPhase = CallPhase.WAKING_VM)
                                    } else s
                                }
                                wakeGate.request(ownerKey, targetVmId) {
                                    if (!isCallGenActive(callGen)) return@request null
                                    val current = st.loadPairing()?.takeIf { it.ownerKey() == ownerKey } ?: return@request null
                                    MuseApi.wakeVm(current.accessToken, targetVmId, ServerHosts.apiRoot(current.apiUrlV2))
                                }
                            }
                        }
                        try {
                            candidate.waitTransportReady(20_000L)
                            if (!isCallGenActive(callGen)) {
                                stopDef.complete(Unit)
                                sessJob.cancel()
                                return null
                            }
                            return candidate to stopDef
                        } catch (e: CancellationException) {
                            stopDef.complete(Unit)
                            sessJob.cancel()
                            throw e
                        } catch (_: Exception) {
                            stopDef.complete(Unit)
                            sessJob.join()
                            if (!isCallGenActive(callGen)) return null
                            if (attempt == 1) {
                                _state.update { s ->
                                    if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                        s.copy(callPhase = CallPhase.WAKING_VM)
                                    } else s
                                }
                                delay(4000L)
                                if (!isCallGenActive(callGen)) return null
                                val latestAccess = st.loadPairing()?.takeIf { it.ownerKey() == ownerKey }?.accessToken ?: return null
                                val refreshedVms = MuseApi.fetchVmsWithStatus(latestAccess, apiRoot).first
                                val updated = MuseApi.selectVm(refreshedVms, targetVmId)
                                if (updated != null) {
                                    targetVmId = MuseApi.vmSessionId(updated).ifEmpty { targetVmId }
                                    targetToken = updated.vmAuthToken
                                    cacheVmTarget(ownerKey, targetVmId, targetToken, targetNoiseHost, apiRoot)
                                }
                            }
                        }
                    }
                    _state.update { s ->
                        if (isCallGenActive(callGen)) {
                            s.copy(
                                errorSeverity = ErrorSeverity.NETWORK_WARNING,
                                errorMessage = "Muse VMへの接続がタイムアウトしました。しばらくして再試行してください。",
                            )
                        } else s
                    }
                    return null
                }

                if (!isCallGenActive(callGen)) return@launch
                val createdTrack = AndroidPcm24kTrack()
                synchronized(callLock) {
                    if (!isCallGenActive(callGen)) {
                        createdTrack.release()
                        return@launch
                    }
                    track = createdTrack
                    activeCallTrack = createdTrack
                }

                val pcmSource = object : VoicePcmSource {
                    override suspend fun nextFrame(): ByteArray? {
                        while (isCallGenActive(callGen)) {
                            val frame = preRollBuffer.pollTriggeredFrame()
                            if (frame != null) return frame
                            delay(10L)
                        }
                        return null
                    }

                    override fun backlogBytes(): Int? {
                        val b = preRollBuffer.backlogBytes()
                        return if (b > RealtimeVoiceCall.FRAME_BYTES) b else null
                    }
                }

                val silenceTimer = CallSilenceTimer { seconds ->
                    if (isCallGenActive(callGen)) {
                        _state.update { if (isCallGenActive(callGen)) it.copy(hangupSeconds = seconds) else it }
                        Log.i(TAG, "Silence countdown: $seconds")
                    }
                }
                var activeRespId: String? = null
                val transcriptBuilder = StringBuilder()
                var readyReceived = false

                fun buildCall(session: LinkSession, usedPrewarmed: Boolean): RealtimeVoiceCall =
                    RealtimeVoiceCall(
                        session = session,
                        deviceId = pairing.nodeId,
                        screen = true,
                        halfDuplex = true,
                        silenceTimer = silenceTimer,
                        overallTimeoutSec = _state.value.sessionLimitSec.toDouble(),
                        onRemoteCleanupFailed = { failedCallId, bodyBytes ->
                            enqueuePendingEndCall(ownerKey, failedCallId, bodyBytes)
                        },
                        onEvent = { ev ->
                            if (!isCallGenActive(callGen)) return@RealtimeVoiceCall
                            when (ev) {
                                is VoiceCallEvent.Ready -> {
                                    readyReceived = true
                                    val elapsed = SystemClock.elapsedRealtime() - callStartMs
                                    Log.i(TAG, "VoiceCall READY in ${elapsed}ms (prewarmed=$usedPrewarmed)")
                                    preRollBuffer.muteUntil(SystemClock.elapsedRealtime() + READY_CHIME_MUTE_MS)
                                    EarconPlayer.playReadyChime()
                                    _state.update { s ->
                                        if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                            s.copy(callPhase = CallPhase.LISTENING)
                                        } else s
                                    }
                                }
                                is VoiceCallEvent.WorkingChanged -> {
                                    _state.update { s ->
                                        if (!isCallGenActive(callGen) || s.callPhase == CallPhase.IDLE) s
                                        else if (ev.working && s.callPhase != CallPhase.SPEAKING) s.copy(callPhase = CallPhase.THINKING)
                                        else if (!ev.working && s.callPhase == CallPhase.THINKING) s.copy(callPhase = CallPhase.LISTENING)
                                        else s
                                    }
                                }
                                is VoiceCallEvent.TranscriptDelta -> {
                                    val cleaned = sanitizeDisplayText(ev.text)
                                    if (ev.responseId != activeRespId) {
                                        activeRespId = ev.responseId
                                        if (transcriptBuilder.isNotEmpty()) transcriptBuilder.append("\n\n")
                                    }
                                    transcriptBuilder.append(cleaned)
                                    silenceTimer.reply(transcriptBuilder.takeLast(32).toString())
                                    val textNow = transcriptBuilder.toString().takeLast(2400)
                                    _state.update { s ->
                                        if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                            s.copy(callPhase = CallPhase.SPEAKING, transcriptText = textNow)
                                        } else s
                                    }
                                }
                                is VoiceCallEvent.TranscriptDone -> {
                                    val cleaned = sanitizeDisplayText(ev.text)
                                    if (cleaned.isNotEmpty()) {
                                        silenceTimer.reply(cleaned)
                                        if (transcriptBuilder.isEmpty()) {
                                            transcriptBuilder.append(cleaned)
                                        }
                                        _state.update { s ->
                                            if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                                s.copy(transcriptText = transcriptBuilder.toString().takeLast(2400))
                                            } else s
                                        }
                                    }
                                }
                                is VoiceCallEvent.AudioLevel -> {
                                    _state.update { s ->
                                        if (!isCallGenActive(callGen) || s.callPhase == CallPhase.IDLE) s
                                        else {
                                            val nextPhase = when {
                                                ev.speaking -> CallPhase.SPEAKING
                                                s.callPhase == CallPhase.SPEAKING -> CallPhase.LISTENING
                                                else -> s.callPhase
                                            }
                                            s.copy(micRms = ev.micRms, callPhase = nextPhase)
                                        }
                                    }
                                }
                                is VoiceCallEvent.PlaybackFlushed -> {
                                    _state.update { s ->
                                        if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                            s.copy(callPhase = CallPhase.LISTENING)
                                        } else s
                                    }
                                }
                                is VoiceCallEvent.InputSuppressed -> Unit
                            }
                        },
                    )

                val useVideoCall = _state.value.videoCallEnabled
                h264Decoder.resetSession()

                suspend fun runOnSession(session: LinkSession, usedPrewarmed: Boolean) {
                    if (!isCallGenActive(callGen)) return
                    if (useVideoCall) {
                        val vcall = RealtimeVideoCall(
                            session = session,
                            deviceId = pairing.nodeId,
                            videoSink = h264Decoder,
                            halfDuplex = true,
                            silenceTimer = silenceTimer,
                            overallTimeoutSec = _state.value.sessionLimitSec.toDouble(),
                            onRemoteCleanupFailed = { failedCallId, bodyBytes ->
                                enqueuePendingEndCall(ownerKey, failedCallId, bodyBytes)
                            },
                            onEvent = { ev ->
                                if (!isCallGenActive(callGen)) return@RealtimeVideoCall
                                when (ev) {
                                    is VideoCallEvent.Connected -> {
                                        readyReceived = true
                                        val elapsed = SystemClock.elapsedRealtime() - callStartMs
                                        Log.i(TAG, "VideoCall READY in ${elapsed}ms via ${ev.transport} (prewarmed=$usedPrewarmed)")
                                        preRollBuffer.muteUntil(SystemClock.elapsedRealtime() + READY_CHIME_MUTE_MS)
                                        EarconPlayer.playReadyChime()
                                        _state.update { s ->
                                            if (isCallGenActive(callGen) && s.callPhase != CallPhase.IDLE) {
                                                s.copy(callPhase = CallPhase.LISTENING, videoTransport = ev.transport)
                                            } else s
                                        }
                                    }
                                    is VideoCallEvent.VideoFrame -> {
                                        _state.update { s ->
                                            if (isCallGenActive(callGen) &&
                                                s.callPhase != CallPhase.IDLE &&
                                                (s.liveVideoWidth != ev.width || s.liveVideoHeight != ev.height)
                                            ) {
                                                s.copy(liveVideoWidth = ev.width, liveVideoHeight = ev.height)
                                            } else s
                                        }
                                    }
                                    is VideoCallEvent.AudioLevel -> {
                                        _state.update { s ->
                                            if (!isCallGenActive(callGen) || s.callPhase == CallPhase.IDLE) s
                                            else {
                                                val nextPhase = if (ev.speaking) CallPhase.SPEAKING else CallPhase.LISTENING
                                                s.copy(micRms = ev.micRms, callPhase = nextPhase)
                                            }
                                        }
                                    }
                                }
                            },
                        )
                        synchronized(callLock) {
                            if (!isCallGenActive(callGen)) return
                            currentVideoCall = vcall
                        }
                        val reason = vcall.run(pcmSource, track!!)
                        Log.i(TAG, "Call finished: $reason")
                    } else {
                        val vcall = buildCall(session, usedPrewarmed)
                        synchronized(callLock) {
                            if (!isCallGenActive(callGen)) return
                            currentVoiceCall = vcall
                        }
                        val reason = vcall.run(pcmSource, track!!)
                        Log.i(TAG, "Call finished: $reason")
                    }
                }

                val prewarmed = takePrewarmedVoiceLink(ownerKey)
                if (prewarmed != null) {
                    voiceLinkStop = prewarmed.stopSignal
                    Log.i(TAG, "startVoiceCall: fast-path prewarmed Noise session (${SystemClock.elapsedRealtime() - callStartMs}ms, video=$useVideoCall)")
                    try {
                        runOnSession(prewarmed.session, usedPrewarmed = true)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (readyReceived || !isCallGenActive(callGen)) throw e
                        Log.w(TAG, "Prewarmed session failed before Ready (${e.message}); retrying with fresh session")
                        synchronized(callLock) {
                            if (isCallGenActive(callGen)) {
                                currentVoiceCall = null
                                currentVideoCall = null
                            }
                        }
                        voiceLinkStop?.complete(Unit)
                        voiceLinkStop = null
                        cachedVmTarget = null
                        val fresh = openFreshVoiceSession(allowCache = false) ?: return@launch
                        voiceLinkStop = fresh.second
                        runOnSession(fresh.first, usedPrewarmed = false)
                    }
                } else {
                    val fresh = openFreshVoiceSession(allowCache = true) ?: return@launch
                    voiceLinkStop = fresh.second
                    Log.i(TAG, "startVoiceCall: fresh Noise transport ready in ${SystemClock.elapsedRealtime() - callStartMs}ms (video=$useVideoCall)")
                    runOnSession(fresh.first, usedPrewarmed = false)
                }
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                if (isCallGenActive(callGen)) {
                    _state.update {
                        it.copy(
                            errorSeverity = ErrorSeverity.NETWORK_WARNING,
                            errorMessage = "通話エラー: ${e.message ?: "切断されました"}",
                        )
                    }
                }
            } finally {
                var endedAsActiveCall = false
                synchronized(callLock) {
                    if (activeCallGen == callGen) {
                        endedAsActiveCall = true
                        activeCallGen = 0L
                        activeCallOwnerKey = ""
                        activeCallJob = null
                        currentVoiceCall = null
                        currentVideoCall = null
                        activeCallTrack = null
                    }
                }
                voiceLinkStop?.complete(Unit)
                try {
                    track?.release()
                } catch (_: Exception) {
                }
                if (endedAsActiveCall) {
                    h264Decoder.resetSession()
                    preRollBuffer.reset()
                    detectorResetRequested.set(true)
                    EarconPlayer.playEndChime()
                    _state.update {
                        it.copy(
                            callPhase = CallPhase.IDLE,
                            hangupSeconds = 0,
                            callEndsAtElapsedMs = 0L,
                            micRms = 0,
                            liveVideoActive = false,
                            videoTransport = "",
                            postHangupGuardUntilElapsedMs = SystemClock.elapsedRealtime() + POST_HANGUP_GUARD_MS,
                        )
                    }
                    if (_state.value.isPaired && _state.value.linkConnected) {
                        ensurePrewarmedVoiceLink(delayMs = 500L)
                        triggerAvatarSync(delayMs = 1_500L)
                    }
                    diagLog("Diag: Call end (call job finished)")
                }
                try {
                    if (screenWl?.isHeld == true) screenWl.release()
                } catch (_: Exception) {
                }
                try {
                    if (wl?.isHeld == true) wl.release()
                } catch (_: Exception) {
                }
            }
        }
        synchronized(callLock) {
            if (activeCallGen == callGen) {
                activeCallJob = launchedJob
            } else {
                launchedJob.cancel()
            }
        }
    }

    private fun wakeDisplayAndBringToFront() {
        val ctx = appContext ?: return
        try {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
            @Suppress("DEPRECATION")
            val pulse = pm?.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "echomuse:wakeword_wakeup",
            )
            pulse?.acquire(10_000L)
        } catch (_: Exception) {
        }
        try {
            val launch = Intent(ctx, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                )
            }
            ctx.startActivity(launch)
        } catch (_: Exception) {
        }
    }

    fun bargeInCall() {
        val voice = currentVoiceCall
        val video = currentVideoCall
        if (voice == null && video == null) return
        scope.launch {
            try {
                voice?.bargeIn()
                video?.bargeIn()
            } catch (_: Exception) {
            }
        }
    }

    fun hangupCall(reason: String = "user_hangup") {
        diagLog("Diag: hangupCall reason=" + reason)
        var jobToCancel: Job? = null
        var voiceToStop: RealtimeVoiceCall? = null
        var videoToStop: RealtimeVideoCall? = null
        var trackToRelease: AndroidPcm24kTrack? = null
        var wasActive = false
        val guardUntil = SystemClock.elapsedRealtime() + POST_HANGUP_GUARD_MS

        synchronized(callLock) {
            if (activeCallGen != 0L || _state.value.callPhase != CallPhase.IDLE) {
                wasActive = true
                activeCallGen = 0L
                activeCallOwnerKey = ""
                jobToCancel = activeCallJob
                activeCallJob = null
                voiceToStop = currentVoiceCall
                currentVoiceCall = null
                videoToStop = currentVideoCall
                currentVideoCall = null
                trackToRelease = activeCallTrack
                activeCallTrack = null
            }
        }

        preRollBuffer.reset()
        detectorResetRequested.set(true)
        h264Decoder.resetSession()

        _state.update {
            it.copy(
                callPhase = CallPhase.IDLE,
                hangupSeconds = 0,
                callEndsAtElapsedMs = 0L,
                micRms = 0,
                liveVideoActive = false,
                videoTransport = "",
                postHangupGuardUntilElapsedMs = guardUntil,
            )
        }

        if (wasActive) {
            EarconPlayer.playEndChime()
        }

        val tr = trackToRelease
        if (tr != null) {
            scope.launch {
                try {
                    tr.release()
                } catch (_: Exception) {
                }
            }
        }
        voiceToStop?.requestHangup(reason)
        videoToStop?.requestHangup(reason)
        jobToCancel?.cancel()

        if (wasActive && _state.value.isPaired && _state.value.linkConnected) {
            ensurePrewarmedVoiceLink(delayMs = 700L)
            triggerAvatarSync(delayMs = 1_500L)
        }
    }

    private fun clearPendingEndCalls() {
        synchronized(pendingEndCallsLock) {
            pendingEndCalls.clear()
        }
    }

    internal fun enqueuePendingEndCall(
        ownerKey: String,
        callId: String,
        bodyBytes: ByteArray,
        autoFlush: Boolean = true,
    ) {
        if (ownerKey.isEmpty()) return
        val st = store
        if (st != null && !st.pairingMatchesOwner(ownerKey)) return
        val now = SystemClock.elapsedRealtime()
        val queued = synchronized(pendingEndCallsLock) {
            if (st != null && !st.pairingMatchesOwner(ownerKey)) {
                pendingEndCalls.removeIf { it.ownerKey != (st.loadPairing()?.ownerKey() ?: "") }
                false
            } else {
                pendingEndCalls.removeIf {
                    now - it.createdAtElapsedMs > PENDING_END_CALL_TTL_MS ||
                        it.ownerKey != ownerKey ||
                        it.callId == callId
                }
                while (pendingEndCalls.size >= 4) {
                    pendingEndCalls.removeFirst()
                }
                pendingEndCalls.addLast(
                    PendingEndCall(
                        ownerKey = ownerKey,
                        callId = callId,
                        bodyBytes = bodyBytes,
                        createdAtElapsedMs = now,
                    )
                )
                true
            }
        }
        if (!queued) return
        Log.w(TAG, "Queued fallback /voice/end-call cleanup for call_id=$callId")
        if (autoFlush) {
            scope.launch {
                flushPendingEndCalls(ownerKey)
            }
        }
    }

    internal suspend fun flushPendingEndCalls(
        ownerKey: String,
        onBeforeSnapshotLockForTest: (() -> Unit)? = null,
        requestTimeoutMs: Long = 5_000L,
    ) = endCallFlushMutex.withLock {
        if (ownerKey.isEmpty()) return@withLock
        val st = store
        if (st != null && !st.pairingMatchesOwner(ownerKey)) {
            synchronized(pendingEndCallsLock) { prunePendingEndCallsLocked() }
            return@withLock
        }
        val link = activeControlLink.get() ?: return@withLock
        if (link.ownerKey != ownerKey) return@withLock
        val ctrlSession = link.session
        if (!ctrlSession.isReadyAndOpen) return@withLock
        onBeforeSnapshotLockForTest?.invoke()
        val now = SystemClock.elapsedRealtime()
        val snapshot = synchronized(pendingEndCallsLock) {
            val liveOwner = prunePendingEndCallsLocked(now)
            if (st != null && liveOwner != ownerKey) {
                emptyList()
            } else {
                pendingEndCalls.filter { it.ownerKey == ownerKey }
            }
        }
        for (item in snapshot) {
            if (item.ownerKey != link.ownerKey) continue
            if (st != null && !st.pairingMatchesOwner(ownerKey)) break
            if (activeControlLink.get() !== link || !ctrlSession.isReadyAndOpen) break
            var done = false
            try {
                val (status, resp) = ctrlSession.request(
                    method = "POST",
                    path = "/voice/end-call",
                    body = item.bodyBytes,
                    headers = listOf(NoiseHeader("Content-Type", "application/json")),
                    timeoutMs = requestTimeoutMs,
                )
                if (status in 200..299) {
                    val json = runCatching { JSONObject(String(resp, Charsets.UTF_8)) }.getOrNull()
                    val res = json?.optJSONObject("result")
                    if (json?.optBoolean("ok", false) == true && res?.optBoolean("ok", false) == true) {
                        done = true
                        Log.i(TAG, "Fallback /voice/end-call acknowledged for call_id=${item.callId}")
                    }
                } else if (status in 400..499) {
                    done = true
                }
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                Log.w(TAG, "Fallback /voice/end-call timed out for call_id=${item.callId}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Fallback /voice/end-call retry failed for call_id=${item.callId}: ${e.message}")
            }
            synchronized(pendingEndCallsLock) {
                prunePendingEndCallsLocked()
                val match = pendingEndCalls.firstOrNull { it.callId == item.callId && it.ownerKey == ownerKey }
                if (match != null) {
                    if (done || match.attempts + 1 >= 3) {
                        pendingEndCalls.remove(match)
                    } else {
                        match.attempts += 1
                    }
                }
            }
        }
    }

    private fun sanitizeDisplayText(raw: String): String =
        buildString(raw.length) {
            for (ch in raw) {
                if (ch == '\n' || ch == '\t' || ch.code >= 0x20) append(ch)
            }
        }

    private fun ensureBackgroundLoops() {
        ensureLinkLoop()
        ensureTokenRotationLoop()
        ensureAvatarSyncLoop()
        ensureUsageLoop()
        ensureDiagWatch()
        ensureBoardLoop()
        if (_state.value.hasMicPermission) {
            ensureAudioLoop()
        }
    }

    // Diag: watch link / pairing-window state transitions and log them once per change.
    private fun ensureDiagWatch() {
        if (diagWatchJob?.isActive == true) return
        diagWatchJob = scope.launch {
            var prevLink: Boolean? = null
            var prevPairing: Boolean? = null
            _state.collect { st ->
                val pl = prevLink
                if (pl != null && pl != st.linkConnected) {
                    diagLog("Diag: linkConnected -> " + st.linkConnected + " (" + st.linkStatusText + ")")
                }
                prevLink = st.linkConnected
                val pp = prevPairing
                if (pp != null && pp != st.pairingWindowOpen) {
                    diagLog("Diag: pairingWindow -> " + if (st.pairingWindowOpen) "open" else "closed")
                }
                prevPairing = st.pairingWindowOpen
            }
        }
    }

    // Standby board (weather / warnings). Fetching follows the tablet
    // boards' cadence: warnings and the precipitation sentence ride the
    // info cadence (15 min from 04:30 to 10:00, hourly otherwise); the
    // forecast refreshes hourly. Fetches are skipped while a call is
    // active; failures keep the last values, but only for up to
    // BOARD_STALE_MS (3h) — past that the element is hidden rather
    // than shown stale. With no region selected, only the region
    // candidate lists are maintained and the board itself stays empty.
    private fun ensureBoardLoop() {
        if (boardJob?.isActive == true) return
        boardJob = scope.launch {
            while (isActive) {
                val cycleMs = infoIntervalMs(LocalDateTime.now())
                try {
                    if (_state.value.boardEnabled && _state.value.callPhase == CallPhase.IDLE) {
                        refreshBoard()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Board refresh failed", e)
                }
                try {
                    refreshCalendar()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Calendar refresh failed", e)
                }
                delay(cycleMs)
            }
        }
    }

    /** JMA area master: memory -> disk cache -> network (and re-cache). */
    private fun loadAreaMaster(): AreaMaster? {
        areaMasterCache?.let { return it }
        val ctx = appContext ?: return null
        val file = File(ctx.filesDir, AREA_MASTER_FILE)
        if (file.isFile) {
            try {
                val parsed = parseAreaMaster(file.readText(Charsets.UTF_8))
                areaMasterCache = parsed
                return parsed
            } catch (e: Exception) {
                Log.w(TAG, "Board area master cache parse failed", e)
            }
        }
        val body = boardHttpGet(BoardUrls.JMA_AREA_MASTER, 20_000, BoardUrls.BOARD_UA)
            ?: return null
        return try {
            val parsed = parseAreaMaster(body)
            areaMasterCache = parsed
            try {
                file.writeText(body, Charsets.UTF_8)
            } catch (_: Exception) {
            }
            diagLog("Diag: Board area master loaded offices=" + parsed.offices.size)
            parsed
        } catch (e: Exception) {
            Log.w(TAG, "Board area master parse failed", e)
            null
        }
    }

    /** True while [region] is still the selected one (same pref/area/city). */
    private fun regionStillCurrent(region: BoardRegion): Boolean {
        val cur = _state.value.boardRegion ?: return false
        return cur.prefCode == region.prefCode &&
            cur.areaCode == region.areaCode &&
            cur.cityCode == region.cityCode
    }

    private fun updateRegionOptions(
        prefOptions: List<RegionOption>,
        areaOptions: List<RegionOption>,
        cityOptions: List<RegionOption>,
    ) {
        val st = _state.value
        if (st.boardPrefOptions == prefOptions &&
            st.boardAreaOptions == areaOptions &&
            st.boardCityOptions == cityOptions
        ) {
            return
        }
        _state.update {
            it.copy(
                boardPrefOptions = prefOptions,
                boardAreaOptions = areaOptions,
                boardCityOptions = cityOptions,
            )
        }
        val sig = "prefs=${prefOptions.size} areas=${areaOptions.size} cities=${cityOptions.size}"
        if (sig != lastRegionOptionsLog) {
            lastRegionOptionsLog = sig
            diagLog("Diag: Board region options $sig")
        }
    }

    /** Identity of a warning result for the publish hysteresis. */
    private fun warningSignature(w: ActiveWarnings): String =
        w.codes.joinToString(",") + "|" + w.level + "|" + w.special + "|" + (w.text ?: "")

    private fun refreshBoard() {
        val master = loadAreaMaster()
        val prefOptions = master?.offices ?: _state.value.boardPrefOptions
        val region = _state.value.boardRegion
        if (region == null) {
            updateRegionOptions(prefOptions, emptyList(), emptyList())
            if (_state.value.board != BoardSnapshot()) {
                _state.update { it.copy(board = BoardSnapshot()) }
            }
            return
        }
        var areaOptions = _state.value.boardAreaOptions
        var cityOptions = _state.value.boardCityOptions

        // Freshness: hide elements whose source has not been refreshed
        // successfully for over BOARD_STALE_MS instead of showing stale
        // data (e.g. during a JMA outage or after a feed format
        // change). A success later in this same pass brings them back.
        val stale = applyBoardStaleness(_state.value.board, System.currentTimeMillis())
        if (stale.hidWeekly || stale.hidPrecip || stale.hidWarnings) {
            _state.update { it.copy(board = stale.board) }
            if (stale.hidWarnings) {
                publishedWarnings = ActiveWarnings()
                pendingWarningSig = null
            }
            if (stale.hidWeekly) diagLog("Diag: Board stale: weekly forecast hidden")
            if (stale.hidPrecip) diagLog("Diag: Board stale: precip hidden")
            if (stale.hidWarnings) diagLog("Diag: Board stale: warnings hidden")
        }

        val nowMs = System.currentTimeMillis()
        if (nowMs - _state.value.board.forecastFetchedAtMs >= 55 * 60_000L) {
            val body = boardHttpGet(region.forecastUrl, 15_000, BoardUrls.BOARD_UA)
            if (body != null && regionStillCurrent(region)) {
                try {
                    // The feed's temperature point drives the heading;
                    // adopt it before parsing so temps resolve at once.
                    var effective = region
                    val point = parseTempPoint(body)
                    if (point != null &&
                        (point.code != region.tempPointCode || point.name != region.tempPointName)
                    ) {
                        effective = region.copy(
                            tempPointCode = point.code,
                            tempPointName = point.name,
                        )
                        _state.update { it.copy(boardRegion = effective) }
                        persistBoardRegion(effective)
                        diagLog("Diag: Board temp point -> " + point.code + "(" + point.name + ")")
                    }
                    val days = parseWeeklyForecast(body, LocalDate.now(), effective)
                    if (days.isNotEmpty() && regionStillCurrent(effective)) {
                        _state.update {
                            it.copy(
                                board = it.board.copy(
                                    weekly = days,
                                    forecastFetchedAtMs = System.currentTimeMillis(),
                                )
                            )
                        }
                        diagLog("Diag: Board forecast updated days=" + days.size)
                    }
                    if (master != null) {
                        val valid = master.officeAreas[region.prefCode]
                            .orEmpty().map { it.code }.toSet() + region.prefCode
                        val feedAreas = parseForecastAreas(body, region.prefCode, valid)
                        if (feedAreas.isNotEmpty()) areaOptions = feedAreas
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Board forecast parse failed", e)
                }
            }
        }
        val warnBody = boardHttpGet(region.warningUrl, 15_000, BoardUrls.BOARD_UA)
        if (warnBody != null && regionStillCurrent(region)) {
            try {
                val w = parseActiveWarnings(
                    warnBody, region.cityCode, region.areaCode, region.cityName,
                )
                // Hysteresis: a raw result that differs from the
                // published one is published only after the same raw
                // result is seen twice in a row, so a transient feed
                // reordering cannot flap the band. The fetch itself
                // succeeded either way, so the info timestamp (the
                // freshness clock for the band) always advances.
                val rawSig = warningSignature(w)
                val publish = when {
                    rawSig == warningSignature(publishedWarnings) -> {
                        pendingWarningSig = null
                        false
                    }
                    rawSig == pendingWarningSig -> {
                        publishedWarnings = w
                        pendingWarningSig = null
                        true
                    }
                    else -> {
                        pendingWarningSig = rawSig
                        false
                    }
                }
                _state.update {
                    var b = it.board.copy(
                        infoFetchedAtMs = System.currentTimeMillis(),
                    )
                    if (publish) {
                        b = b.copy(
                            warningText = w.text,
                            warningLevel = w.level,
                            specialWarning = w.special,
                        )
                    }
                    it.copy(board = b)
                }
                diagLog(
                    "Diag: Board warnings raw level=" + w.level + " codes=" + w.codes +
                        " published level=" + publishedWarnings.level +
                        " codes=" + publishedWarnings.codes +
                        when {
                            publish -> " (published)"
                            pendingWarningSig != null -> " (change pending)"
                            else -> ""
                        }
                )
            } catch (e: Exception) {
                Log.w(TAG, "Board warning parse failed", e)
            }
            if (master != null) {
                val feedCodes = parseWarningCityCodes(warnBody).toSet()
                val masterCities = master.areaCities[region.areaCode].orEmpty()
                val filtered = masterCities.filter { it.code in feedCodes }
                cityOptions = filtered.ifEmpty { masterCities }
            }
        }
        // Resolve the municipality coordinates (for the precipitation
        // sentence) whenever they are missing or belong to another city.
        var effectiveRegion = _state.value.boardRegion
        if (effectiveRegion != null && regionStillCurrent(region) &&
            (effectiveRegion.lat == 0.0 && effectiveRegion.lon == 0.0 ||
                prefs()?.getString(KEY_BOARD_GEO_CITY, null) != effectiveRegion.cityCode) &&
            effectiveRegion.cityName.isNotEmpty()
        ) {
            val geoBody = boardHttpGet(
                BoardUrls.geocodeUrl(effectiveRegion.cityName), 15_000, BoardUrls.BOARD_UA,
            )
            val coords = geoBody?.let {
                try {
                    parseGeocode(it, effectiveRegion.prefName)
                } catch (e: Exception) {
                    Log.w(TAG, "Board geocode parse failed", e)
                    null
                }
            }
            if (coords != null && regionStillCurrent(region)) {
                val updated = effectiveRegion.copy(lat = coords.first, lon = coords.second)
                _state.update { it.copy(boardRegion = updated) }
                persistBoardRegion(updated)
                prefs()?.edit()?.putString(KEY_BOARD_GEO_CITY, updated.cityCode)?.apply()
                diagLog(
                    "Diag: Board geocode " + updated.cityName +
                        " -> " + coords.first + "," + coords.second
                )
                effectiveRegion = updated
            }
        }
        val meteoRegion = effectiveRegion
        if (meteoRegion != null && regionStillCurrent(region) &&
            !(meteoRegion.lat == 0.0 && meteoRegion.lon == 0.0)
        ) {
            val meteoBody = boardHttpGet(
                BoardUrls.openMeteoUrl(meteoRegion.lat, meteoRegion.lon),
                15_000, BoardUrls.BOARD_UA,
            )
            if (meteoBody != null && regionStillCurrent(region)) {
                try {
                    val tempC = try {
                        parseCurrentTemp(meteoBody)
                    } catch (_: Exception) {
                        null
                    }
                    if (tempC != null && tempC != _state.value.board.currentTempC) {
                        _state.update {
                            it.copy(board = it.board.copy(currentTempC = tempC))
                        }
                    }
                    val text = buildPrecipText(meteoBody, LocalDateTime.now())
                    if (text != null) {
                        // The fetch succeeded: advance the freshness
                        // clock even when the sentence is unchanged.
                        val changed = text != _state.value.board.precipText
                        _state.update {
                            it.copy(
                                board = it.board.copy(
                                    precipText = text,
                                    precipFetchedAtMs = System.currentTimeMillis(),
                                )
                            )
                        }
                        if (changed) diagLog("Diag: Board precip: " + text)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Board precip parse failed", e)
                }
            }
        }
        updateRegionOptions(prefOptions, areaOptions, cityOptions)
    }

    // Muse の残り利用枠。接続できたらすぐ 1 回読み、接続中は 1 分ごとに読み直す
    // （VM 側の書き出しは 15 分ごと）。切断中は何もしない。
    private fun ensureUsageLoop() {
        if (usageLoopJob?.isActive == true) return
        usageLoopJob = scope.launch {
            state.map { it.isPaired && it.linkConnected }.distinctUntilChanged().collectLatest { connected ->
                if (!connected) return@collectLatest
                var lastDetail = ""
                while (isActive) {
                    val link = activeControlLink.get()
                    if (link != null && link.session.isReadyAndOpen) {
                        val result = jp.nuits.echomuse.protocol.MuseUsageReader.fetch(link.session)
                        val usage = result.usage
                        if (usage != null && store?.pairingMatchesOwner(link.ownerKey) == true) {
                            _state.update {
                                if (it.usage == usage && it.usageOwnerKey == link.ownerKey) it
                                else it.copy(usage = usage, usageOwnerKey = link.ownerKey)
                            }
                        }
                        val detail = usage?.let { "remaining=${it.remainingPercent}% updatedAt=${it.updatedAt}" }
                            ?: result.detail
                        if (detail != lastDetail) {
                            lastDetail = detail
                            diagLog("Diag: Usage $detail")
                        }
                    }
                    delay(USAGE_REFRESH_INTERVAL_MS)
                }
            }
        }
    }

    private fun ensureAvatarSyncLoop() {
        if (avatarSyncLoopJob?.isActive == true) return
        avatarSyncLoopJob = scope.launch {
            // Interrupt the standby delay on call entry, not on every mic level or phase change.
            state.map { it.callPhase != CallPhase.IDLE }.distinctUntilChanged().collectLatest { inCall ->
                val interval = if (inCall) CALL_AVATAR_SYNC_INTERVAL_MS else AVATAR_SYNC_INTERVAL_MS
                while (isActive) {
                    delay(interval)
                    val current = state.value
                    if (current.isPaired && current.linkConnected) triggerAvatarSync()
                }
            }
        }
    }

    @Synchronized
    private fun triggerAvatarSync(delayMs: Long = 0L) {
        val st = store ?: return
        if (appContext == null) return
        if (avatarSyncJob?.isActive == true) return
        avatarSyncJob = scope.launch {
            if (delayMs > 0L) delay(delayMs)
            val pairing = st.loadPairing() ?: return@launch
            val link = activeControlLink.get() ?: return@launch
            val ownerKey = pairing.ownerKey()
            val session = link.session
            if (link.ownerKey != ownerKey || !session.isReadyAndOpen) return@launch
            avatarSyncOwnerKey = ownerKey
            val synced = AvatarSync.sync(session, st.dir, ownerKey) { updated ->
                if (st.pairingMatchesOwner(ownerKey)) {
                    _state.update { s ->
                        if (s.pairedOwnerKey == ownerKey || s.pairedOwnerKey.isEmpty()) s.copy(avatarAssets = updated) else s
                    }
                }
            }
            if (st.pairingMatchesOwner(ownerKey) && _state.value.avatarAssets != synced) {
                _state.update { s ->
                    if (s.pairedOwnerKey == ownerKey || s.pairedOwnerKey.isEmpty()) s.copy(avatarAssets = synced) else s
                }
            }
        }
    }

    private fun restartLinkLoop(forOwnerKey: String = store?.loadPairing()?.ownerKey() ?: "", clearVmCache: Boolean = false) {
        clearPrewarmedVoiceLink(clearVmCache = clearVmCache)
        val oldStop = linkStopDeferred
        linkStopDeferred = null
        oldStop?.complete(Unit)
        linkLoopJob?.cancel()
        linkLoopJob = null
        activeControlLink.set(null)
        _state.update { s ->
            if (s.isPaired && s.linkConnected) {
                s.copy(
                    linkConnected = false,
                    linkStatusText = "${s.museName} 再接続中...",
                )
            } else {
                s
            }
        }
        activeLinkOwnerKey = forOwnerKey
        ensureLinkLoop()
    }

    private fun cacheVmTarget(
        ownerKey: String,
        vmId: String,
        vmAuthToken: String,
        noiseHost: String,
        apiRoot: String,
    ) {
        cachedVmTarget = CachedVmTarget(
            ownerKey = ownerKey,
            vmId = vmId,
            vmAuthToken = vmAuthToken,
            noiseHost = noiseHost,
            apiRoot = apiRoot,
            cachedAtElapsedMs = SystemClock.elapsedRealtime(),
        )
    }

    private fun clearPrewarmedVoiceLink(clearVmCache: Boolean) {
        synchronized(prewarmLock) {
            prewarmLauncherJob?.cancel()
            prewarmLauncherJob = null
            prewarmedVoiceLink?.let { link ->
                link.stopSignal.complete(Unit)
                link.job.cancel()
            }
            prewarmedVoiceLink = null
            if (clearVmCache) {
                cachedVmTarget = null
            }
        }
    }

    private fun takePrewarmedVoiceLink(ownerKey: String): PrewarmedVoiceLink? {
        synchronized(prewarmLock) {
            prewarmLauncherJob?.cancel()
            prewarmLauncherJob = null
            val existing = prewarmedVoiceLink ?: return null
            prewarmedVoiceLink = null
            val ageMs = SystemClock.elapsedRealtime() - existing.createdAtElapsedMs
            if (existing.target.ownerKey == ownerKey &&
                ageMs < PREWARM_MAX_AGE_MS &&
                existing.session.isReadyAndOpen
            ) {
                return existing
            }
            existing.stopSignal.complete(Unit)
            existing.job.cancel()
            return null
        }
    }

    private fun ensurePrewarmedVoiceLink(delayMs: Long = 0L) {
        val st = store ?: return
        val pairing = st.loadPairing() ?: return
        val target = cachedVmTarget ?: return
        if (isCallActive || !isNetworkOnline()) return
        if (target.ownerKey != pairing.ownerKey()) return

        synchronized(prewarmLock) {
            val existing = prewarmedVoiceLink
            if (existing != null &&
                existing.target.ownerKey == target.ownerKey &&
                existing.target.vmId == target.vmId &&
                existing.job.isActive &&
                (SystemClock.elapsedRealtime() - existing.createdAtElapsedMs) < PREWARM_MAX_AGE_MS
            ) {
                return
            }
            prewarmLauncherJob?.cancel()
            prewarmLauncherJob = scope.launch {
                if (delayMs > 0L) delay(delayMs)
                if (isCallActive || !isNetworkOnline()) return@launch
                val curTarget = cachedVmTarget ?: return@launch
                val curPairing = st.loadPairing() ?: return@launch
                val ownerKey = curPairing.ownerKey()
                if (curTarget.ownerKey != ownerKey) return@launch

                val stopDef = CompletableDeferred<Unit>()
                val candidate = LinkSession(
                    noiseHost = curTarget.noiseHost,
                    vmId = curTarget.vmId,
                    vmAuthToken = curTarget.vmAuthToken,
                    device = buildDeviceDescription(curPairing.nodeId),
                    registerDevice = false,
                    appId = "hatch-web",
                    ownerGuard = { st.pairingMatchesOwner(ownerKey) },
                )
                val startedAt = SystemClock.elapsedRealtime()
                lateinit var holder: PrewarmedVoiceLink
                val runJob = scope.launch(start = CoroutineStart.LAZY) {
                    val outcome = candidate.run(stopDef)
                    var shouldRewarm = false
                    synchronized(prewarmLock) {
                        if (prewarmedVoiceLink === holder) {
                            prewarmedVoiceLink = null
                            shouldRewarm = outcome == LinkOutcome.CLOSED &&
                                _state.value.linkConnected &&
                                !isCallActive &&
                                (SystemClock.elapsedRealtime() - startedAt) >= 15_000L
                        }
                    }
                    if (shouldRewarm) {
                        ensurePrewarmedVoiceLink(delayMs = 5_000L)
                    }
                }
                holder = PrewarmedVoiceLink(
                    target = curTarget,
                    session = candidate,
                    stopSignal = stopDef,
                    job = runJob,
                    createdAtElapsedMs = startedAt,
                )
                synchronized(prewarmLock) {
                    prewarmedVoiceLink?.let { prev ->
                        prev.stopSignal.complete(Unit)
                        prev.job.cancel()
                    }
                    prewarmedVoiceLink = holder
                }
                runJob.start()
                try {
                    candidate.waitTransportReady(20_000L)
                    Log.i(TAG, "Voice Noise session prewarmed in ${SystemClock.elapsedRealtime() - startedAt}ms (vm=${curTarget.vmId})")
                } catch (e: CancellationException) {
                    synchronized(prewarmLock) {
                        if (prewarmedVoiceLink === holder) {
                            prewarmedVoiceLink = null
                        }
                    }
                    stopDef.complete(Unit)
                    runJob.cancel()
                    throw e
                } catch (_: Exception) {
                    synchronized(prewarmLock) {
                        if (prewarmedVoiceLink === holder) {
                            prewarmedVoiceLink = null
                        }
                    }
                    stopDef.complete(Unit)
                    runJob.cancel()
                }
            }
        }
    }

    internal fun handleControlRegistered(
        ownerKey: String,
        pairingUsername: String,
        vmId: String,
        vmAuthToken: String,
        noiseHost: String,
        apiRoot: String,
        session: LinkSession,
        resolvedMuseName: String?,
    ) {
        val st = store
        if (ownerKey.isEmpty() || !session.isReadyAndOpen) return
        if (st != null && !st.pairingMatchesOwner(ownerKey)) return
        val link = activeControlLink.updateAndGet { cur ->
            when {
                cur == null -> OwnedControlSession(ownerKey, session)
                cur.ownerKey == ownerKey && cur.session === session -> cur
                cur.ownerKey == ownerKey && cur.session.isReadyAndOpen && cur.session.sessionSeq > session.sessionSeq -> cur
                else -> OwnedControlSession(ownerKey, session)
            }
        }
        if (link == null || link.session !== session || !session.isReadyAndOpen) {
            if (link?.session === session && !session.isReadyAndOpen) {
                activeControlLink.compareAndSet(link, null)
            }
            return
        }
        if (st != null && !st.pairingMatchesOwner(ownerKey)) {
            activeControlLink.compareAndSet(link, null)
            return
        }
        cacheVmTarget(ownerKey, vmId, vmAuthToken, noiseHost, apiRoot)
        val diskAvatar = if (st != null) {
            val (liveOwner, loaded) = AvatarSync.reconcileAndLoadCache(st.dir) {
                st.loadPairing()?.ownerKey() ?: ""
            }
            if (liveOwner == ownerKey) loaded else return
        } else {
            AvatarAssets()
        }
        val name = resolvedMuseName?.takeIf { it.isNotBlank() } ?: "Muse"
        _state.update { prev ->
            if (activeControlLink.get() !== link || !session.isReadyAndOpen || (st != null && !st.pairingMatchesOwner(ownerKey))) {
                prev
            } else {
                val sameOwner = prev.pairedOwnerKey == ownerKey
                prev.copy(
                    isPaired = true,
                    pairedOwnerKey = ownerKey,
                    pairedUsername = pairingUsername,
                    museName = name,
                    linkConnected = true,
                    linkStatusText = "$name 接続済み",
                    avatarAssets = if (!sameOwner) {
                        diskAvatar
                    } else if (prev.avatarAssets.ownerKey == ownerKey && prev.avatarAssets.hasAnyMedia) {
                        prev.avatarAssets
                    } else {
                        diskAvatar
                    },
                    pinnedNotice = if (sameOwner) prev.pinnedNotice else "",
                    transcriptText = if (sameOwner) prev.transcriptText else "",
                    errorSeverity = ErrorSeverity.NONE,
                    errorMessage = "",
                )
            }
        }
        val hasPendingEndCalls = synchronized(pendingEndCallsLock) {
            pendingEndCalls.any { it.ownerKey == ownerKey }
        }
        if (hasPendingEndCalls) {
            scope.launch {
                flushPendingEndCalls(ownerKey)
            }
        }
        if (!isCallActive) ensurePrewarmedVoiceLink()
        triggerAvatarSync()
    }

    private fun ensureLinkLoop() {
        if (appContext == null) return
        if (linkLoopJob?.isActive == true) return
        linkLoopJob = scope.launch {
            var backoffMs = 2000L
            val authGate = AuthRejectionGate()
            while (isActive) {
                val st = store
                val pairing = st?.loadPairing()
                if (st == null || pairing == null) {
                    activeLinkOwnerKey = ""
                    _state.update { it.copy(linkConnected = false, linkStatusText = "未ペアリング") }
                    delay(3000L)
                    continue
                }
                val ownerKey = pairing.ownerKey()
                activeLinkOwnerKey = ownerKey
                if (!isNetworkOnline()) {
                    if (st.pairingMatchesOwner(ownerKey)) {
                        _state.update {
                            it.copy(
                                linkConnected = false,
                                linkStatusText = "Wi-Fi未接続",
                                errorSeverity = ErrorSeverity.NETWORK_WARNING,
                                errorMessage = "Wi-Fiが切断されています",
                            )
                        }
                    }
                    delay(4000L)
                    continue
                }

                val apiRoot = ServerHosts.apiRoot(pairing.apiUrlV2)
                val (vms, status) = MuseApi.fetchVmsWithStatus(pairing.accessToken, apiRoot)
                diagLog("Diag: Link fetchVms status=$status vms=${vms.size}")
                if (!isActive || !st.pairingMatchesOwner(ownerKey)) continue
                if (authGate.onFetchStatus(ownerKey, status)) {
                    val rotResult = rotateDeviceTokenWithStatus(pairing)
                    val waitMs = authGate.delayAfterRefreshMs(ownerKey, rotResult.first, rotResult.second)
                    diagLog("Diag: Link auth refresh rotated=${rotResult.first} status=${rotResult.second} waitMs=$waitMs")
                    if (isActive && waitMs > 0L && st.pairingMatchesOwner(ownerKey)) {
                        _state.update {
                            it.copy(
                                linkConnected = false,
                                linkStatusText = "認証更新待機中",
                                errorSeverity = ErrorSeverity.NETWORK_WARNING,
                                errorMessage = if (rotResult.first) {
                                    "サーバーでトークンが拒否されました。しばらくして再試行します。"
                                } else {
                                    "トークン更新に一時失敗しました。再試行します。"
                                },
                            )
                        }
                        delay(waitMs)
                    }
                    continue
                }
                val chosen = MuseApi.selectVm(vms, pairing.preferredVmId)
                val vmId = chosen?.let { MuseApi.vmSessionId(it) } ?: ""
                if (chosen == null || vmId.isEmpty()) {
                    diagLog("Diag: Link no usable VM (vms=${vms.size}) backoffMs=$backoffMs")
                    if (st.pairingMatchesOwner(ownerKey)) {
                        _state.update { it.copy(linkConnected = false, linkStatusText = "VM取得待機中") }
                    }
                    delay(backoffMs)
                    backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
                    continue
                }

                val stopDef = CompletableDeferred<Unit>()
                linkStopDeferred = stopDef
                val noiseHost = ServerHosts.noiseHost(pairing.noiseHost)
                val sessionStartMs = SystemClock.elapsedRealtime()
                lateinit var session: LinkSession
                session = LinkSession(
                    noiseHost = noiseHost,
                    vmId = vmId,
                    vmAuthToken = chosen.vmAuthToken,
                    device = buildDeviceDescription(pairing.nodeId),
                    registerDevice = true,
                    ownerGuard = { st.pairingMatchesOwner(ownerKey) },
                    onDiag = { diagLog("Diag: Link $it") },
                    onRegistered = { resolvedMuseName ->
                        handleControlRegistered(
                            ownerKey = ownerKey,
                            pairingUsername = pairing.username,
                            vmId = vmId,
                            vmAuthToken = chosen.vmAuthToken,
                            noiseHost = noiseHost,
                            apiRoot = apiRoot,
                            session = session,
                            resolvedMuseName = resolvedMuseName,
                        )
                    },
                    onCommand = { cmdName, params ->
                        if (!st.pairingMatchesOwner(ownerKey)) {
                            JSONObject().put("ok", false).put("error", "unpaired")
                        } else {
                            executeDeviceCommand(cmdName, params, ownerKey)
                        }
                    },
                )

                val outcome = runControlSession(ownerKey, session, stopDef)
                diagLog(
                    "Diag: Link session end outcome=$outcome " +
                        "livedMs=${SystemClock.elapsedRealtime() - sessionStartMs} detail=${session.endDetail}",
                )
                if (!isActive) break
                if (!st.pairingMatchesOwner(ownerKey)) continue

                when (outcome) {
                    LinkOutcome.UNPAIRED -> {
                        if (st.unpairIfOwner(ownerKey)) {
                            handleAuthUnpaired("remote_unpair", "Muse側からペアリングが解除されました")
                        }
                    }
                    LinkOutcome.UNREACHABLE -> {
                        wakeGate.request(ownerKey, vmId) {
                            val current = st.loadPairing()?.takeIf { it.ownerKey() == ownerKey } ?: return@request null
                            MuseApi.wakeVm(current.accessToken, vmId, ServerHosts.apiRoot(current.apiUrlV2)).also {
                                diagLog("Diag: Link wakeVm status=${it.status} retryAfterS=${it.retryAfterSeconds} body=${it.errorBody}")
                            }
                        }
                        delay(5000L)
                    }
                    LinkOutcome.STOPPED -> delay(500L)
                    else -> {
                        val livedMs = SystemClock.elapsedRealtime() - sessionStartMs
                        backoffMs = if (livedMs >= 30_000L) 1500L else (backoffMs * 2).coerceAtMost(60_000L)
                        delay(backoffMs)
                    }
                }
            }
        }
    }

    private fun ensureTokenRotationLoop() {
        if (tokenRotateJob?.isActive == true) return
        tokenRotateJob = scope.launch {
            while (isActive) {
                delay(60_000L)
                val pairing = store?.loadPairing() ?: continue
                val ageSec = (System.currentTimeMillis() / 1000L) - pairing.accessTokenSavedAt
                if (ageSec >= 3 * 3600L && isNetworkOnline()) {
                    rotateDeviceTokenWithStatus(pairing)
                }
            }
        }
    }

    private val wakeGate = WakeGate(SystemClock::elapsedRealtime)
    private val rotationGate = RotationGate(SystemClock::elapsedRealtime)

    internal suspend fun runControlSession(
        ownerKey: String,
        session: LinkSession,
        stopDef: CompletableDeferred<Unit>,
    ): LinkOutcome {
        val st = store
        val outcome = try {
            session.run(stopDef)
        } finally {
            activeControlLink.updateAndGet { cur ->
                if (cur != null && (cur.session === session || !cur.session.isReadyAndOpen)) null else cur
            }
        }
        if (!currentCoroutineContext().isActive) return outcome
        if (st != null && !st.pairingMatchesOwner(ownerKey)) return outcome
        _state.update { s ->
            if (hasLiveControlSession(ownerKey)) s
            else s.copy(
                linkConnected = false,
                linkStatusText = if (s.isPaired) "${s.museName} 再接続中..." else "未ペアリング",
            )
        }
        return outcome
    }

    internal fun handleAuthUnpaired(hangupReason: String, message: String) {
        val st = store
        val stillPaired = st?.loadPairing() != null
        if (!stillPaired) {
            stopBlePairing()
            linkStopDeferred?.complete(Unit)
            activeControlLink.set(null)
            if (st != null) {
                synchronized(pendingEndCallsLock) { prunePendingEndCallsLocked() }
                AvatarSync.reconcileAndLoadCache(st.dir) { st.loadPairing()?.ownerKey() ?: "" }
            } else {
                clearPendingEndCalls()
                appContext?.let { AvatarSync.clearCache(File(it.filesDir, "musegadget")) }
            }
            clearPrewarmedVoiceLink(clearVmCache = true)
            avatarSyncJob?.cancel()
            avatarSyncJob = null
            avatarSyncOwnerKey = ""
            hangupCall(hangupReason)
        }
        refreshStateFromDisk()
        _state.update { s ->
            if (s.isPaired || st?.loadPairing() != null) s else s.copy(
                pairedOwnerKey = "",
                pairedUsername = "",
                linkConnected = false,
                linkStatusText = "未ペアリング",
                avatarAssets = AvatarAssets(),
                museName = "Muse",
                pinnedNotice = "",
                transcriptText = "",
                setupOverrideStep = if (s.hasSdkToken) 2 else 1,
                errorSeverity = ErrorSeverity.AUTH_REQUIRED,
                pairingStatusText = message,
                errorMessage = message,
            )
        }
    }

    private suspend fun rotateDeviceTokenWithStatus(pairing: SavedPairing): Pair<Boolean, Int?> =
        rotationGate.run(pairing.refreshToken) {
            val st = store ?: return@run false to null
            val result = st.rotate(pairing) {
                MuseApi.refreshDeviceToken(
                    refreshToken = pairing.refreshToken,
                    deviceId = pairing.nodeId,
                    apiRoot = ServerHosts.apiRoot(pairing.apiUrlV2),
                    sdkToken = try { st.loadSdkToken() } catch (_: Exception) { null },
                )
            }
            if (result.first || result.second == 401) clearPrewarmedVoiceLink(clearVmCache = true)
            if (result.second == 401 && st.loadPairing() == null) {
                handleAuthUnpaired("refresh_rejected", "デバイストークンが拒否されました。再ペアリングしてください。")
            }
            result
        }

    private fun buildDeviceDescription(nodeId: String): DeviceDescription {
        val healthCmd = JSONObject()
            .put("description", "Report uptime, free memory, Wi-Fi state, and Hey Muse wake-word status on Echo Show 5.")
            .put("required", JSONObject())
            .put("optional", JSONObject())
        val cardCmd = JSONObject()
            .put("description", "Show or clear a short text note on the Echo Show 5 ambient standby display.")
            .put("required", JSONObject().put("text", JSONObject().put("type", "string").put("description", "Note text to pin on screen, or empty string to clear.")))
            .put("optional", JSONObject())
        return DeviceDescription(
            nodeId = nodeId,
            displayName = "Echo Show 5",
            version = MuseApi.APP_VERSION,
            modelId = "echo-show-5-cronos",
            modelName = "Amazon Echo Show 5 2nd Gen",
            guide = DEVICE_GUIDE_MD,
            commands = mapOf(
                "device.health" to healthCmd,
                "display.card" to cardCmd,
            ),
        )
    }

    internal fun executeDeviceCommand(
        name: String,
        params: JSONObject,
        ownerKey: String? = null,
        onBeforeStateUpdateForTest: (() -> Unit)? = null,
    ): JSONObject {
        return when (name) {
            "device.health" -> {
                val rt = Runtime.getRuntime()
                val s = _state.value
                val payload = JSONObject()
                    .put("uptime_seconds", SystemClock.elapsedRealtime() / 1000L)
                    .put("jvm_used_mb", (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024))
                    .put("wake_word_enabled", s.wakeWordEnabled)
                    .put("wake_listening_active", s.wakeListeningActive)
                    .put("hardware_mic_muted", s.hardwareMicMuted)
                JSONObject().put("ok", true).put("payload", payload)
            }
            "display.card" -> {
                val st = store
                if (ownerKey != null && st != null && !st.pairingMatchesOwner(ownerKey)) {
                    return JSONObject().put("ok", false).put("error", "unpaired")
                }
                val text = sanitizeDisplayText(params.optString("text", "")).trim().take(200)
                onBeforeStateUpdateForTest?.invoke()
                var accepted = true
                _state.update { prev ->
                    val ownerValid = ownerKey == null ||
                        ((st == null || st.pairingMatchesOwner(ownerKey)) &&
                            (prev.pairedOwnerKey == ownerKey || (st == null && prev.pairedOwnerKey.isEmpty())))
                    if (!ownerValid) {
                        accepted = false
                        prev
                    } else {
                        prev.copy(pinnedNotice = text)
                    }
                }
                if (!accepted) {
                    JSONObject().put("ok", false).put("error", "unpaired")
                } else {
                    JSONObject().put("ok", true).put("payload", JSONObject().put("pinned", text))
                }
            }
            else -> JSONObject().put("ok", false).put("error", "unknown command: $name")
        }
    }

    private fun restartAudioLoop() {
        diagLog("Diag: AudioLoop restart requested")
        val prev = audioLoopJob
        audioLoopJob = null
        ensureAudioLoop(waitForPrevious = prev)
    }

    private fun ensureAudioLoop(waitForPrevious: Job? = null) {
        if (audioLoopJob?.isActive == true) return
        audioLoopJob = scope.launch {
            if (waitForPrevious != null) {
                try {
                    waitForPrevious.cancelAndJoin()
                } catch (_: Exception) {
                }
            }
            while (isActive) {
                if (!_state.value.hasMicPermission) {
                    _state.update { it.copy(wakeListeningActive = false) }
                    delay(2000L)
                    continue
                }
                var record: AudioRecord? = null
                var detector: WakeWordDetector? = null
                try {
                    val sensitivity = _state.value.wakeSensitivity
                    detector = WakeWordDetector(sensitivity)
                    record = AndroidMic24kCapture().openRecord()
                    record.startRecording()
                    diagLog("Diag: AudioLoop start sensitivity=" + sensitivity)

                    val frameShorts = ShortArray(RealtimeVoiceCall.FRAME_SAMPLES) // 960 samples @ 24 kHz = 40 ms
                    var zeroFrames = 0
                    var consecutiveReadErrors = 0
                    // WakeDiag: diagnostic-only accumulators (no effect on detection behavior).
                    var lastDiagLogMs = 0L
                    var diagMaxRms = 0.0

                    while (isActive && _state.value.hasMicPermission) {
                        var readTotal = 0
                        var readErr = 0
                        while (readTotal < frameShorts.size && isActive) {
                            val n = record.read(frameShorts, readTotal, frameShorts.size - readTotal)
                            if (n < 0) {
                                readErr = n
                                break
                            }
                            if (n == 0) {
                                delay(10L)
                                break
                            }
                            readTotal += n
                        }
                        if (readErr < 0) {
                            consecutiveReadErrors += 1
                            if (consecutiveReadErrors >= 5 || readErr == AudioRecord.ERROR_DEAD_OBJECT) {
                                throw IllegalStateException("AudioRecord read failed ($readErr)")
                            }
                            delay(20L)
                            continue
                        }
                        consecutiveReadErrors = 0
                        if (readTotal <= 0) continue

                        val nowElapsed = SystemClock.elapsedRealtime()
                        if (AndroidMic24kCapture.isPureDigitalSilence(frameShorts, readTotal)) {
                            zeroFrames = (zeroFrames + 1).coerceAtMost(1000)
                        } else {
                            zeroFrames = 0
                        }
                        val hwMuted = zeroFrames >= 15 // >= 0.6s pure zero samples from privacy FPGA gate

                        // WakeDiag: track the loudest frame RMS inside the current log window.
                        try {
                            var sumSq = 0.0
                            for (i in 0 until readTotal) {
                                val v = frameShorts[i].toDouble()
                                sumSq += v * v
                            }
                            val rms = kotlin.math.sqrt(sumSq / readTotal)
                            if (rms > diagMaxRms) diagMaxRms = rms
                        } catch (_: Exception) {
                        }

                        val callActive = isCallActive
                        if (callActive) {
                            val rawBytes = AndroidMic24kCapture.shortsToLittleEndianBytes(frameShorts, readTotal)
                            // Software mute: replace the uplink PCM with silence.
                            val pcmBytes = if (_state.value.softwareMicMuted) ByteArray(rawBytes.size) else rawBytes
                            preRollBuffer.pushFrame(pcmBytes, nowElapsed)
                        }

                        if (detectorResetRequested.compareAndSet(true, false)) {
                            detector.reset()
                            diagLog("Diag: Detector reset (requested)")
                        }

                        val inCooldown = nowElapsed < _state.value.postHangupGuardUntilElapsedMs
                        val curState = _state.value
                        // Phone mode only: detection pauses while the
                        // activity is not in the foreground (the user
                        // is operating the phone, or it is being
                        // driven over adb with the app backgrounded).
                        val fgGateOk = !curState.phoneMode || curState.appForeground
                        val shouldDetect = !callActive &&
                            !inCooldown &&
                            curState.wakeWordEnabled &&
                            !curState.wakeAdminSuspended &&
                            fgGateOk &&
                            !curState.softwareMicMuted &&
                            curState.isPaired &&
                            curState.effectiveStage == ScreenStage.STANDBY &&
                            !hwMuted

                        var woke = false
                        if (shouldDetect) {
                            woke = detector.feed24k(frameShorts, readTotal)
                        }

                        val cur = _state.value
                        if (cur.hardwareMicMuted != hwMuted) {
                            diagLog("Diag: hwMuted -> " + hwMuted + " zeroFrames=" + zeroFrames)
                        }
                        if (woke || cur.wakeListeningActive != shouldDetect || cur.hardwareMicMuted != hwMuted) {
                            val score = if (woke) detector.takePeakScore() else 0f
                            _state.update { s ->
                                s.copy(
                                    wakeListeningActive = shouldDetect,
                                    hardwareMicMuted = hwMuted,
                                    lastWakeScore = if (score > 0f) score else s.lastWakeScore,
                                )
                            }
                        }

                        // WakeDiag: once every ~2 s, log why detection is (not) running.
                        // Gated by the persisted setting; read fresh each time so the
                        // settings toggle takes effect without restarting this loop.
                        try {
                            if (curState.wakeDiagLogEnabled && nowElapsed - lastDiagLogMs >= 2000L) {
                                lastDiagLogMs = nowElapsed
                                Log.i(
                                    TAG,
                                    "Diag: WakeDiag: shouldDetect=" + shouldDetect +
                                        " callActive=" + callActive +
                                        " inCooldown=" + inCooldown +
                                        " wakeWordEnabled=" + curState.wakeWordEnabled +
                                        " adminSuspended=" + curState.wakeAdminSuspended +
                                        " fgGateOk=" + fgGateOk +
                                        " softwareMicMuted=" + curState.softwareMicMuted +
                                        " isPaired=" + curState.isPaired +
                                        " stage=" + curState.effectiveStage +
                                        " hwMuted=" + hwMuted +
                                        " zeroFrames=" + zeroFrames +
                                        " maxRms=" + diagMaxRms.toInt() +
                                        " peakScore=" + (detector?.takePeakScore() ?: 0f),
                                )
                                diagMaxRms = 0.0
                            }
                        } catch (_: Exception) {
                        }

                        if (woke && !isCallActive) {
                            detector.reset()
                            diagLog("Diag: Detector reset (wake detected)")
                            startVoiceCall()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Audio capture loop restarting after error: ${e.message}")
                    _state.update { it.copy(wakeListeningActive = false) }
                    delay(1500L)
                } finally {
                    try {
                        record?.stop()
                    } catch (_: Exception) {
                    }
                    try {
                        record?.release()
                    } catch (_: Exception) {
                    }
                    try {
                        detector?.close()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun isNetworkOnline(): Boolean {
        val ctx = appContext ?: return false
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}

class EchoMuseService : Service() {
    companion object {
        const val CHANNEL_ID = "echomuse_resident"
        const val NOTIFICATION_ID = 1001

        fun start(context: Context) {
            val intent = Intent(context, EchoMuseService::class.java)
            context.startForegroundService(intent)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification())
        EchoMuseRuntime.initialize(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        EchoMuseRuntime.initialize(this)
        EchoMuseRuntime.refreshPermissions()
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = NotificationChannel(
            CHANNEL_ID,
            "Echo Muse 常駐サービス",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Hey Muse ウェイクワード待受と Muse 接続を維持します"
            setShowBadge(false)
        }
        nm.createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val pi = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Echo Muse")
            .setContentText("Muse スマートディスプレイ待受中")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }
}

class AdminCommandReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_SET_TOKEN = "jp.nuits.echomuse.ACTION_SET_TOKEN"
        const val ACTION_START_PAIRING = "jp.nuits.echomuse.ACTION_START_PAIRING"
        const val ACTION_STOP_PAIRING = "jp.nuits.echomuse.ACTION_STOP_PAIRING"
        const val ACTION_START_CALL = "jp.nuits.echomuse.ACTION_START_CALL"
        const val ACTION_HANGUP = "jp.nuits.echomuse.ACTION_HANGUP"
        const val ACTION_TOGGLE_WAKEWORD = "jp.nuits.echomuse.ACTION_TOGGLE_WAKEWORD"
        const val ACTION_PAUSE_WAKE = "jp.nuits.echomuse.ACTION_PAUSE_WAKE"
        const val ACTION_RESUME_WAKE = "jp.nuits.echomuse.ACTION_RESUME_WAKE"
        const val ACTION_SET_CALENDAR_URLS = "jp.nuits.echomuse.ACTION_SET_CALENDAR_URLS"
        const val ACTION_CLEAR_CALENDAR_URLS = "jp.nuits.echomuse.ACTION_CLEAR_CALENDAR_URLS"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val act = intent?.action ?: return
        EchoMuseRuntime.initialize(context)
        when (act) {
            ACTION_SET_TOKEN -> {
                val tok = intent.getStringExtra("token") ?: ""
                val res = EchoMuseRuntime.setSdkToken(tok)
                resultCode = if (res.isSuccess) 0 else 1
                resultData = if (res.isSuccess) {
                    "OK: ${EchoMuseRuntime.state.value.sdkTokenFingerprint}"
                } else {
                    "ERROR: ${res.exceptionOrNull()?.message}"
                }
            }
            ACTION_START_PAIRING -> {
                EchoMuseRuntime.openSetupStep(2)
                EchoMuseRuntime.startBlePairing()
                resultCode = 0
                resultData = "OK: BLE advertising as ${EchoMuseRuntime.state.value.bleName}"
            }
            ACTION_STOP_PAIRING -> {
                EchoMuseRuntime.stopBlePairing()
                resultCode = 0
                resultData = "OK: stopped"
            }
            ACTION_START_CALL -> {
                EchoMuseRuntime.startVoiceCall()
                resultCode = 0
                resultData = "OK: starting call"
            }
            ACTION_HANGUP -> {
                EchoMuseRuntime.hangupCall()
                resultCode = 0
                resultData = "OK: hangup"
            }
            ACTION_TOGGLE_WAKEWORD -> {
                val next = !EchoMuseRuntime.state.value.wakeWordEnabled
                EchoMuseRuntime.setWakeWordEnabled(next)
                resultCode = 0
                resultData = "OK: wakeWordEnabled=$next"
            }
            ACTION_PAUSE_WAKE -> {
                EchoMuseRuntime.setWakeAdminSuspended(true)
                resultCode = 0
                resultData = "OK: wakeAdminSuspended=true"
            }
            ACTION_RESUME_WAKE -> {
                EchoMuseRuntime.setWakeAdminSuspended(false)
                resultCode = 0
                resultData = "OK: wakeAdminSuspended=false"
            }
            ACTION_SET_CALENDAR_URLS -> {
                // Sets the standby calendar card's ICS addresses
                // (extra "urls": one address per line), saved to the
                // same preferences entry as the settings dialog and
                // fetched immediately. The addresses are secrets —
                // anyone holding one can read that calendar — so,
                // exactly like the SDK token, the values are never
                // logged and never echoed back; only the count is.
                val raw = intent.getStringExtra("urls") ?: ""
                val accepted = EchoMuseRuntime.setCalendarIcsUrls(raw)
                val n = EchoMuseRuntime.calendarIcsUrls().size
                resultCode = if (accepted && n > 0) 0 else 1
                resultData = if (accepted && n > 0) {
                    "OK: $n calendar feed(s) set"
                } else {
                    "ERROR: ICS addresses rejected"
                }
            }
            ACTION_CLEAR_CALENDAR_URLS -> {
                // Back to unconfigured: the calendar card hides.
                EchoMuseRuntime.setCalendarIcsUrls("")
                resultCode = 0
                resultData = "OK: calendar feeds cleared"
            }
            "jp.nuits.echomuse.ACTION_PREVIEW_UI" -> {
                val mode = intent.getStringExtra("mode") ?: "reset"
                EchoMuseRuntime.applyUiPreview(mode)
                resultCode = 0
                resultData = "OK: preview=$mode"
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_BOOT_COMPLETED) {
            EchoMuseService.start(context)
            try {
                context.startActivity(
                    Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
            }
        }
    }
}
