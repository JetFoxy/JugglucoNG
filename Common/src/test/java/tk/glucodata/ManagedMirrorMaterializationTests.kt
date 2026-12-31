package tk.glucodata

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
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
import tk.glucodata.drivers.ManagedSensorUiFamily
import tk.glucodata.drivers.sibionics.SibionicsBleManager
import tk.glucodata.drivers.sibionics.SibionicsRegistry

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = NativeHistoryTestApplication::class,
    shadows = [ManagedMirrorMaterializationNative::class])
@ConscryptMode(ConscryptMode.Mode.OFF)
class ManagedMirrorMaterializationTests {
    private val app get() = RuntimeEnvironment.getApplication() as Applic
    private val sensor = ManagedMirrorMaterializationNative.sensor
    private lateinit var holder: SensorBluetooth
    private var oldHolder: SensorBluetooth? = null
    private var oldApp: Applic? = null
    private var oldRoster = emptyList<SuperGattCallback>()

    @Before fun init() {
        oldHolder = SensorBluetooth.blueone
        oldApp = Applic.app
        oldRoster = SensorBluetooth.mygatts().toList()
        Applic.app = app
        SensorBluetooth.gattcallbacks.clear()
        holder = SensorBluetooth()
        SensorBluetooth.blueone = holder
        ManagedMirrorMaterializationNative.reset()
        SensorIdentity.invalidateCaches()
    }

    @After fun finish() {
        SensorBluetooth.gattcallbacks.forEach { it.free() }
        SensorBluetooth.gattcallbacks.clear()
        SensorBluetooth.gattcallbacks.addAll(oldRoster)
        SensorBluetooth.blueone = oldHolder
        Applic.app = oldApp
        SensorIdentity.invalidateCaches()
    }

    private fun provision(): Boolean {
        val registry = SibionicsRegistry
        val setup = registry.localHandoffSetup(app, sensor)
        val record = "$sensor|12:23:34:45:56:67|test|${setup.variant.id}|${setup.shortCode}||"
        val wire = JSONObject().put("version", 1).put("takeover", true).put("refresh", true)
            .put("managedSensorId", sensor).put("entries", JSONArray().put(JSONObject()
                .put("prefs", "tk.glucodata_preferences").put("key", registry.HANDOFF_RECORDS_KEY)
                .put("type", "stringSet").put("value", JSONArray(listOf(record))))).toString().toByteArray()
        return ManagedSensorHandoff.applyIncomingForDirect(app, wire, sensor)
    }

    private fun mirror(): SuperGattCallback =
        holder.getGattCallback(ManagedMirrorMaterializationNative.short, 41L).also {
            assertTrue(it is Libre2GattCallback)
            SensorBluetooth.gattcallbacks.add(it)
        }

    @Test fun historyBeforeSetupReplacesOnlyTheGenericMirrorAndDoesNotDialBeforeTheRoute() {
        val placeholder = mirror()
        val unrelated = holder.getGattCallback("OTHERLIBRE2", 99L).also {
            SensorBluetooth.gattcallbacks.add(it)
        }
        assertTrue(provision())
        val roster = SensorBluetooth.mygatts()
        val actual = roster.first { SensorIdentity.matches(it.SerialNumber, sensor) }
        assertTrue(actual is SibionicsBleManager)
        assertEquals("12:23:34:45:56:67", actual.mActiveDeviceAddress)
        assertSame(unrelated, roster[1])
        assertEquals(2, roster.size)
        assertEquals(listOf(41L), ManagedMirrorMaterializationNative.freed)
        assertEquals(0L, placeholder.dataptr)
        assertEquals(0L, actual.dataptr) // managed driver owns native mirror writes itself
        assertFalse(holder.bluetoothStarted)
        assertFalse(actual.connectScheduled())
        // Repeated setup materialization must neither replace the real driver nor free another wrapper.
        SensorBluetooth.ensurePersistedManagedCallbacks()
        assertSame(actual, SensorBluetooth.mygatts()[0])
        assertEquals(listOf(41L), ManagedMirrorMaterializationNative.freed)
    }

    @Test fun aProvisionedNativeCollectorCannotBeReplacedByALooseManagedAlias() {
        ManagedMirrorMaterializationNative.isShell = false
        val live = mirror()
        assertTrue(provision())
        assertSame(live, SensorBluetooth.mygatts().single())
        assertEquals(41L, live.dataptr)
        assertTrue(ManagedMirrorMaterializationNative.freed.isEmpty())
    }

    @Test fun aStaleOrUnrelatedNativePointerCannotAuthorizeReplacementEvenWithMatchingSerial() {
        ManagedMirrorMaterializationNative.pointerIndex = 99
        val unrelated = mirror()
        assertTrue(provision())
        assertSame(unrelated, SensorBluetooth.mygatts().single())
        assertEquals(41L, unrelated.dataptr)
        assertTrue(ManagedMirrorMaterializationNative.freed.isEmpty())
    }

    @Test fun earlierRosterRemovalDuringConstructionCannotOverwriteAnotherDriver() {
        val earlier = holder.getGattCallback("EARLIER", 98L).also { SensorBluetooth.gattcallbacks.add(it) }
        val old = mirror()
        val later = holder.getGattCallback("LATER", 99L).also { SensorBluetooth.gattcallbacks.add(it) }
        ManagedMirrorMaterializationNative.beforeManagedConstruction = {
            // A legacy registry's direct COW-list mutation does not take the outer roster monitor.
            assertTrue(SensorBluetooth.gattcallbacks.remove(earlier))
            earlier.free()
        }
        assertTrue(provision())
        assertEquals(2, SensorBluetooth.mygatts().size)
        assertTrue(SensorBluetooth.mygatts()[0] is SibionicsBleManager)
        assertSame(later, SensorBluetooth.mygatts()[1])
        assertEquals(99L, later.dataptr)
        assertEquals(0L, old.dataptr)
        assertEquals(listOf(98L, 41L), ManagedMirrorMaterializationNative.freed)
    }

    @Test fun removalOfTheTargetDuringConstructionMustNotInstallAStaleReplacement() {
        val old = mirror()
        val later = holder.getGattCallback("LATER", 99L).also { SensorBluetooth.gattcallbacks.add(it) }
        ManagedMirrorMaterializationNative.beforeManagedConstruction = {
            assertTrue(SensorBluetooth.gattcallbacks.remove(old))
            old.free()
        }
        assertTrue(provision())
        assertSame(later, SensorBluetooth.mygatts().single())
        assertTrue(ManagedMirrorMaterializationNative.freed.none { it == later.dataptr })
        assertEquals(listOf(41L), ManagedMirrorMaterializationNative.freed)
    }

    @Test fun nativeRebindDuringConstructionInvalidatesTheOriginalReplacementProof() {
        val old = mirror()
        ManagedMirrorMaterializationNative.beforeManagedConstruction = {
            // Model a legacy native rebind at the factory boundary. The original
            // credential-free slot proof cannot authorize replacing the new data.
            Natives.freedataptr(old.dataptr)
            old.dataptr = 97L
        }
        assertTrue(provision())
        assertSame(old, SensorBluetooth.mygatts().single())
        assertEquals(97L, old.dataptr)
        assertEquals(listOf(41L), ManagedMirrorMaterializationNative.freed)
    }

    @Test fun staleReplacementMustNotFreeTheBorrowedNativeWrapperOfARetiringDriver() {
        val native = ManagedMirrorMaterializationNative
        val old = Libre2GattCallback(native.aidexShort, 41L)
        SensorBluetooth.gattcallbacks.add(old)
        app.getSharedPreferences("tk.glucodata_preferences", Context.MODE_PRIVATE).edit()
            .putStringSet("aidex_sensors", setOf(native.aidex)).commit()
        native.pointerIndex = 6
        native.allowedFamily = ManagedSensorUiFamily.AIDEX
        native.constructionPointer = 41L
        native.beforeManagedConstruction = {
            // The real AiDEX constructor was given the same native stream pointer.
            // A direct COW-list retire can detach the old callback, but its free()
            // cannot finish until the factory leaves the callback lifetime monitor.
            assertTrue(Thread.holdsLock(old))
            assertTrue(SensorBluetooth.gattcallbacks.remove(old))
        }
        holder.addPersistedManagedCallbacks()
        assertTrue(SensorBluetooth.mygatts().isEmpty())
        assertEquals(41L, old.dataptr)
        assertTrue(native.freed.isEmpty())
        old.free()
        assertEquals(listOf(41L), native.freed)
    }

    @Test fun pointerSharedAtStartRemainsBorrowedIfItsOtherOwnerIsRemovedDuringSetup() {
        val old = mirror()
        val keeper = object : SuperGattCallback("UNRELATED", 41L, 0) {}
        SensorBluetooth.gattcallbacks.add(keeper)
        ManagedMirrorMaterializationNative.beforeManagedConstruction = {
            assertTrue(SensorBluetooth.gattcallbacks.remove(keeper))
        }
        assertTrue(provision())
        assertTrue(SensorBluetooth.mygatts().single() is SibionicsBleManager)
        assertEquals(0L, old.dataptr)
        assertEquals(41L, keeper.dataptr)
        assertTrue(ManagedMirrorMaterializationNative.freed.isEmpty())
        keeper.free()
        assertEquals(listOf(41L), ManagedMirrorMaterializationNative.freed)
    }

    @Test fun replacementDoesNotFreeAWrapperKeptByAnotherCallback() {
        val old = mirror()
        val keeper = object : SuperGattCallback("UNRELATED", 41L, 0) {}
        SensorBluetooth.gattcallbacks.add(keeper)
        assertTrue(provision())
        assertTrue(SensorBluetooth.mygatts()[0] is SibionicsBleManager)
        assertEquals(0L, old.dataptr)
        assertSame(keeper, SensorBluetooth.mygatts()[1])
        assertEquals(41L, keeper.dataptr)
        assertTrue(ManagedMirrorMaterializationNative.freed.isEmpty())
    }

    @Test fun aDifferentDriverIsNeverReplacedEvenWhenItsNativeSlotLooksLikeAShell() {
        val existing = object : SuperGattCallback(ManagedMirrorMaterializationNative.short, 41L, 0) {}
        SensorBluetooth.gattcallbacks.add(existing)
        assertTrue(provision())
        assertSame(existing, SensorBluetooth.mygatts().single())
        assertTrue(ManagedMirrorMaterializationNative.freed.isEmpty())
    }

    @Test fun existingLocalReadingProtectsEvenAShellLookingCallback() {
        val live = mirror()
        live.charcha[0] = 123456L
        assertTrue(provision())
        assertSame(live, SensorBluetooth.mygatts().single())
        assertTrue(ManagedMirrorMaterializationNative.freed.isEmpty())
    }
}

@Implements(value = Natives::class, callThroughByDefault = false)
class ManagedMirrorMaterializationNative {
    companion object {
        const val sensor = "SIBI:123ABC45678"
        const val short = "123ABC45678"
        const val aidexShort = "SYNTHAIDEX1"
        const val aidex = "X-$aidexShort"
        var allowedFamily = ManagedSensorUiFamily.SIBIONICS
        var constructionPointer = 0L
        var isShell = true
        var pointerIndex = 5
        val freed = mutableListOf<Long>()
        var beforeManagedConstruction: (() -> Unit)? = null
        fun reset() {
            isShell = true; pointerIndex = 5; freed.clear(); beforeManagedConstruction = null
            allowedFamily = ManagedSensorUiFamily.SIBIONICS; constructionPointer = 0L
        }
        @JvmStatic @Implementation fun getDeviceAddress(ptr: Long, getnew: Boolean): String? {
            if (ptr == constructionPointer) {
                val action = beforeManagedConstruction
                beforeManagedConstruction = null
                action?.invoke()
            }
            return null
        }
        @JvmStatic @Implementation fun __staticInitializer__() {}
        @JvmStatic @Implementation fun getLibreVersion(ptr: Long) = 2
        @JvmStatic @Implementation fun getSensorIndex(id: String): Int = when(id) {
            sensor, short -> 5
            aidex, aidexShort -> 6
            else -> -1
        }
        @JvmStatic @Implementation fun getdataptr(id: String): Long = if (id == aidex) 41L else 0L
        @JvmStatic @Implementation fun getSensorIndexFromDataPtr(p: Long): Int = if (p == 41L) pointerIndex else -1
        @JvmStatic @Implementation fun resolveFullSensorName(id: String): String? = when(id) {
            sensor, short -> sensor
            aidex, aidexShort -> aidex
            else -> null
        }
        @JvmStatic @Implementation fun isManagedMirrorPlaceholder(ptr: Long, familyCode: Int): Boolean =
            isShell && ptr == 41L && familyCode == allowedFamily.nativeCode
        @JvmStatic @Implementation fun freedataptr(ptr: Long) { if (ptr != 0L) freed += ptr }
        @JvmStatic @Implementation fun activeSensors() = emptyArray<String>()
    }
}
