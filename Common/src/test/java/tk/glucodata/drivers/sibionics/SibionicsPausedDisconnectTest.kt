package tk.glucodata.drivers.sibionics

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Handler
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBluetoothDevice
import tk.glucodata.Applic
import tk.glucodata.Natives
import tk.glucodata.SensorBluetooth
import tk.glucodata.SensorTraceRing
import tk.glucodata.SuperGattCallback
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Exercise the real driver and shared connect scheduler against a fake radio.
 * No storage, algorithm, or glucose output is required for this link-state bug. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SibionicsPausedDisconnectTest.TestApplication::class,
    shadows = [SibionicsPausedDisconnectTest.NativeStub::class,
        SibionicsPausedDisconnectTest.DeviceStub::class, SibionicsPausedDisconnectTest.GattStub::class])
class SibionicsPausedDisconnectTest {
    class TestApplication : Applic() { override fun onCreate() {} }

    @Implements(value = Natives::class, callThroughByDefault = false)
    class NativeStub {
        companion object {
            @JvmStatic @Implementation fun __staticInitializer__() {}
            @JvmStatic @Implementation fun getDeviceAddress(pointer: Long, scanned: Boolean): String = ADDRESS
        }
    }

    @Implements(BluetoothDevice::class)
    class DeviceStub : ShadowBluetoothDevice() {
        @RealObject private lateinit var actual: BluetoothDevice
        @Implementation
        public override fun connectGatt(context: Context, autoConnect: Boolean, callback: BluetoothGattCallback,
            transport: Int): BluetoothGatt = Shadow.newInstanceOf(BluetoothGatt::class.java).also {
                Shadow.extract<GattStub>(it).peer = actual
                opened.add(it)
            }
    }

    @Implements(value = BluetoothGatt::class, callThroughByDefault = false)
    class GattStub {
        lateinit var peer: BluetoothDevice
        val notify = BluetoothGattCharacteristic(SibionicsConstants.CHAR_NOTIFY_FF31,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY, 0).also {
            it.addDescriptor(BluetoothGattDescriptor(SibionicsConstants.CCCD, 0))
        }
        private val write = BluetoothGattCharacteristic(SibionicsConstants.CHAR_WRITE_FF32,
            BluetoothGattCharacteristic.PROPERTY_WRITE, 0)
        private val service = BluetoothGattService(SibionicsConstants.SERVICE_FF30,
            BluetoothGattService.SERVICE_TYPE_PRIMARY).also {
            it.addCharacteristic(notify)
            it.addCharacteristic(write)
        }
        var closes = 0
        var disconnects = 0
        var discoverCalls = 0
        var rssiReads = 0
        val discoverResults = ArrayDeque<Boolean>()
        var discoverFailure: RuntimeException? = null
        var onDiscoverServices: (() -> Unit)? = null
        var onServiceLookup: (() -> Unit)? = null
        var onDescriptorWrite: (() -> Unit)? = null
        val priorities = mutableListOf<Int>()
        @Implementation fun getDevice(): BluetoothDevice = peer
        @Implementation fun getService(uuid: UUID): BluetoothGattService? {
            onServiceLookup?.invoke()
            return service.takeIf { uuid == it.uuid }
        }
        @Implementation fun discoverServices(): Boolean {
            discoverCalls++
            onDiscoverServices?.invoke()
            discoverFailure?.let { throw it }
            return discoverResults.removeFirstOrNull() ?: true
        }
        @Implementation fun readRemoteRssi(): Boolean {
            rssiReads++
            return true
        }
        @Implementation fun requestConnectionPriority(priority: Int): Boolean {
            priorities.add(priority)
            return true
        }
        @Implementation fun setCharacteristicNotification(ch: BluetoothGattCharacteristic, enabled: Boolean): Boolean = true
        @Implementation fun writeDescriptor(descriptor: BluetoothGattDescriptor): Boolean {
            onDescriptorWrite?.invoke()
            return true
        }
        @Implementation fun writeCharacteristic(ch: BluetoothGattCharacteristic): Boolean = true
        @Implementation fun disconnect() { disconnects++ }
        @Implementation fun close() { closes++ }
    }

    companion object {
        private const val ADDRESS = "02:00:00:00:00:01"
        private val opened = LinkedBlockingQueue<BluetoothGatt>()
    }

    private lateinit var driver: SibionicsBleManager
    private val gattField = SuperGattCallback::class.java.getDeclaredField("mBluetoothGatt").apply { isAccessible = true }
    private val pendingField = SuperGattCallback::class.java.getDeclaredField("connectPending").apply { isAccessible = true }
    private val rssiLinkMethod = SibionicsBleManager::class.java
        .getDeclaredMethod("isRssiLinkConnected", BluetoothGatt::class.java)
        .apply { isAccessible = true }
    private fun field(name: String) = SibionicsBleManager::class.java.getDeclaredField(name).apply { isAccessible = true }
    private fun gatt() = gattField.get(driver) as BluetoothGatt?
    private fun phase() = field("phase").get(driver) as SibionicsLinkPhase
    private fun rssiAllowed(gatt: BluetoothGatt) = rssiLinkMethod.invoke(driver, gatt) as Boolean
    private fun drain() = shadowOf((field("handler").get(driver) as Handler).looper).idle()
    private fun advance(delayMs: Long) =
        shadowOf((field("handler").get(driver) as Handler).looper).idleFor(delayMs, TimeUnit.MILLISECONDS)

    @Before fun setUp() {
        Applic.app = RuntimeEnvironment.getApplication() as TestApplication
        opened.clear()
        shadowOf(BluetoothAdapter.getDefaultAdapter()).setEnabled(true)
        SensorBluetooth.blueone = SensorBluetooth()
        driver = SibionicsBleManager("SIBI:SYNTHETICGS1", 1L)
    }

    @After fun tearDown() {
        driver.setPause(true)
        driver.close()
        SensorBluetooth.blueone = null
        opened.clear()
    }

    private fun awaitAttempt(): BluetoothGatt {
        val attempt = opened.poll(5, TimeUnit.SECONDS) ?: error("No new Bluetooth GATT scheduled")
        // The base scheduler holds this monitor until connectGatt's result is stored.
        synchronized(driver) { assertSame(attempt, gatt()) }
        return attempt
    }

    private fun streaming(attempt: BluetoothGatt = run {
        assertTrue(driver.connectDevice(0))
        awaitAttempt()
    }): BluetoothGatt {
        driver.onConnectionStateChange(attempt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        drain()
        driver.onServicesDiscovered(attempt, BluetoothGatt.GATT_SUCCESS)
        val radio = Shadow.extract<GattStub>(attempt)
        driver.onDescriptorWrite(attempt, radio.notify.getDescriptor(SibionicsConstants.CCCD), BluetoothGatt.GATT_SUCCESS)
        // A syntactically valid page starts/refreshes the streaming phase. Empty
        // synthetic payload avoids changing the user's or fixture's medical history.
        emitEmptyPage(attempt)
        drain()
        assertEquals(SibionicsLinkPhase.STREAMING, phase())
        assertTrue(driver.hasLocallyConnectedGatt())
        return attempt
    }

    private fun emitEmptyPage(attempt: BluetoothGatt) {
        val page = byteArrayOf(0xAA.toByte(), 0x55, 9, 0, 0)
        page[4] = SibionicsProtocol.checksum(page, 4)
        driver.onCharacteristicChanged(attempt, Shadow.extract<GattStub>(attempt).notify, page)
    }

    private fun pausedRelease(attempt: BluetoothGatt) {
        // Exactly the two driver calls made by SensorOwnershipRuntime.release.
        driver.setPause(true)
        driver.disconnect()
        assertEquals(1, Shadow.extract<GattStub>(attempt).disconnects)
        driver.onConnectionStateChange(attempt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_DISCONNECTED)
    }

    @Test fun highPriorityIsRequestedOnlyAfterSuccessfulDiscovery() {
        assertTrue(driver.connectDevice(0))
        val a = awaitAttempt()
        driver.onConnectionStateChange(a, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        drain()
        val radio = Shadow.extract<GattStub>(a)
        assertFalse(radio.priorities.contains(BluetoothGatt.CONNECTION_PRIORITY_HIGH))
        driver.onServicesDiscovered(a, BluetoothGatt.GATT_SUCCESS)
        assertTrue(radio.priorities.contains(BluetoothGatt.CONNECTION_PRIORITY_HIGH))
    }

    @Test fun chineseHistoryWithoutTerminalStillRelaxesHighPriority() {
        val a = streaming()
        val radio = Shadow.extract<GattStub>(a)
        assertTrue(radio.priorities.contains(BluetoothGatt.CONNECTION_PRIORITY_HIGH))
        shadowOf((field("handler").get(driver) as Handler).looper).idleFor(6, TimeUnit.SECONDS)
        assertTrue("Chinese streaming data must arm the same priority cap as V120", radio.priorities.contains(BluetoothGatt.CONNECTION_PRIORITY_BALANCED))
        assertSame(a, gatt())
    }

    @Test fun physicalDisconnectWhilePausedClearsFreshStreamingLinkWithoutReconnect() {
        val a = streaming()
        pausedRelease(a)
        drain()
        assertTrue(driver.pauseRequested())
        assertNull(gatt())
        assertEquals(SibionicsLinkPhase.IDLE, phase())
        assertFalse(driver.hasLocallyConnectedGatt())
        assertEquals(0L, field("reconnectDueAtMs").getLong(driver))
        assertFalse(pendingField.getBoolean(driver))
        assertFalse(driver.connectDevice(0))
        assertTrue(opened.isEmpty())
        assertTrue(Shadow.extract<GattStub>(a).closes > 0)

        // Null current GATT must not make a late retired callback look current.
        driver.onConnectionStateChange(a, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        emitEmptyPage(a)
        drain()
        assertNull(gatt())
        assertEquals(SibionicsLinkPhase.IDLE, phase())
        assertTrue(driver.pauseRequested())

        driver.setPause(false)
        assertTrue(driver.connectDevice(0))
        val b = awaitAttempt()
        assertNotSame(a, b)
        streaming(b)
    }

    @Test fun immediateResumeBeforeHandlerCleanupRetiresOldGattAndProtectsReplacement() {
        val a = streaming()
        // The queued connection handler needs this monitor. Holding it reproduces
        // resume immediately after Android's callback, before handler cleanup.
        synchronized(driver) {
            pausedRelease(a)
            driver.setPause(false)
            assertTrue(driver.connectDevice(0))
        }
        val b = awaitAttempt()
        streaming(b)

        // Multiple late callbacks from A must not invalidate B's proof or
        // notification session, even after A's initial cleanup has been processed.
        driver.onConnectionStateChange(a, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        driver.onConnectionStateChange(a, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_DISCONNECTED)
        driver.onConnectionStateChange(a, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        drain()
        assertSame(b, gatt())
        assertEquals(SibionicsLinkPhase.STREAMING, phase())
        assertTrue(driver.hasLocallyConnectedGatt())
        assertEquals(0, Shadow.extract<GattStub>(b).closes)
        assertTrue(opened.isEmpty())
    }

    @Test fun explicitSoftDisconnectClearsSharedProofBeforeRetiredCallback() {
        val a = streaming()
        driver.softDisconnect()
        assertNull(gatt())
        assertNull(SuperGattCallback::class.java.getDeclaredField("locallyConnectedGatt").apply {
            isAccessible = true
        }.get(driver))
        assertTrue(driver.pauseRequested())

        driver.softReconnect()
        val b = awaitAttempt()
        streaming(b)
        driver.onConnectionStateChange(a, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_DISCONNECTED)
        drain()
        assertSame(b, gatt())
        assertTrue(driver.hasLocallyConnectedGatt())
    }

    @Test fun duplicateConnectAgainstFreshStreamingGattStillCoalesces() {
        val a = streaming()
        assertTrue(driver.connectDevice(0))
        drain()
        assertSame(a, gatt())
        assertFalse(pendingField.getBoolean(driver))
        assertTrue(opened.isEmpty())
        assertEquals(0, Shadow.extract<GattStub>(a).closes)
    }

    @Test fun staleGattDoesNotRunPendingServiceDiscoveryAfterDisconnect() {
        assertTrue(driver.connectDevice(0))
        val a = awaitAttempt()
        val radio = Shadow.extract<GattStub>(a)
        driver.onConnectionStateChange(a, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        drain()
        assertEquals(SibionicsLinkPhase.DISCOVERING, phase())
        assertEquals(0, radio.discoverCalls)

        driver.onConnectionStateChange(a, 19, BluetoothProfile.STATE_DISCONNECTED)
        drain()
        advance(1_000L)
        assertEquals(0, radio.discoverCalls)
    }

    @Test fun discoveryRefusalRetriesOnceBeforeSucceeding() {
        assertTrue(driver.connectDevice(0))
        val a = awaitAttempt()
        val radio = Shadow.extract<GattStub>(a)
        radio.discoverResults.addLast(false)
        radio.discoverResults.addLast(true)

        driver.onConnectionStateChange(a, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        drain()
        advance(250L)
        assertEquals(1, radio.discoverCalls)
        assertEquals(SibionicsLinkPhase.DISCOVERING, phase())
        assertSame(a, gatt())

        advance(500L)
        assertEquals(2, radio.discoverCalls)
        assertEquals(SibionicsLinkPhase.DISCOVERING, phase())
        assertSame(a, gatt())
        assertEquals(0, radio.closes)
    }

    @Test fun repeatedDiscoveryRefusalTearsDownAndSchedulesReconnect() {
        assertTrue(driver.connectDevice(0))
        val a = awaitAttempt()
        val radio = Shadow.extract<GattStub>(a)
        radio.discoverResults.addLast(false)
        radio.discoverResults.addLast(false)

        driver.onConnectionStateChange(a, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        drain()
        advance(250L)
        assertEquals(1, radio.discoverCalls)
        assertSame(a, gatt())

        val beforeReconnect = System.currentTimeMillis()
        advance(500L)
        assertEquals(2, radio.discoverCalls)
        assertNull(gatt())
        assertEquals(SibionicsLinkPhase.IDLE, phase())
        assertTrue(radio.closes > 0)
        val reconnectDue = field("reconnectDueAtMs").getLong(driver)
        assertTrue("Expected normal 8s reconnect backoff after repeated refusal", reconnectDue - beforeReconnect >= 7_000L)
    }

    @Test fun discoverySecurityExceptionDoesNotRetryAndUsesNormalBackoff() {
        assertTrue(driver.connectDevice(0))
        val a = awaitAttempt()
        val radio = Shadow.extract<GattStub>(a)
        radio.discoverFailure = SecurityException("missing BLUETOOTH_CONNECT")

        driver.onConnectionStateChange(a, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        drain()
        val before = System.currentTimeMillis()
        advance(250L)
        assertEquals(1, radio.discoverCalls)
        assertNull(gatt())
        assertEquals(SibionicsLinkPhase.IDLE, phase())
        assertTrue(radio.closes > 0)
        val reconnectDue = field("reconnectDueAtMs").getLong(driver)
        assertTrue("Expected normal 8s reconnect backoff on SecurityException", reconnectDue - before >= 7_000L)
        advance(1_000L)
        assertEquals(1, radio.discoverCalls)
    }

    @Test fun acceptedDiscoveryWithoutCallbackLogsStartAndTimesOutSetup() {
        assertTrue(driver.connectDevice(0))
        val a = awaitAttempt()
        val radio = Shadow.extract<GattStub>(a)

        driver.onConnectionStateChange(a, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        drain()
        advance(250L)
        assertEquals(1, radio.discoverCalls)
        assertEquals(SibionicsLinkPhase.DISCOVERING, phase())
        assertTrue(
            SensorTraceRing.snapshot().any {
                it.contains("SibionicsManaged") && it.contains("discoverServices started=true")
            },
        )

        advance(15_000L)
        assertNull(gatt())
        assertEquals(SibionicsLinkPhase.IDLE, phase())
        assertTrue(radio.closes > 0)
        assertTrue(field("reconnectDueAtMs").getLong(driver) > 0L)
        assertTrue(
            SensorTraceRing.snapshot().any {
                it.contains("SibionicsManaged") && it.contains("GATT setup timeout phase=DISCOVERING")
            },
        )
    }

    @Test fun lateServicesDiscoveredFromRetiredGattDoesNotCancelReplacementDiscovery() {
        assertTrue(driver.connectDevice(0))
        val a = awaitAttempt()
        driver.onConnectionStateChange(a, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        drain()
        pausedRelease(a)
        driver.setPause(false)
        assertTrue(driver.connectDevice(0))
        val b = awaitAttempt()
        val radioB = Shadow.extract<GattStub>(b)

        driver.onConnectionStateChange(b, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        drain()
        assertEquals(SibionicsLinkPhase.DISCOVERING, phase())
        assertEquals(0, radioB.discoverCalls)

        driver.onServicesDiscovered(a, BluetoothGatt.GATT_SUCCESS)
        advance(250L)
        assertEquals(1, radioB.discoverCalls)
        assertSame(b, gatt())
        assertEquals(SibionicsLinkPhase.DISCOVERING, phase())
    }

    @Test fun discoveryCallbackSerializesLookupAndSubscriptionWithGattReplacement() {
        assertTrue(driver.connectDevice(0))
        val a = awaitAttempt()
        val radio = Shadow.extract<GattStub>(a)
        driver.onConnectionStateChange(a, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        drain()
        advance(250L)

        // The replacement connect uses this same monitor. Check at the precise
        // boundaries where an old callback could otherwise overwrite its phase.
        var lookedUpService = false
        var subscribed = false
        radio.onServiceLookup = {
            assertTrue("Service lookup must hold the GATT replacement monitor", Thread.holdsLock(driver))
            lookedUpService = true
        }
        radio.onDescriptorWrite = {
            assertTrue("Subscription must hold the GATT replacement monitor", Thread.holdsLock(driver))
            assertSame(a, gatt())
            assertEquals(SibionicsLinkPhase.ENABLING_NOTIFY, phase())
            subscribed = true
        }
        driver.onServicesDiscovered(a, BluetoothGatt.GATT_SUCCESS)
        assertTrue(lookedUpService)
        assertTrue(subscribed)
    }

    @Test fun refusalOnSupersededGattDoesNotTearDownReplacementConnection() {
        assertTrue(driver.connectDevice(0))
        val a = awaitAttempt()
        val radioA = Shadow.extract<GattStub>(a)
        radioA.discoverResults.addLast(false)
        radioA.discoverResults.addLast(false)

        driver.onConnectionStateChange(a, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        drain()
        advance(250L)
        assertEquals(1, radioA.discoverCalls)

        // Simulate disconnect + resume replacing `a` with `b` while the second
        // discoverServices() call on `a` is returning false.
        var replacement: BluetoothGatt? = null
        radioA.onDiscoverServices = {
            pausedRelease(a)
            driver.setPause(false)
            assertTrue(driver.connectDevice(0))
            replacement = awaitAttempt()
        }

        advance(500L)
        val b = requireNotNull(replacement)
        assertEquals(2, radioA.discoverCalls)
        assertSame(b, gatt())
        assertEquals(SibionicsLinkPhase.CONNECTING, phase())
        assertEquals(0, Shadow.extract<GattStub>(b).closes)
        assertEquals(0L, field("reconnectDueAtMs").getLong(driver))
    }

    @Test fun rssiPollingIsSuppressedDuringSetupAndAllowedWhileStreaming() {
        assertTrue(driver.connectDevice(0))
        val a = awaitAttempt()
        driver.onConnectionStateChange(a, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        drain()
        assertEquals(SibionicsLinkPhase.DISCOVERING, phase())
        assertFalse(rssiAllowed(a))

        driver.onServicesDiscovered(a, BluetoothGatt.GATT_SUCCESS)
        assertEquals(SibionicsLinkPhase.ENABLING_NOTIFY, phase())
        assertFalse(rssiAllowed(a))

        val radio = Shadow.extract<GattStub>(a)
        driver.onDescriptorWrite(a, radio.notify.getDescriptor(SibionicsConstants.CCCD), BluetoothGatt.GATT_SUCCESS)
        emitEmptyPage(a)
        drain()
        assertEquals(SibionicsLinkPhase.STREAMING, phase())
        assertTrue(rssiAllowed(a))
    }

    @Test fun connectionParamsUpdatesLogCurrentGattAndIgnoreStaleGatt() {
        assertTrue(driver.connectDevice(0))
        val a = awaitAttempt()
        driver.onConnectionStateChange(a, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        drain()

        driver.onConnectionUpdated(a, 12, 0, 500, BluetoothGatt.GATT_SUCCESS)
        val afterCurrent = SensorTraceRing.snapshot()
        assertTrue(
            afterCurrent.any {
                it.contains("SibionicsManaged") &&
                    it.contains("conn params interval=12 latency=0 timeout=500 status=0 phase=DISCOVERING")
            },
        )

        val stale = Shadow.newInstanceOf(BluetoothGatt::class.java)
        driver.onConnectionUpdated(stale, 80, 4, 600, BluetoothGatt.GATT_SUCCESS)
        val afterStale = SensorTraceRing.snapshot()
        assertFalse(afterStale.any { it.contains("conn params interval=80 latency=4 timeout=600") })
    }
}
