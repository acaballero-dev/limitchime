package dev.acaballero.limitchime

/** A driver-triggered session owns one instance; settings, GPS and audio are outside the policy. */
internal class AlertGate {
    enum class Decision { NONE, SILENCE, CHIME }

    private var lastLimit: Int? = null
    private var lastMargin = -1
    private var aboveCount = 0
    private var fired = false
    private var lastSampleMs: Long? = null
    private var lastChimeMs: Long? = null

    fun sample(speed: Int?, limit: Int?, margin: Int, repeat: Boolean, now: Long): Boolean =
        decide(speed, limit, margin, repeat, enabled = true, nowMs = now) == Decision.CHIME

    fun decide(speed: Int?, limit: Int?, margin: Int, repeat: Boolean, enabled: Boolean, nowMs: Long): Decision {
        if (!enabled || speed == null || limit == null || limit <= 0) {
            clearEpisode()
            return Decision.SILENCE
        }
        val tolerance = margin.coerceIn(0, MAX_MARGIN)
        val changed = lastLimit != limit || lastMargin != tolerance
        if (changed) clearEpisode()
        lastLimit = limit
        lastMargin = tolerance
        val minimum = threshold(limit, tolerance)
        if (speed < minimum) {
            aboveCount = 0
            lastSampleMs = null
            if (speed <= maxOf(limit, minimum - 3)) fired = false
            return Decision.SILENCE
        }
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
        val canChime = lastChimeMs?.let { nowMs - it >= REPEAT_INTERVAL_MS } ?: true
        if (aboveCount >= 2 && canChime && (!fired || repeat)) {
            fired = true
            lastChimeMs = nowMs
            return Decision.CHIME
        }
        return if (changed) Decision.SILENCE else Decision.NONE
    }

    private fun clearEpisode() {
        lastLimit = null
        lastMargin = -1
        aboveCount = 0
        fired = false
        lastSampleMs = null
    }

    companion object {
        const val DEFAULT_MARGIN = 4
        const val MAX_MARGIN = 15
        const val REPEAT_SECONDS = 30
        private const val REPEAT_INTERVAL_MS = REPEAT_SECONDS * 1_000L
        fun threshold(limit: Int, margin: Int) = limit + margin.coerceIn(0, MAX_MARGIN).coerceAtLeast(1)
    }
}

/** A personal reminder never replaces the map result or uses its display. */
internal data class AlertTarget(val speedKmh: Int, val isPersonal: Boolean) {
    companion object {
        const val DEFAULT_PERSONAL = 50
        const val MIN_PERSONAL = 20
        const val MAX_PERSONAL = 130

        fun pick(roadLimit: Int?, personalCap: Int?): AlertTarget? = when {
            roadLimit != null -> AlertTarget(roadLimit, false)
            personalCap != null && personalCap in MIN_PERSONAL..MAX_PERSONAL -> AlertTarget(personalCap, true)
            else -> null
        }
    }
}
