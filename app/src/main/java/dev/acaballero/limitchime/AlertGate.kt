package dev.acaballero.limitchime

internal enum class AlertMode(val id: String) {
    SINGLE("single"), COUNTED("counted"), LOOP("loop")
}

internal data class AlertPattern(
    val mode: AlertMode = AlertMode.SINGLE,
    val intervalMillis: Int = AlertGate.REPEAT_SECONDS * 1_000,
    val count: Int = DEFAULT_COUNT,
) {
    val intervalMs: Long get() = intervalMillis.coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS).toLong()
    val clipMs: Long get() = if (mode == AlertMode.SINGLE) MAX_CLIP_MS else minOf(MAX_CLIP_MS, intervalMs - 100L)
    val maxPlays: Int get() = when (mode) {
        AlertMode.SINGLE -> 1
        AlertMode.COUNTED -> count.coerceIn(MIN_COUNT, MAX_COUNT)
        AlertMode.LOOP -> Int.MAX_VALUE
    }
    companion object {
        const val MIN_INTERVAL_MS = 500
        const val MAX_INTERVAL_MS = 120_000
        const val STEP_MS = 100
        fun parseInterval(text: String): Int? {
            val m = Regex("([0-9]{1,3})(?:[,.]([0-9]))?").matchEntire(text.trim()) ?: return null
            return (m.groupValues[1].toInt() * 1_000 +
                (m.groupValues[2].toIntOrNull() ?: 0) * STEP_MS).takeIf { it in MIN_INTERVAL_MS..MAX_INTERVAL_MS }
        }
        fun formatInterval(millis: Int): String =
            "${millis / 1_000},${millis % 1_000 / STEP_MS}"
        const val MIN_COUNT = 2
        const val MAX_COUNT = 10
        const val DEFAULT_COUNT = 3
        const val MAX_CLIP_MS = 8_000L
        fun legacy(repeat: Boolean) = AlertPattern(if (repeat) AlertMode.LOOP else AlertMode.SINGLE)
    }
}

/** A driver-triggered session owns one instance; settings, GPS and audio are outside the policy. */
internal class AlertGate {
    enum class Decision { NONE, SILENCE, CHIME }

    private var lastLimit: Int? = null
    private var lastMargin = -1
    private var lastPattern: AlertPattern? = null
    private var aboveCount = 0
    private var played = 0
    private var lastSampleMs: Long? = null
    private var lastChimeMs: Long? = null

    fun sample(speed: Int?, limit: Int?, margin: Int, repeat: Boolean, now: Long): Boolean =
        decide(speed, limit, margin, repeat, enabled = true, nowMs = now) == Decision.CHIME

    fun sample(speed: Int?, limit: Int?, margin: Int, pattern: AlertPattern, now: Long): Boolean =
        decide(speed, limit, margin, pattern, enabled = true, nowMs = now) == Decision.CHIME

    fun decide(speed: Int?, limit: Int?, margin: Int, repeat: Boolean, enabled: Boolean, nowMs: Long): Decision =
        decide(speed, limit, margin, AlertPattern.legacy(repeat), enabled, nowMs)

    fun decide(speed: Int?, limit: Int?, margin: Int, pattern: AlertPattern, enabled: Boolean, nowMs: Long): Decision {
        return decideInternal(speed, limit, margin, pattern, enabled, nowMs, preconfirmedAbove = false)
    }

    /** A provider may pre-confirm that the last two GPS samples exceeded its matched limit. */
    fun decideConfirmed(speed: Int?, limit: Int?, margin: Int, pattern: AlertPattern,
                        enabled: Boolean, nowMs: Long, priorSamplesAbove: Boolean): Decision {
        return decideInternal(speed, limit, margin, pattern, enabled, nowMs, preconfirmedAbove = priorSamplesAbove)
    }

    private fun decideInternal(speed: Int?, limit: Int?, margin: Int, pattern: AlertPattern,
                               enabled: Boolean, nowMs: Long, preconfirmedAbove: Boolean): Decision {
        if (!enabled || speed == null || limit == null || limit <= 0) {
            clearEpisode()
            return Decision.SILENCE
        }
        val tolerance = margin.coerceIn(0, MAX_EFFECTIVE_MARGIN)
        val changed = lastLimit != limit || lastMargin != tolerance || lastPattern != pattern
        if (changed) clearEpisode()
        lastLimit = limit
        lastMargin = tolerance
        lastPattern = pattern
        val minimum = threshold(limit, tolerance)
        if (speed < minimum) {
            aboveCount = 0
            lastSampleMs = null
            if (speed <= maxOf(limit, minimum - 3)) played = 0
            return Decision.SILENCE
        }
        if (preconfirmedAbove) {
            // TomTom only reports one limit after matching three recent GPS points.
            // If two of those points already exceeded this threshold, use that evidence
            // instead of waiting for two more fixes after the online response arrives.
            aboveCount = 2
            lastSampleMs = nowMs
        } else {
            val elapsed = lastSampleMs?.let { nowMs - it }
            when {
                elapsed == null || elapsed < 0L || elapsed > 6_000L -> {
                    aboveCount = 1
                    lastSampleMs = nowMs
                }
                elapsed >= 350L -> {
                    aboveCount = (aboveCount + 1).coerceAtMost(2)
                    lastSampleMs = nowMs
                }
            }
        }
        // Keep a short cooldown even across GPS loss and limit changes. Single mode
        // does not inherit the interval configured for counted and loop mode.
        val minDelay = if (pattern.mode == AlertMode.SINGLE) 3_000L else pattern.intervalMs
        val canChime = lastChimeMs?.let { nowMs - it >= minDelay } ?: true
        if (aboveCount >= 2 && canChime && played < pattern.maxPlays) {
            return chime(nowMs)
        }
        return if (changed) Decision.SILENCE else Decision.NONE
    }

    /** A timer may repeat an already confirmed alert, but never counts as a GPS sample. */
    fun nextRepeatAt(): Long? {
        val pattern = lastPattern ?: return null
        if (pattern.mode == AlertMode.SINGLE || aboveCount < 2 || played < 1 || played >= pattern.maxPlays) return null
        return lastChimeMs?.plus(pattern.intervalMs)
    }

    fun repeatWithoutNewSample(nowMs: Long): Decision {
        val sample = lastSampleMs ?: return Decision.NONE
        val due = nextRepeatAt() ?: return Decision.NONE
        if (nowMs - sample !in 0L..<6_000L || nowMs < due) return Decision.NONE
        return chime(nowMs)
    }

    private fun chime(nowMs: Long): Decision {
        played += 1
        lastChimeMs = nowMs
        return Decision.CHIME
    }

    private fun clearEpisode() {
        lastLimit = null
        lastMargin = -1
        lastPattern = null
        aboveCount = 0
        played = 0
        lastSampleMs = null
    }

    companion object {
        const val DEFAULT_MARGIN = 4
        const val MAX_MARGIN = 15
        const val MAX_MARGIN_PERCENT = 30
        private const val MAX_EFFECTIVE_MARGIN = 120
        fun marginForPercent(limit: Int?, percent: Int): Int =
            ((limit ?: 0).coerceIn(0, 400) * percent.coerceIn(0, MAX_MARGIN_PERCENT) + 99) / 100
        const val REPEAT_SECONDS = 30
        fun threshold(limit: Int, margin: Int) = limit + margin.coerceIn(0, MAX_EFFECTIVE_MARGIN).coerceAtLeast(1)
    }
}

/** A personal reminder never replaces the map result or uses its display. */
internal data class AlertTarget(val speedKmh: Int, val isPersonal: Boolean) {
    companion object {
        const val DEFAULT_PERSONAL = 50
        const val MIN_PERSONAL = 20
        const val MAX_PERSONAL = 130

        fun pick(roadLimit: Int?, personalCap: Int?, fixedCap: Int? = null, roadMargin: Int = 0): AlertTarget? {
            val road = roadLimit?.let { AlertTarget(it, false) }
            val fixed = fixedCap?.takeIf { it in MIN_PERSONAL..MAX_PERSONAL }?.let { AlertTarget(it, true) }
            val backup = personalCap?.takeIf { it in MIN_PERSONAL..MAX_PERSONAL }?.let { AlertTarget(it, true) }
            if (fixed != null && (road == null ||
                    AlertGate.threshold(fixed.speedKmh, 0) < AlertGate.threshold(road.speedKmh, roadMargin)))
                return fixed
            return road ?: backup
        }
    }
}
