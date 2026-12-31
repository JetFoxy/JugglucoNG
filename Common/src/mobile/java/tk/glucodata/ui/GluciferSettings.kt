@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package tk.glucodata.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.util.Locale
import tk.glucodata.ui.symbols.Symbols
import tk.glucodata.GluciferPayload
import tk.glucodata.GluciferSendLimiter
import tk.glucodata.OutboundApiSettings
import tk.glucodata.R
import tk.glucodata.alerts.AlertType
import tk.glucodata.ui.components.AdaptiveTrailingRow

internal const val GLUCIFER_SETUP_GUIDE = "https://github.com/pannal/glucifer-ha#quick-setup"

@Composable
internal fun GluciferConnectionHeading() {
    var showHelp by rememberSaveable { mutableStateOf(false) }
    AdaptiveTrailingRow(
        modifier = Modifier.fillMaxWidth(),
        trailingContent = {
            TextButton(onClick = { showHelp = true }, shapes = ButtonDefaults.shapes(),
                contentPadding = ButtonDefaults.TextButtonWithIconContentPadding) {
                Icon(Symbols.Help, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.help))
            }
        }
    ) {
        SettingsSubsectionTitle(stringResource(R.string.outbound_api_connection))
    }
    if (showHelp) GluciferHelpDialog(onDismiss = { showHelp = false })
}

/** The same switch rows as the other API presets, with optional details disclosed on demand. */
@Composable
internal fun GluciferOptions(
    destination: OutboundApiSettings.Destination,
    onChange: (OutboundApiSettings.Destination) -> Unit
) {
    var expandedSection by rememberSaveable(destination.id) { mutableStateOf<Int?>(null) }
    var timingHelp by rememberSaveable(destination.id) { mutableStateOf(false) }
    var confirmJournalClear by rememberSaveable(destination.id) { mutableStateOf(false) }
    val fields = listOf(
        "predictions" to R.string.wear_prediction_title,
        "trend" to R.string.stats_trend,
        "delta_mgdl" to R.string.glucifer_delta,
        "rate_mgdl_min" to R.string.glucifer_rate,
        "raw_mgdl" to R.string.glucifer_raw,
        "auto_mgdl" to R.string.glucifer_auto,
        "iob_u" to R.string.notification_show_iob_title,
        "eiob_u" to R.string.journal_eiob_display_title,
        "cob_g" to R.string.notification_show_cob_title,
        "battery_percent" to R.string.glucifer_phone_battery,
        "sensor_id" to R.string.glucifer_sensor_id,
        "sensor_generation" to R.string.glucifer_sensor_generation,
        "sensor_started_ms" to R.string.sensor_started,
        "sensor_expires_ms" to R.string.sensor_expected_end,
        "sensor_warmup" to R.string.sensor_warming_up
    )
    val alerts = AlertType.settingsEntries.mapNotNull { type ->
        val key = type.name.lowercase(Locale.ROOT)
        if (key in GluciferPayload.alerts) "alert:$key" to type.nameResId else null
    }
    fun selection(key: String, selected: Boolean) = onChange(destination.copy(
        gluciferFields = if (selected) destination.gluciferFields + key else destination.gluciferFields - key
    ))

    Text(
        stringResource(R.string.glucifer_glucose_required),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    ApiDestinationControlPanel {
        listOf(R.string.glucifer_data_title to fields, R.string.glucose_alerts_title to alerts).forEach { (title, items) ->
            GluciferDisclosure(
                title = stringResource(title),
                summary = stringResource(R.string.glucifer_selection_summary,
                    items.count { it.first in destination.gluciferFields }, items.size),
                expanded = expandedSection == title,
                onExpandedChange = { expandedSection = if (it) title else null }
            ) {
                items.forEachIndexed { index, (key, label) ->
                    if (index > 0) ControlDivider()
                    ToggleRow(stringResource(label), null, key in destination.gluciferFields, { selection(key, it) })
                }
            }
            ControlDivider()
        }
        ToggleRow(
            title = stringResource(R.string.clone_history_glucose),
            subtitle = stringResource(R.string.stats_span_days, 7),
            checked = destination.gluciferHistory,
            onCheckedChange = { onChange(destination.copy(gluciferHistory = it)) }
        )
        ControlDivider()
        ToggleRow(
            title = stringResource(R.string.clone_history_journal),
            subtitle = if (destination.gluciferJournal) null else stringResource(R.string.stats_span_days, destination.gluciferJournalDays),
            checked = destination.gluciferJournal,
            onCheckedChange = {
                if (it) onChange(destination.copy(gluciferJournal = true)) else confirmJournalClear = true
            }
        )
        GluciferDetails(destination.gluciferJournal) {
            ControlDivider()
            GluciferChoice(
                title = stringResource(R.string.export_range_title),
                value = destination.gluciferJournalDays,
                options = listOf(1, 3, 7, 14, 30, 60, 90),
                label = { stringResource(R.string.stats_span_days, it) },
                onChange = { onChange(destination.copy(gluciferJournalDays = it)) }
            )
            ControlDivider()
            ToggleRow(stringResource(R.string.glucifer_journal_notes), null,
                destination.gluciferJournalNotes, { onChange(destination.copy(gluciferJournalNotes = it)) })
            Text(stringResource(R.string.glucifer_journal_help), style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    ApiDestinationControlPanel {
        GluciferDisclosure(
            title = stringResource(R.string.outbound_api_delivery),
            summary = if (destination.gluciferLiveBypass) stringResource(R.string.glucose_meter_recheck_now)
                else stringResource(R.string.glucifer_spacing_summary, gluciferIntervalLabel(destination.gluciferMinIntervalSeconds)),
            expanded = expandedSection == R.string.outbound_api_delivery,
            onExpandedChange = { expandedSection = if (it) R.string.outbound_api_delivery else null }
        ) {
            ToggleRow(stringResource(R.string.glucifer_live_short), null, destination.gluciferLiveBypass, {
                onChange(destination.copy(gluciferLiveBypass = it))
            })
            ControlDivider()
            GluciferChoice(
                title = stringResource(R.string.glucifer_fallback_short),
                value = destination.gluciferFallbackSeconds,
                options = GluciferSendLimiter.intervals,
                label = { gluciferIntervalLabel(it) },
                onChange = { onChange(destination.copy(gluciferFallbackSeconds = it)) }
            )
            ControlDivider()
            GluciferChoice(
                title = stringResource(if (destination.gluciferLiveBypass)
                    R.string.glucifer_spacing_short else R.string.glucifer_all_spacing_title),
                value = destination.gluciferMinIntervalSeconds,
                options = GluciferSendLimiter.intervals,
                label = { gluciferIntervalLabel(it) },
                onChange = { onChange(destination.copy(gluciferMinIntervalSeconds = it)) }
            )
            TextButton(onClick = { timingHelp = true }, modifier = Modifier.padding(horizontal = 16.dp),
                shapes = ButtonDefaults.shapes(),
                contentPadding = ButtonDefaults.TextButtonWithIconContentPadding) {
                Icon(Symbols.Help, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.help))
            }
        }
    }
    if (timingHelp) GluciferHelpDialog(timing = true, onDismiss = { timingHelp = false })
    if (confirmJournalClear) {
        AlertDialog(
            onDismissRequest = { confirmJournalClear = false },
            title = { Text(stringResource(R.string.glucifer_journal_clear_title)) },
            text = { Text(stringResource(R.string.glucifer_journal_clear_body),
                modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = {
                TextButton(onClick = {
                    confirmJournalClear = false
                    onChange(destination.copy(gluciferJournal = false))
                }, shapes = ButtonDefaults.shapes(),
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text(stringResource(R.string.glucifer_journal_clear_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmJournalClear = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

/** A disclosure uses the API editor's row grid; its children own their single 16dp inset. */
@Composable
private fun GluciferDisclosure(
    title: String,
    summary: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    content: @Composable () -> Unit
) {
    ApiChoiceRow(title, summary, expanded = expanded) { onExpandedChange(!expanded) }
    GluciferDetails(expanded) {
        ControlDivider()
        content()
    }
}

/** Reveal rows from their header; their width and text wrapping never animate. */
@Composable
private fun GluciferDetails(visible: Boolean, content: @Composable () -> Unit) {
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        visible = visible,
        enter = expandVertically(motion.defaultSpatialSpec(), expandFrom = Alignment.Top) + fadeIn(motion.defaultEffectsSpec()),
        exit = shrinkVertically(motion.defaultSpatialSpec(), shrinkTowards = Alignment.Top) + fadeOut(motion.fastEffectsSpec()),
    ) {
        Column(Modifier.fillMaxWidth()) { content() }
    }
}

@Composable
private fun gluciferIntervalLabel(seconds: Int): String = when {
    seconds >= 3600 -> stringResource(R.string.stats_duration_hours, seconds / 3600)
    seconds >= 60 -> stringResource(R.string.stats_duration_minutes, seconds / 60)
    else -> stringResource(R.string.voice_bt_announce_delay_value, seconds)
}

/** Long lists of time choices stay in a labelled selector, rather than filling the page. */
@Composable
private fun GluciferChoice(
    title: String,
    value: Int,
    options: List<Int>,
    label: @Composable (Int) -> String,
    onChange: (Int) -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val labels = options.map { label(it) }
    Box {
        ApiChoiceRow(title, label(value)) { expanded = true }
        DropdownMenuPopup(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuGroup(
                shapes = MenuDefaults.groupShape(0, 1),
                modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())
            ) {
                options.forEachIndexed { index, option ->
                    SelectableDropdownMenuItem(
                        selected = option == value,
                        shapes = MenuDefaults.itemShape(index, options.size),
                        text = { Text(labels[index]) },
                        onClick = { onChange(option); expanded = false }
                    )
                }
            }
        }
    }
}

@Composable
internal fun GluciferHelpDialog(timing: Boolean = false, onDismiss: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (timing) R.string.outbound_api_delivery else R.string.glucifer_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (timing) {
                    Text(stringResource(R.string.glucifer_live_bypass_help))
                    Text(stringResource(R.string.glucifer_fallback_help))
                    Text(stringResource(R.string.glucifer_background_spacing_help))
                    Text(stringResource(R.string.glucifer_all_spacing_help))
                } else {
                    Text(stringResource(R.string.glucifer_description))
                    Text(stringResource(R.string.glucifer_help_install))
                    Text(stringResource(R.string.glucifer_help_pair))
                    Text(stringResource(R.string.glucifer_help_test))
                    TextButton(onClick = { uriHandler.openUri(GLUCIFER_SETUP_GUIDE) }, shapes = ButtonDefaults.shapes(),
                        contentPadding = ButtonDefaults.TextButtonWithIconContentPadding) {
                        Icon(Symbols.OpenInNewFilled, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.glucifer_setup_guide))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes(),
                contentPadding = ButtonDefaults.TextButtonContentPadding) { Text(stringResource(R.string.close)) }
        }
    )
}
