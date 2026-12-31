package tk.glucodata

import android.content.Context
import android.content.SharedPreferences
import tk.glucodata.drivers.aidex.native.protocol.AiDexPairKeyBackup
import java.nio.charset.StandardCharsets
import java.util.LinkedHashSet
import org.json.JSONArray
import org.json.JSONObject
import tk.glucodata.drivers.ManagedSensorIdentityRegistry
import tk.glucodata.drivers.icanhealth.ICanHealthConstants
import tk.glucodata.drivers.icanhealth.ICanHealthRegistry
import tk.glucodata.drivers.medtrum.MedtrumPersistence
import tk.glucodata.drivers.medtrum.MedtrumRegistry
import tk.glucodata.drivers.sibionics.SibionicsConstants
import tk.glucodata.drivers.sibionics.SibionicsRegistry
import tk.glucodata.drivers.sibionics.SibionicsBleManager

object ManagedSensorHandoff {
    private const val LOG_ID = "ManagedSensorHandoff"
    private const val VERSION = 1
    private const val STANDBY_VERSION = 2
    private const val MAIN_PREFS = "tk.glucodata_preferences"
    private const val AIDEX_NATIVE_PREFS = "AiDexNativePrefs"
    private val aidexCheckpointPrefixes = listOf(
        "historyRawNextIndex_", "historyBriefNextIndex_", "historyFallbackIndex_", "historyFallbackGlucose_",
    )
    // Redundant AiDex PAIR-key vault. Carrying it lets the receiving device (e.g. the watch)
    // stream from the sensor unbonded on the saved key, instead of pairing from scratch.
    private const val AIDEX_PAIR_KEY_PRIMARY_PREFS = "AiDexPairKeysPrimary"
    private const val AIDEX_PAIR_KEY_RECOVERY_PREFS = "AiDexPairKeysRecovery"
    private const val AIDEX_PAIR_KEY_ENTRY_PREFIX = "pairKey_v1_"
    private const val MEDTRUM_PREFS = MedtrumPersistence.PREFS_NAME
    private const val VIEW_MODE_PREFS = "managed_sensor_view_modes"
    private const val KEY_MANAGED_CURRENT = "managed_current_sensor"

    private val prefsToExport = arrayOf(
        MAIN_PREFS,
        AIDEX_NATIVE_PREFS,
        AIDEX_PAIR_KEY_PRIMARY_PREFS,
        AIDEX_PAIR_KEY_RECOVERY_PREFS,
        VIEW_MODE_PREFS,
    )
    private val aidexPairKeyPrefs = setOf(AIDEX_PAIR_KEY_PRIMARY_PREFS, AIDEX_PAIR_KEY_RECOVERY_PREFS)
    private val managedRecordSetKeys = setOf(
        "aidex_sensors",
        "anytime_sensors",
        "icanhealth_sensors",
        "mq_sensors",
        "ottai_sensors",
        // Sibionics was missing here and below, so a handoff carried nothing at
        // all about a Sibionics sensor: the watch received the takeover, had no
        // record, no auth material and no session state, and sat on "waiting to
        // connect" for good.
        "sibionics_managed_sensors",
    )
    private val managedKeyPrefixes = arrayOf(
        "aidex_",
        "anytime_",
        "icanhealth_",
        "mq_",
        "ottai_",
        "sibionics_",
        "api_glucose_source_",
        "nightscout_follower_",
        "view_mode_",
    )

    @JvmStatic
    fun createOutgoingPayload(context: Context? = Applic.app): ByteArray =
        createOutgoingPayload(context, refresh = false)

    /**
     * @param refresh the receiver already had this sensor's setup and is only
     *   being brought up to date; it skips the full-history request a real
     *   handover needs. Older receivers ignore the key and behave as before.
     */
    fun createOutgoingPayload(context: Context?, refresh: Boolean): ByteArray {
        return createScopedPayload(context, SensorIdentity.resolveMainSensor(), refresh, standby = false)
    }

    /** Capture the selected lane once before asynchronous transfer/route delivery. */
    fun forSelectedSensor(context: Context, target: String, refresh: Boolean = false): ByteArray =
        createScopedPayload(context, target, refresh, standby = false)

    /** Standby setup must not replace the watch's selected sensor. Version 1
     * readers reject this envelope instead of silently selecting its lane. */
    fun createStandbyPayload(context: Context, sensorId: String, refresh: Boolean = true): ByteArray =
        createScopedPayload(context, sensorId, refresh = refresh, standby = true)

    internal fun forAutoSetup(context: Context, sensorId: String, refresh: Boolean, modern: Boolean): ByteArray =
        createScopedPayload(context, sensorId, refresh, standby = modern, autoSetup = true)

    private fun createScopedPayload(
        context: Context?, target: String?, refresh: Boolean, standby: Boolean, autoSetup: Boolean = standby,
    ): ByteArray {
        val ctx = context ?: Applic.app
        val candidates = collectManagedCandidates(target)
        val currentManaged = if (ctx != null && target != null) {
            ManagedSensorIdentityRegistry.persistedSensorIds(ctx).firstOrNull { SensorIdentity.matches(it, target) }
        } else null

        val root = JSONObject()
            .put("version", if (standby) STANDBY_VERSION else VERSION)
            .put("takeover", true)
            .put("managedSensorId", currentManaged ?: JSONObject.NULL)
            .put("refresh", refresh)

        val entries = JSONArray()
        if (ctx != null && candidates.isNotEmpty()) {
            prefsToExport.forEach { prefsName ->
                exportPrefs(ctx, prefsName, candidates, entries, standby, autoSetup)
            }
            exportMedtrumPrefs(ctx, candidates, entries)
        }
        root.put("entries", entries)
        // Libre 3 secrets are sealed with this device's Keystore, so they cannot travel as
        // preference entries; the driver exports them for the watch to seal again.
        if (ctx != null) {
            val libre3 = JSONArray()
            tk.glucodata.drivers.libre3.Libre3Persistence.sensorIds(ctx)
                .filter { id -> candidates.any { SensorIdentity.matches(it, id) } }
                .forEach { id -> tk.glucodata.drivers.libre3.Libre3Persistence.exportForWatch(ctx, id)?.let(libre3::put) }
            if (libre3.length() > 0) root.put("libre3", libre3)
        }
        // A Dexcom has no preferences to carry; its setup is the scan it came from.
        if (target != null) DexcomWatchSetup.attach(root, target)
        // Which namespaces actually travelled is otherwise invisible: a receiver that comes up
        // with no auth material looks exactly like one that was never sent any.
        run {
            val perPrefs = LinkedHashMap<String, Int>()
            for (i in 0 until entries.length()) {
                val name = entries.optJSONObject(i)?.optString("prefs").orEmpty()
                if (name.isNotEmpty()) perPrefs[name] = (perPrefs[name] ?: 0) + 1
            }
            Log.i(LOG_ID, "handoff payload: ${entries.length()} entries $perPrefs candidates=$candidates")
        }
        return root.toString().toByteArray(StandardCharsets.UTF_8)
    }

    internal fun carriesAutoSetup(payload: ByteArray, target: String): Boolean = runCatching {
        val root = JSONObject(payload.decodeToString())
        val managed = root.optString("managedSensorId", "")
        val entries = root.optJSONArray("entries") ?: JSONArray()
        val carriesManaged = SensorIdentity.matches(managed, target) &&
            ((0 until entries.length()).any { entries.optJSONObject(it)?.optString("key") != KEY_MANAGED_CURRENT } ||
                (root.optJSONArray("libre3")?.length() ?: 0) > 0)
        carriesManaged || (SensorIdentity.matches(DexcomWatchSetup.incomingSerial(root), target) && DexcomWatchSetup.carriesSetup(root))
    }.getOrDefault(false)

    @JvmStatic
    fun applyIncoming(context: Context? = Applic.app, data: ByteArray?): Boolean =
        applyIncomingInternal(context, data, directTarget = null)

    /** Called only on the native operations slot for an acknowledged Direct
     * request. Unlike legacy transfer, true means selected setup actually applied. */
    internal fun applyIncomingForDirect(context: Context, data: ByteArray?, target: String): Boolean =
        applyIncomingInternal(context, data, directTarget = target)

    private fun applyIncomingInternal(context: Context?, data: ByteArray?, directTarget: String?): Boolean {
        val requireCompatibleCheckpoint = directTarget != null
        val ctx = context ?: Applic.app ?: return false
        if (data == null) return false
        var newlyPrepared: String? = null
        return runCatching {
            val root = JSONObject(String(data, StandardCharsets.UTF_8))
            val version = root.optInt("version", 0)
            val standby = version == STANDBY_VERSION
            if ((!standby && version != VERSION) || !root.optBoolean("takeover", false)) {
                return@runCatching false
            }
            // Checked here, at apply time, not only when the sender decided to
            // send: once this device reads the sensor its driver state is newer
            // than the copy in flight, and importing it would rewind the
            // sensor's cursors and replay or lose history. A payload can name
            // two sensors, the managed one and a Dexcom, and each is judged on
            // its own.
            val managedSensor = root.optString("managedSensorId", "").trim()
                .takeIf { it.isNotEmpty() && it != "null" }
            val dexcomSerial = DexcomWatchSetup.incomingSerial(root)
            // A standby envelope provisions exactly one secondary without changing selection.
            if (standby && listOfNotNull(managedSensor, dexcomSerial).size != 1) return@runCatching false
            if (directTarget != null) {
                val represented = listOfNotNull(managedSensor, dexcomSerial)
                if (standby || represented.any { !SensorIdentity.matches(it, directTarget) } ||
                    !validateDirectEntries(root, directTarget, represented)
                ) return@runCatching false
                if (represented.isEmpty()) return@runCatching nativeOnlyReceiverReady(root, directTarget).also {
                    if (!it) Log.w(LOG_ID, "Direct setup needs a locally provisioned native sensor on this watch")
                }
                // A singleton Medtrum slot cannot be replaced in uncommitted
                // setup. A later lane may decline, or the phone may cancel.
                val incomingMedtrum = incomingMedtrumSensorId(root.optJSONArray("entries") ?: return@runCatching false)
                val existingMedtrum = MedtrumPersistence.getSensorId(ctx)
                if (incomingMedtrum != null && existingMedtrum.isNotBlank() &&
                    !SensorIdentity.matches(existingMedtrum, incomingMedtrum)) {
                    Log.w(LOG_ID, "Direct setup needs an available Medtrum slot on the watch; existing setup retained")
                    return@runCatching false
                }
                // A proven local stream already has its setup. A connected
                // GATT without a fresh receipt isn't enough for that shortcut.
                if (SensorOwnershipRuntime.hasFreshLocalReadingProof(directTarget)) return@runCatching sibionicsCheckpointReady(ctx, managedSensor ?: directTarget, root.optJSONArray("entries"))
                val directEntries = root.optJSONArray("entries") ?: return@runCatching false
                val carriesManagedSetup = (0 until directEntries.length()).any {
                    directEntries.optJSONObject(it)?.optString("key") != KEY_MANAGED_CURRENT
                } || (root.optJSONArray("libre3")?.length() ?: 0) > 0
                if (managedSensor != null && !carriesManagedSetup && !DexcomWatchSetup.carriesSetup(root)) return@runCatching false
            }
            val parts = handoffToApply(managedSensor, dexcomSerial) { SensorOwnershipRuntime.readsLocally(it) }
            if (parts == null) {
                if (Applic.isWearable && standby && managedSensor != null &&
                    applyLiveSibionicsSelectionFromStandby(ctx, managedSensor, root.optJSONArray("entries"))
                ) {
                    return@runCatching true
                }
                Log.i(LOG_ID, "handoff ignored: already reading ${managedSensor ?: dexcomSerial} here")
                return@runCatching false
            }
            val entries = if (parts.managed) root.optJSONArray("entries") ?: JSONArray() else JSONArray()
            // Older Auto senders included cursors; do not let standby or the
            // legacy refresh reset an existing receiver's local progress.
            val ignoreAutoCheckpoint = directTarget == null && (standby || root.optBoolean("refresh", false))
            val incomingMedtrumId = incomingMedtrumSensorId(entries)
            val localMedtrumId = MedtrumPersistence.getSensorId(ctx).trim().takeIf { it.isNotEmpty() }
            val applyMedtrum = incomingMedtrumId != null && shouldApplyMedtrumHandoff(
                localMedtrumId = localMedtrumId,
                incomingMedtrumId = incomingMedtrumId,
                standby = standby || directTarget != null,
                readsHere = { SensorOwnershipRuntime.readsLocally(it) },
            )
            if (directTarget != null && incomingMedtrumId != null && !applyMedtrum) return@runCatching false
            // A new managed record provisioned from the phone is standby until
            // the route or Auto permits BLE. Do not mark an already-local setup
            // just because a refresh or an unsuccessful request named it.
            if (Applic.isWearable && directTarget != null && parts.managed && managedSensor != null &&
                ManagedSensorIdentityRegistry.resolvePersistedFamily(managedSensor) == null &&
                SensorBluetooth.mygatts().none { it is tk.glucodata.drivers.ManagedBluetoothSensorDriver &&
                    SensorIdentity.matches(it.SerialNumber, managedSensor) }) {
                // Before import: callback materialization (even on restart) must see the provenance.
                if (!WearDirectSetup.rememberPreparedLane(ctx, managedSensor)) return@runCatching false
                newlyPrepared = managedSensor
            }
            if (incomingMedtrumId != null && !applyMedtrum) {
                Log.i(LOG_ID, "handoff skipped Medtrum entries: already reading ${localMedtrumId ?: incomingMedtrumId} here")
            }
            if (applyMedtrum && localMedtrumId != null && !SensorIdentity.matches(localMedtrumId, incomingMedtrumId)) {
                // Switching to another Medtrum transmitter: drop stale archive tracking, retire any
                // running driver, and finish the previous native mirror by ID even when Bluetooth
                // is stopped and gattcallbacks is empty (matching MedtrumRegistry.addSensor).
                MedtrumPersistence.setPendingArchive(ctx, "")
                runCatching { MedtrumRegistry.retireOtherDrivers(incomingMedtrumId) }
                    .onFailure { Log.stack(LOG_ID, "retireOtherMedtrumDrivers", it) }
                runCatching { Natives.finishSensorById(localMedtrumId) }
                    .onFailure { Log.stack(LOG_ID, "finishPreviousMedtrumMirror", it) }
            }
            // Existing GS1 callbacks keep a private in-memory cursor. Transfer the
            // complete checkpoint to that callback, not just its preferences.
            val existingSibi = managedSensor?.takeIf { parts.managed }?.let { sensorId ->
                SensorBluetooth.mygatts()?.filterIsInstance<SibionicsBleManager>()
                    ?.firstOrNull { it.SerialNumber == sensorId }
            }
            val sibiSensor = existingSibi?.SerialNumber ?: managedSensor?.takeIf { parts.managed }
            // A stopped radio has no callback, but its saved GS1 session is still authoritative.
            val existingSibiId = existingSibi?.SerialNumber ?: sibiSensor?.takeIf { id ->
                id.startsWith(SibionicsConstants.MANAGED_PREFIX, ignoreCase = true) &&
                    SibionicsRegistry.persistedRecords(ctx).any { it.sensorId == id &&
                        !it.variant.usesGs1ProProtocol && !it.variant.usesGs3Protocol }
            }
            val sibiKeys = sibiSensor?.let(SibionicsRegistry::handoffCheckpointKeys).orEmpty()
            val sibiFields = sibiSensor?.let { sibionicsCheckpointFields(it, entries, includeRoster = existingSibiId != null) }.orEmpty()
            val deferredImports = if (requireCompatibleCheckpoint && existingSibiId != null) ArrayList<JSONObject>() else null
            fun applyEntry(entry: JSONObject): Boolean {
                if (deferredImports != null) {
                    deferredImports.add(entry)
                    return true
                }
                return importEntry(ctx, entry) || !requireCompatibleCheckpoint
            }
            val iCanEdgeEntries = ArrayList<JSONObject>()
            for (index in 0 until entries.length()) {
                val entry = entries.optJSONObject(index) ?: continue
                if (ignoreAutoCheckpoint && entry.optString("prefs") == AIDEX_NATIVE_PREFS &&
                    isAiDexCheckpointKey(entry.optString("key"))) continue
                if (entry.optString("prefs") == MAIN_PREFS && isICanCoveredEdgeKey(entry.optString("key"))) {
                    iCanEdgeEntries.add(entry)
                    continue
                }
                // Preparing a Direct lane must not select it before the
                // phone actually authorizes the route.
                if ((standby || directTarget != null) && entry.optString("key") == KEY_MANAGED_CURRENT) continue
                if (!applyMedtrum && incomingMedtrumId != null) {
                    val prefsName = entry.optString("prefs")
                    if (prefsName == MEDTRUM_PREFS) continue
                    if (prefsName == MAIN_PREFS &&
                        entry.optString("key") == KEY_MANAGED_CURRENT &&
                        SensorIdentity.matches(entry.optString("value", ""), incomingMedtrumId)
                    ) {
                        continue
                    }
                }
                if (existingSibiId != null && entry.optString("prefs") == MAIN_PREFS &&
                    entry.optString("key") == SibionicsRegistry.HANDOFF_RECORDS_KEY
                ) {
                    val array = entry.optJSONArray("value") ?: continue
                    val records = (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotEmpty) }
                    val unrelated = records.filterNot { SibionicsRegistry.isHandoffRecordFor(existingSibiId, it) }
                    // Do not merge competing versions of the existing setup record.
                    // Preserve the usual import behavior for any unrelated records.
                    if (unrelated.isNotEmpty() && !applyEntry(JSONObject(entry.toString()).put("value", JSONArray(unrelated))))
                        return@runCatching false
                    continue
                }
                if (existingSibiId != null && entry.optString("prefs") == MAIN_PREFS && entry.optString("key") in sibiKeys) continue
                if (!applyEntry(entry)) return@runCatching false
            }
            sibiSensor?.let { sensorId ->
                if (existingSibiId != null) {
                    val checkpoint = SibionicsRegistry.requestedCheckpoint(sensorId, sibiFields)
                    // A partial payload cannot reset omitted optional settings. Auto
                    // refresh has no request generation, so require advancing source evidence.
                    val fullRecord = (sibiFields[SibionicsRegistry.HANDOFF_RECORDS_KEY] as? Set<*>)?.isNotEmpty() == true
                    val explicit = fullRecord && requireCompatibleCheckpoint
                    val autoRefresh = fullRecord && !explicit && (standby || root.optBoolean("refresh", false))
                    val accepted = checkpoint != null && (existingSibi?.stageHandoffCheckpoint(checkpoint, explicit, autoRefresh)
                        ?: SibionicsRegistry.stageHandoffCheckpoint(ctx, sensorId, checkpoint, explicit = explicit, autoRefresh = autoRefresh))
                    if (requireCompatibleCheckpoint && !accepted) return@runCatching false
                    if (accepted && !SibionicsRegistry.learnHandoffProtocol(ctx, sensorId, sibiFields) && requireCompatibleCheckpoint)
                        return@runCatching false
                    if (accepted && !SibionicsRegistry.learnHandoffAddress(ctx, sensorId, sibiFields) && requireCompatibleCheckpoint)
                        return@runCatching false
                } else SibionicsRegistry.incomingCheckpoint(sensorId, sibiFields)?.let {
                    SibionicsRegistry.noteProvisionedPeerCheckpoint(sensorId, it)
                }
            }
            // Legacy imports keep their previous best-effort behavior. For an
            // acknowledged setup, rejection must precede unrelated prefs writes.
            if (deferredImports != null && deferredImports.any { !importEntry(ctx, it) }) return@runCatching false
            if (!applyICanCoveredEdges(ctx, iCanEdgeEntries, directTarget) && requireCompatibleCheckpoint) return@runCatching false
            if (applyMedtrum) {
                val transferredAddr = MedtrumPersistence.getLastBtAddress(ctx).takeIf { it.isNotBlank() }
                runCatching {
                    MedtrumRegistry.findDriver(incomingMedtrumId)?.let { driver ->
                        if (!driver.mActiveDeviceAddress.equals(transferredAddr, ignoreCase = true)) {
                            driver.mActiveDeviceAddress = transferredAddr
                            driver.mActiveBluetoothDevice = null
                        }
                    }
                }.onFailure { Log.stack(LOG_ID, "refreshMedtrumAddress", it) }
            }
            if (parts.managed && !importLibre3(ctx, root.optJSONArray("libre3")) && directTarget != null)
                return@runCatching false
            managedSensor
                ?.takeIf { parts.managed && !standby && directTarget == null }
                ?.takeUnless { incomingMedtrumId != null && !applyMedtrum && SensorIdentity.matches(it, incomingMedtrumId) }
                ?.let { sensorId ->
                    if (!SensorIdentity.hasNativeSensorBacking(sensorId)) {
                        ManagedCurrentSensor.set(sensorId)
                    }
                }
            run {
            val perPrefs = LinkedHashMap<String, Int>()
            for (i in 0 until entries.length()) {
                val name = entries.optJSONObject(i)?.optString("prefs").orEmpty()
                if (name.isNotEmpty()) perPrefs[name] = (perPrefs[name] ?: 0) + 1
            }
                Log.i(LOG_ID, "handoff applied: ${entries.length()} entries $perPrefs")
            }
            val dexcomSetup = parts.dexcom && DexcomWatchSetup.carriesSetup(root)
            if (dexcomSetup && directTarget != null) {
                // We are already on nativeOps: application must finish before
                // the receipt, not be queued behind it.
                val setup = DexcomWatchSetup.applyOnWatch(root, directPreparation = true) ?: return@runCatching false
                SensorIdentity.invalidateCaches()
                requestBacklog(root, mirrorDiscarded = setup == DexcomWatchSetup.Result.SET_UP)
            } else if (dexcomSetup) {
                // Builds a native record and the driver roster, like the netinfo
                // and start handlers, which run one at a time on this slot; run
                // beside them it could overlap a netinfo rebuild. The backlog is
                // asked for after it, so it lands in the record this makes.
                MessageReceiver.runNativeOp("Dexcom setup") {
                    val setup = runCatching { DexcomWatchSetup.applyOnWatch(root) }
                        .onFailure { Log.stack(LOG_ID, "Dexcom setup", it) }.getOrNull()
                    if (setup != null) {
                        SensorIdentity.invalidateCaches()
                        requestBacklog(root, mirrorDiscarded = setup == DexcomWatchSetup.Result.SET_UP)
                    }
                }
            }
            SensorIdentity.invalidateCaches()
            if (!dexcomSetup) requestBacklog(root, mirrorDiscarded = false)
            // The record is now stored, but drivers are only built from storage at Bluetooth
            // start. Without this the receiving device holds the sensor on paper and never
            // opens a connection — no GATT attempt, no broadcast fallback — until the app is
            // restarted, and the claim times out back to the sender.
            SensorBluetooth.ensurePersistedManagedCallbacks()
            directTarget == null || (directSetupReady(ctx, directTarget) &&
                (managedSensor == null || sibionicsCheckpointReady(ctx, managedSensor, entries)))
        }.getOrElse { th ->
            Log.stack(LOG_ID, "applyIncoming", th)
            false
        }.also {
            // If preparation failed before creating a record, nothing was imported.
            newlyPrepared?.takeIf { id -> ManagedSensorIdentityRegistry.resolvePersistedFamily(id) == null }
                ?.let { id -> WearDirectSetup.forgetPreparedLane(ctx, id) }
        }
    }

    /** Generic readiness of the exact selected record. Driver-specific
     * checkpoint validation can additionally veto this in its import path. */
    internal fun directSetupReady(context: Context, target: String): Boolean {
        val canonical = SensorIdentity.canonicalSensorId(target) ?: return false
        fun matchesExact(id: String?) = SensorIdentity.canonicalSensorId(id)?.equals(canonical, ignoreCase = true) == true
        val callback = SensorBluetooth.mygatts().any { matchesExact(it.SerialNumber) }
        val persisted = ManagedSensorIdentityRegistry.persistedSensorIds(context).any(::matchesExact) ||
            runCatching { Natives.activeSensors()?.any(::matchesExact) == true }.getOrDefault(false)
        // If a radio is already active (perhaps for another sensor), the
        // selected lane must have its callback now, not only a preference.
        return if (SensorBluetooth.blueone?.bluetoothStarted == true) callback else persisted || callback
    }

    /** Native-only legacy drivers have no exportable managed setup. A bounded
     * route attempt preserves their previous native sync path, but must never
     * be reported as an applied setup receipt. Require a concrete sender
     * callback for this exact lane, not an empty or malformed managed payload. */
    private fun nativeOnlyEnvelope(root: JSONObject, target: String): Boolean {
        val managed = root.optString("managedSensorId", "").trim()
        if ((managed.isNotEmpty() && managed != "null") || DexcomWatchSetup.incomingSerial(root) != null ||
            DexcomWatchSetup.carriesSetup(root) || root.optInt("version") != VERSION || !root.optBoolean("takeover") ||
            (root.optJSONArray("libre3")?.length() ?: 0) != 0 || !validateDirectEntries(root, target, emptyList())) return false
        val entries = root.optJSONArray("entries") ?: return false
        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: return false
            if (entry.optString("prefs") != VIEW_MODE_PREFS &&
                !(entry.optString("prefs") == MAIN_PREFS && entry.optString("key") == KEY_MANAGED_CURRENT)) return false
        }
        return true
    }

    /** A mirrored history record also has a native pointer and can acquire a
     * Libre callback by elimination. Only the exact native BLE setup, not
     * either of those artifacts, is a preparation receipt. */
    private fun nativeSetup(target: String, receiver: Boolean): Boolean {
        val canonical = SensorIdentity.canonicalSensorId(target) ?: return false
        if (CloneSensorRegistry.isCloneSensor(canonical)) return false
        val kind = runCatching { Natives.wearNativeSetupKind(canonical) }.getOrDefault(0)
        if (kind == 0) return false
        fun hasDriver() = SensorBluetooth.mygatts().any { cb ->
            cb.dataptr != 0L && SensorIdentity.canonicalSensorId(cb.SerialNumber)?.equals(canonical, true) == true &&
                when (cb) {
                    is Libre2GattCallback -> kind == SensorSourceResolver.SENSOR_KIND_LIBRE2
                    is SiGattCallback -> kind == SensorSourceResolver.SENSOR_KIND_SIBIONICS
                    is AccuGattCallback -> kind == SensorSourceResolver.SENSOR_KIND_ACCUCHEK
                    is CareSensAirGattCallback -> kind == SensorSourceResolver.SENSOR_KIND_CARESENS_AIR
                    else -> false
                }
        }
        if (hasDriver()) return true
        if (!receiver) return false
        val one = SensorBluetooth.blueone
        // Cold watch: radio activation will build its roster from active native records.
        // On a running watch materialize the missing callback without starting a scan.
        val active = Natives.activeSensors()?.singleOrNull {
            SensorIdentity.canonicalSensorId(it)?.equals(canonical, true) == true
        } ?: return false
        if (one?.bluetoothStarted != true) return true
        one.prepareNativeCallback(active)
        return hasDriver()
    }

    /** New set lanes require receiver application readiness, not just sender
     * transport. Duplicate receipts revalidate the concrete callback. */
    private fun nativeOnlyReceiverReady(root: JSONObject, target: String): Boolean =
        nativeOnlyEnvelope(root, target) && nativeSetup(target, receiver = true)
    internal fun directReceiptReady(context: Context, data: ByteArray, target: String): Boolean {
        val root = runCatching { JSONObject(data.toString(Charsets.UTF_8)) }.getOrNull() ?: return false
        val managed = root.optString("managedSensorId", "").trim()
        val incomingMedtrum = incomingMedtrumSensorId(root.optJSONArray("entries") ?: return false)
        if (incomingMedtrum != null && !SensorIdentity.matches(MedtrumPersistence.getSensorId(context), incomingMedtrum)) return false
        return if ((managed.isEmpty() || managed == "null") && DexcomWatchSetup.incomingSerial(root) == null)
            nativeOnlyReceiverReady(root, target)
        else directSetupReady(context, target) && sibionicsCheckpointReady(context, managed, root.optJSONArray("entries"))
    }

    internal fun nativeOnlyLegacyRoute(data: ByteArray, target: String): Boolean {
        val root = runCatching { JSONObject(data.toString(Charsets.UTF_8)) }.getOrNull() ?: return false
        return nativeOnlyEnvelope(root, target) && nativeSetup(target, receiver = false)
    }

    private fun validateDirectEntries(root: JSONObject, target: String, represented: List<String>): Boolean {
        val candidates = collectManagedCandidates(target) + represented
        val entries = root.optJSONArray("entries") ?: return false
        val medtrumId = incomingMedtrumSensorId(entries)
        if (medtrumId != null && !SensorIdentity.matches(medtrumId, target)) return false
        for (i in 0 until entries.length()) {
            val entry = entries.optJSONObject(i) ?: return false
            val prefsName = entry.optString("prefs")
            val key = entry.optString("key")
            if (prefsName == MEDTRUM_PREFS) {
                if (medtrumId == null || key !in MedtrumPersistence.HANDOFF_KEYS) return false
                continue
            }
            if (prefsName !in prefsToExport) return false
            val value = when (entry.optString("type")) {
                "string" -> entry.opt("value") as? String ?: return false
                "int", "long", "float" -> entry.opt("value") as? Number ?: return false
                "boolean" -> entry.opt("value") as? Boolean ?: return false
                "stringSet" -> {
                    val array = entry.optJSONArray("value") ?: return false
                    val rows = (0 until array.length()).map { array.opt(it) as? String ?: return false }.toSet()
                    if (key in managedRecordSetKeys && rows.any { row ->
                            candidates.none { SensorIdentity.matches(row.substringBefore('|'), it) }
                        }) return false
                    rows
                }
                else -> return false
            }
            if (!shouldExportKey(key, value, candidates, prefsName)) return false
        }
        val libre3 = root.optJSONArray("libre3")
        if (libre3 != null && (0 until libre3.length()).any {
            !SensorIdentity.matches(libre3.optJSONObject(it)?.optString("sensor"), target)
        }) return false
        return true
    }

    private fun sibionicsCheckpointFields(sensorId: String, entries: JSONArray, includeRoster: Boolean): Map<String, Any> {
        val keys = SibionicsRegistry.handoffCheckpointKeys(sensorId)
        val fields = HashMap<String, Any>()
        for (index in 0 until entries.length()) {
            val entry = entries.optJSONObject(index) ?: continue
            if (entry.optString("prefs") != MAIN_PREFS) continue
            val key = entry.optString("key")
            if (includeRoster && key == SibionicsRegistry.HANDOFF_RECORDS_KEY) {
                val array = entry.optJSONArray("value") ?: continue
                fields[key] = (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotEmpty) }
                    .filter { SibionicsRegistry.isHandoffRecordFor(sensorId, it) }.toSet()
            } else if (key in keys) {
                when (entry.optString("type")) {
                    "int" -> fields[key] = entry.optInt("value")
                    "long" -> fields[key] = entry.optLong("value")
                    "string" -> fields[key] = entry.optString("value")
                    "float" -> fields[key] = entry.optDouble("value").toFloat()
                    "boolean" -> fields[key] = entry.optBoolean("value")
                }
            }
        }
        return fields
    }

    private fun applyLiveSibionicsSelectionFromStandby(
        context: Context,
        sensorId: String,
        entries: JSONArray?,
    ): Boolean {
        if (entries == null || !sensorId.startsWith(SibionicsConstants.MANAGED_PREFIX, ignoreCase = true)) {
            return false
        }
        val activeDriver = SensorBluetooth.mygatts()?.filterIsInstance<SibionicsBleManager>()
            ?.firstOrNull { it.SerialNumber == sensorId } ?: return false
        val fields = sibionicsCheckpointFields(sensorId, entries, includeRoster = true)
        val incoming = SibionicsRegistry.requestedCheckpoint(sensorId, fields) ?: return false
        val local = SibionicsRegistry.localHandoffSetup(context, sensorId)
        if (!incoming.setup.sameIdentity(local) ||
            incoming.setup.probeCode != local.probeCode ||
            incoming.setup.sensitivity != local.sensitivity ||
            incoming.setup.selection == local.selection
        ) {
            return false
        }
        return activeDriver.applyPhoneAlgorithmSelection(incoming.setup.selection)
    }

    /** Narrow checkpoint revalidation for acknowledged setup retries. Other
     * families still use their existing generic readiness checks. */
    internal fun sibionicsCheckpointReady(context: Context, sensorId: String, entries: JSONArray?): Boolean {
        if (!sensorId.startsWith(tk.glucodata.drivers.sibionics.SibionicsConstants.MANAGED_PREFIX, ignoreCase = true)) return true
        val record = SibionicsRegistry.persistedRecords(context).singleOrNull { it.sensorId == sensorId } ?: return false
        if (record.variant.usesGs1ProProtocol || record.variant.usesGs3Protocol) return true
        return entries != null && SibionicsRegistry.handoffPreparationReady(context, sensorId,
            sibionicsCheckpointFields(sensorId, entries, includeRoster = true))
    }

    private fun importLibre3(context: Context, sensors: JSONArray?): Boolean {
        if (sensors == null) return true
        var applied = true
        for (i in 0 until sensors.length()) {
            val json = sensors.optJSONObject(i)
            val id = json?.let { runCatching { tk.glucodata.drivers.libre3.Libre3Persistence.importFromPhone(context, it) }
                .onFailure { Log.stack(LOG_ID, "Libre 3 handoff", it) }.getOrNull() }
            if (id == null) {
                applied = false
                continue
            }
            // A driver already running here picks up the new pairing; otherwise the
            // ensurePersistedManagedCallbacks() below builds one.
            tk.glucodata.drivers.libre3.Libre3Registry.findDriver(id)?.onNfcRecordUpdated()
            Log.i(LOG_ID, "Libre 3 $id received")
        }
        return applied
    }

    /**
     * @param mirrorDiscarded the Dexcom setup may have moved this device's mirrored copy of
     *   the sensor aside, which leaves nothing but what the sender serves now; it serves the
     *   full horizon again at once instead of waiting out its spacing between full serves.
     */
    private fun requestBacklog(root: JSONObject, mirrorDiscarded: Boolean) {
        // Ask the sender for its backlog now. A full-horizon serve is otherwise throttled
        // to its own schedule, so a device could take a sensor over holding only the last
        // few minutes and wait minutes for the rest — while the sender had all of it and
        // the Data Layer was idle.
        // Explicit Direct handoff retains the existing AiDex cursor transfer.
        // Auto setup never takes over a receiver's download progress: this
        // asynchronous request cannot prove which offsets it durably holds.
        // A refresh of setup this device already had needs no backlog.
        if (root.optBoolean("refresh", false) && !mirrorDiscarded) return
        runCatching { WearSync2.requestSync(deep = true, force = mirrorDiscarded) }
            .onFailure { Log.stack(LOG_ID, "handoff deep sync request", it) }
    }

    private fun collectManagedCandidates(target: String?): Set<String> {
        val out = LinkedHashSet<String>()
        fun add(id: String?) {
            id?.trim()?.takeIf { it.isNotEmpty() }?.let { sensorId ->
                out.add(sensorId)
                out.add(SensorIdentity.resolveAppSensorId(sensorId) ?: sensorId)
                out.add(SensorIdentity.resolveNativeSensorName(sensorId) ?: sensorId)
                out.add(SensorIdentity.resolveRoomStorageSensorId(sensorId) ?: sensorId)
                SensorIdentity.resolveNativeHistorySensorNames(sensorId).forEach(out::add)
            }
        }

        add(target)
        return out
    }

    private fun isAiDexCheckpointKey(key: String) = aidexCheckpointPrefixes.any { key.startsWith(it) }

    private fun exportPrefs(
        context: Context,
        prefsName: String,
        candidates: Set<String>,
        entries: JSONArray,
        standby: Boolean,
        autoSetup: Boolean,
    ) {
        val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        prefs.all.forEach { (key, value) ->
            if (standby && key == KEY_MANAGED_CURRENT) return@forEach
            // Auto provisions identity and setup, not download progress: even a
            // fresh source receipt doesn't prove the receiver durably has its history.
            if (autoSetup && prefsName == AIDEX_NATIVE_PREFS && isAiDexCheckpointKey(key)) return@forEach
            if (shouldExportKey(key, value, candidates, prefsName)) {
                // A roster key may contain several sessions. Only send the
                // records for the lane guarded by the receiver's ownership proof.
                val scoped = if (key in managedRecordSetKeys && value is Set<*>) {
                    value.filterIsInstance<String>().filter { recordMatchesCandidate(it, candidates) }.toSet()
                } else value
                entries.put(encodeEntry(prefsName, key, scoped))
            }
        }
    }

    /**
     * Medtrum keeps its single active transmitter in a dedicated SharedPreferences file
     * whose keys do not contain the sensor serial. Export all six transferable keys
     * together whenever the persisted transmitter matches [candidates] so the watch
     * receives serial, MAC address, auth dialect, and session identity without inheriting
     * stale values from a previously paired patch or phone-local archive markers.
     */
    private fun exportMedtrumPrefs(
        context: Context,
        candidates: Set<String>,
        entries: JSONArray,
    ) {
        val sensorId = MedtrumPersistence.getSensorId(context).trim()
        val serialNumber = MedtrumPersistence.getSerialNumber(context)
        if (sensorId.isEmpty() || serialNumber <= 0L) return
        if (candidates.none { SensorIdentity.matches(it, sensorId) }) return
        entries.put(encodeEntry(MEDTRUM_PREFS, MedtrumPersistence.KEY_SERIAL_NUMBER, serialNumber))
        entries.put(encodeEntry(MEDTRUM_PREFS, MedtrumPersistence.KEY_SENSOR_ID, sensorId))
        entries.put(encodeEntry(MEDTRUM_PREFS, MedtrumPersistence.KEY_BT_ADDRESS, MedtrumPersistence.getLastBtAddress(context)))
        entries.put(encodeEntry(MEDTRUM_PREFS, MedtrumPersistence.KEY_LEGACY_AUTH, MedtrumPersistence.isLegacyAuth(context)))
        entries.put(encodeEntry(MEDTRUM_PREFS, MedtrumPersistence.KEY_SENSOR_START_MS, MedtrumPersistence.getSensorStartMs(context)))
        entries.put(encodeEntry(MEDTRUM_PREFS, MedtrumPersistence.KEY_SESSION_KEY, MedtrumPersistence.getSessionKey(context)))
    }

    private fun incomingMedtrumSensorId(entries: JSONArray): String? {
        for (index in 0 until entries.length()) {
            val entry = entries.optJSONObject(index) ?: continue
            if (entry.optString("prefs") != MEDTRUM_PREFS) continue
            if (entry.optString("key") == MedtrumPersistence.KEY_SENSOR_ID) {
                return entry.optString("value", "").trim().takeIf { it.isNotEmpty() }
            }
        }
        return null
    }

    private fun shouldExportKey(
        key: String,
        value: Any?,
        candidates: Set<String>,
        prefsName: String
    ): Boolean {
        if (prefsName == VIEW_MODE_PREFS) {
            return keyMatchesCandidate(key, candidates)
        }
        if (key == KEY_MANAGED_CURRENT) {
            val current = value as? String ?: return false
            return candidates.any { SensorIdentity.matches(it, current) }
        }
        if (key in managedRecordSetKeys) {
            @Suppress("UNCHECKED_CAST")
            val set = value as? Set<String> ?: return false
            return set.any { recordMatchesCandidate(it, candidates) }
        }
        if (prefsName in aidexPairKeyPrefs) {
            // Vault entries are keyed by canonical bare serial (pairKey_v1_<SERIAL>); match on
            // the same canonicalization so a stored "X-..." candidate still lines up.
            if (!key.startsWith(AIDEX_PAIR_KEY_ENTRY_PREFIX)) return false
            val entrySerial = key.removePrefix(AIDEX_PAIR_KEY_ENTRY_PREFIX)
            return candidates.any { candidate ->
                entrySerial.equals(
                    AiDexPairKeyBackup.canonicalBareSerial(candidate),
                    ignoreCase = true,
                )
            }
        }
        if (prefsName == AIDEX_NATIVE_PREFS) {
            return keyMatchesCandidate(key, candidates)
        }
        return managedKeyPrefixes.any { key.startsWith(it) } && keyMatchesCandidate(key, candidates)
    }

    private fun encodeEntry(prefsName: String, key: String, value: Any?): JSONObject {
        val out = JSONObject()
            .put("prefs", prefsName)
            .put("key", key)
        when (value) {
            is String -> out.put("type", "string").put("value", value)
            is Int -> out.put("type", "int").put("value", value)
            is Long -> out.put("type", "long").put("value", value)
            is Float -> out.put("type", "float").put("value", value.toDouble())
            is Boolean -> out.put("type", "boolean").put("value", value)
            is Set<*> -> {
                val array = JSONArray()
                value.filterIsInstance<String>().forEach(array::put)
                out.put("type", "stringSet").put("value", array)
            }
            else -> out.put("type", "unsupported").put("value", JSONObject.NULL)
        }
        return out
    }

    private fun isICanCoveredEdgeKey(key: String) =
        key.startsWith(ICanHealthConstants.PREF_HISTORY_EDGE_SEQUENCE_PREFIX) ||
            key.startsWith(ICanHealthConstants.PREF_HISTORY_EDGE_TIMESTAMP_PREFIX)

    /** The covered sequence and its timestamp describe the same real reading;
     * generic per-entry preference imports may split or rewind that checkpoint. */
    private fun applyICanCoveredEdges(context: Context, entries: List<JSONObject>, directTarget: String?): Boolean {
        if (entries.isEmpty()) return true
        val records = ICanHealthRegistry.persistedRecords(context)
        val directCanonical = directTarget?.let(SensorIdentity::canonicalSensorId)
        val sequencePrefix = ICanHealthConstants.PREF_HISTORY_EDGE_SEQUENCE_PREFIX
        val timestampPrefix = ICanHealthConstants.PREF_HISTORY_EDGE_TIMESTAMP_PREFIX
        // Older unscoped envelopes can carry multiple sensors. Do not mix fields
        // under different suffixes, even if an old alias resolves to the same id.
        val bySensor = entries.groupBy {
            it.optString("key").removePrefix(sequencePrefix).removePrefix(timestampPrefix)
        }.mapNotNull { (suffix, fields) ->
            val record = records.singleOrNull { it.sensorId.equals(suffix, ignoreCase = true) }
                ?: records.singleOrNull { it.matchesId(suffix) } ?: return@mapNotNull null
            if (ICanHealthConstants.isProvisionalSensorId(record.sensorId) ||
                (directTarget != null && !record.sensorId.equals(directCanonical, ignoreCase = true))) return@mapNotNull null
            record.sensorId to fields
        }.groupBy({ it.first }, { it.second })
        for ((sensor, groups) in bySensor) {
            val fields = groups.singleOrNull() ?: continue
            val sequence = fields.singleOrNull { it.optString("key").startsWith(sequencePrefix) }
                ?.takeIf { it.optString("type") == "int" }?.optInt("value", -1) ?: continue
            val timestamp = fields.singleOrNull { it.optString("key").startsWith(timestampPrefix) }
                ?.takeIf { it.optString("type") == "long" }?.optLong("value", 0L) ?: continue
            if (sequence < 0 || timestamp <= 0L) continue
            if (!ICanHealthRegistry.importHandoffCoveredEdge(context, sensor, sequence, timestamp)) return false
        }
        return true
    }

    private fun importEntry(context: Context, entry: JSONObject): Boolean {
        val prefsName = entry.optString("prefs", "").takeIf { it.isNotBlank() } ?: return false
        val key = entry.optString("key", "").takeIf { it.isNotBlank() } ?: return false
        val editor = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit()
        when (entry.optString("type")) {
            "string" -> editor.putString(key, entry.optString("value", ""))
            "int" -> editor.putInt(key, entry.optInt("value"))
            "long" -> editor.putLong(key, entry.optLong("value"))
            "float" -> editor.putFloat(key, entry.optDouble("value").toFloat())
            "boolean" -> editor.putBoolean(key, entry.optBoolean("value"))
            "stringSet" -> mergeStringSet(context, prefsName, key, entry.optJSONArray("value"), editor)
            else -> return false
        }
        val committed = editor.commit()
        // Written straight through SharedPreferences, so the in-memory cache in
        // ManagedCurrentSensor would otherwise keep serving the pre-handoff value.
        if (prefsName == MAIN_PREFS && key == KEY_MANAGED_CURRENT) {
            ManagedCurrentSensor.invalidate()
        }
        return committed
    }

    private fun mergeStringSet(
        context: Context,
        prefsName: String,
        key: String,
        array: JSONArray?,
        editor: SharedPreferences.Editor
    ) {
        val merged = LinkedHashSet<String>()
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
            .getStringSet(key, emptySet())
            ?.let(merged::addAll)
        if (array != null) {
            for (index in 0 until array.length()) {
                array.optString(index, "").takeIf { it.isNotEmpty() }?.let(merged::add)
            }
        }
        editor.putStringSet(key, merged)
    }

    /**
     * Whether a per-sensor preference key would travel with a handoff. Exposed so
     * a test can pin every managed driver's namespace: a driver missing from the
     * lists above hands over a sensor the other device cannot connect to, and
     * nothing else fails loudly enough to notice.
     */
    internal fun exportsKeyForSensor(key: String, sensorId: String): Boolean =
        shouldExportKey(key, "", setOf(sensorId), MAIN_PREFS)

    /** Whether an AiDex PAIR-key vault entry would travel with a handoff. For tests. */
    internal fun exportsPairKeyEntryForSensor(entryKey: String, sensorId: String): Boolean =
        shouldExportKey(entryKey, "", setOf(sensorId), AIDEX_PAIR_KEY_PRIMARY_PREFS)

    /** Whether a Medtrum preference key is part of the transferable handoff set. For tests. */
    internal fun exportsMedtrumKey(key: String): Boolean = key in MedtrumPersistence.HANDOFF_KEYS

    private fun keyMatchesCandidate(key: String, candidates: Set<String>): Boolean =
        candidates.any { candidate ->
            val id = candidate.trim()
            id.isNotEmpty() && (
                key.equals(id, ignoreCase = true) ||
                    key.endsWith(id, ignoreCase = true) ||
                    key.contains(id, ignoreCase = true)
                )
        }

    private fun recordMatchesCandidate(record: String, candidates: Set<String>): Boolean =
        candidates.any { candidate ->
            SensorIdentity.matches(record.substringBefore('|'), candidate) ||
                record.contains(candidate, ignoreCase = true)
        }
}

/** Which parts of an incoming handoff this device takes: the managed sensor's state, the Dexcom setup. */
internal class HandoffApply(val managed: Boolean, val dexcom: Boolean)

/**
 * What to take from a handoff naming [managedSensor] and/or [dexcomSerial]:
 * every part whose sensor this device does not already read. Null when the
 * payload names sensors and this device reads all of them; a payload naming
 * none is taken whole.
 */
internal fun handoffToApply(
    managedSensor: String?,
    dexcomSerial: String?,
    readsHere: (String) -> Boolean,
): HandoffApply? {
    val managedHere = managedSensor != null && readsHere(managedSensor)
    val dexcomHere = dexcomSerial != null && readsHere(dexcomSerial)
    val namesSensor = managedSensor != null || dexcomSerial != null
    if (namesSensor && (managedSensor == null || managedHere) && (dexcomSerial == null || dexcomHere)) {
        return null
    }
    return HandoffApply(managed = !managedHere, dexcom = !dexcomHere)
}

/**
 * Medtrum uses a single-slot preference file; never overwrite it while this device
 * is actively reading either its currently persisted Medtrum patch or the incoming one.
 */
internal fun shouldApplyMedtrumHandoff(
    localMedtrumId: String?,
    incomingMedtrumId: String?,
    readsHere: (String) -> Boolean,
    standby: Boolean = false,
): Boolean {
    // The watch has one Medtrum slot. Background provisioning is never a
    // request to retire or finish its existing transmitter, even between readings.
    if (standby && localMedtrumId != null && !SensorIdentity.matches(localMedtrumId, incomingMedtrumId)) return false
    if (localMedtrumId != null && readsHere(localMedtrumId)) return false
    if (incomingMedtrumId != null && readsHere(incomingMedtrumId)) return false
    return true
}
