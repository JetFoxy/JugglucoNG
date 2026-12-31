package tk.glucodata.drivers

import tk.glucodata.Applic
import android.content.Context
import tk.glucodata.Log
import tk.glucodata.SensorIdentity
import tk.glucodata.SuperGattCallback
import tk.glucodata.drivers.aidex.AiDexManagedSensorIdentityAdapter
import tk.glucodata.drivers.api.ApiGlucoseSourceIdentityAdapter
import tk.glucodata.drivers.anytime.AnytimeManagedSensorIdentityAdapter
import tk.glucodata.drivers.icanhealth.ICanHealthManagedSensorIdentityAdapter
import tk.glucodata.drivers.libre3.Libre3IdentityAdapter
import tk.glucodata.drivers.medtrum.MedtrumIdentityAdapter
import tk.glucodata.drivers.mq.MQManagedSensorIdentityAdapter
import tk.glucodata.drivers.ottai.OttaiManagedSensorIdentityAdapter
import tk.glucodata.drivers.sibionics.SibionicsManagedSensorIdentityAdapter
import tk.glucodata.drivers.nightscout.NightscoutFollowerIdentityAdapter

object ManagedSensorIdentityRegistry {
    private const val TAG = "ManagedSensorIdentity"

    val all: List<ManagedSensorIdentityAdapter> = listOf(
        AiDexManagedSensorIdentityAdapter,
        AnytimeManagedSensorIdentityAdapter,
        ICanHealthManagedSensorIdentityAdapter,
        MQManagedSensorIdentityAdapter,
        MedtrumIdentityAdapter,
        Libre3IdentityAdapter,
        OttaiManagedSensorIdentityAdapter,
        SibionicsManagedSensorIdentityAdapter,
        NightscoutFollowerIdentityAdapter,
        tk.glucodata.share.lumiflex.LumiflexFollowerRegistry,
        ApiGlucoseSourceIdentityAdapter,
    )

    private fun orderedAdapters(sensorId: String?, context: Context?): Sequence<ManagedSensorIdentityAdapter> {
        val normalized = sensorId?.trim().takeIf { !it.isNullOrEmpty() }
        if (normalized == null || context == null) {
            return all.asSequence()
        }
        val preferred = all.filter { adapter -> adapter.hasPersistedManagedRecord(normalized) }
        if (preferred.isEmpty()) {
            return all.asSequence()
        }
        return sequence {
            preferred.forEach { yield(it) }
            all.forEach { adapter ->
                if (!preferred.contains(adapter)) {
                    yield(adapter)
                }
            }
        }
    }

    /**
     * The family whose persisted record owns [sensorId], or null when no
     * adapter claims it. Reads only the adapters' own records: no driver needs
     * to be running, and no SensorBluetooth lock is taken, so this is safe on
     * the reading broadcast path.
     */
    @JvmStatic
    fun resolvePersistedFamily(sensorId: String?): ManagedSensorUiFamily? {
        val normalized = sensorId?.trim().takeIf { !it.isNullOrEmpty() } ?: return null
        return all.firstOrNull { adapter ->
            runCatching { adapter.hasPersistedManagedRecord(normalized) }.getOrDefault(false)
        }?.uiFamily
    }

    /** Persisted-only display identity recovery; safe under the selection write lock. */
    fun resolvePromotedDisplaySelection(context: Context?, sensorId: String?): String? =
        all.mapNotNull { it.resolvePromotedDisplaySelection(context, sensorId) }
            .distinct().singleOrNull()

    fun persistedSensorIds(context: Context): List<String> =
        all.asSequence()
            .flatMap { it.persistedSensorIds(context).asSequence() }
            .distinct()
            .toList()

    /** Prove this native slot belongs to the exact managed record, not another
     * sensor accepted by the display/suffix alias matcher. No stream acquisition. */
    fun exactPersistedNativeFamily(sensorId: String, nativeIndex: Int): ManagedSensorUiFamily? {
        if (nativeIndex < 0) return null
        val owner = all.singleOrNull { adapter ->
            adapter.hasPersistedManagedRecord(sensorId) &&
                adapter.resolveCanonicalSensorId(sensorId).equals(sensorId, ignoreCase = true)
        } ?: return null
        val expectedNames = listOfNotNull(sensorId, owner.resolveNativeSensorName(sensorId)) +
            owner.resolveNativeHistorySensorNames(sensorId)
        return owner.uiFamily.takeIf {
            expectedNames.any { name ->
                tk.glucodata.Natives.resolveFullSensorName(name).equals(name, ignoreCase = true) &&
                    tk.glucodata.Natives.getSensorIndex(name) == nativeIndex
            }
        }
    }

    fun createManagedCallback(context: Context, sensorId: String, dataptr: Long): SuperGattCallback? =
        orderedAdapters(sensorId, context)
            .mapNotNull { it.createManagedCallback(context, sensorId, dataptr) }
            .firstOrNull()

    fun resolveManagedCallbackDataptr(sensorId: String?): Long? =
        orderedAdapters(sensorId, Applic.app)
            .mapNotNull { it.resolveCallbackDataptr(sensorId) }
            .firstOrNull()

    fun resolveManagedNativeSensorName(sensorId: String?): String? =
        orderedAdapters(sensorId, Applic.app)
            .mapNotNull { it.resolveNativeSensorName(sensorId) }
            .firstOrNull { it.isNotBlank() }

    fun isExternallyManagedBleSensor(sensorId: String?): Boolean =
        orderedAdapters(sensorId, Applic.app).any { it.isExternallyManagedBleSensor(sensorId) }

    fun usesNativeDirectStreamShell(sensorId: String?): Boolean =
        orderedAdapters(sensorId, Applic.app).any { it.usesNativeDirectStreamShell(sensorId) }

    fun hasNativeSensorBacking(sensorId: String?): Boolean? =
        orderedAdapters(sensorId, Applic.app)
            .mapNotNull { it.hasNativeSensorBacking(sensorId) }
            .firstOrNull()

    fun shouldUseNativeHistorySync(sensorId: String?): Boolean? =
        orderedAdapters(sensorId, Applic.app)
            .mapNotNull { it.shouldUseNativeHistorySync(sensorId) }
            .firstOrNull()

    fun removePersistedSensor(context: Context, sensorId: String?) {
        val normalized = sensorId?.trim().takeIf { !it.isNullOrEmpty() }
        if (normalized != null) {
            val exactOwners = all.filter { adapter ->
                adapter.persistedSensorIds(context).any { it.equals(normalized, ignoreCase = true) }
            }
            val owners = if (exactOwners.isNotEmpty()) {
                exactOwners
            } else {
                all.filter { it.hasPersistedManagedRecord(normalized) }
            }
            when (owners.size) {
                0 -> Unit
                1 -> owners.single().removePersistedSensor(context, normalized)
                else -> Log.e(
                    TAG,
                    "Refusing ambiguous persisted sensor removal for $normalized: " +
                        owners.joinToString { it.javaClass.simpleName }
                )
            }
            // Refused or incomplete removal must not turn a persisted
            // phone-prepared standby lane into an independent local collector.
            if (Applic.isWearable && owners.size <= 1 && resolvePersistedFamily(normalized) == null) {
                tk.glucodata.WearDirectSetup.forgetPreparedLane(context, normalized)
            }
        }
        ManagedSensorViewModeStore.clear(context, sensorId)
        SensorIdentity.invalidateCaches()
        // Removals never propagated to the watch: its handoff-synced record
        // kept the sensor listed as "Connected" and hijacked current selection.
        tk.glucodata.WearSync2.pushRemoval(sensorId)
    }
}
