package tk.glucodata.drivers

import android.content.Context
import tk.glucodata.R

/**
 * Display-only localization for status strings that drivers still use as stable
 * internal state markers. Never feed a mapped value back into driver comparisons.
 */
object SensorStatusDisplay {
    @JvmStatic
    fun localize(context: Context?, status: String?): String {
        if (context == null || status.isNullOrEmpty()) return status.orEmpty()

        when {
            status == "Status=133" ->
                return context.getString(R.string.status_connection_failed)
            status.startsWith("Status=") ->
                return context.getString(R.string.status_disconnected) +
                    " (" + status.removePrefix("Status=") + ")"
            status == "Loss of signal" ->
                return context.getString(R.string.lossofsignal)
            status == "resetdataptr" ->
                return context.getString(R.string.status_disconnected)
            status == "Searching for sensors" ->
                return context.getString(R.string.aidex_searching_sensors)
        }

        historyProgress(status, "Fetching history...", R.string.aidex_status_fetching_history_progress)
            ?.let { return context.getString(it.first, it.second, it.third) }
        historyProgress(status, "Storing history...", R.string.aidex_status_storing_history_progress)
            ?.let { return context.getString(it.first, it.second, it.third) }

        warmupStatus(status)?.let { (prefix, minutes, extended) ->
            val prefixText = localize(context, prefix)
            val resId = if (extended) {
                R.string.aidex_status_warmup_extended
            } else {
                R.string.aidex_status_warmup
            }
            return context.getString(resId, prefixText, minutes)
        }

        noValidDataStatus(status)?.let { prefix ->
            return context.getString(
                R.string.aidex_status_no_valid_data,
                localize(context, prefix),
            )
        }

        val resId = when (status) {
            "Connected" -> R.string.status_connected
            "Connected (broadcast fallback)" -> R.string.aidex_status_connected_broadcast_fallback
            "Disconnected" -> R.string.status_disconnected
            "Connecting..." -> R.string.connecting
            "Reconnecting", "Reconnecting...", "Recovering connection", "Recovering" ->
                R.string.clone_transport_reconnecting
            "Scanning for broadcasts..." -> R.string.aidex_status_scanning_broadcasts
            "Broadcast Mode — Receiving" -> R.string.aidex_status_broadcast_mode_receiving
            "Broadcast Mode" -> R.string.aidex_status_broadcast_mode
            "Broadcast Only" -> R.string.aidex_status_broadcast_only
            "Unpaired — tap Pair to reconnect" -> R.string.aidex_status_unpaired_reconnect
            "Paused" -> R.string.sensor_status_paused
            "Bonding..." -> R.string.aidex_status_bonding
            "Pairing..." -> R.string.aidex_status_pairing
            "Discovering services..." -> R.string.sensor_status_discovering_services
            "Configuring notifications..." -> R.string.aidex_status_configuring_notifications
            "Key exchange..." -> R.string.aidex_status_key_exchange
            "Fetching history..." -> R.string.aidex_status_fetching_history
            "Storing history..." -> R.string.aidex_status_storing_history
            "Waiting for first valid reading" -> R.string.aidex_status_waiting_first_reading
            "Receiving" -> R.string.aidex_status_receiving
            "Pairing cancelled — tap to retry" -> R.string.aidex_status_pairing_cancelled_retry
            "Pair rejected — Broadcast Only" -> R.string.aidex_status_pair_rejected_broadcast
            "Broadcast fallback" -> R.string.aidex_status_broadcast_fallback
            "Unpair not confirmed — key retained" -> R.string.aidex_status_unpair_not_confirmed
            "Pairing key unavailable — Broadcast Only" ->
                R.string.aidex_status_pairing_key_unavailable_broadcast
            "Unpaired — Broadcast Only" -> R.string.aidex_status_unpaired_broadcast_only
            "Unpair failed — key retained" -> R.string.aidex_status_unpair_failed_key_retained
            "Connect before unpairing — key retained" ->
                R.string.aidex_status_connect_before_unpair
            "Unpairing..." -> R.string.aidex_status_unpairing
            "Re-pairing..." -> R.string.aidex_status_repairing
            else -> return status
        }
        return context.getString(resId)
    }

    private fun historyProgress(
        status: String,
        prefix: String,
        resId: Int,
    ): Triple<Int, Int, Int>? {
        val match = Regex("^" + Regex.escape(prefix) + " (\\d+)/(\\d+)$").matchEntire(status)
            ?: return null
        return Triple(
            resId,
            match.groupValues[1].toIntOrNull() ?: return null,
            match.groupValues[2].toIntOrNull() ?: return null,
        )
    }

    private data class Warmup(val prefix: String, val minutes: Int, val extended: Boolean)

    private fun warmupStatus(status: String): Warmup? {
        val match = Regex("^(.*?) — Warmup( extended)? (\\d+)m$").matchEntire(status)
            ?: return null
        return Warmup(
            prefix = match.groupValues[1],
            minutes = match.groupValues[3].toIntOrNull() ?: return null,
            extended = match.groupValues[2].isNotEmpty(),
        )
    }

    private fun noValidDataStatus(status: String): String? =
        Regex("^(.*?) — No valid data yet$").matchEntire(status)?.groupValues?.get(1)
}
