package tk.glucodata

import com.google.android.gms.wearable.Node
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import kotlin.math.roundToInt

/** The actual v1 decoder must route a measured low terminal to the exact companion-commit path, not history-only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = WearCloneRelayStockTests.TestApplication::class,
    shadows = [WearCloneRelayStockTests.NativeInputs::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class WearCloneRelayStockTests {
    class TestApplication : Applic() { override fun onCreate() {} }
    @Implements(value = Natives::class, callThroughByDefault = false)
    class NativeInputs {
        companion object {
            val exact = mutableListOf<Int>()
            val history = mutableListOf<Int>()
            val rebuild = mutableListOf<Int>()
            @JvmStatic @Implementation fun importWearCompanionLiveTail(
                times: LongArray, glucose: FloatArray, raws: FloatArray, temps: FloatArray,
                serial: String, sourceOrigin: Long,
            ): Long {
                exact += (glucose.last() * 100).roundToInt()
                return (1L shl 32) or times.size.toLong()
            }
            @JvmStatic @Implementation fun importWearAuthoritativeRebuildWithRawTemp(
                times: LongArray, glucose: FloatArray, raws: FloatArray, temps: FloatArray,
                serial: String, localOwner: Boolean, sourceOrigin: Long,
            ): Int { rebuild += (glucose.last() * 100).roundToInt(); return times.size }
            @JvmStatic @Implementation fun importWearGlucoseStreamBatchWithRawTemp(
                times: LongArray, glucose: FloatArray, raws: FloatArray, temps: FloatArray,
                serial: String, localOwner: Boolean, sourceOrigin: Long, repairOnly: Boolean,
            ): Int { history += (glucose.last() * 100).roundToInt(); return times.size }
        }
    }
    private val companionId = "relay-test-selected-phone"
    private val serial = "RELAYSAMP1"
    private val senderField = MessageSender::class.java.getDeclaredField("messagesender").apply { isAccessible = true }
    private var oldApp: Applic? = null
    private var oldSender: Any? = null
    @Before fun init() {
        oldApp = Applic.app; oldSender = senderField.get(null)
        Applic.app = RuntimeEnvironment.getApplication() as TestApplication
        senderField.set(null, MessageSender(Applic.app).apply {
            nodes = setOf(object : Node {
                override fun getId() = companionId
                override fun getDisplayName() = companionId
                override fun isNearby() = true
            })
        })
        NativeInputs.exact.clear(); NativeInputs.history.clear(); NativeInputs.rebuild.clear()
        WearProtocol.resetForTest()
        WearProtocol.onPeerVersionReport("v:1\nauto-reading-lease-1".toByteArray(), companionId)
        WearProtocol.onPeerVersionReport("v:1\nauto-reading-lease-1".toByteArray(), "foreign-phone")
        assertEquals(companionId, HistorySyncAccess.wearCloneCompanion())
    }
    @After fun reset() {
        HistorySyncAccess.clearWearCloneCompanionReceipt(serial)
        WearProtocol.resetForTest(); senderField.set(null, oldSender); Applic.app = oldApp
        NativeInputs.exact.clear(); NativeInputs.history.clear(); NativeInputs.rebuild.clear()
    }

    @Test fun authoritativeRebuildRequiresSelectedCompanionNode() {
        val now = System.currentTimeMillis() / 1000L
        val triples = longArrayOf(now - 120L, 1200L, 1100L)
        val chunk = WearSync2.encodeChunk(serial, triples, 0, 1, true, 0L,
            false, false, null, null, authoritativeRebuild = true)
        WearSync2.handleChunkNow(chunk, readsLocallyOverride = false, nodeId = "foreign-phone")
        WearSync2.handleChunkNow(chunk, readsLocallyOverride = false, nodeId = null)
        assertTrue(NativeInputs.rebuild.isEmpty())
        assertEquals(listOf(1200, 1200), NativeInputs.history)
        WearSync2.handleChunkNow(chunk, readsLocallyOverride = false, nodeId = companionId)
        assertEquals(listOf(1200), NativeInputs.rebuild)
    }

    @Test fun exactRepresentableLowStockTerminalCanRelayButInvalidForeignAndUnmarkedCannot() {
        val now = System.currentTimeMillis() / 1000L
        fun receive(stock: Long, node: String = companionId, live: Boolean = true, end: Long = now - 60L) {
            val triples = longArrayOf(end - 60L, 144L, 0L, end, stock, 0L)
            val chunk = WearSync2.encodeChunk(serial, triples, 0, 2, true, 0L,
                false, false, null, null, watchLiveEnd = live)
            WearSync2.handleChunkNow(chunk, readsLocallyOverride = false, nodeId = node)
        }
        receive(144L) // actual marked, authenticated low sample
        receive(201L) // ordinary valid terminal
        receive(0L) // invalid final, MUST NOT promote earlier low row
        receive(5520L) // unrepresentable native sentinel
        receive(144L, node = "foreign-phone")
        receive(144L, live = false)
        receive(144L, end = now - 600L)
        assertEquals(listOf(144, 201), NativeInputs.exact)
        assertEquals(listOf(144, 5520, 144, 144, 144), NativeInputs.history)
        assertFalse(SensorOwnershipRuntime.hasRecentLocalReadingAtWireTime(serial, now - 60L, Notify.glucosetimeout))
    }
}
