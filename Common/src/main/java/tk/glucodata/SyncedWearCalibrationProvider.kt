package tk.glucodata

object SyncedWearCalibrationProvider : CalibrationProvider {
    private const val MGDL_PER_MMOL = 18.0182f
    private const val PREFS = "tk.glucodata_preferences"
    private const val KEY = "wear_synced_calibration_v1"
    // Keep the existing display cache readable by older Wear builds. The exact
    // profile is saved atomically with it and must describe that very payload.
    private const val PROFILE_KEY = "wear_synced_clone_profile_v1."
    private const val PROFILE_NODE_KEY = "wear_synced_clone_profile_node_v1."
    // Bound to the exact encoded payload and source. Old draft builds may
    // have exported sensor names containing pairing credentials.
    private const val PROFILE_READONLY_POLICY_KEY = "wear_synced_clone_profile_readonly_v2."
    private const val PROFILE_WATERMARK_KEY = "wear_synced_clone_profile_watermark_v1."
    private const val PROFILE_STRIPPED_LANES_KEY = "wear_synced_clone_profile_stripped_v1."
    private const val LAST_VERIFIED_SOURCE_NODE_KEY = "wear_synced_clone_profile_last_verified_node_v1"
    private const val STRIPPED_LANE_AUTO = 1
    private const val STRIPPED_LANE_RAW = 2

    // Keyed by canonical sensor id. A single slot meant a second sensor's serve
    // overwrote the first one's anchors, so whichever sensor reported last was
    // the only one that stayed calibrated.
    private val payloads = java.util.concurrent.ConcurrentHashMap<String, WearCalibrationPayload>()
    // Bind the node to the exact immutable payload instance, not merely its
    // sensor key. A reader racing a replacement may fail closed, never pair
    // the previous node's profile with the new node's provenance.
    private data class ProfileSource(val payload: WearCalibrationPayload, val node: String)
    private val profileSources = java.util.concurrent.ConcurrentHashMap<String, ProfileSource>()
    // Semantic revision/digest is the highest forwarded profile for this
    // sensor, even across companion changes. Node tracks wire ordering only;
    // the active exact export is bound separately in profileSources.
    private data class ProfileWatermark(val node: String, val revision: Long, val digest: String)
    private val profileWatermarks = mutableMapOf<String, ProfileWatermark>()
    // Only a verified old bound sidecar may serve as a comparison reference
    // during the transition to the safe producer. Never expose it as a profile.
    private val draftMigrationProfiles = mutableMapOf<String, String>()
    // Latched per-sensor bitmask of lanes whose readings already carry driver-integrated
    // calibration in native polls.dat. Kept for the sensor's lifetime so switching from
    // integrated -> unintegrated never turns follower-side calibration back on over retained
    // pre-calibrated history (prevents double-calibration without per-reading DB migration).
    private val strippedLanes = java.util.concurrent.ConcurrentHashMap<String, Int>()

    private val pointValues = listOf("sensorValue", "sensorValueRaw", "sensorValueStock", "userValue")

    // The watermark is already scoped to a shared calibration lane. History
    // and current sync can use different names for that lane (e.g. Libre 3
    // legacy and managed records). Ignore only those equivalent identity
    // labels; retain every value and setting, with no numerical tolerance.
    private fun normalizeProfileIdentity(root: org.json.JSONObject): org.json.JSONObject {
        val sensor = root.getString("sensorId")
        root.remove("sensorId")
        val rows = root.getJSONArray("calibrations")
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            if (SensorIdentity.sharesCalibrations(row.optString("sensorId"), sensor)) {
                row.remove("sensorId")
            }
        }
        return root
    }

    private fun profileWatermark(node: String, json: String): ProfileWatermark {
        val root = org.json.JSONObject(json)
        return ProfileWatermark(node, root.getLong("revision"),
            "lane." + profileDigest(normalizeProfileIdentity(root).toString()))
    }

    // An old draft's mg/dL->mmol conversion can lose a Float bit. Compare
    // exact cross-unit conversions in either direction when the old bound
    // profile is still available. No same-unit tolerance or rounding.
    private fun equivalentDraftUnits(previous: String?, next: String): Boolean = runCatching {
        val a = normalizeProfileIdentity(org.json.JSONObject(previous ?: return@runCatching false))
        val b = normalizeProfileIdentity(org.json.JSONObject(next))
        if (a.getString("units") == b.getString("units")) return@runCatching false
        val mmol = if (a.getString("units") == "mmol/L") a else b
        val mgdl = if (mmol === a) b else a
        val x = mmol.getJSONArray("calibrations")
        val y = mgdl.getJSONArray("calibrations")
        if (x.length() != y.length()) return@runCatching false
        for (i in 0 until x.length()) for (field in pointValues) {
            val xv = x.getJSONObject(i).getDouble(field).toFloat()
            val yv = y.getJSONObject(i).getDouble(field).toFloat()
            if (!xv.isFinite() || !yv.isFinite() ||
                (xv * MGDL_PER_MMOL != yv && yv * (1f / MGDL_PER_MMOL) != xv)) return@runCatching false
            x.getJSONObject(i).remove(field)
            y.getJSONObject(i).remove(field)
        }
        mmol.remove("units")
        mgdl.remove("units")
        mmol.toString() == mgdl.toString()
    }.getOrDefault(false)

    private fun decodeWatermark(value: String?): ProfileWatermark? {
        val parts = value?.split(':', limit = 3) ?: return null
        val semanticRevision = parts.first().toLongOrNull()?.takeIf { it >= 0L } ?: return null
        val digest = parts.getOrNull(1)?.takeIf { it.isNotBlank() } ?: return null
        val node = parts.getOrNull(2)?.takeIf { it.isNotBlank() } ?: return null
        return ProfileWatermark(node, semanticRevision, digest)
    }

    private fun profileNode(payload: WearCalibrationPayload): String? =
        profileSources[keyOf(payload.sensorId)]?.takeIf { it.payload === payload }?.node

    /** Source provenance only, for the current companion resolver when discovery
     * is empty and no active Direct route pins a node. Never establishes BLE ownership. */
    internal fun lastVerifiedSourceNode(): String? = runCatching {
        Applic.app?.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            ?.getString(LAST_VERIFIED_SOURCE_NODE_KEY, null)?.takeIf { it.isNotBlank() }
    }.getOrNull()



    @Volatile
    private var restored = false

    /** The last accepted payload's: the highest one would hide a change made under an earlier phone clock. */
    @Volatile
    private var revision = 0L

    private fun keyOf(sensorId: String): String =
        (runCatching { SensorIdentity.canonicalSensorId(sensorId) }.getOrNull() ?: sensorId).lowercase()

    /**
     * The payload used to live only in memory, so every app restart left the
     * watch believing the sensor was uncalibrated until the next serve landed —
     * the displayed value flipped between the calibrated and uncalibrated lane
     * on each reopen. Persist it so the choice is stable across restarts.
     */
    @Synchronized
    private fun restoreLocked() {
        if (restored) return
        restored = true
        runCatching {
            val prefs = Applic.app?.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE) ?: return@runCatching
            profileSources.clear()
            profileWatermarks.clear()
            draftMigrationProfiles.clear()
            strippedLanes.clear()
            stored(prefs).forEach { (prefKey, base) ->
                // Older v5 development builds saved an unbound profile. An
                // unknown origin cannot be assumed to be the selected phone.
                val encoded = runCatching { prefs.getString(PROFILE_KEY + prefKey, null) }.getOrNull()
                val binding = runCatching { prefs.getString(PROFILE_NODE_KEY + prefKey, null) }.getOrNull()
                val node = if (encoded != null && binding != null) {
                    val prefix = profileDigest(encoded) + ":"
                    binding.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.takeIf { it.isNotBlank() }
                } else null
                val extended = if (node != null) decodeStored(prefs, PROFILE_KEY + prefKey) else null
                // A downgraded build may have written a new base payload
                // without touching the extra key. Never resurrect its old profile.
                val bound = extended?.takeIf { SensorIdentity.sharesCalibrations(base.sensorId, it.sensorId) }
                    ?.let(::validatedProfile)
                val boundWatermark = if (bound != null && node != null)
                    profileWatermark(node, bound) else null
                // Migrate an old bound sidecar even if its display base was
                // subsequently changed by a downgrade. Never migrate unbound
                // profiles, and never re-authorize one whose base differs.
                val savedWatermark = decodeWatermark(prefs.getString(PROFILE_WATERMARK_KEY + prefKey, null))
                // Upgrade a raw-JSON digest only when the old source-bound
                // profile proves its exact revision and content.
                val watermark = if (bound != null && boundWatermark != null &&
                    savedWatermark == boundWatermark.copy(digest = profileDigest(bound))
                ) boundWatermark else savedWatermark ?: boundWatermark
                val exact = bound?.takeIf {
                    extended?.copy(mirrorProfileJson = null) == base && watermark == boundWatermark &&
                        binding == prefs.getString(PROFILE_READONLY_POLICY_KEY + prefKey, null)
                }
                val payload = base.copy(mirrorProfileJson = exact)
                val key = keyOf(payload.sensorId)
                if (watermark != null) profileWatermarks[key] = watermark
                if (exact == null && bound != null && watermark == boundWatermark) {
                    draftMigrationProfiles[key] = bound
                }
                payloads[key] = payload
                val stripped = prefs.getInt(PROFILE_STRIPPED_LANES_KEY + prefKey, 0) and
                    (STRIPPED_LANE_AUTO or STRIPPED_LANE_RAW)
                if (stripped != 0) strippedLanes[key] = stripped
                if (exact != null && node != null) profileSources[key] = ProfileSource(payload, node)
                else profileSources.remove(key)
            }
            revision = payloads.values.maxOfOrNull { it.revision } ?: 0L
        }.onFailure { Log.stack("SyncedWearCalibration", "restore", it) }
    }

    private fun stored(prefs: android.content.SharedPreferences): Map<String, WearCalibrationPayload> =
        prefs.all.keys
            .filter { it == KEY || it.startsWith("$KEY.") }
            .mapNotNull { prefKey -> decodeStored(prefs, prefKey)?.let { prefKey to it } }
            .toMap()

    private fun decodeStored(prefs: android.content.SharedPreferences, prefKey: String): WearCalibrationPayload? =
        runCatching {
            WearCalibrationPayload.decode(
                android.util.Base64.decode(prefs.getString(prefKey, null).orEmpty(), android.util.Base64.NO_WRAP),
            )
        }.getOrNull()

    /** Keep the phone's complete v2 profile, including empty/deleted profiles and revisions. */
    private fun validatedProfile(payload: WearCalibrationPayload): String? {
        val json = payload.mirrorProfileJson ?: return null
        if (json.toByteArray(Charsets.UTF_8).size !in 1..WearCalibrationPayload.MAX_MIRROR_PROFILE_BYTES) return null
        val root = runCatching { org.json.JSONObject(json) }.getOrNull() ?: return null
        val sensor = root.optString("sensorId")
        if (root.optInt("version") != 2 || root.optString("units") !in setOf("mg/dL", "mmol/L") ||
            root.optLong("revision", -1L) < 0L || root.optLong("createdAt", -1L) != root.optLong("revision") ||
            root.optJSONArray("calibrations") == null || !SensorIdentity.isUsableSensorId(sensor) ||
            !SensorIdentity.sharesCalibrations(payload.sensorId, sensor)
        ) return null
        return json
    }

    /**
     * [verifiedSourceNode] is supplied only for the selected authenticated
     * companion at receipt. Legacy/unselected display packets retain their
     * existing behavior but cannot attest a new exact Clone profile.
     * @return whether the exact Clone profile or its source changed.
     */
    @Synchronized
    fun update(next: WearCalibrationPayload, verifiedSourceNode: String? = null): Boolean {
        if (next.sensorId.isBlank()) return false
        restoreLocked()
        val key = keyOf(next.sensorId)
        val current = payloads[key]
        val previousNode = current?.let(::profileNode)
        val sourceNode = verifiedSourceNode?.takeIf { it.isNotBlank() }
        val proposed = if (sourceNode != null) validatedProfile(next) else null
        // The driver-replacement path already establishes that two records
        // share one calibration table. Keep its revision floor when the old
        // record is retired, rather than letting an alias reset it.
        val replacedEntries = payloads.entries.filter { it.key != key && replaces(next, it.value) }
        val previousWatermark = (listOfNotNull(profileWatermarks[key]) +
            replacedEntries.mapNotNull { profileWatermarks[it.key] }).maxByOrNull { it.revision }
        val proposedWatermark = if (proposed != null && sourceNode != null) profileWatermark(sourceNode, proposed) else null
        val sourceChanged = proposedWatermark != null && previousWatermark != null && sourceNode != previousWatermark.node
        // A newly selected companion may supply display data under an earlier
        // wire clock. It cannot reset the semantic Clone receiver revision.
        if (current != null && next.revision < current.revision && !sourceChanged) return false
        val base = next.copy(mirrorProfileJson = null)
        val duplicateProfile = current?.takeIf {
            !sourceChanged && proposed == null && previousNode != null &&
                (next.mirrorProfileJson == null || sourceNode == null) &&
                (sourceNode == null || sourceNode == previousNode) && it.copy(mirrorProfileJson = null) == base
        }?.mirrorProfileJson
        // The ordinary Clone receiver imports strictly newer revisions, even
        // after changing the watch's paired phone. Equal revisions are safe
        // only for unchanged physical calibrations and settings.
        val profile = duplicateProfile ?: proposed?.takeIf { candidate ->
            previousWatermark == null || (proposedWatermark != null &&
                (proposedWatermark.revision > previousWatermark.revision ||
                    (proposedWatermark.revision == previousWatermark.revision &&
                        (proposedWatermark.digest == previousWatermark.digest ||
                            profileDigest(candidate) == previousWatermark.digest ||
                            equivalentDraftUnits(
                                (listOfNotNull(current?.mirrorProfileJson, draftMigrationProfiles[key]) +
                                    replacedEntries.flatMap {
                                        listOfNotNull(it.value.mirrorProfileJson, draftMigrationProfiles[it.key])
                                    }).firstOrNull {
                                        val fingerprint = profileWatermark(previousWatermark.node, it)
                                        fingerprint.revision == previousWatermark.revision &&
                                            (fingerprint.digest == previousWatermark.digest ||
                                                profileDigest(it) == previousWatermark.digest)
                                    }, candidate,
                            )))))
        }
        val acceptedNode = if (profile == null) null else if (duplicateProfile != null) previousNode else sourceNode
        val accepted = base.copy(mirrorProfileJson = profile)
        val watermark = if (profile != null && acceptedNode != null)
            profileWatermark(acceptedNode, profile)
        else if (sourceChanged) previousWatermark?.copy(node = requireNotNull(sourceNode))
        else previousWatermark
        val watermarkChanged = watermark != previousWatermark
        // A sensor whose driver was replaced has a second record, and its payload ends here. Revisions
        // come from the phone's clock, so after a correction they cannot tell which of the two is newer.
        val replaced = replacedEntries.isNotEmpty()
        val replacedProfile = replacedEntries.any { it.value.mirrorProfileJson != null }
        val previousStripped = strippedLanes[key] ?: 0
        var inheritedStripped = previousStripped
        replacedEntries.forEach {
            profileSources.remove(it.key)
            profileWatermarks.remove(it.key)
            draftMigrationProfiles.remove(it.key)
            inheritedStripped = inheritedStripped or (strippedLanes.remove(it.key) ?: 0)
        }
        val parsedProfile = profile?.let { runCatching { org.json.JSONObject(it) }.getOrNull() }
        val parsedRows = parsedProfile?.optJSONArray("calibrations")
        for (raw in listOf(false, true)) {
            if (integratedByDriver(accepted, raw) &&
                hasCalibrationInLane(accepted, parsedProfile, parsedRows, raw)) {
                inheritedStripped = inheritedStripped or laneBit(raw)
            }
        }
        val strippedChanged = inheritedStripped != previousStripped
        val integrationChanged = profile != null &&
            (current?.autoIntegratedByDriver != accepted.autoIntegratedByDriver ||
                current?.rawIntegratedByDriver != accepted.rawIntegratedByDriver)
        if (profile != null) draftMigrationProfiles.remove(key)
        payloads.entries.removeAll { it.key != key && replaces(accepted, it.value) }
        val displayChanged = replaced || current?.copy(revision = next.revision, mirrorProfileJson = null) != base
        val profileChanged = current?.mirrorProfileJson != profile || previousNode != acceptedNode ||
            replacedProfile || strippedChanged || integrationChanged
        payloads[key] = accepted
        if (inheritedStripped != 0) strippedLanes[key] = inheritedStripped
        else strippedLanes.remove(key)
        if (acceptedNode != null) profileSources[key] = ProfileSource(accepted, acceptedNode)
        else profileSources.remove(key)
        if (watermark != null) profileWatermarks[key] = watermark
        revision = next.revision
        runCatching {
            val prefs = Applic.app?.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE) ?: return@runCatching
            val edit = prefs.edit()
            stored(prefs).forEach { (prefKey, old) ->
                if (replaces(accepted, old)) edit.remove(prefKey).remove(PROFILE_KEY + prefKey)
                    .remove(PROFILE_NODE_KEY + prefKey).remove(PROFILE_WATERMARK_KEY + prefKey)
                    .remove(PROFILE_READONLY_POLICY_KEY + prefKey)
                    .remove(PROFILE_STRIPPED_LANES_KEY + prefKey)
            }
            val prefKey = "$KEY.$key"
            edit.putString(prefKey, encodeStored(base))
            if (inheritedStripped != 0) {
                edit.putInt(PROFILE_STRIPPED_LANES_KEY + prefKey, inheritedStripped)
            } else edit.remove(PROFILE_STRIPPED_LANES_KEY + prefKey)
            if (watermark != null) {
                edit.putString(PROFILE_WATERMARK_KEY + prefKey, "${watermark.revision}:${watermark.digest}:${watermark.node}")
            } else edit.remove(PROFILE_WATERMARK_KEY + prefKey)
            if (profile == null || acceptedNode == null) {
                edit.remove(PROFILE_KEY + prefKey).remove(PROFILE_NODE_KEY + prefKey)
                    .remove(PROFILE_READONLY_POLICY_KEY + prefKey)
            } else {
                val encoded = encodeStored(accepted)
                val binding = profileDigest(encoded) + ":" + acceptedNode
                edit.putString(PROFILE_KEY + prefKey, encoded)
                    .putString(PROFILE_NODE_KEY + prefKey, binding)
                    .putString(PROFILE_READONLY_POLICY_KEY + prefKey, binding)
            }
            // Remember a newly accepted verified source even when it sends a
            // profile identical to the one already bound to that node. Do not
            // advance this on a legacy/unverified or rejected exact payload.
            val lastNodeChanged = proposed != null && proposed == profile && acceptedNode == sourceNode &&
                prefs.getString(LAST_VERIFIED_SOURCE_NODE_KEY, null) != acceptedNode
            if (lastNodeChanged) edit.putString(LAST_VERIFIED_SOURCE_NODE_KEY, acceptedNode)
            if (profileChanged || watermarkChanged || lastNodeChanged) {
                check(edit.commit()) { "Could not persist exact Clone calibration profile" }
            } else edit.apply()
        }.onFailure { Log.stack("SyncedWearCalibration", "persist", it) }
        // A managed driver that integrates the calibration has to replay its
        // history when the anchors move, exactly as CalibrationManager makes it
        // do on the phone. Without this the watch kept serving readings fitted
        // against the anchor set it started with.
        runCatching {
            tk.glucodata.drivers.ManagedSensorRuntime.notifyUserCalibrationRevisionChanged(next.revision)
        }.onFailure { Log.stack("SyncedWearCalibration", "notify drivers", it) }
        // The phone resends these anchors with its reading tail. A new wire revision
        // still participates in ordering, but it does not by itself change the display.
        if (displayChanged) UiRefreshBus.requestSyncedDataRefresh()
        if (profileChanged) UiRefreshBus.requestStatusRefresh()
        return profileChanged
    }

    // The node also attests the exact encoded payload on disk. A downgraded
    // v5 writer that changes only the sidecar cannot inherit the old binding.
    private fun profileDigest(encoded: String): String = android.util.Base64.encodeToString(
        java.security.MessageDigest.getInstance("SHA-256").digest(encoded.toByteArray(Charsets.UTF_8)),
        android.util.Base64.NO_WRAP,
    )

    private fun encodeStored(payload: WearCalibrationPayload): String =
        android.util.Base64.encodeToString(WearCalibrationPayload.encode(payload), android.util.Base64.NO_WRAP)

    internal fun mirrorProfileSensorIds(selectedCompanion: String? = HistorySyncAccess.wearCloneCompanion()): Array<String> {
        if (selectedCompanion == null) return emptyArray()
        restoreLocked()
        return payloads.values.filter { it.mirrorProfileJson != null && profileNode(it) == selectedCompanion }
            .map { it.sensorId }.distinct().toTypedArray()
    }

    private fun laneBit(raw: Boolean): Int = if (raw) STRIPPED_LANE_RAW else STRIPPED_LANE_AUTO

    private fun hasCalibrationInLane(
        payload: WearCalibrationPayload,
        root: org.json.JSONObject?,
        rows: org.json.JSONArray?,
        raw: Boolean,
    ): Boolean {
        val anchors = if (raw) payload.raw.anchorsMgdl else payload.auto.anchorsMgdl
        val integrated = if (raw) payload.rawIntegration.anchorsMgdl else payload.autoIntegration.anchorsMgdl
        if (anchors.isNotEmpty() || integrated.isNotEmpty()) return true
        if (root == null || rows == null) return false
        return root.optBoolean(if (raw) "rawEnabled" else "autoEnabled", true) &&
            (0 until rows.length()).any { i ->
                rows.optJSONObject(i)?.let {
                    it.optBoolean("isEnabled", true) && it.optBoolean("isRawMode") == raw
                } == true
            }
    }

    @Synchronized
    private fun latchStrippedLanes(key: String, mask: Int) {
        val current = strippedLanes[key] ?: 0
        val merged = current or mask
        if (merged == current) return
        strippedLanes[key] = merged
        runCatching {
            val prefs = Applic.app?.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE) ?: return@runCatching
            prefs.edit().putInt(PROFILE_STRIPPED_LANES_KEY + "$KEY.$key", merged).commit()
        }.onFailure { Log.stack("SyncedWearCalibration", "persist stripped lanes", it) }
    }

    internal fun exportMirrorProfile(sensorId: String, selectedCompanion: String? = HistorySyncAccess.wearCloneCompanion()): String? {
        if (!SensorIdentity.isUsableSensorId(sensorId) || selectedCompanion == null) return null
        restoreLocked()
        val payload = selectPayload(payloads.values, sensorId, null) ?: return null
        // A persisted selected Direct route is still authoritative while its
        // phone is away. An absent/ambiguous route or a different selected
        // node must not export the old node's profile.
        if (profileNode(payload) != selectedCompanion) return null
        val profile = payload.mirrorProfileJson ?: return null
        val root = org.json.JSONObject(profile)
        val rows = root.getJSONArray("calibrations")
        // Legacy pre-calibrated / overwrite modes can bake calibration into
        // both lanes without provenance; keep failing closed on those.
        for (raw in listOf(false, true)) {
            if (hasCalibrationInLane(payload, root, rows, raw) &&
                (payload.valuesPrecalibrated || payload.overwriteSensorValues)) return null
        }
        // Driver-integrated lanes (e.g. Sibionics STOCK_CALIBRATED / ADAPTIVE_V2_CALIBRATED,
        // AiDEX calibrated, Anytime CT3) already store calibrated values in polls.dat.
        // Strip and disable only the integrated lane in the exported follower profile so
        // the follower displays the pre-calibrated readings directly without double-fitting,
        // while keeping unintegrated lanes (e.g. Raw) intact. Latch the strip for this
        // sensor's lifetime so toggling integration off later cannot double-calibrate
        // retained pre-calibrated history.
        val key = keyOf(payload.sensorId)
        val persistedStripped = strippedLanes[key] ?: 0
        var stripMask = persistedStripped
        for (raw in listOf(false, true)) {
            if (!hasCalibrationInLane(payload, root, rows, raw)) continue
            if (integratedByDriver(payload, raw) ||
                tk.glucodata.drivers.ManagedSensorRuntime.integratesUserCalibration(sensorId, raw)) {
                stripMask = stripMask or laneBit(raw)
            }
        }
        if (stripMask == 0) return profile
        if (stripMask != persistedStripped) latchStrippedLanes(key, stripMask)
        val stripAuto = (stripMask and STRIPPED_LANE_AUTO) != 0
        val stripRaw = (stripMask and STRIPPED_LANE_RAW) != 0
        var revisionFloor = root.optLong("revision", 0L)
        val kept = org.json.JSONArray()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val ts = row.optLong("timestamp", 0L)
            if (ts > revisionFloor) revisionFloor = ts
            val isRaw = row.optBoolean("isRawMode", false)
            if ((isRaw && stripRaw) || (!isRaw && stripAuto)) continue
            kept.put(row)
        }
        if (stripAuto) root.put("autoEnabled", false)
        if (stripRaw) root.put("rawEnabled", false)
        root.put("calibrations", kept)
        // Strictly advance above any previously forwarded unstripped revision so an
        // existing Clone follower replaces its cached profile rather than keeping it.
        // Mark as Watch-Clone-stripped so the follower never pushes it back over
        // ordinary bidirectional Clone to overwrite the source phone's calibrations.
        val strippedRevision = revisionFloor + 1L
        root.put("revision", strippedRevision)
        root.put("createdAt", strippedRevision)
        root.put("watchCloneStripped", true)
        return root.toString(2)
    }

    private fun replaces(next: WearCalibrationPayload, old: WearCalibrationPayload): Boolean =
        SensorIdentity.sharesCalibrations(old.sensorId, next.sensorId)

    override fun hasActiveCalibration(isRawMode: Boolean, sensorId: String?): Boolean {
        val current = matchingPayload(sensorId) ?: return false
        return mode(current, isRawMode).anchorsMgdl.isNotEmpty()
    }

    /**
     * Corrects a reading with the phone's anchors and settings, using the same
     * computation the phone runs.
     *
     * This used to return the value untouched, because sync2 corrected values
     * before sending them. That left the watch unable to correct anything it read
     * itself, so taking the sensor over dropped the display straight back to raw
     * numbers. Both devices now store raw and correct here.
     */
    override fun getCalibratedValue(
        value: Float,
        timestamp: Long,
        isRawMode: Boolean,
        emitDiagnostics: Boolean,
        sensorId: String?,
    ): Float {
        val current = matchingPayload(sensorId) ?: return value
        // Older phones corrected on the way out; correcting again would double it.
        if (current.valuesPrecalibrated || current.overwriteSensorValues) return value
        if (!value.isFinite() || value <= 0f) return value
        val watchUnitMgdlPerUnit = if (runCatching { Applic.unit == 1 }.getOrDefault(false)) MGDL_PER_MMOL else 1f
        return calibrateWithPayload(value, timestamp, isRawMode, watchUnitMgdlPerUnit, current)
    }

    /** Pure seam used to pin phone/watch unit parity without Android state. */
    internal fun calibrateWithPayload(
        value: Float,
        timestamp: Long,
        isRawMode: Boolean,
        watchUnitMgdlPerUnit: Float,
        payload: WearCalibrationPayload,
    ): Float {
        val anchors = mode(payload, isRawMode).anchorsMgdl
        if (anchors.isEmpty() || !value.isFinite() || value <= 0f) return value
        // The phone's managed driver folded the fit into the value it stored for
        // this lane, and CalibrationManager leaves such a value alone. Applying
        // the anchors here as well showed the watch a second correction of an
        // already corrected reading — 7,8 on the phone read 7,4 here.
        if (integratedByDriver(payload, isRawMode)) return value
        val points = pointsOf(mode(payload, isRawMode), payload.sourceUnitMgdlPerUnit.toFloat())
        if (points.isEmpty()) return value
        val tuning = if (isRawMode) payload.rawTuning else payload.tuning
        val resolved = tk.glucodata.data.calibration.CalibrationMath.resolvePointsForTimestamp(
            allPoints = points,
            targetTimestamp = timestamp,
            earliestPoint = points.firstOrNull(),
            tuning = tuning,
        )
        if (resolved.isEmpty()) return value
        return evaluate(value, timestamp, watchUnitMgdlPerUnit, payload, tuning, resolved)
    }

    /**
     * The watch's side of a driver that folds calibration into what it stores.
     *
     * Called by the managed driver before it writes a reading, exactly as the
     * phone's CalibrationManager is. Without it the watch wrote stock values for
     * as long as it owned the sensor, and both devices then showed them as
     * corrected — the reason a calibration entered at 5,1 → 3,4 left 5,1 on
     * screen.
     *
     * Uses [WearCalibrationPayload.autoIntegration]: the phone's own anchors,
     * rebased onto the stock values behind them. An empty set means the phone
     * does not integrate this lane either, and the driver's values are left
     * alone — display-time correction handles those.
     */
    override fun getIntegratedCalibratedSeries(
        values: FloatArray,
        timestamps: LongArray,
        isRawMode: Boolean,
        sensorId: String?,
    ): FloatArray {
        if (values.size != timestamps.size || values.isEmpty()) return values.copyOf()
        val payload = matchingPayload(sensorId) ?: return values.copyOf()
        val watchUnit = if (runCatching { Applic.unit == 1 }.getOrDefault(false)) MGDL_PER_MMOL else 1f
        return integrateWithPayload(values, timestamps, isRawMode, watchUnit, payload)
    }

    /** Pure seam for [getIntegratedCalibratedSeries]; see [calibrateWithPayload]. */
    internal fun integrateWithPayload(
        values: FloatArray,
        timestamps: LongArray,
        isRawMode: Boolean,
        watchUnitMgdlPerUnit: Float,
        payload: WearCalibrationPayload,
    ): FloatArray {
        val points = pointsOf(
            if (isRawMode) payload.rawIntegration else payload.autoIntegration,
            payload.sourceUnitMgdlPerUnit.toFloat(),
        )
        if (points.isEmpty()) return values.copyOf()
        val tuning = if (isRawMode) payload.rawTuning else payload.tuning
        return FloatArray(values.size) { index ->
            val value = values[index]
            if (!value.isFinite() || value <= 0f) {
                value
            } else {
                // CalibrationManager.evaluateCalibratedSeries narrows the anchor
                // set per reading only when past history is locked; otherwise
                // every reading is fitted against all of them. Reproduce that
                // choice, or the watch and the phone disagree on old readings.
                val resolved = if (tuning.lockPastHistory) {
                    tk.glucodata.data.calibration.CalibrationMath.resolvePointsForTimestamp(
                        allPoints = points,
                        targetTimestamp = timestamps[index],
                        earliestPoint = points.firstOrNull(),
                        tuning = tuning,
                    )
                } else {
                    points
                }
                if (resolved.isEmpty()) {
                    value
                } else {
                    evaluate(value, timestamps[index], watchUnitMgdlPerUnit, payload, tuning, resolved)
                }
            }
        }
    }

    private fun pointsOf(
        mode: WearCalibrationMode,
        sourceScale: Float,
    ): List<tk.glucodata.data.calibration.CalPoint> {
        val anchors = mode.anchorsMgdl
        val points = ArrayList<tk.glucodata.data.calibration.CalPoint>(anchors.size / 3)
        var offset = 0
        while (offset + 2 < anchors.size) {
            points.add(
                tk.glucodata.data.calibration.CalPoint(
                    x = anchors[offset] / sourceScale,
                    y = anchors[offset + 1] / sourceScale,
                    timestamp = anchors[offset + 2].toLong(),
                ),
            )
            offset += 3
        }
        return points.sortedBy { it.timestamp }
    }

    /** The shared computation, in the unit the phone fitted the anchors in. */
    private fun evaluate(
        value: Float,
        timestamp: Long,
        watchUnitMgdlPerUnit: Float,
        payload: WearCalibrationPayload,
        tuning: tk.glucodata.data.calibration.CalibrationTuning,
        resolved: List<tk.glucodata.data.calibration.CalPoint>,
    ): Float {
        val sourceScale = payload.sourceUnitMgdlPerUnit.toFloat()
        val sourceValue = value * watchUnitMgdlPerUnit / sourceScale
        val computation = tk.glucodata.data.calibration.CalibrationMath.computeAlgorithm(
            algorithm = tuning.algorithm,
            targetValue = sourceValue.toDouble(),
            targetTimestamp = timestamp,
            points = resolved,
            tuning = tuning,
        )
        val correctedSource = tk.glucodata.data.calibration.CalibrationMath.sanitizeCalibratedValue(
            computation.prediction,
            sourceValue,
        )
        val finalSource = if (tuning.applyToPast) {
            correctedSource
        } else {
            tk.glucodata.data.calibration.CalibrationMath.applyPastPolicy(
                originalValue = sourceValue,
                calibratedValue = correctedSource,
                targetTimestamp = timestamp,
                points = resolved,
            )
        }
        if (!finalSource.isFinite() || finalSource <= 0f) return value
        return (finalSource * sourceScale / watchUnitMgdlPerUnit).toFloat()
    }

    override fun getIntegratedCalibrationFingerprint(sensorId: String?, isRawMode: Boolean): Long {
        val payload = matchingPayload(sensorId) ?: return 0L
        val anchors = if (isRawMode) payload.rawIntegration else payload.autoIntegration
        var hash = payload.revision
        anchors.anchorsMgdl.forEach { hash = hash * 31L + java.lang.Double.doubleToRawLongBits(it) }
        return hash
    }

    override fun shouldHideInitialWhenCalibrated(): Boolean {
        restoreLocked()
        return payloads.values.any { it.hideInitialWhenCalibrated }
    }

    override fun getActiveCalibrationAnchors(sensorId: String?, isRawMode: Boolean): DoubleArray {
        val current = matchingPayload(sensorId) ?: return DoubleArray(0)
        // Canonical mg/dL, exactly like CalibrationManager on the phone: the
        // callers convert to the display unit themselves. Converting here too
        // divided every anchor twice, so a 3.0 mmol calibration was listed as
        // "0,2".
        return mode(current, isRawMode).anchorsMgdl.copyOf()
    }

    override fun activeCalibrationAnchorsAreMgdl(): Boolean = true

    override fun getRevision(): Long {
        restoreLocked()
        return revision
    }

    private fun mode(payload: WearCalibrationPayload, isRawMode: Boolean): WearCalibrationMode =
        if (isRawMode) payload.raw else payload.auto

    private fun integratedByDriver(payload: WearCalibrationPayload, isRawMode: Boolean): Boolean =
        if (isRawMode) payload.rawIntegratedByDriver else payload.autoIntegratedByDriver

    internal fun matchingPayload(sensorId: String?): WearCalibrationPayload? {
        restoreLocked()
        return selectPayload(payloads.values, sensorId, resolveMainSensorId())
    }

    private fun resolveMainSensorId(): String? =
        runCatching { SensorIdentity.resolveMainSensor() }.getOrNull()

    /**
     * Picks the payload for a reading: the sensor the caller named, else the device's own main
     * sensor. With no sensor context at all only a single payload is unambiguous — choosing the
     * highest revision is how a second sensor got the first one's calibration (direction.md §6 Q2).
     * Pure, so the choice is testable on its own.
     */
    internal fun selectPayload(
        candidates: Collection<WearCalibrationPayload>,
        requestedSensorId: String?,
        mainSensorId: String?,
    ): WearCalibrationPayload? {
        if (candidates.isEmpty()) return null
        val requested = requestedSensorId?.trim()?.takeIf { it.isNotEmpty() }
            ?: mainSensorId?.trim()?.takeIf { it.isNotEmpty() }
        if (requested == null) return candidates.singleOrNull()
        return candidates.firstOrNull { keyOf(it.sensorId) == keyOf(requested) }
            // An identity match: the phone may name the sensor differently from the id the caller holds.
            ?: candidates.firstOrNull { SensorIdentity.matches(it.sensorId, requested) }
            // Another record of the same sensor (its driver was replaced) shares its calibrations.
            ?: candidates.firstOrNull { SensorIdentity.sharesCalibrations(it.sensorId, requested) }
    }
}
