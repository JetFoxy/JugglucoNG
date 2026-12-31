package tk.glucodata

/** A shared request budget for live data, retries, tests, and history, using monotonic time. */
internal class GluciferSendLimiter {
    private val lastRequest = mutableMapOf<String, Long>()

    fun remaining(id: String, seconds: Int, nowMs: Long): Long =
        lastRequest[id]?.let { (interval(seconds) * 1000L - (nowMs - it)).coerceAtLeast(0) } ?: 0

    fun ready(id: String, seconds: Int, nowMs: Long): Boolean = remaining(id, seconds, nowMs) == 0L

    fun acquire(id: String, seconds: Int, nowMs: Long): Boolean {
        if (!ready(id, seconds, nowMs)) return false
        lastRequest[id] = nowMs
        return true
    }

    companion object {
        val intervals = listOf(1, 5, 10, 30, 60, 120, 360, 900, 1800, 3600, 21600, 43200, 86400)
        fun interval(seconds: Int): Int = seconds.takeIf { it in intervals } ?: 3600
    }
}

/** Live events can bypass background pacing; all requests retain a one-second ceiling. */
internal class GluciferDeliveryBudget {
    // When all traffic shares a slot, alternate live and background work.
    // Rotate the background preference so a busy journal cannot starve backfill.
    enum class Turn { LIVE, JOURNAL, HISTORY }
    private val next = mutableMapOf<String, Turn>()
    private val historyNext = mutableSetOf<String>()

    fun sent(id: String, kind: Turn) {
        next[id] = if (kind != Turn.LIVE) Turn.LIVE
            else if (historyNext.remove(id)) Turn.HISTORY else Turn.JOURNAL
        if (kind == Turn.JOURNAL) historyNext.add(id)
    }

    fun turn(id: String, bypass: Boolean): Turn = if (bypass) Turn.LIVE else next[id] ?: Turn.LIVE

    private val requests = GluciferSendLimiter()
    private val background = GluciferSendLimiter()

    fun remaining(id: String, seconds: Int, bypass: Boolean, live: Boolean, nowMs: Long): Long =
        maxOf(requests.remaining(id, 1, nowMs),
            if (live && bypass) 0 else background.remaining(id, seconds, nowMs))

    fun acquire(id: String, seconds: Int, bypass: Boolean, live: Boolean, nowMs: Long): Boolean {
        if (remaining(id, seconds, bypass, live, nowMs) != 0L) return false
        requests.acquire(id, 1, nowMs)
        if (!live || !bypass) background.acquire(id, seconds, nowMs)
        return true
    }
}

/** Inactivity deadlines, reset by successful live pushes. All times are monotonic. */
internal class GluciferFallbackClock {
    private val activity = mutableMapOf<String, Long>()

    fun remaining(id: String, seconds: Int, nowMs: Long): Long {
        val last = activity.getOrPut(id) { nowMs }
        return (GluciferSendLimiter.interval(seconds) * 1000L - (nowMs - last)).coerceAtLeast(0)
    }

    fun reset(id: String, nowMs: Long) { activity[id] = nowMs }
    fun retain(ids: Set<String>) { activity.keys.retainAll(ids) }
}
