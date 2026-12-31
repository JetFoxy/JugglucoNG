package tk.glucodata

import org.junit.Assert.*
import org.junit.Test
import tk.glucodata.GluciferDeliveryBudget.Turn

class GluciferSendLimiterTests {
    @Test fun `all intervals bound repeated live history test and retry attempts`() {
        assertEquals(listOf(1, 5, 10, 30, 60, 120, 360, 900, 1800, 3600, 21600, 43200, 86400), GluciferSendLimiter.intervals)
        for (seconds in GluciferSendLimiter.intervals) {
            val limiter = GluciferSendLimiter()
            assertTrue(limiter.acquire("phone", seconds, 100))
            for (now in listOf(100L, 101L, 100L + seconds * 1000L - 1)) {
                assertFalse(limiter.acquire("phone", seconds, now))
            }
            assertTrue(limiter.acquire("phone", seconds, 100L + seconds * 1000L))
        }
    }

    @Test fun `destinations have independent budgets and interval changes use the last request`() {
        val limiter = GluciferSendLimiter()
        assertTrue(limiter.acquire("first", 1, 100))
        assertTrue(limiter.acquire("second", 360, 100))
        assertFalse(limiter.acquire("first", 360, 1100))
        assertTrue(limiter.acquire("first", 1, 1100))
        assertFalse(limiter.acquire("second", 360, 1100))
    }

    @Test fun `blocked requests expose the remaining wait without extending it`() {
        val limiter = GluciferSendLimiter()
        assertTrue(limiter.acquire("phone", 5, 1000))
        assertEquals(4700L, limiter.remaining("phone", 5, 1300))
        assertFalse(limiter.acquire("phone", 5, 1500))
        assertEquals(4500L, limiter.remaining("phone", 5, 1500))
        assertTrue(limiter.ready("phone", 5, 6000))
    }

    @Test fun `new destinations default to one second limit and one hour inactivity fallback`() {
        val destination = OutboundApiSettings.createDestination(OutboundApiSettings.PRESET_GLUCIFER)
        assertEquals(1, destination.gluciferMinIntervalSeconds)
        assertEquals(3600, destination.gluciferFallbackSeconds)
        assertTrue(destination.gluciferLiveBypass)
        assertEquals(3600, GluciferSendLimiter.interval(0))
        assertEquals(3600, GluciferSendLimiter.interval(9999))
    }

    @Test fun `delivery preferences round trip and old saved destinations get the defaults`() {
        val encode = OutboundApiSettings::class.java.getDeclaredMethod("encodeDestinations", List::class.java).apply { isAccessible = true }
        val decode = OutboundApiSettings::class.java.getDeclaredMethod("decodeDestinations", String::class.java).apply { isAccessible = true }
        val destination = OutboundApiSettings.createDestination(OutboundApiSettings.PRESET_GLUCIFER)
            .copy(gluciferMinIntervalSeconds = 5, gluciferFallbackSeconds = 30, gluciferLiveBypass = false, gluciferJournal = true, gluciferJournalDays = 90, gluciferJournalNotes = true)
        val raw = encode.invoke(OutboundApiSettings, listOf(destination)).toString()
        @Suppress("UNCHECKED_CAST")
        val restored = (decode.invoke(OutboundApiSettings, raw) as List<OutboundApiSettings.Destination>).single()
        assertEquals(5, restored.gluciferMinIntervalSeconds)
        assertEquals(30, restored.gluciferFallbackSeconds)
        assertFalse(restored.gluciferLiveBypass)
        assertTrue(restored.gluciferJournal)
        assertEquals(90, restored.gluciferJournalDays)
        assertTrue(restored.gluciferJournalNotes)
        val old = org.json.JSONArray(raw)
        listOf("gluciferJournal", "gluciferJournalDays", "gluciferJournalNotes").forEach { old.getJSONObject(0).remove(it) }
        old.getJSONObject(0).remove("gluciferMinIntervalSeconds")
        old.getJSONObject(0).remove("gluciferFallbackSeconds")
        old.getJSONObject(0).remove("gluciferLiveBypass")
        @Suppress("UNCHECKED_CAST")
        val migrated = (decode.invoke(OutboundApiSettings, old.toString()) as List<OutboundApiSettings.Destination>).single()
        assertEquals(1, migrated.gluciferMinIntervalSeconds)
        assertEquals(3600, migrated.gluciferFallbackSeconds)
        assertTrue(migrated.gluciferLiveBypass)
        assertFalse(migrated.gluciferJournal)
        assertFalse(migrated.gluciferJournalNotes)
        assertEquals(7, migrated.gluciferJournalDays)
    }
}

class GluciferDeliveryBudgetTests {
    @Test fun pacedRequestsRotateWithoutStarvingAnyQueue() {
        val budget = GluciferDeliveryBudget()
        listOf(Turn.LIVE, Turn.JOURNAL, Turn.LIVE, Turn.HISTORY, Turn.LIVE).forEachIndexed { index, expected ->
            val now = index * 360_000L
            assertEquals(expected, budget.turn("phone", false))
            assertEquals(Turn.LIVE, budget.turn("phone", true))
            assertEquals(Turn.LIVE, budget.turn("other", false))
            assertTrue(budget.acquire("phone", 360, false, expected == Turn.LIVE, now))
            budget.sent("phone", expected)
            assertFalse(budget.acquire("phone", 360, false, true, now + 60_000L))
        }
    }

    @Test fun `a day long background interval never holds up minute glucose events`() {
        val budget = GluciferDeliveryBudget()
        assertTrue(budget.acquire("phone", 86400, true, false, 0))
        for (minute in 1..60) {
            val now = minute * 60_000L
            assertTrue(budget.acquire("phone", 86400, true, true, now))
            assertFalse(budget.acquire("phone", 86400, true, false, now + 1000))
        }
        assertTrue(budget.acquire("phone", 86400, true, false, 86_400_000L))
    }

    @Test fun `all requests still have one second separation`() {
        val budget = GluciferDeliveryBudget()
        assertTrue(budget.acquire("phone", 360, true, false, 0))
        assertFalse(budget.acquire("phone", 360, true, true, 999))
        assertTrue(budget.acquire("phone", 360, true, true, 1000))
        assertFalse(budget.acquire("phone", 360, true, false, 1001))
    }

    @Test fun `opting out applies selected interval to live events too`() {
        val budget = GluciferDeliveryBudget()
        assertTrue(budget.acquire("phone", 360, false, false, 0))
        assertEquals(300_000L, budget.remaining("phone", 360, false, true, 60_000L))
        assertFalse(budget.acquire("phone", 360, false, true, 60_000L))
        assertTrue(budget.acquire("phone", 360, false, true, 360_000L))
    }
}

class GluciferFallbackClockTests {
    @Test fun `minute sensor reports keep the six minute fallback asleep`() {
        val clock = GluciferFallbackClock()
        assertEquals(360_000L, clock.remaining("libre3", 360, 0))
        for (minute in 1..60) {
            val now = minute * 60_000L
            assertEquals(300_000L, clock.remaining("libre3", 360, now))
            clock.reset("libre3", now)
            assertEquals(360_000L, clock.remaining("libre3", 360, now))
        }
        assertEquals(1L, clock.remaining("libre3", 360, 3_959_999))
        assertEquals(0L, clock.remaining("libre3", 360, 3_960_000))
    }

    @Test fun `journal sends reset inactivity and other phones retain their own deadline`() {
        val clock = GluciferFallbackClock()
        clock.remaining("first", 360, 0)
        clock.remaining("second", 120, 0)
        clock.reset("first", 30_000)
        assertEquals(330_000L, clock.remaining("first", 360, 60_000))
        assertEquals(60_000L, clock.remaining("second", 120, 60_000))
        assertEquals(0L, clock.remaining("first", 10, 60_000))
    }

    @Test fun `removing and adding a destination does not retain its previous deadline`() {
        val clock = GluciferFallbackClock()
        clock.remaining("phone", 360, 0)
        clock.retain(emptySet())
        assertEquals(360_000L, clock.remaining("phone", 360, 600_000))
    }
}
