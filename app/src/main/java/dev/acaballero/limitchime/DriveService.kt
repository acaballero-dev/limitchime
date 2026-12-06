package dev.acaballero.limitchime

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

data class DriveState(
    val active: Boolean = false,
    val speedKmh: Int? = null,
    val limitKmh: Int? = null,
    val overlayVisible: Boolean = false,
    val overlayEditing: Boolean = false,
    val message: String? = null,
    val limitStatus: String? = null,
    val personalCapKmh: Int? = null,
    val fixedCapKmh: Int? = null,
    val limitFromTomTom: Boolean = false,
    val alertThresholdKmh: Int? = null,
    val alertAudioStatus: String? = null,
)

class DriveService : Service() {
    companion object {
        const val PREFS = "limitchime_preferences"
        const val KEY_SOUND_URI = "alert_sound_uri"
        const val KEY_SOUND_ENABLED = "alert_sound_enabled"
        const val KEY_ALERT_MARGIN = "alert_margin_kmh"
        const val KEY_ALERT_MARGIN_PERCENT = "alert_margin_percent"
        const val KEY_ALERT_MARGIN_USES_PERCENT = "alert_margin_uses_percent"
        const val KEY_ALERT_REPEAT = "alert_repeat"
        const val KEY_ALERT_MODE = "alert_mode"
        const val KEY_ALERT_INTERVAL = "alert_interval_seconds"
        const val KEY_ALERT_INTERVAL_MS = "alert_interval_ms"
        const val KEY_ALERT_COUNT = "alert_play_count"
        const val KEY_SOUND_NAME = "alert_sound_name"

        internal fun loadPattern(prefs: SharedPreferences): AlertPattern {
            val mode = AlertMode.entries.firstOrNull { it.id == prefs.getString(KEY_ALERT_MODE, null) }
                ?: AlertPattern.legacy(prefs.getBoolean(KEY_ALERT_REPEAT, false)).mode
            return AlertPattern(mode,
                prefs.getInt(KEY_ALERT_INTERVAL_MS, prefs.getInt(KEY_ALERT_INTERVAL, ALERT_REPEAT_SECONDS).coerceIn(1, 120) * 1_000)
                    .coerceIn(AlertPattern.MIN_INTERVAL_MS, AlertPattern.MAX_INTERVAL_MS),
                prefs.getInt(KEY_ALERT_COUNT, AlertPattern.DEFAULT_COUNT).coerceIn(AlertPattern.MIN_COUNT, AlertPattern.MAX_COUNT))
        }

        internal fun savePattern(prefs: SharedPreferences, pattern: AlertPattern) {
            prefs.edit().putString(KEY_ALERT_MODE, pattern.mode.id)
                .putInt(KEY_ALERT_INTERVAL_MS, pattern.intervalMillis.coerceIn(AlertPattern.MIN_INTERVAL_MS, AlertPattern.MAX_INTERVAL_MS))
                .putInt(KEY_ALERT_COUNT, pattern.count.coerceIn(AlertPattern.MIN_COUNT, AlertPattern.MAX_COUNT)).apply()
        }
        const val KEY_PERSONAL_CAP_ENABLED = "personal_cap_enabled"
        const val KEY_PERSONAL_CAP_KMH = "personal_cap_kmh"
        const val KEY_LAST_FIXED_CAP = "last_fixed_cap"
        private const val EXTRA_FIXED_CAP = "fixed_cap"
        const val DEFAULT_ALERT_MARGIN = AlertGate.DEFAULT_MARGIN
        const val MAX_ALERT_MARGIN = AlertGate.MAX_MARGIN
        const val ALERT_REPEAT_SECONDS = AlertGate.REPEAT_SECONDS
        private var soundPreview: SoundCue? = null
        private val previewRunning = MutableStateFlow(false)
        val soundPreviewActive = previewRunning.asStateFlow()
        private val previewTimer by lazy { Handler(Looper.getMainLooper()) }
        private var sequenceRunning = false

        private fun previewPlayer(app: Context) = soundPreview ?: SoundCue(app) {
            previewRunning.value = it || sequenceRunning
        }.also { soundPreview = it }

        /** Explicit settings action, independent from the sound enabled switch. Call on main. */
        fun previewSound(context: Context, personal: Boolean = false, maxClipMs: Long = AlertPattern.MAX_CLIP_MS): Boolean {
            if (state.value.active) return false
            stopSoundPreview()
            val app = context.applicationContext
            val source = app.getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_SOUND_URI, null)
            val player = previewPlayer(app)
            return if (personal) player.playPersonal { !state.value.active }
                else player.play(source, maxClipMs) { !state.value.active }
        }

        /** Simulate the cadence for up to 15 seconds, without GPS or a drive session. */
        internal fun previewPattern(context: Context, pattern: AlertPattern): Boolean {
            if (state.value.active || pattern.mode == AlertMode.SINGLE) return false
            stopSoundPreview()
            val app = context.applicationContext
            val source = app.getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_SOUND_URI, null)
            val player = previewPlayer(app)
            val ends = SystemClock.elapsedRealtime() + 15_000L
            sequenceRunning = true
            val pulse = object : Runnable {
                var count = 0
                override fun run() {
                    val remaining = ends - SystemClock.elapsedRealtime()
                    if (!sequenceRunning || state.value.active || remaining <= 0L) {
                        stopSoundPreview()
                        return
                    }
                    val started = player.play(source, minOf(pattern.clipMs, remaining)) {
                        sequenceRunning && !state.value.active && SystemClock.elapsedRealtime() < ends
                    }
                    if (!started) { stopSoundPreview(); return }
                    count++
                    if (count < pattern.maxPlays && pattern.intervalMs < remaining)
                        previewTimer.postDelayed(this, pattern.intervalMs)
                    else previewTimer.postDelayed({ stopSoundPreview() }, minOf(remaining, pattern.clipMs))
                }
            }
            pulse.run()
            return sequenceRunning
        }

        fun stopSoundPreview() {
            sequenceRunning = false
            previewTimer.removeCallbacksAndMessages(null)
            soundPreview?.stop()
            soundPreview = null
            previewRunning.value = false
        }
        private const val START = "dev.acaballero.limitchime.START"
        private const val STOP = "dev.acaballero.limitchime.STOP"
        private const val OVERLAY = "dev.acaballero.limitchime.OVERLAY"
        private const val EDIT = "dev.acaballero.limitchime.EDIT"
        private const val CHANNEL = "drive"
        private const val NOTICE = 17
        private const val STALE_MS = 6_000L
        private val mutable = MutableStateFlow(DriveState())
        val state = mutable.asStateFlow()
        fun start(context: Context, fixedCap: Int? = null) {
            val intent = Intent(context, DriveService::class.java).setAction(START)
            if (fixedCap != null) intent.putExtra(EXTRA_FIXED_CAP, fixedCap)
            runCatching { context.startForegroundService(intent) }
                .onFailure { mutable.value = DriveState(message = "No se pudo iniciar el trayecto.") }
        }
        fun stop(context: Context) { context.stopService(Intent(context, DriveService::class.java)) }
        fun setOverlay(context: Context, visible: Boolean) {
            if (state.value.active) context.startService(Intent(context, DriveService::class.java).setAction(OVERLAY).putExtra("visible", visible))
        }
        fun editOverlay(context: Context) {
            if (state.value.active) context.startService(Intent(context, DriveService::class.java).setAction(EDIT))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val locations by lazy { getSystemService(LocationManager::class.java) }
    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }
    private lateinit var worker: HandlerThread
    private var limits: OfflineLimits? = null // worker thread only
    private val onlineSettings by lazy { TomTomPrefs(applicationContext) }
    @Volatile private var onlineLimits: TomTomProvider? = null
    private val onlinePrefsChange = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == TomTomPrefs.ENABLED && !onlineSettings.enabled) {
            onlineLimits?.clear()
            if (running && mutable.value.limitFromTomTom) clearReading("TomTom desactivado")
        }
    }
    private var running = false // main thread only
    private var terminationMessage: String? = null
    private var overlay: OverlayController? = null
    private val alertGate = AlertGate()
    private var previousTarget: AlertTarget? = null
    private val alertSound by lazy { SoundCue(applicationContext) }
    private var readingValidUntil = 0L
    private var gpsValidUntil = 0L
    private val onlineExpired = Runnable { expireOnlineReading() }
    private val repeatAlert = Runnable { repeatAlertIfValid() }
    private val alertPrefs = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == OverlayPrefs.APPEARANCE) {
            val window = overlay
            if (window != null && !window.refreshPreferences()) revokeOverlay()
        }
        if (key == KEY_SOUND_ENABLED || key == KEY_SOUND_URI || key == KEY_ALERT_MARGIN ||
            key == KEY_ALERT_MARGIN_PERCENT || key == KEY_ALERT_MARGIN_USES_PERCENT ||
            key == KEY_PERSONAL_CAP_ENABLED || key == KEY_PERSONAL_CAP_KMH || key == KEY_ALERT_MODE ||
            key == KEY_ALERT_COUNT || key == KEY_ALERT_INTERVAL_MS) {
            main.removeCallbacks(repeatAlert)
            alertGate.decide(null, null, 0, false, false, SystemClock.elapsedRealtime())
            alertSound.stop()
        }
    }
    private val stale = Runnable { clearReading("Buscando señal GPS…") }

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val age = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
            if (age < 0 || age > STALE_MS * 1_000_000L) {
                main.post { if (running) clearReading("Buscando señal GPS…") }
                return
            }
            val speed = if (location.hasSpeed() && location.speed.isFinite() && location.speed >= 0f &&
                (!location.hasSpeedAccuracy() || location.speedAccuracyMetersPerSecond in 0f..3f)) {
                (location.speed * 3.6f).takeIf { it <= 400f }?.roundToInt()
            } else null
            // Pass weak fixes through so they immediately clear matcher continuity.
            val matcher = limits
            val (offlineLimit, offlineStatus) = if (matcher == null) null to "Mapa offline no disponible"
            else runCatching {
                val known = matcher.lookup(location)
                known to if (known == null) matcher.lastStatus else null
            }.getOrElse { null to "Mapa offline no disponible" }
            val provider = onlineLimits
            val online = if (offlineLimit == null && onlineSettings.enabled) {
                provider?.lookup(location, matcher?.unambiguousRoad)
            } else {
                provider?.clear()
                null
            }
            main.post {
                if (!running) return@post
                val remaining = STALE_MS - (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000L
                if (remaining <= 0) { clearReading("Buscando señal GPS…"); return@post }
                main.removeCallbacks(stale)
                main.postDelayed(stale, remaining)
                val now = SystemClock.elapsedRealtime()
                gpsValidUntil = location.elapsedRealtimeNanos / 1_000_000L + STALE_MS
                val usableOnline = online.takeIf { onlineSettings.enabled }
                val onlineLimit = usableOnline?.limit?.takeIf { (usableOnline.expiresAtMs ?: 0) > now }
                val limit = offlineLimit ?: onlineLimit
                main.removeCallbacks(onlineExpired)
                readingValidUntil = if (offlineLimit == null && onlineLimit != null) {
                    val expires = usableOnline?.expiresAtMs ?: now
                    if (expires < gpsValidUntil) main.postDelayed(onlineExpired, (expires - now).coerceAtLeast(1))
                    minOf(expires, gpsValidUntil)
                } else gpsValidUntil
                val limitStatus = if (limit == null) usableOnline?.status?.let {
                    if (it == TomTomStatus.OK) TomTomStatus.NO_MATCH.label else it.label
                } ?: offlineStatus else null
                display(mutable.value.copy(speedKmh = speed, limitKmh = limit, limitStatus = limitStatus,
                    limitFromTomTom = offlineLimit == null && limit != null,
                    personalCapKmh = if (limit == null && speed != null && prefs.getBoolean(KEY_SOUND_ENABLED, true))
                        currentPersonalCap() else null,
                    message = if (speed == null) "Velocidad GPS sin confirmar" else null))
                val evidence = if (offlineLimit == null && onlineLimit != null)
                    usableOnline?.confirmedSpeedsKmh.orEmpty() else emptyList()
                DiagnosticLog.record(applicationContext,
                    "gps age_ms=${(SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000L}" +
                        " accuracy_m=${location.accuracy}" +
                        " speed_kmh=${speed ?: "unknown"}" +
                        " offline_limit=${offlineLimit ?: "unknown"}" +
                        " online_status=${usableOnline?.status?.name ?: "not_requested"}" +
                        " online_limit=${onlineLimit ?: "unknown"}" +
                        " online_expires_in_ms=${usableOnline?.expiresAtMs?.minus(now) ?: "unknown"}" +
                        " confirmed_speeds_kmh=${evidence.joinToString(",") { it?.toString() ?: "unknown" }}")
                if (speed != null && speed > 3 && mutable.value.overlayEditing) window(true, false)
                evaluateSound(speed, limit, evidence)
            }
        }
        override fun onProviderEnabled(provider: String) { main.post { if (running) clearReading("Buscando señal GPS…") } }
        override fun onProviderDisabled(provider: String) { main.post { if (running) clearReading("Activa la ubicación del teléfono") } }
        @Deprecated("Legacy API")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            START -> if (!running) begin(intent.getIntExtra(EXTRA_FIXED_CAP, -1)
                .takeIf { it in AlertTarget.MIN_PERSONAL..AlertTarget.MAX_PERSONAL })
            STOP -> stopSelf()
            OVERLAY -> if (running) window(intent.getBooleanExtra("visible", false), false)
            EDIT -> if (running) {
                val current = mutable.value
                if (current.overlayEditing || (current.speedKmh ?: 0) <= 3) window(true, !current.overlayEditing)
                else display(current.copy(message = "Detén el vehículo para colocar el flotante."))
            }
            else -> if (!running) stopSelf()
        }
        return START_NOT_STICKY
    }
    private fun begin(fixedCap: Int?) {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            fail("Concede ubicación precisa para iniciar el trayecto."); return
        }
        try {
            stopSoundPreview()
            val notice = notification()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(NOTICE, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            else startForeground(NOTICE, notice)
            onlineLimits = TomTomProvider(applicationContext)
            worker = HandlerThread("limitchime-gps").apply { start() }
            Handler(worker.looper).post { limits = runCatching { OfflineLimits(applicationContext) }.getOrNull() }
            locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, listener, worker.looper)
            running = true
            onlineSettings.preferences.registerOnSharedPreferenceChangeListener(onlinePrefsChange)
            prefs.registerOnSharedPreferenceChangeListener(alertPrefs)
            val hasGps = locations.isProviderEnabled(LocationManager.GPS_PROVIDER)
            display(DriveState(active = true, fixedCapKmh = fixedCap, message = if (hasGps) "Buscando señal GPS…" else "Activa la ubicación del teléfono"))
            DiagnosticLog.record(applicationContext, "trip.started fixed_cap_kmh=${fixedCap ?: "none"}")
        } catch (_: RuntimeException) { fail("No se pudo iniciar la ubicación GPS.") }
    }
    private fun fail(message: String) { terminationMessage = message; mutable.value = DriveState(message = message); stopSelf() }
    private fun display(value: DriveState) {
        mutable.value = value
        if (overlay?.render(value) == false) revokeOverlay()
    }

    private fun revokeOverlay() {
        overlay?.close()
        overlay = null
        mutable.value = mutable.value.copy(overlayVisible = false, overlayEditing = false,
            message = "Se perdió el acceso al flotante.")
    }
    private fun expireOnlineReading() {
        val state = mutable.value
        if (!running || !state.limitFromTomTom) return
        readingValidUntil = gpsValidUntil
        display(state.copy(limitKmh = null, limitFromTomTom = false, limitStatus = "TomTom · esperando un límite vigente",
            personalCapKmh = currentPersonalCap()))
        evaluateSound(state.speedKmh, null)
    }

    private fun clearReading(message: String) {
        readingValidUntil = 0
        gpsValidUntil = 0
        main.removeCallbacks(onlineExpired)
        main.removeCallbacks(stale)
        onlineLimits?.clear()
        display(mutable.value.copy(speedKmh = null, limitKmh = null, limitStatus = null, limitFromTomTom = false, personalCapKmh = null, alertThresholdKmh = null, alertAudioStatus = null, message = message))
        evaluateSound(null, null)
    }
    private fun window(show: Boolean, edit: Boolean) {
        if (!show) {
            overlay?.close(); overlay = null
            display(mutable.value.copy(overlayVisible = false, overlayEditing = false)); return
        }
        val controller = overlay ?: runCatching { OverlayController(this) { window(true, false) } }.getOrNull()
        val success = controller?.show(edit) == true
        if (success) overlay = controller else { controller?.close(); overlay = null }
        display(mutable.value.copy(overlayVisible = success, overlayEditing = success && edit,
            message = if (!success) "No se pudo mostrar el flotante. Comprueba el permiso." else mutable.value.message))
    }
    private fun currentPersonalCap(): Int? =
        if (prefs.getBoolean(KEY_PERSONAL_CAP_ENABLED, false)) prefs.getInt(KEY_PERSONAL_CAP_KMH,
            AlertTarget.DEFAULT_PERSONAL).coerceIn(AlertTarget.MIN_PERSONAL, AlertTarget.MAX_PERSONAL) else null

    private fun evaluateSound(speed: Int?, limit: Int?, confirmedSpeedsKmh: List<Int?> = emptyList()) {
        val target = AlertTarget.pick(limit, currentPersonalCap(), state.value.fixedCapKmh, currentMargin(limit))
        val now = SystemClock.elapsedRealtime()
        if (previousTarget != target) {
            alertGate.decide(null, null, 0, false, false, now)
            alertSound.stop()
            previousTarget = target
        }
        val margin = if (target?.isPersonal == true) 0 else currentMargin(limit)
        val pattern = loadPattern(prefs)
        val enabled = prefs.getBoolean(KEY_SOUND_ENABLED, true)
        val threshold = target?.speedKmh?.takeIf { enabled }?.let { AlertGate.threshold(it, margin) }
        val state = mutable.value
        if (state.alertThresholdKmh != threshold || (speed == null || threshold == null || speed < threshold) && state.alertAudioStatus != null)
            display(state.copy(alertThresholdKmh = threshold,
                alertAudioStatus = state.alertAudioStatus.takeIf { speed != null && threshold != null && speed >= threshold }))
        val thresholdForTarget = target?.speedKmh?.let {
            AlertGate.threshold(it, if (target.isPersonal) 0 else margin)
        }
        val lastConfirmedSpeeds = confirmedSpeedsKmh.takeLast(2)
        val priorSamplesAbove = thresholdForTarget != null && lastConfirmedSpeeds.size == 2 &&
            lastConfirmedSpeeds.all { it != null && it >= thresholdForTarget }
        val decision = if (priorSamplesAbove) {
            alertGate.decideConfirmed(speed, target?.speedKmh, margin, pattern, enabled, now, true)
        } else {
            alertGate.decide(speed, target?.speedKmh, margin, pattern, enabled, now)
        }
        DiagnosticLog.record(applicationContext,
            "alert speed_kmh=${speed ?: "unknown"} target_kmh=${target?.speedKmh ?: "unknown"}" +
                " threshold_kmh=${threshold ?: "unknown"} enabled=$enabled prior_samples_above=$priorSamplesAbove decision=$decision")
        when (decision) {
            AlertGate.Decision.SILENCE -> alertSound.stop()
            AlertGate.Decision.NONE -> Unit
            AlertGate.Decision.CHIME -> playAlert(target, pattern)
        }
        scheduleRepeat()
    }

    private fun scheduleRepeat() {
        main.removeCallbacks(repeatAlert)
        val due = alertGate.nextRepeatAt() ?: return
        if (due < readingValidUntil && alertValid(previousTarget))
            main.postDelayed(repeatAlert, (due - SystemClock.elapsedRealtime()).coerceAtLeast(1L))
    }

    private fun repeatAlertIfValid() {
        val target = previousTarget
        if (!alertValid(target)) return
        if (alertGate.repeatWithoutNewSample(SystemClock.elapsedRealtime()) == AlertGate.Decision.CHIME)
            playAlert(target, loadPattern(prefs))
        scheduleRepeat()
    }

    private fun playAlert(target: AlertTarget?, pattern: AlertPattern) {
        if (!alertValid(target)) return
        val media = getSystemService(AudioManager::class.java)
        val muted = media.getStreamVolume(AudioManager.STREAM_MUSIC) == 0 ||
            media.isStreamMute(AudioManager.STREAM_MUSIC)
        val started = if (target?.isPersonal == true) alertSound.playPersonal { alertValid(target) }
            else alertSound.play(prefs.getString(KEY_SOUND_URI, null), pattern.clipMs) { alertValid(target) }
        val explanation = when {
            muted -> "Volumen multimedia silenciado"
            !started -> "Android no pudo iniciar el aviso sonoro"
            else -> null
        }
        if (mutable.value.alertAudioStatus != explanation)
            display(mutable.value.copy(alertAudioStatus = explanation))
        DiagnosticLog.record(applicationContext,
            "alert.play personal=${target?.isPersonal == true} started=$started muted=$muted")
    }

    private fun currentMargin(limit: Int?) =
        if (prefs.getBoolean(KEY_ALERT_MARGIN_USES_PERCENT, false))
            AlertGate.marginForPercent(limit, prefs.getInt(KEY_ALERT_MARGIN_PERCENT, 10))
        else prefs.getInt(KEY_ALERT_MARGIN, DEFAULT_ALERT_MARGIN).coerceIn(0, MAX_ALERT_MARGIN)
    private fun alertValid(target: AlertTarget?): Boolean {
        val reading = state.value
        return target != null && running && SystemClock.elapsedRealtime() < readingValidUntil && prefs.getBoolean(KEY_SOUND_ENABLED, true) &&
            AlertTarget.pick(reading.limitKmh, currentPersonalCap(), reading.fixedCapKmh, currentMargin(reading.limitKmh)) == target &&
            reading.speedKmh != null && reading.speedKmh >=
                AlertGate.threshold(target.speedKmh, if (target.isPersonal) 0 else currentMargin(reading.limitKmh))
    }
    @Suppress("DEPRECATION")
    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Trayecto activo", NotificationManager.IMPORTANCE_LOW))
        val click = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val end = PendingIntent.getService(this, 2, Intent(this, DriveService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_limitchime)
            .setContentTitle("LimitChime").setContentText("Trayecto activo · ubicación GPS")
            .setContentIntent(click).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Finalizar", end).build()).build()
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig); overlay?.reposition()
    }
    override fun onDestroy() {
        onlineSettings.preferences.unregisterOnSharedPreferenceChangeListener(onlinePrefsChange)
        onlineLimits?.close()
        onlineLimits = null
        running = false
        main.removeCallbacksAndMessages(null)
        runCatching { locations.removeUpdates(listener) }
        if (::worker.isInitialized) Handler(worker.looper).post { runCatching { limits?.close() }; worker.quitSafely() }
        overlay?.close(); overlay = null
        prefs.unregisterOnSharedPreferenceChangeListener(alertPrefs)
        alertSound.stop()
        DiagnosticLog.record(applicationContext, "trip.stopped")
        mutable.value = DriveState(message = terminationMessage)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}

/** Main-thread player shared by on-road alerts and the settings preview. */
private class SoundCue(private val context: Context, private val active: (Boolean) -> Unit = {}) {
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var tone: ToneGenerator? = null
    private val release = Runnable { stop() }
    private var decodeTimeout: Runnable? = null

    fun stop() {
        main.removeCallbacks(release)
        decodeTimeout?.let(main::removeCallbacks)
        decodeTimeout = null
        val oldPlayer = player
        val oldTone = tone
        player = null
        tone = null
        oldPlayer?.let { runCatching { it.release() } }
        oldTone?.let { runCatching { it.release() } }
        active(false)
    }

    fun play(source: String?, maxClipMs: Long, allowed: () -> Boolean): Boolean {
        stop()
        if (!allowed()) return false
        if (source.isNullOrBlank()) return beep()
        return try {
            val fresh = MediaPlayer().also { player = it }
            fresh.setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            fresh.setDataSource(context, Uri.parse(source))
            fresh.setOnPreparedListener {
                if (player === fresh) {
                    if (allowed()) {
                        runCatching {
                            fresh.start()
                            decodeTimeout?.let(main::removeCallbacks)
                            decodeTimeout = null
                            main.postDelayed(release, maxClipMs.coerceIn(400L, AlertPattern.MAX_CLIP_MS))
                        }.onFailure { stop(); if (allowed()) beep() }
                    } else stop()
                }
            }
            fresh.setOnCompletionListener { if (player === fresh) stop() }
            fresh.setOnErrorListener { _, _, _ ->
                if (player === fresh) {
                    stop()
                    if (allowed()) beep()
                }
                true
            }
            val timeout = Runnable {
                if (player === fresh) {
                    stop()
                    if (allowed()) beep()
                }
            }
            decodeTimeout = timeout
            fresh.prepareAsync()
            active(true)
            main.postDelayed(timeout, minOf(700L, maxClipMs * 2 / 3).coerceAtLeast(150L))
            true
        } catch (_: Exception) {
            stop()
            allowed() && beep()
        }
    }

    fun playPersonal(allowed: () -> Boolean): Boolean {
        stop()
        return allowed() && beep(ToneGenerator.TONE_PROP_BEEP, 160)
    }

    private fun beep(kind: Int = ToneGenerator.TONE_PROP_BEEP2, duration: Int = 345): Boolean {
        val buzzer = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 85) }.getOrNull() ?: return false
        tone = buzzer
        val started = runCatching { buzzer.startTone(kind, duration) }.getOrDefault(false)
        if (started) { active(true); main.postDelayed(release, 500L) } else stop()
        return started
    }
}
