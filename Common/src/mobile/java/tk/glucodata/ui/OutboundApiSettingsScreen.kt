@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)

package tk.glucodata.ui

import tk.glucodata.ui.components.ExpressiveFieldDefaults
import androidx.compose.material3.TextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.ListItemDefaults
import tk.glucodata.ui.components.ExpressiveTextField
import tk.glucodata.ui.components.GlucoseFieldLabel
import tk.glucodata.ui.components.PasswordVisibilityButton
import tk.glucodata.ui.components.ExpandableEditorCard
import tk.glucodata.ui.components.IconTile
import tk.glucodata.ui.components.AdaptiveTrailingRow
import tk.glucodata.ui.components.IconButtonTooltip
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ButtonDefaults
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.RadioButton
import tk.glucodata.ui.components.AdaptiveFieldRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import androidx.compose.runtime.DisposableEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import tk.glucodata.Applic
import tk.glucodata.OutboundApi
import tk.glucodata.OutboundApiInsulinTokens
import tk.glucodata.OutboundApiSettings
import tk.glucodata.R
import tk.glucodata.GluciferSetup
import tk.glucodata.ui.setup.rememberUnifiedQrScanLauncher
import tk.glucodata.data.journal.JournalRepository
import tk.glucodata.sms.SmsWatchdog
import tk.glucodata.ui.components.AppScaffold
import tk.glucodata.ui.components.AppTopBar
import tk.glucodata.ui.components.scrollsUnderTopBar
import tk.glucodata.ui.components.CardPosition
import tk.glucodata.ui.components.CompactSheetDragHandle
import tk.glucodata.ui.components.SettingsItem
import tk.glucodata.ui.components.StableModalBottomSheet
import tk.glucodata.ui.components.StyledSwitch
import tk.glucodata.ui.components.cardShape
import tk.glucodata.ui.symbols.Symbols

@Composable
fun OutboundApiSettingsScreen(navController: NavController) {
    val context = LocalContext.current
    val listState = rememberLazyListState()
    var config by remember { mutableStateOf(OutboundApiSettings.load(context)) }
    var expandedId by rememberSaveable {
        mutableStateOf(config.destinations.firstOrNull { it.enabled && !it.isReady() }?.id)
    }
    var showSecretForId by rememberSaveable { mutableStateOf<String?>(null) }
    var showAddSheet by rememberSaveable { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<OutboundApiSettings.Destination?>(null) }
    DisposableEffect(context) {
        val unsubscribe = OutboundApiSettings.observe(context) { config = it }
        onDispose { unsubscribe() }
    }

    fun save(next: OutboundApiSettings.Config) {
        val normalized = next.copy(enabled = true)
        config = normalized
        OutboundApiSettings.save(context, normalized)
    }

    fun updateDestination(
        destinationId: String,
        transform: (OutboundApiSettings.Destination) -> OutboundApiSettings.Destination
    ) {
        save(config.copy(destinations = config.destinations.map { destination ->
            if (destination.id == destinationId) transform(destination) else destination
        }))
    }

    fun addDestination(preset: String) {
        val destination = OutboundApiSettings.createDestination(preset)
        save(config.copy(destinations = config.destinations + destination))
        expandedId = destination.id
        // The heading occupies item zero. Keep the newly appended editor reachable.
        listState.requestScrollToItem(if (config.destinations.size == 1) 0 else config.destinations.size)
        showSecretForId = null
        showAddSheet = false
    }

    fun deleteDestination(destination: OutboundApiSettings.Destination) {
        val remaining = config.destinations.filterNot { it.id == destination.id }
        save(config.copy(destinations = remaining))
        if (expandedId == destination.id) expandedId = null
        pendingDelete = null
        showSecretForId = null
    }

    fun sendTest(destination: OutboundApiSettings.Destination) {
        val message = if (destination.isSms()) {
            when (SmsWatchdog.sendTest(context, destination.id)) {
                SmsWatchdog.TEST_SENT -> R.string.sms_test_sent
                SmsWatchdog.TEST_NO_PERMISSION -> R.string.sms_test_no_permission
                SmsWatchdog.TEST_NO_TELEPHONY -> R.string.sms_test_no_telephony
                SmsWatchdog.TEST_BUDGET_EXHAUSTED -> R.string.sms_test_budget
                else -> R.string.sms_test_no_contacts
            }
        } else {
            when (OutboundApi.enqueueCurrentTest(context, destination.id)) {
                OutboundApi.TEST_QUEUED -> R.string.outbound_api_test_queued
                OutboundApi.TEST_NO_CURRENT_READING -> R.string.outbound_api_no_current_reading
                else -> R.string.outbound_api_not_configured
            }
        }
        Toast.makeText(context, context.getString(message), Toast.LENGTH_SHORT).show()
        config = OutboundApiSettings.load(context)
    }

    LaunchedEffect(config.destinations.size) {
        if (expandedId != null && config.destinations.none { it.id == expandedId }) {
            expandedId = null
        }
    }

    if (showAddSheet) {
        PresetPickerSheet(
            onDismiss = { showAddSheet = false },
            onPreset = ::addDestination
        )
    }

    pendingDelete?.let { destination ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            icon = { Icon(Symbols.DeleteFilled, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
            title = { Text(stringResource(R.string.deletequestion)) },
            text = {
                Text(
                    stringResource(
                        R.string.outbound_api_delete_destination_message,
                        destination.resolvedName()
                    )
                )
            },
            confirmButton = {
                TextButton(onClick = { deleteDestination(destination) }, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.TextButtonContentPadding) {
                    Text(stringResource(R.string.delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.TextButtonContentPadding) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }

    AppScaffold(
        contentWindowInsets = WindowInsets.safeDrawing,
        floatingActionButton = {
            val empty = config.destinations.isEmpty()
            val label = stringResource(R.string.outbound_api_add_destination)
            ExtendedFloatingActionButton(
                expanded = empty,
                onClick = { showAddSheet = true },
                modifier = Modifier.semantics { contentDescription = label },
                icon = { Icon(Symbols.AddFilled, null) },
                text = { Text(label) }
            )
        },
        topBar = {
            AppTopBar(
                title = stringResource(R.string.outbound_api_settings_title),
                onNavigateBack = { navController.popBackStack() },
            )
        }
    ) { padding ->
        LazyColumn(
            state = listState.scrollsUnderTopBar(),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 100.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (config.destinations.isNotEmpty()) item("outbound_destinations") {
                SettingsSubsectionTitle(stringResource(R.string.outbound_api_destinations))
            }
            items(config.destinations, key = { it.id }) { destination ->
                DestinationCard(
                    destination = destination,
                    expanded = destination.id == expandedId,
                    showSecret = showSecretForId == destination.id,
                    onToggleExpanded = {
                        expandedId = if (expandedId == destination.id) null else destination.id
                    },
                    onEnabledChange = { checked ->
                        updateDestination(destination.id) { it.copy(enabled = checked) }
                        if (checked) expandedId = destination.id
                    },
                    onDelete = { pendingDelete = destination },
                    onShowSecretChange = { show -> showSecretForId = if (show) destination.id else null },
                    onChange = { updated -> updateDestination(destination.id) { updated } },
                    onChangePreset = { preset ->
                        updateDestination(destination.id) { it.withPreset(preset) }
                        showSecretForId = null
                    },
                    onSendTest = { sendTest(destination) }
                )
            }

            item("api_source_entry") {
                SettingsItem(
                    title = stringResource(R.string.api_source_settings_title),
                    modifier = Modifier.padding(top = if (config.destinations.isEmpty()) 0.dp else 16.dp),
                    subtitle = stringResource(R.string.api_source_desc),
                    icon = Symbols.CloudDownloadFilled,
                    iconTint = MaterialTheme.colorScheme.tertiary,
                    position = CardPosition.SINGLE,
                    onClick = { navController.navigate("settings/api-source") }
                )
            }
            if (config.destinations.isEmpty()) item("empty_destinations") {
                Column(
                    Modifier.fillMaxWidth().fillParentMaxHeight(0.75f).padding(vertical = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    DestinationIllustration()
                    Text(stringResource(R.string.outbound_api_no_destinations),
                        Modifier.padding(top = 20.dp), style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center)
                    Text(stringResource(R.string.outbound_api_empty_hint),
                        Modifier.widthIn(max = 320.dp).padding(top = 8.dp, start = 12.dp, end = 12.dp),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun DestinationCard(
    destination: OutboundApiSettings.Destination,
    expanded: Boolean,
    showSecret: Boolean,
    onToggleExpanded: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onShowSecretChange: (Boolean) -> Unit,
    onChange: (OutboundApiSettings.Destination) -> Unit,
    onChangePreset: (String) -> Unit,
    onSendTest: () -> Unit
) {
    val container = if (destination.enabled || expanded) {
        MaterialTheme.colorScheme.surfaceContainerHigh
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }
    val spec = presetSpec(destination.normalizedPreset())
    val presetLabel = stringResource(if (destination.isGlucifer()) R.string.glucifer_title else spec.titleRes)
    val title = destination.resolvedName().takeUnless { it == OutboundApiSettings.defaultName(spec.id) } ?: presetLabel
    ExpandableEditorCard(
        title = title,
        subtitle = when {
            destination.enabled && !destination.isReady() -> stringResource(R.string.calibration_model_row_incomplete)
            else -> presetLabel.takeUnless { it.equals(title, ignoreCase = true) }
        },
        expanded = expanded, onToggleExpanded = onToggleExpanded, onDelete = onDelete,
        titleMaxLines = 2,
        leadingContent = { IconTile(spec.icon, MaterialTheme.colorScheme.primary) },
        containerColor = container,
        headerControls = {
            StyledSwitch(checked = destination.enabled, onCheckedChange = onEnabledChange,
                modifier = Modifier.semantics { contentDescription = title })
        },
    ) {
        DestinationEditor(
            destination = destination,
            showSecret = showSecret,
            onShowSecretChange = onShowSecretChange,
            onChange = onChange,
            onChangePreset = onChangePreset
        )
        DestinationStatus(destination = destination)
        var confirmTestSms by remember(destination.id) { mutableStateOf(false) }
        if (confirmTestSms) {
            val recipientCount = destination.smsPolicy.numbers().size
            AlertDialog(
                onDismissRequest = { confirmTestSms = false },
                icon = { Icon(Symbols.SmsFilled, contentDescription = null) },
                title = { Text(stringResource(R.string.sms_test_confirm_title)) },
                text = {
                    Text(
                        stringResource(
                            R.string.sms_test_confirm_message,
                            recipientCount
                        )
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmTestSms = false
                        onSendTest()
                    },
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = ButtonDefaults.TextButtonContentPadding) {
                        Text(stringResource(R.string.sms_send_test))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmTestSms = false }, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.TextButtonContentPadding) {
                        Text(stringResource(R.string.cancel))
                    }
                }
            )
        }
        // A test SMS is charged and must be confirmed.
        Button(
            onClick = { if (destination.isSms()) confirmTestSms = true else onSendTest() },
            enabled = destination.isReady(),
            modifier = Modifier.fillMaxWidth(),
            shapes = ButtonDefaults.shapes(),
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding
        ) {
            Icon(if (destination.isSms()) Symbols.SmsFilled else Symbols.SendFilled, null)
            Text(stringResource(if (destination.isSms()) R.string.sms_send_test else R.string.outbound_api_send_test),
                Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun DestinationIllustration() {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(184.dp, 140.dp)) {
        Canvas(Modifier.fillMaxSize()) {
            val scale = size.width / 184f
            fun point(x: Int, y: Int) = Offset(x * scale, y * scale)
            fun line(from: Offset, to: Offset, tint: Color, width: Int) =
                drawLine(tint, from, to, width * scale, StrokeCap.Round)
            fun rect(x: Int, y: Int, w: Int, h: Int, radius: Int, tint: Color) =
                drawRoundRect(tint, point(x, y), Size(w * scale, h * scale), CornerRadius(radius * scale))
            drawCircle(colors.surfaceContainerHigh, 65 * scale, point(84, 70))
            for (end in listOf(point(128, 22), point(162, 70), point(128, 118))) {
                line(point(68, 70), end, colors.outlineVariant, 3)
            }
            rect(6, 14, 66, 112, 14, colors.onSurfaceVariant)
            rect(10, 18, 58, 104, 10, colors.primaryContainer)
            line(point(32, 25), point(46, 25), colors.onPrimaryContainer, 3)
            line(point(30, 115), point(48, 115), colors.onPrimaryContainer, 2)
            val trace = listOf(point(17, 81), point(28, 73), point(38, 76), point(52, 57), point(60, 59))
            trace.zipWithNext { a, b -> line(a, b, colors.onPrimaryContainer, 3) }
            drawCircle(colors.onPrimaryContainer, 4 * scale, trace.last())
        }
        @Composable fun endpoint(x: Int, y: Int, icon: ImageVector, background: Color, tint: Color) {
            Surface(Modifier.absoluteOffset(x.dp, y.dp).size(44.dp), shape = MaterialTheme.shapes.large, color = background) {
                Box(contentAlignment = Alignment.Center) { Icon(icon, null, tint = tint) }
            }
        }
        endpoint(106, 0, Symbols.SendFilled, colors.secondaryContainer, colors.onSecondaryContainer)
        endpoint(140, 48, Symbols.WebhookFilled, colors.primaryContainer, colors.onPrimaryContainer)
        endpoint(106, 96, Symbols.SmsFilled, colors.tertiaryContainer, colors.onTertiaryContainer)
    }
}

@Composable
internal fun DestinationEditor(
    destination: OutboundApiSettings.Destination,
    showSecret: Boolean,
    onShowSecretChange: (Boolean) -> Unit,
    onChange: (OutboundApiSettings.Destination) -> Unit,
    onChangePreset: (String) -> Unit
) {
    val preset = destination.normalizedPreset()
    val isGlucifer = destination.isGlucifer()
    val isCustom = preset == OutboundApiSettings.PRESET_CUSTOM_JSON
    val isVk = preset == OutboundApiSettings.PRESET_GLUCO_WATCH_VK ||
        preset == OutboundApiSettings.PRESET_VK_MESSAGES
    val isTelegram = preset == OutboundApiSettings.PRESET_TELEGRAM_BOT
    val isSms = preset == OutboundApiSettings.PRESET_SMS
    var showPresetSheet by rememberSaveable(destination.id) { mutableStateOf(false) }

    if (showPresetSheet) {
        PresetPickerSheet(
            title = stringResource(R.string.outbound_api_provider),
            selectedPreset = preset,
            onDismiss = { showPresetSheet = false },
            onPreset = {
                onChangePreset(it)
                showPresetSheet = false
            }
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (isGlucifer) GluciferConnectionHeading()
        else SettingsSubsectionTitle(stringResource(R.string.outbound_api_connection))
        ApiChoiceRow(
            label = stringResource(R.string.outbound_api_provider),
            value = stringResource(presetSpec(preset).titleRes),
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            wrapValue = true,
            onClick = { showPresetSheet = true }
        )
    }
    ExpressiveTextField(
        value = destination.name,
        onValueChange = { onChange(destination.copy(name = it)) },
        modifier = Modifier.fillMaxWidth(),
        singleLine = true,
        label = { Text(stringResource(R.string.outbound_api_destination_name)) },
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Next
        )
    )

    if (isSms) {
        // SMS has no endpoint, headers or trigger thresholds of its own; everything
        // it needs lives in its policy editor.
        SmsDestinationEditor(destination = destination, onChange = onChange)
        TemplateEditor(destination = destination, onChange = onChange)
        return
    }

    if (isTelegram || isVk) {
        ExpressiveTextField(
            value = destination.token,
            onValueChange = { onChange(destination.copy(token = it)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = {
                Text(
                    stringResource(
                        if (isTelegram) R.string.outbound_api_telegram_token else R.string.outbound_api_vk_token
                    )
                )
            },
            leadingIcon = { Icon(Symbols.KeyFilled, contentDescription = null) },
            visualTransformation = if (showSecret) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                PasswordVisibilityButton(showSecret) { onShowSecretChange(!showSecret) }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Next
            )
        )
        ExpressiveTextField(
            value = destination.chatId,
            onValueChange = { onChange(destination.copy(chatId = it)) },
            modifier = Modifier.fillMaxWidth(),
            minLines = 1,
            label = { Text(stringResource(R.string.outbound_api_recipient_ids)) },
            supportingText = {
                Text(
                    stringResource(
                        if (isTelegram) {
                            R.string.outbound_api_telegram_recipient_help
                        } else {
                            R.string.outbound_api_vk_recipient_help
                        }
                    )
                )
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Next
            )
        )
    }

    if (isGlucifer) GluciferQrSetup(destination, onChange)
    val invalidWebhook = isGlucifer && destination.url.isNotBlank() && GluciferSetup.parseQr(destination.url) == null
    ExpressiveTextField(
        isError = invalidWebhook,
        value = destination.url.ifBlank { OutboundApiSettings.defaultUrl(preset) },
        onValueChange = { url ->
            // Wrap a long endpoint visually, but never save a line break in it.
            if ('\r' !in url && '\n' !in url) onChange(destination.copy(url = url))
        },
        modifier = Modifier.fillMaxWidth(),
        singleLine = isGlucifer && !showSecret,
        maxLines = if (isGlucifer && !showSecret) 1 else 3,
        label = { Text(stringResource(R.string.outbound_api_url_label)) },
        supportingText = if (invalidWebhook) {
            { Text(stringResource(R.string.nightscout_status_response_invalid_url) + " " + stringResource(R.string.glucifer_webhook_example)) }
        } else if (isTelegram) {
            { Text(stringResource(R.string.outbound_api_url_template_help)) }
        } else null,
        leadingIcon = { Icon(Symbols.LinkFilled, contentDescription = null) },
        visualTransformation = if (isGlucifer && !showSecret) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = if (isGlucifer) {
            { PasswordVisibilityButton(showSecret) { onShowSecretChange(!showSecret) } }
        } else null,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (isGlucifer) KeyboardType.Password else KeyboardType.Uri,
            imeAction = if (isGlucifer) ImeAction.Done else ImeAction.Next
        )
    )

    if (isGlucifer) {
        GluciferOptions(destination, onChange)
        return
    }

    ExpressiveTextField(
        value = destination.headers,
        onValueChange = { onChange(destination.copy(headers = it)) },
        modifier = Modifier.fillMaxWidth(),
        minLines = if (isCustom) 3 else 1,
        label = { Text(stringResource(R.string.outbound_api_headers)) },
        placeholder = { Text(stringResource(R.string.outbound_api_headers_placeholder)) },
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Default
        )
    )

    if (isVk) {
        ExpressiveTextField(
            value = destination.apiVersion,
            onValueChange = { onChange(destination.copy(apiVersion = it)) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(stringResource(R.string.outbound_api_vk_version)) },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Done
            )
        )
    }

    DeliverySection(destination = destination, onChange = onChange)
    if (isTelegram) {
        BubbleRefreshSection(destination = destination, onChange = onChange)
    }
    TemplateEditor(destination = destination, onChange = onChange)
}

@Composable
private fun DeliverySection(
    destination: OutboundApiSettings.Destination,
    onChange: (OutboundApiSettings.Destination) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsSubsectionTitle(stringResource(R.string.outbound_api_delivery))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = cardShape(CardPosition.SINGLE, radius = 16.dp),
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier.padding(bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TriggerPicker(destination = destination, onChange = onChange)
                ExpressiveTextField(
                    value = destination.minIntervalMinutes.toString(),
                    onValueChange = { raw ->
                        onChange(destination.copy(minIntervalMinutes = raw.filter { it.isDigit() }.toIntOrNull() ?: 0))
                    },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    singleLine = true,
                    label = { Text(stringResource(R.string.outbound_api_min_interval)) },
                    supportingText = { Text(stringResource(R.string.outbound_api_min_interval_desc)) },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Next
                    )
                )
            }
        }
    }
}

@Composable
internal fun ApiChoiceRow(
    label: String,
    value: String,
    spokenValue: String = value,
    expanded: Boolean? = null,
    containerColor: Color = Color.Transparent,
    wrapValue: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().semantics {
            if (spokenValue != value) contentDescription = "$label, $spokenValue"
        },
        shape = cardShape(CardPosition.SINGLE),
        color = containerColor
    ) {
        AdaptiveTrailingRow(
            modifier = Modifier.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
            wrapTrailingValue = wrapValue,
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(value, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.primary)
                    val angle by animateFloatAsState(if (expanded == true) 180f else 0f,
                        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(), label = "disclosureChevron")
                    Icon(
                        Symbols.ExpandMoreFilled, modifier = Modifier.graphicsLayer { rotationZ = angle },
                        contentDescription = expanded?.let { stringResource(if (it) R.string.show_less else R.string.show_more) },
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        ) {
            Text(label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun TriggerPicker(
    destination: OutboundApiSettings.Destination,
    onChange: (OutboundApiSettings.Destination) -> Unit
) {
    var showSheet by rememberSaveable(destination.id) { mutableStateOf(false) }
    if (showSheet) {
        TriggerEditorSheet(
            destination = destination,
            onDismiss = { showSheet = false },
            onChange = onChange
        )
    }

    ApiChoiceRow(
        label = stringResource(R.string.outbound_api_trigger),
        value = triggerSummary(destination),
        spokenValue = triggerSummary(destination, spoken = true),
        onClick = { showSheet = true }
    )
}

@Composable
private fun TriggerEditorSheet(
    destination: OutboundApiSettings.Destination,
    onDismiss: () -> Unit,
    onChange: (OutboundApiSettings.Destination) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    StableModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { CompactSheetDragHandle() },
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        TriggerEditorContent(destination, onChange)
    }
}

@Composable
internal fun TriggerEditorContent(
    destination: OutboundApiSettings.Destination,
    onChange: (OutboundApiSettings.Destination) -> Unit
) {
    var lowText by rememberSaveable(destination.id) {
        mutableStateOf(formatThreshold(destination.triggerLowMgdl))
    }
    var highText by rememberSaveable(destination.id) {
        mutableStateOf(formatThreshold(destination.triggerHighMgdl))
    }
    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        Text(
            text = stringResource(R.string.outbound_api_trigger),
            style = MaterialTheme.typography.titleLarge
        )
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            triggerModes.forEachIndexed { index, mode ->
                val selected = destination.normalizedTriggerMode() == mode
                val spoken = triggerSummary(destination, mode, spoken = true)
                val position = when (index) {
                    0 -> CardPosition.TOP
                    triggerModes.lastIndex -> CardPosition.BOTTOM
                    else -> CardPosition.MIDDLE
                }
                Surface(
                    shape = cardShape(position),
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth()
                            .semantics { contentDescription = spoken }
                            .selectable(selected = selected, role = Role.RadioButton,
                                onClick = { onChange(destination.copy(triggerMode = mode)) })
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Text(triggerSummary(destination, mode), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
        AdaptiveFieldRow {
            ExpressiveTextField(
                value = lowText,
                onValueChange = { raw ->
                    lowText = raw.filterThresholdInput()
                    parseThreshold(lowText, destination.triggerLowMgdl)?.let { threshold ->
                        onChange(destination.copy(triggerLowMgdl = threshold))
                    }
                },
                singleLine = true,
                label = { GlucoseFieldLabel(stringResource(R.string.low)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next)
            )
            ExpressiveTextField(
                value = highText,
                onValueChange = { raw ->
                    highText = raw.filterThresholdInput()
                    parseThreshold(highText, destination.triggerHighMgdl)?.let { threshold ->
                        onChange(destination.copy(triggerHighMgdl = threshold))
                    }
                },
                singleLine = true,
                label = { GlucoseFieldLabel(stringResource(R.string.high)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done)
            )
        }
    }
}

/** The nested control surface used by API destinations, matching Telegram. */
@Composable
internal fun ApiDestinationControlPanel(content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = cardShape(CardPosition.SINGLE, radius = 16.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), content = content)
    }
}

@Composable
internal fun BubbleRefreshSection(
    destination: OutboundApiSettings.Destination,
    onChange: (OutboundApiSettings.Destination) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsSubsectionTitle(stringResource(R.string.outbound_api_bubble_title))
        BubbleRefreshControls(destination, onChange)
    }
}

@Composable
private fun BubbleRefreshControls(
    destination: OutboundApiSettings.Destination,
    onChange: (OutboundApiSettings.Destination) -> Unit
) {
    ApiDestinationControlPanel {
        ToggleRow(
            title = stringResource(R.string.outbound_api_bubble_refresh_title),
            subtitle = stringResource(R.string.outbound_api_bubble_refresh_desc),
            checked = destination.refreshInPlaceEnabled,
            onCheckedChange = { checked ->
                onChange(destination.copy(refreshInPlaceEnabled = checked))
            }
        )
        if (destination.refreshInPlaceEnabled) {
            ControlDivider()
            NumberStepper(
                label = stringResource(R.string.outbound_api_bubble_refresh_window),
                value = destination.refreshWindowMinutes,
                range = 1..60,
                onChange = { onChange(destination.copy(refreshWindowMinutes = it)) }
            )
        }
        ControlDivider()
        ToggleRow(
            title = stringResource(R.string.outbound_api_bubble_suppress_title),
            subtitle = stringResource(R.string.outbound_api_bubble_suppress_desc),
            checked = destination.suppressDeltaBelowMgdl > 0,
            onCheckedChange = { checked ->
                onChange(
                    destination.copy(
                        suppressDeltaBelowMgdl = if (checked) {
                            OutboundApiSettings.DEFAULT_SUPPRESS_DELTA_BELOW_MGDL
                        } else 0
                    )
                )
            }
        )
        ControlDivider()
        ToggleRow(
            title = stringResource(R.string.outbound_api_bubble_stale_title),
            subtitle = stringResource(R.string.outbound_api_bubble_stale_desc),
            checked = destination.staleEnabled,
            onCheckedChange = { checked ->
                onChange(destination.copy(staleEnabled = checked))
            }
        )
        if (destination.staleEnabled) {
            ControlDivider()
            NumberStepper(
                label = stringResource(R.string.outbound_api_bubble_stale_threshold),
                value = destination.staleThresholdMinutes,
                range = 1..120,
                onChange = { stale ->
                    val missed = if (destination.missedThresholdMinutes <= stale) stale + 1
                    else destination.missedThresholdMinutes
                    onChange(
                        destination.copy(
                            staleThresholdMinutes = stale,
                            missedThresholdMinutes = missed
                        )
                    )
                }
            )
            ControlDivider()
            NumberStepper(
                label = stringResource(R.string.outbound_api_bubble_missed_threshold),
                value = destination.missedThresholdMinutes,
                range = (destination.staleThresholdMinutes + 1)..240,
                onChange = { onChange(destination.copy(missedThresholdMinutes = it)) }
            )
        }
    }
}

@Composable
internal fun ControlDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.38f)
    )
}

@Composable
internal fun ToggleRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    AdaptiveTrailingRow(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (subtitle.isNullOrBlank()) 64.dp else 72.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        spacing = 12.dp,
        trailingContent = { StyledSwitch(checked = checked, enabled = enabled, onCheckedChange = null) }
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
internal fun NumberStepper(
    label: String,
    value: Int,
    range: IntRange,
    onChange: (Int) -> Unit
) {
    AdaptiveTrailingRow(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        trailingContent = {
            Surface(
                shape = cardShape(CardPosition.SINGLE, radius = 24.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHighest
            ) {
                Row(
                    modifier = Modifier.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButtonTooltip(stringResource(R.string.outbound_api_decrease_value)) {
                        IconButton(
                            onClick = { onChange((value - 1).coerceAtLeast(range.first)) },
                            enabled = value > range.first,
                            modifier = Modifier.size(48.dp),
                            shapes = IconButtonDefaults.shapes()
                        ) {
                            Icon(
                                Symbols.RemoveFilled,
                                contentDescription = stringResource(R.string.outbound_api_decrease_value)
                            )
                        }
                    }
                    Text(
                        text = value.toString(),
                        modifier = Modifier.widthIn(min = 34.dp),
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    IconButtonTooltip(stringResource(R.string.outbound_api_increase_value)) {
                        IconButton(
                            onClick = { onChange((value + 1).coerceAtMost(range.last)) },
                            enabled = value < range.last,
                            modifier = Modifier.size(48.dp),
                            shapes = IconButtonDefaults.shapes()
                        ) {
                            Icon(
                                Symbols.AddFilled,
                                contentDescription = stringResource(R.string.outbound_api_increase_value)
                            )
                        }
                    }
                }
            }
        }
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun TemplateEditor(
    destination: OutboundApiSettings.Destination,
    onChange: (OutboundApiSettings.Destination) -> Unit
) {
    var field by remember(destination.id) {
        mutableStateOf(
            TextFieldValue(
                text = destination.messageTemplate,
                selection = TextRange(destination.messageTemplate.length)
            )
        )
    }
    LaunchedEffect(destination.id, destination.messageTemplate) {
        if (destination.messageTemplate != field.text) {
            field = TextFieldValue(
                text = destination.messageTemplate,
                selection = TextRange(destination.messageTemplate.length)
            )
        }
    }

    fun replaceSelection(token: String) {
        val start = minOf(field.selection.start, field.selection.end).coerceIn(0, field.text.length)
        val end = maxOf(field.selection.start, field.selection.end).coerceIn(0, field.text.length)
        val nextText = field.text.replaceRange(start, end, token)
        val nextCursor = start + token.length
        field = TextFieldValue(nextText, TextRange(nextCursor))
        onChange(destination.copy(messageTemplate = nextText))
    }

    TextField(
        shape = ExpressiveFieldDefaults.shape,
        colors = ExpressiveFieldDefaults.colors(),
        value = field,
        onValueChange = {
            field = it
            onChange(destination.copy(messageTemplate = it.text))
        },
        modifier = Modifier.fillMaxWidth(),
        minLines = 3,
        label = { Text(stringResource(R.string.outbound_api_message_template)) },
        supportingText = { Text(stringResource(R.string.outbound_api_template_desc)) },
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Text,
            imeAction = ImeAction.Default
        )
    )

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        templateTokens.forEach { token ->
            AssistChip(
                onClick = { replaceSelection(token) },
                label = { Text(token) }
            )
        }
    }

    // Insulin-type tokens are spelled after the user's own preset names, which
    // may be in any script — chips are the only practical way to enter them.
    val insulinTokens = insulinTemplateTokens()
    if (insulinTokens.isNotEmpty()) {
        SettingsSubsectionTitle(stringResource(R.string.outbound_api_insulin_tokens))
        Text(
            text = stringResource(R.string.outbound_api_insulin_tokens_desc),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            insulinTokens.forEach { token ->
                AssistChip(
                    onClick = { replaceSelection(token) },
                    label = { Text(token) }
                )
            }
        }
    }
}

/** Tokens for the insulin types the journal currently has active, in display order. */
@Composable
private fun insulinTemplateTokens(): List<String> {
    val tokens by produceState(initialValue = emptyList<String>()) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                OutboundApiInsulinTokens.tokensForNames(
                    JournalRepository().getInsulinPresetsSnapshot()
                        .filterNot { it.isArchived }
                        .sortedBy { it.sortOrder }
                        .map { it.displayName }
                )
            }.getOrDefault(emptyList())
        }
    }
    return tokens
}

@Composable
private fun DestinationStatus(destination: OutboundApiSettings.Destination) {
    val context = LocalContext.current
    fun formatTime(epochMillis: Long): String {
        if (epochMillis <= 0L) return context.getString(R.string.outbound_api_status_never)
        return DateFormat.getDateTimeInstance(
            DateFormat.SHORT,
            DateFormat.SHORT,
            Locale.getDefault()
        ).format(Date(epochMillis))
    }

    SettingsSubsectionTitle(stringResource(R.string.status))
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = stringResource(R.string.outbound_api_last_success_format, formatTime(destination.lastSuccessAtMs)),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = stringResource(R.string.outbound_api_last_attempt_format, formatTime(destination.lastAttemptAtMs)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (destination.lastResponseCode != 0) {
            Text(
                text = stringResource(R.string.outbound_api_last_code_format, destination.lastResponseCode),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        destination.lastError?.takeIf { it.isNotBlank() }?.let { error ->
            Text(
                text = stringResource(R.string.outbound_api_last_error_format, error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
internal fun SettingsSubsectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 2.dp)
    )
}

@Composable
internal fun PresetPickerSheet(
    title: String = stringResource(R.string.outbound_api_add_destination),
    presets: List<ApiPresetSpec> = destinationPresets,
    selectedPreset: String? = null,
    onDismiss: () -> Unit,
    onPreset: (String) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    StableModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { CompactSheetDragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(bottom = 4.dp)
            )
            ApiPresetList(presets, selectedPreset, onPreset)
        }
    }
}

@Composable
private fun ApiPresetList(presets: List<ApiPresetSpec>, selectedPreset: String?, onPreset: (String) -> Unit) {
    val colors = ListItemDefaults.segmentedColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        leadingContentColor = MaterialTheme.colorScheme.primary
    )
    Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        presets.forEachIndexed { index, spec ->
            val current = selectedPreset == spec.id
            SegmentedListItem(
                onClick = { onPreset(spec.id) },
                modifier = Modifier.fillMaxWidth().semantics { if (selectedPreset != null) selected = current },
                shapes = ListItemDefaults.segmentedShapes(index, presets.size),
                colors = colors,
                verticalAlignment = Alignment.CenterVertically,
                leadingContent = { Icon(spec.icon, null) },
                trailingContent = if (current) {
                    { Icon(Symbols.CheckFilled, null, tint = MaterialTheme.colorScheme.primary) }
                } else null
            ) {
                Text(stringResource(spec.titleRes))
            }
        }
    }
}

internal data class ApiPresetSpec(
    val id: String,
    val titleRes: Int,
    val icon: ImageVector
)

private val destinationPresets by lazy {
    listOf(
        ApiPresetSpec(
            id = OutboundApiSettings.PRESET_CUSTOM_JSON,
            titleRes = R.string.outbound_api_preset_custom_json,
            icon = Symbols.WebhookFilled
        ),
        ApiPresetSpec(
            id = OutboundApiSettings.PRESET_SMS,
            titleRes = R.string.outbound_api_preset_sms,
            icon = Symbols.SmsFilled
        ),
        ApiPresetSpec(
            id = OutboundApiSettings.PRESET_TELEGRAM_BOT,
            titleRes = R.string.outbound_api_preset_telegram,
            icon = Symbols.SendFilled
        ),
        ApiPresetSpec(
            id = OutboundApiSettings.PRESET_GLUCO_WATCH_VK,
            titleRes = R.string.outbound_api_preset_gluco_watch_vk,
            icon = Symbols.WatchFilled
        ),
        ApiPresetSpec(
            id = OutboundApiSettings.PRESET_VK_MESSAGES,
            titleRes = R.string.outbound_api_preset_vk,
            icon = Symbols.MessageFilled
        ),
        ApiPresetSpec(
            id = OutboundApiSettings.PRESET_GLUCIFER,
            titleRes = R.string.glucifer_preset,
            icon = Symbols.HubFilled
        )
    )
}

private fun presetSpec(preset: String) = destinationPresets.firstOrNull { it.id == preset } ?: destinationPresets.first()

private val triggerModes = listOf(
    OutboundApiSettings.TRIGGER_ALWAYS,
    OutboundApiSettings.TRIGGER_AT_OR_BELOW,
    OutboundApiSettings.TRIGGER_AT_OR_ABOVE,
    OutboundApiSettings.TRIGGER_OUTSIDE_RANGE
)

@Composable
private fun triggerSummary(
    destination: OutboundApiSettings.Destination,
    mode: String = destination.normalizedTriggerMode(),
    spoken: Boolean = false
): String {
    val suffix = if (spoken) " " + stringResource(if (Applic.unit == 1) R.string.unit_mmol else R.string.unit_mg) else ""
    val low = formatThreshold(destination.triggerLowMgdl) + suffix
    val high = formatThreshold(destination.triggerHighMgdl) + suffix
    return when (mode) {
        OutboundApiSettings.TRIGGER_AT_OR_BELOW ->
            stringResource(R.string.outbound_api_trigger_summary_low, low)
        OutboundApiSettings.TRIGGER_AT_OR_ABOVE ->
            stringResource(R.string.outbound_api_trigger_summary_high, high)
        OutboundApiSettings.TRIGGER_OUTSIDE_RANGE ->
            stringResource(R.string.outbound_api_trigger_summary_range, low, high)
        else -> stringResource(R.string.outbound_api_trigger_summary_always)
    }
        .replace("≤ ", "≤\u00A0")
        .replace("≥ ", "≥\u00A0")
}

internal fun formatThreshold(mgdl: Int): String =
    if (Applic.unit == 1) {
        String.format(Locale.US, "%.1f", mgdl / MGDL_PER_MMOLL)
    } else {
        mgdl.coerceAtLeast(1).toString()
    }

internal fun parseThreshold(raw: String, fallbackMgdl: Int): Int? {
    val normalized = raw.replace(',', '.').trim()
    if (normalized.isBlank()) return null
    val value = normalized.toFloatOrNull() ?: return null
    if (!value.isFinite() || value <= 0f) return null
    val mgdl = if (Applic.unit == 1) {
        (value * MGDL_PER_MMOLL).roundToInt()
    } else {
        value.roundToInt()
    }
    return mgdl.coerceIn(1, 600).takeIf { it != fallbackMgdl } ?: mgdl.coerceIn(1, 600)
}

internal fun String.filterThresholdInput(): String =
    filter { it.isDigit() || it == '.' || it == ',' }

private const val MGDL_PER_MMOLL = 18.0182f

private val templateTokens = listOf(
    "{value}",
    "{battery}",
    "{unit}",
    "{trend_arrow}",
    "{time}",
    "{mgdl}",
    "{mmol}",
    "{auto}",
    "{auto_value}",
    "{auto_mgdl}",
    "{auto_mmol}",
    "{raw}",
    "{raw_mgdl}",
    "{raw_mmol}",
    "{rate_mgdl}",
    "{rate_mmol}",
    "{timestamp}",
    "{sensor}",
    "{recipient}",
    "{iob}",
    "{journal_iob}",
    "{cob}",
    "{journal_cob}",
    "{journal_events}",
    "{journal}",
    "{status}",
    "{status_emoji}",
    "{temp}"
)

@Composable
private fun GluciferQrSetup(destination: OutboundApiSettings.Destination, onChange: (OutboundApiSettings.Destination) -> Unit) {
    val context = LocalContext.current
    var pendingUrl by remember(destination.id) { mutableStateOf<String?>(null) }
    val scan = rememberUnifiedQrScanLauncher(requestCode = 0x4748, title = stringResource(R.string.scan_qr_button), onScanResult = { text ->
        val url = GluciferSetup.parseQr(text)
        if (url == null) Toast.makeText(context, R.string.mirror_invalid_qr_code, Toast.LENGTH_SHORT).show()
        else pendingUrl = url
    })
    FilledTonalButton(onClick = scan, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp), shapes = ButtonDefaults.shapes(),
        contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
        Icon(
            imageVector = Symbols.QrCodeScannerFilled,
            contentDescription = null,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = stringResource(R.string.scan_qr_button),
            modifier = Modifier.padding(start = 8.dp)
        )
    }
    pendingUrl?.let { url ->
        AlertDialog(onDismissRequest = { pendingUrl = null },
            title = { Text(stringResource(R.string.glucifer_title)) },
            text = { Text(stringResource(R.string.glucifer_qr_confirm, GluciferSetup.hostLabel(url))) },
            confirmButton = { TextButton(onClick = { onChange(destination.copy(url = url)); pendingUrl = null }, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.TextButtonContentPadding) { Text(stringResource(R.string.confirm)) } },
            dismissButton = { TextButton(onClick = { pendingUrl = null }, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.TextButtonContentPadding) { Text(stringResource(R.string.cancel)) } })
    }
}
