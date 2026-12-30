@file:OptIn(ExperimentalMaterial3Api::class)

package tk.glucodata.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Uri
import android.nfc.NfcAdapter
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tk.glucodata.BluetoothScanPermissions
import tk.glucodata.LibreNfc
import tk.glucodata.Natives
import tk.glucodata.R
import tk.glucodata.SensorSourceResolver
import tk.glucodata.alerts.AlertRepository
import tk.glucodata.alerts.AlertType
import tk.glucodata.alerts.CustomAlertRepository
import tk.glucodata.alerts.FullScreenIntentReadiness
import tk.glucodata.data.settings.FloatingSettingsRepository
import tk.glucodata.ui.components.AppScaffold
import tk.glucodata.ui.components.AppTopBar
import tk.glucodata.ui.components.BannerAction
import tk.glucodata.ui.components.IconButtonTooltip
import tk.glucodata.ui.components.IconSectionHeader
import tk.glucodata.ui.components.SettingsItem
import tk.glucodata.ui.components.StatusBanner
import tk.glucodata.ui.components.scrollsUnderTopBar
import tk.glucodata.ui.symbols.Symbols
import tk.glucodata.ui.util.readableOn
import tk.glucodata.ui.util.semanticReadableOn

private const val CGM_READINESS_PREFS = "cgm_readiness"
private const val DISMISS_SENSORS = "dismiss_sensors_signature"
private const val DISMISS_DASHBOARD = "dismiss_dashboard_signature"
private const val DISMISS_SETUP = "dismiss_setup_signature"

internal enum class CgmReadinessStatus {
    Critical,
    Warning,
    Advisory,
    Inactive,
    Ready
}

private enum class CgmReadinessAction(val label: Int, val opensSettings: Boolean = true) {
    RequestBlePermissions(R.string.cgm_readiness_allow_action, false),
    RequestNotificationPermission(R.string.cgm_readiness_allow_action, false),
    EnableBluetooth(R.string.cgm_readiness_enable_bluetooth_action, false),
    RequestBatteryExemption(R.string.cgm_readiness_allow_action, false),
    OpenBatterySettings(R.string.cgm_readiness_open_battery_action),
    OpenBluetoothSettings(R.string.app_updates_permission_action),
    OpenBlePermissions(R.string.app_updates_permission_action),
    OpenExactAlarmSettings(R.string.cgm_readiness_open_alarm_action),
    OpenFullScreenIntentSettings(R.string.cgm_readiness_open_full_screen_action),
    OpenNotificationSettings(R.string.cgm_readiness_open_notifications_action),
    OpenDndSettings(R.string.cgm_readiness_open_dnd_action),
    OpenLocationSettings(R.string.cgm_readiness_open_location_action),
    OpenNfcSettings(R.string.cgm_readiness_open_nfc_action),
    OpenDataSaverSettings(R.string.cgm_readiness_open_data_saver_action),
    OpenOverlaySettings(R.string.cgm_readiness_open_overlay_action),
    OpenAppSettings(R.string.app_updates_permission_action),
}

private data class CgmReadinessItem(
    val id: String,
    val titleRes: Int,
    val detailRes: Int,
    val status: CgmReadinessStatus,
    val action: CgmReadinessAction,
)

private data class CgmReadinessSnapshot(
    val items: List<CgmReadinessItem>
) {
    // Keep dismissal signatures in check order, independent of presentation.
    val attentionItems: List<CgmReadinessItem> = items.filter { it.status != CgmReadinessStatus.Ready && it.status != CgmReadinessStatus.Inactive }
    val criticalItems: List<CgmReadinessItem> = attentionItems.filter { it.status == CgmReadinessStatus.Critical }
    val signature: String = attentionItems.joinToString("|") { "${it.id}:${it.status.name}" }
    val criticalSignature: String = criticalItems.joinToString("|") { "${it.id}:${it.status.name}" }
}

internal data class SettingsReadiness(val status: CgmReadinessStatus, val issueTitleRes: Int?) {
    @Composable
    fun subtitle(): String {
        val label = stringResource(status.labelRes())
        return if (issueTitleRes == null) label else "$label · ${stringResource(issueTitleRes)}"
    }
}

private fun CgmReadinessSnapshot.toSettingsReadiness(): SettingsReadiness {
    val issue = attentionItems.minByOrNull { it.status }
    return SettingsReadiness(issue?.status ?: CgmReadinessStatus.Ready, issue?.titleRes)
}

@Composable
internal fun rememberSettingsReadiness(): SettingsReadiness {
    val context = LocalContext.current.applicationContext
    var refreshTick by remember { mutableIntStateOf(0) }
    val summary = remember(context, refreshTick) {
        buildCgmReadinessSnapshot(context).toSettingsReadiness()
    }
    RefreshReadinessOnReturn { refreshTick++ }
    return summary
}

// Keep System check in Advanced. Only active problems get an extra route below Search.
internal fun LazyListScope.readinessShortcut(summary: SettingsReadiness, onOpen: () -> Unit) {
    val title = summary.issueTitleRes ?: return
    val status = summary.status
    if (status != CgmReadinessStatus.Critical && status != CgmReadinessStatus.Warning) return
    item(key = "readiness_shortcut", contentType = "settings_row") {
        SettingsItem(
            title = stringResource(title),
            subtitle = "${stringResource(R.string.cgm_readiness_title)} · ${stringResource(status.labelRes())}",
            icon = status.symbol(),
            iconTint = status.statusColor().semanticReadableOn(MaterialTheme.colorScheme.surfaceContainerHigh),
            modifier = checkMotion().padding(bottom = 16.dp),
            onClick = onOpen,
        )
    }
}

private fun android.content.SharedPreferences.Editor.dismissReadinessEverywhere(
    snapshot: CgmReadinessSnapshot
): android.content.SharedPreferences.Editor {
    return putString(DISMISS_SENSORS, snapshot.signature)
        .putString(DISMISS_DASHBOARD, snapshot.criticalSignature)
        .putString(DISMISS_SETUP, snapshot.signature)
}

@Volatile
private var cachedReadinessSnapshotDefault: CgmReadinessSnapshot? = null

internal fun clearCgmReadinessSnapshotCacheForTest() {
    cachedReadinessSnapshotDefault = null
}

internal suspend fun warmCgmReadinessSnapshot(context: Context) {
    val appContext = context.applicationContext
    cachedReadinessSnapshotDefault = withContext(Dispatchers.IO) {
        buildCgmReadinessSnapshot(appContext)
    }
}

@Composable
private fun rememberAsyncCgmReadinessSnapshot(
    context: Context,
    refreshTick: Int,
): CgmReadinessSnapshot? {
    val appContext = context.applicationContext
    var snapshot by remember { mutableStateOf(cachedReadinessSnapshotDefault) }
    LaunchedEffect(appContext, refreshTick) {
        val built = withContext(Dispatchers.IO) {
            buildCgmReadinessSnapshot(appContext)
        }
        cachedReadinessSnapshotDefault = built
        snapshot = built
    }
    return snapshot
}

@Composable
fun CgmReadinessScreen(navController: NavController) {
    val context = LocalContext.current
    var refreshTick by remember { mutableIntStateOf(0) }
    val snapshot = remember(refreshTick) {
        buildCgmReadinessSnapshot(context).also { cachedReadinessSnapshotDefault = it }
    }
    val actionHandler = rememberCgmReadinessActionHandler { refreshTick++ }

    RefreshReadinessOnResume { refreshTick++ }

    val groups = remember(snapshot) { snapshot.items.groupBy { it.status }.toSortedMap() }
    val hasIssues = snapshot.attentionItems.isNotEmpty()
    AppScaffold(
        topBar = {
            AppTopBar(
                title = stringResource(R.string.cgm_readiness_title),
                onNavigateBack = { navController.popBackStack() },
                actions = {
                    IconButtonTooltip(stringResource(R.string.refresh)) {
                        IconButton(onClick = { refreshTick++ }, shapes = IconButtonDefaults.shapes()) {
                            Icon(
                                Symbols.RefreshFilled,
                                contentDescription = stringResource(R.string.refresh)
                            )
                        }
                    }
                },
            )
        }
    ) { padding ->
        val ready = groups[CgmReadinessStatus.Ready].orEmpty()
        val arrangement = remember(groups) {
            if (ready.isEmpty() || !hasIssues) Arrangement.Top
            else object : Arrangement.Vertical {
                // In a short list, move the Ready heading and its rows to the bottom together.
                override fun Density.arrange(totalSize: Int, sizes: IntArray, outPositions: IntArray) {
                    with(Arrangement.Top) { arrange(totalSize, sizes, outPositions) }
                    val space = totalSize - sizes.sum()
                    for (i in sizes.lastIndex - ready.size..sizes.lastIndex) outPositions[i] += space
                }
            }
        }
        LazyColumn(
            state = rememberLazyListState().scrollsUnderTopBar(),
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 32.dp),
            verticalArrangement = arrangement,
        ) {
            val inactive = groups[CgmReadinessStatus.Inactive].orEmpty()
            groups.forEach { (status, checks) ->
                if (status == CgmReadinessStatus.Inactive) return@forEach
                if (status == CgmReadinessStatus.Ready && hasIssues) return@forEach
                readinessGroup(status, checks, actionHandler, first = !hasIssues || status == groups.firstKey())
            }
            // Android cannot verify manufacturer-specific background restrictions.
            item(key = "background-advice") {
                CheckDescription(
                    title = stringResource(R.string.cgm_readiness_manufacturer_title),
                    detail = stringResource(R.string.cgm_readiness_manufacturer_detail),
                    modifier = checkMotion().padding(horizontal = 16.dp, vertical = 24.dp),
                )
            }
            if (inactive.isNotEmpty()) readinessGroup(CgmReadinessStatus.Inactive, inactive, actionHandler)
            if (hasIssues && ready.isNotEmpty()) {
                readinessGroup(CgmReadinessStatus.Ready, ready, actionHandler, first = inactive.isEmpty())
            }
        }
    }
}

@Composable
fun SensorsCgmReadinessBanner(
    modifier: Modifier = Modifier,
    onOpenReadiness: () -> Unit
) {
    val context = LocalContext.current
    var refreshTick by remember { mutableIntStateOf(0) }
    val snapshot = rememberAsyncCgmReadinessSnapshot(context, refreshTick)
    val items = snapshot?.attentionItems.orEmpty()
    val prefs = remember(context) { context.getSharedPreferences(CGM_READINESS_PREFS, Context.MODE_PRIVATE) }
    var dismissedSignature by remember { mutableStateOf(prefs.getString(DISMISS_SENSORS, null)) }
    val actionHandler = rememberCgmReadinessActionHandler { refreshTick++ }

    RefreshReadinessOnResume { refreshTick++ }
    ClearDismissalWhenReady(
        prefs = prefs,
        key = DISMISS_SENSORS,
        shouldClear = snapshot != null && items.isEmpty(),
        dismissedSignature = dismissedSignature,
        onCleared = { dismissedSignature = null }
    )

    AnimatedVisibility(
        visible = snapshot != null && items.isNotEmpty() && dismissedSignature != snapshot.signature,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier
    ) {
        snapshot?.let { current ->
            CgmReadinessSummaryCard(
                items = items,
                onDismiss = {
                    prefs.edit().dismissReadinessEverywhere(current).apply()
                    dismissedSignature = current.signature
                },
                onOpenReadiness = onOpenReadiness,
                onAction = actionHandler,
            )
        }
    }
}

@Composable
fun DashboardCgmReadinessBanner(
    modifier: Modifier = Modifier,
    onOpenReadiness: () -> Unit
) {
    val context = LocalContext.current
    var refreshTick by remember { mutableIntStateOf(0) }
    val snapshot = rememberAsyncCgmReadinessSnapshot(context, refreshTick)
    val items = snapshot?.criticalItems.orEmpty()
    val prefs = remember(context) { context.getSharedPreferences(CGM_READINESS_PREFS, Context.MODE_PRIVATE) }
    var dismissedSignature by remember { mutableStateOf(prefs.getString(DISMISS_DASHBOARD, null)) }
    val actionHandler = rememberCgmReadinessActionHandler { refreshTick++ }

    RefreshReadinessOnResume { refreshTick++ }
    ClearDismissalWhenReady(
        prefs = prefs,
        key = DISMISS_DASHBOARD,
        shouldClear = snapshot != null && items.isEmpty(),
        dismissedSignature = dismissedSignature,
        onCleared = { dismissedSignature = null }
    )

    AnimatedVisibility(
        visible = snapshot != null && items.isNotEmpty() && dismissedSignature != snapshot.criticalSignature,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier
    ) {
        snapshot?.let { current ->
            CgmReadinessSummaryCard(
                items = items,
                onDismiss = {
                    prefs.edit().dismissReadinessEverywhere(current).apply()
                    dismissedSignature = current.criticalSignature
                },
                onOpenReadiness = onOpenReadiness,
                onAction = actionHandler,
            )
        }
    }
}

@Composable
fun CgmReadinessSetupBanner(
    modifier: Modifier = Modifier,
    includeLibreNfc: Boolean = false,
    onOpenReadiness: () -> Unit
) {
    val context = LocalContext.current
    var refreshTick by remember { mutableIntStateOf(0) }
    val snapshot = remember(refreshTick, includeLibreNfc) {
        buildCgmReadinessSnapshot(context, includeLibreNfc = includeLibreNfc)
    }
    val items = snapshot.attentionItems
    val prefs = remember(context) { context.getSharedPreferences(CGM_READINESS_PREFS, Context.MODE_PRIVATE) }
    var dismissedSignature by remember { mutableStateOf(prefs.getString(DISMISS_SETUP, null)) }
    val actionHandler = rememberCgmReadinessActionHandler { refreshTick++ }

    RefreshReadinessOnResume { refreshTick++ }
    ClearDismissalWhenReady(
        prefs = prefs,
        key = DISMISS_SETUP,
        shouldClear = items.isEmpty(),
        dismissedSignature = dismissedSignature,
        onCleared = { dismissedSignature = null }
    )

    AnimatedVisibility(
        visible = items.isNotEmpty() && dismissedSignature != snapshot.signature,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
        modifier = modifier
    ) {
        CgmReadinessSummaryCard(
            items = items,
            onDismiss = {
                prefs.edit().dismissReadinessEverywhere(snapshot).apply()
                dismissedSignature = snapshot.signature
            },
            onOpenReadiness = onOpenReadiness,
            onAction = actionHandler,
        )
    }
}

@Composable
private fun CgmReadinessSummaryCard(
    items: List<CgmReadinessItem>,
    onDismiss: () -> Unit,
    onOpenReadiness: () -> Unit,
    onAction: (CgmReadinessAction) -> Unit,
) {
    // Keep the quick action tied to the issue being described, even with several checks pending.
    val issue = items.minByOrNull { it.status } ?: return
    val review = if (items.size == 1) {
        stringResource(R.string.cgm_readiness_review_action)
    } else {
        stringResource(R.string.cgm_readiness_review_count, items.size)
    }
    val colors = MaterialTheme.colorScheme
    StatusBanner(
        title = stringResource(issue.titleRes),
        body = stringResource(issue.detailRes),
        icon = issue.action.illustration(),
        container = issue.status.containerColor(),
        accent = issue.status.statusColor(),
        titleColor = when (issue.status) {
            CgmReadinessStatus.Critical -> colors.onErrorContainer
            CgmReadinessStatus.Warning -> colors.onSurface
            else -> colors.onSecondaryContainer
        },
        onAccent = when (issue.status) {
            CgmReadinessStatus.Critical -> colors.onError
            CgmReadinessStatus.Warning -> colors.surface
            else -> colors.onSecondary
        },
        status = stringResource(issue.status.labelRes()),
        onDismiss = onDismiss,
        primary = BannerAction(stringResource(issue.action.label)) { onAction(issue.action) },
        secondary = BannerAction(review, onOpenReadiness),
    )
}

private fun CgmReadinessAction.illustration(): ImageVector = when (this) {
    CgmReadinessAction.RequestNotificationPermission,
    CgmReadinessAction.OpenNotificationSettings -> Symbols.NotificationsActiveFilled
    CgmReadinessAction.RequestBlePermissions,
    CgmReadinessAction.OpenBlePermissions -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Symbols.DevicesFilled
    } else Symbols.LocationOnFilled
    CgmReadinessAction.OpenBluetoothSettings,
    CgmReadinessAction.EnableBluetooth -> Symbols.BluetoothFilled
    CgmReadinessAction.RequestBatteryExemption,
    CgmReadinessAction.OpenBatterySettings -> Symbols.BatterySaverFilled
    CgmReadinessAction.OpenExactAlarmSettings -> Symbols.AlarmFilled
    CgmReadinessAction.OpenFullScreenIntentSettings -> Symbols.FullscreenFilled
    CgmReadinessAction.OpenDndSettings -> Symbols.DoNotDisturbOnFilled
    CgmReadinessAction.OpenLocationSettings -> Symbols.LocationOnFilled
    CgmReadinessAction.OpenNfcSettings -> Symbols.NfcFilled
    CgmReadinessAction.OpenDataSaverSettings -> Symbols.DataSaverOffFilled
    CgmReadinessAction.OpenOverlaySettings -> Symbols.PhoneAndroidFilled
    CgmReadinessAction.OpenAppSettings -> Symbols.SecurityFilled
}

@Composable
private fun LazyItemScope.checkMotion(): Modifier {
    val motion = MaterialTheme.motionScheme
    return Modifier.animateItem(
        fadeInSpec = motion.defaultEffectsSpec(),
        placementSpec = motion.defaultSpatialSpec(),
        fadeOutSpec = motion.fastEffectsSpec(),
    )
}

private fun LazyListScope.readinessGroup(
    status: CgmReadinessStatus,
    checks: List<CgmReadinessItem>,
    onAction: (CgmReadinessAction) -> Unit,
    first: Boolean = false,
) {
    if (status != CgmReadinessStatus.Inactive) {
        item(key = status.name) {
            IconSectionHeader(
                title = stringResource(status.labelRes()),
                icon = status.symbol(),
                color = status.statusColor().semanticReadableOn(MaterialTheme.colorScheme.surface),
                modifier = checkMotion().padding(top = if (first) 0.dp else 12.dp),
            )
        }
    }
    // Fade a changed check between sections. Its neighbours slide into place.
    itemsIndexed(checks, key = { _, check -> "${status.name}:${check.id}" }) { index, check ->
        val gap = if (index == 0 && status == CgmReadinessStatus.Inactive) 0.dp else ListItemDefaults.SegmentedGap
        ReadinessRow(
            check, index, checks.size, onAction,
            modifier = checkMotion().padding(top = gap),
        )
    }
}

@Composable
private fun ReadinessRow(
    check: CgmReadinessItem,
    index: Int,
    count: Int,
    onAction: (CgmReadinessAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val status = check.status
    val colors = MaterialTheme.colorScheme
    val accent = status.statusColor()
    val container = status.containerColor()
    val ready = status == CgmReadinessStatus.Ready
    val critical = status == CgmReadinessStatus.Critical
    val label = stringResource(status.labelRes())
    val foreground = if (critical) colors.onErrorContainer.readableOn(container, colors.onSurface)
        else colors.onSurface.semanticReadableOn(container)
    val supporting = if (critical) foreground.copy(alpha = 0.9f) else colors.onSurfaceVariant
    val rowColors = ListItemDefaults.segmentedColors(
        containerColor = container,
        contentColor = foreground,
        leadingContentColor = accent.copy(alpha = if (ready) 0.8f else 1f).semanticReadableOn(container, minRatio = 3f),
        trailingContentColor = colors.onSurfaceVariant.copy(alpha = 0.6f).semanticReadableOn(container, minRatio = 3f),
        supportingContentColor = supporting.readableOn(container, foreground),
    )

    val action = check.action
    val actionLabel = stringResource(action.label)
    SegmentedListItem(
        onClick = { onAction(action) },
        modifier = modifier.fillMaxWidth().semantics {
            stateDescription = label
            onClick(label = actionLabel, action = null)
        },
        shapes = ListItemDefaults.segmentedShapes(index, count),
        colors = rowColors,
        verticalAlignment = Alignment.CenterVertically,
        leadingContent = { Icon(action.illustration(), contentDescription = null) },
        trailingContent = if (action.opensSettings) {
            { Icon(Symbols.OpenInNewFilled, contentDescription = null, modifier = Modifier.size(18.dp)) }
        } else null,
        supportingContent = if (ready) null else {
            { Text(stringResource(check.detailRes)) }
        },
    ) {
        Text(
            stringResource(check.titleRes),
            style = if (critical) MaterialTheme.typography.bodyLargeEmphasized else LocalTextStyle.current,
        )
    }
}

@Composable
private fun CheckDescription(title: String, detail: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(
            text = detail,
            modifier = Modifier.padding(top = 4.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CgmReadinessStatus.containerColor(): Color {
    val colors = MaterialTheme.colorScheme
    return when (this) {
        CgmReadinessStatus.Critical -> colors.errorContainer.copy(alpha = 0.52f)
            .compositeOver(colors.surfaceContainerHigh)
        CgmReadinessStatus.Warning -> StatusPalette.warning().copy(alpha = 0.16f)
            .compositeOver(colors.surfaceContainerHigh)
        CgmReadinessStatus.Advisory -> colors.secondaryContainer
        CgmReadinessStatus.Inactive -> colors.surfaceContainerHigh
        CgmReadinessStatus.Ready -> StatusPalette.success().copy(alpha = 0.14f)
            .compositeOver(colors.surfaceContainerLow)
    }
}

private fun CgmReadinessStatus.symbol(): ImageVector = when (this) {
    CgmReadinessStatus.Critical -> Symbols.Error
    CgmReadinessStatus.Warning -> Symbols.WarningAmberFilled
    CgmReadinessStatus.Ready -> Symbols.CheckFilled
    CgmReadinessStatus.Advisory, CgmReadinessStatus.Inactive -> Symbols.Info
}

@Composable
private fun CgmReadinessStatus.statusColor(): Color = when (this) {
    CgmReadinessStatus.Inactive -> MaterialTheme.colorScheme.onSurfaceVariant
    CgmReadinessStatus.Ready -> StatusPalette.success()
    CgmReadinessStatus.Critical -> MaterialTheme.colorScheme.error
    CgmReadinessStatus.Warning -> StatusPalette.warning()
    CgmReadinessStatus.Advisory -> MaterialTheme.colorScheme.secondary
}

private fun CgmReadinessStatus.labelRes(): Int {
    return when (this) {
        CgmReadinessStatus.Inactive -> R.string.disabled_status
        CgmReadinessStatus.Ready -> R.string.cgm_readiness_status_ready
        CgmReadinessStatus.Critical -> R.string.cgm_readiness_status_critical
        CgmReadinessStatus.Warning -> R.string.cgm_readiness_status_warning
        CgmReadinessStatus.Advisory -> R.string.cgm_readiness_status_recommended
    }
}

@Composable
private fun rememberCgmReadinessActionHandler(onChanged: () -> Unit): (CgmReadinessAction) -> Unit {
    val context = LocalContext.current
    val blePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) {
        onChanged()
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        onChanged()
    }
    val activityLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        onChanged()
    }

    return remember(context, onChanged) {
        { action ->
            when (action) {
                CgmReadinessAction.RequestBlePermissions -> {
                    blePermissionLauncher.launch(requiredBleRuntimePermissions())
                }
                CgmReadinessAction.RequestNotificationPermission -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        onChanged()
                    }
                }
                CgmReadinessAction.EnableBluetooth -> {
                    activityLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                }
                else -> {
                    context.startReadinessSettingsActivity(action)
                    onChanged()
                }
            }
        }
    }
}

@Composable
private fun RefreshReadinessOnReturn(onReturn: () -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, onReturn) {
        var attached = false
        val observer = LifecycleEventObserver { _, event ->
            if (attached && (event == Lifecycle.Event.ON_START || event == Lifecycle.Event.ON_RESUME)) {
                onReturn()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        attached = true
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}

@Composable
private fun RefreshReadinessOnResume(onResume: () -> Unit) {
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, onResume) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) onResume()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}

@Composable
private fun ClearDismissalWhenReady(
    prefs: android.content.SharedPreferences,
    key: String,
    shouldClear: Boolean,
    dismissedSignature: String?,
    onCleared: () -> Unit
) {
    LaunchedEffect(shouldClear, dismissedSignature) {
        if (shouldClear && dismissedSignature != null) {
            prefs.edit().remove(key).apply()
            onCleared()
        }
    }
}

private fun buildCgmReadinessSnapshot(
    context: Context,
    includeLibreNfc: Boolean = false
): CgmReadinessSnapshot {
    val appContext = context.applicationContext
    val shouldCheckNfc = includeLibreNfc || (LibreNfc.globalEnabled(appContext) && hasActiveLibre2Sensor())
    val notificationPermission = notificationPermissionItem(appContext)
    return CgmReadinessSnapshot(
        listOf(
            blePermissionItem(appContext),
            bluetoothItem(appContext),
            legacyLocationServicesItem(appContext),
            notificationPermission,
            // A denied runtime permission also disables app notifications. Show only the direct fix.
            if (notificationPermission?.status != CgmReadinessStatus.Critical) appNotificationItem(appContext) else null,
            exactAlarmItem(appContext),
            fullScreenIntentItem(appContext),
            batteryOptimizationItem(appContext),
            dndItem(appContext),
            overlayItem(appContext),
            dataSaverItem(appContext),
            if (shouldCheckNfc) nfcItem(appContext) else null,
        ).filterNotNull()
    )
}

private fun hasActiveLibre2Sensor(): Boolean {
    return runCatching {
        Natives.activeSensors()
            ?.filterNotNull()
            ?.any(::isLibre2SensorId) == true
    }.getOrDefault(false)
}

private fun isLibre2SensorId(sensorId: String): Boolean {
    val kind = runCatching {
        SensorSourceResolver.resolveSensorKind(
            sensorId,
            SensorSourceResolver.SENSOR_KIND_UNKNOWN
        )
    }.getOrDefault(SensorSourceResolver.SENSOR_KIND_UNKNOWN)
    if (kind != SensorSourceResolver.SENSOR_KIND_UNKNOWN) {
        // Includes the managed families, which native alone calls Libre 2 by elimination.
        return kind == SensorSourceResolver.SENSOR_KIND_LIBRE2
    }
    val sensorPtr = runCatching { Natives.str2sensorptr(sensorId) }.getOrDefault(0L)
    if (sensorPtr != 0L) {
        val nativeKind = runCatching { Natives.getSensorptrLibreVersion(sensorPtr) }
            .getOrDefault(SensorSourceResolver.SENSOR_KIND_UNKNOWN)
        return nativeKind == SensorSourceResolver.SENSOR_KIND_LIBRE2
    }
    return false
}

@SuppressLint("MissingPermission")
@Suppress("DEPRECATION")
private fun bluetoothItem(context: Context): CgmReadinessItem? {
    if (
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
    ) {
        return null
    }
    val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    val adapter = manager?.adapter ?: BluetoothAdapter.getDefaultAdapter()
    val ready = adapter?.isEnabled == true
    return CgmReadinessItem(
        id = "bluetooth",
        titleRes = if (ready) R.string.settings_bluetooth_section else R.string.cgm_readiness_bluetooth_off,
        detailRes = R.string.cgm_readiness_bluetooth_detail,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Critical,
        action = if (ready) CgmReadinessAction.OpenBluetoothSettings else CgmReadinessAction.EnableBluetooth,
    )
}

private fun blePermissionItem(context: Context): CgmReadinessItem? {
    val required = requiredBleRuntimePermissions()
    if (required.isEmpty()) return null
    val ready = required.all { permission ->
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }
    val titleRes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        R.string.cgm_readiness_nearby_title
    } else {
        R.string.cgm_readiness_location_permission_title
    }
    val detailRes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        R.string.cgm_readiness_nearby_detail
    } else {
        R.string.cgm_readiness_location_permission_detail
    }
    return CgmReadinessItem(
        id = "ble_permissions",
        titleRes = titleRes,
        detailRes = detailRes,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Critical,
        action = if (ready) CgmReadinessAction.OpenBlePermissions else CgmReadinessAction.RequestBlePermissions,
    )
}

private fun legacyLocationServicesItem(context: Context): CgmReadinessItem? {
    if (Build.VERSION.SDK_INT !in Build.VERSION_CODES.M..Build.VERSION_CODES.R) return null
    val ready = context.isLocationEnabledCompat()
    return CgmReadinessItem(
        id = "location_services",
        titleRes = R.string.cgm_readiness_location_services_title,
        detailRes = R.string.cgm_readiness_location_services_detail,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Critical,
        action = CgmReadinessAction.OpenLocationSettings,
    )
}

private fun notificationPermissionItem(context: Context): CgmReadinessItem? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
    val ready = ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED
    return CgmReadinessItem(
        id = "notification_permission",
        titleRes = if (ready) R.string.cgm_readiness_notification_permission_title else R.string.cgm_readiness_notifications_off,
        detailRes = R.string.cgm_readiness_notification_permission_detail,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Critical,
        action = if (ready) CgmReadinessAction.OpenAppSettings else CgmReadinessAction.RequestNotificationPermission,
    )
}

private fun appNotificationItem(context: Context): CgmReadinessItem {
    val ready = NotificationManagerCompat.from(context).areNotificationsEnabled()
    return CgmReadinessItem(
        id = "notifications",
        titleRes = if (ready) R.string.cgm_readiness_notifications_title else R.string.cgm_readiness_notifications_off,
        detailRes = R.string.cgm_readiness_notification_permission_detail,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Critical,
        action = CgmReadinessAction.OpenNotificationSettings,
    )
}

private fun exactAlarmItem(context: Context): CgmReadinessItem? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
    val ready = alarmManager?.canScheduleExactAlarms() != false
    return CgmReadinessItem(
        id = "exact_alarms",
        titleRes = R.string.cgm_readiness_exact_alarm_title,
        detailRes = R.string.cgm_readiness_exact_alarm_detail,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Critical,
        action = CgmReadinessAction.OpenExactAlarmSettings,
    )
}

private fun fullScreenIntentItem(context: Context): CgmReadinessItem? {
    // Since Android 14 the manifest declaration alone no longer grants
    // USE_FULL_SCREEN_INTENT; it can be missing after install and is taken away
    // again by app updates, so it is re-checked on every snapshot, not cached.
    if (!FullScreenIntentReadiness.shouldCheck(Build.VERSION.SDK_INT, isFullScreenDeliveryEnabledForAnyAlert())) {
        return null
    }
    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    val ready = Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE ||
        manager?.canUseFullScreenIntent() != false
    return CgmReadinessItem(
        id = "full_screen_intent",
        titleRes = R.string.cgm_readiness_full_screen_title,
        detailRes = R.string.cgm_readiness_full_screen_detail,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Critical,
        action = CgmReadinessAction.OpenFullScreenIntentSettings,
    )
}

private fun isFullScreenDeliveryEnabledForAnyAlert(): Boolean {
    val alerts = AlertType.settingsEntries.map { AlertRepository.loadConfig(it) }
    val customAlerts = runCatching { CustomAlertRepository.getAll() }.getOrDefault(emptyList())
    return FullScreenIntentReadiness.anyAlertUsesFullScreen(alerts, customAlerts)
}

private fun batteryOptimizationItem(context: Context): CgmReadinessItem? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    val ready = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
    return CgmReadinessItem(
        id = "battery_optimization",
        titleRes = if (ready) R.string.cgm_readiness_battery_unrestricted else R.string.cgm_readiness_battery_restricted,
        detailRes = R.string.cgm_readiness_battery_detail,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Critical,
        action = if (ready) CgmReadinessAction.OpenBatterySettings else CgmReadinessAction.RequestBatteryExemption,
    )
}

private fun dndItem(context: Context): CgmReadinessItem? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
    if (!isDndOverrideEnabledForAnyAlert()) return null

    val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    val ready = manager?.isNotificationPolicyAccessGranted == true
    return CgmReadinessItem(
        id = "dnd_access",
        titleRes = R.string.cgm_readiness_dnd_title,
        detailRes = R.string.cgm_readiness_dnd_detail,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Warning,
        action = CgmReadinessAction.OpenDndSettings,
    )
}

private fun isDndOverrideEnabledForAnyAlert(): Boolean {
    return AlertType.settingsEntries.any { type ->
        val config = AlertRepository.loadConfig(type)
        config.enabled && config.overrideDND
    }
}

private fun overlayItem(context: Context): CgmReadinessItem? {
    val prefs = context.getSharedPreferences("tk.glucodata_preferences", Context.MODE_PRIVATE)
    val enabled = prefs.getBoolean(FloatingSettingsRepository.KEY_ENABLED, false)
    // One permission serves both uses, so it gets one row. Alarms are the more important one.
    val alarmsNeedIt = FullScreenIntentReadiness.alarmsNeedOverlay(
        Build.VERSION.SDK_INT, isFullScreenDeliveryEnabledForAnyAlert())
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
    val inactive = !enabled && !alarmsNeedIt
    val ready = Settings.canDrawOverlays(context)
    return CgmReadinessItem(
        id = "overlay",
        titleRes = if (alarmsNeedIt) {
            R.string.cgm_readiness_alarm_over_apps_title
        } else {
            R.string.cgm_readiness_overlay_title
        },
        detailRes = when {
            inactive -> R.string.cgm_readiness_overlay_not_needed_detail
            alarmsNeedIt -> R.string.cgm_readiness_alarm_over_apps_detail
            else -> R.string.cgm_readiness_overlay_detail
        },
        status = when {
            ready -> CgmReadinessStatus.Ready
            inactive -> CgmReadinessStatus.Inactive
            else -> CgmReadinessStatus.Warning
        },
        action = CgmReadinessAction.OpenOverlaySettings,
    )
}

private fun dataSaverItem(context: Context): CgmReadinessItem? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return null
    val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    val restricted = manager?.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
    return CgmReadinessItem(
        id = "data_saver",
        titleRes = R.string.cgm_readiness_data_saver_title,
        detailRes = R.string.cgm_readiness_data_saver_detail,
        status = if (restricted) CgmReadinessStatus.Advisory else CgmReadinessStatus.Ready,
        action = CgmReadinessAction.OpenDataSaverSettings,
    )
}

private fun nfcItem(context: Context): CgmReadinessItem? {
    val adapter = NfcAdapter.getDefaultAdapter(context) ?: return null
    val ready = adapter.isEnabled
    return CgmReadinessItem(
        id = "nfc",
        titleRes = R.string.cgm_readiness_nfc_title,
        detailRes = R.string.cgm_readiness_nfc_detail,
        status = if (ready) CgmReadinessStatus.Ready else CgmReadinessStatus.Advisory,
        action = CgmReadinessAction.OpenNfcSettings,
    )
}

private fun requiredBleRuntimePermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) BluetoothScanPermissions.foreground() else emptyArray()

private fun Context.isLocationEnabledCompat(): Boolean {
    val manager = getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return true
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        manager.isLocationEnabled
    } else {
        @Suppress("DEPRECATION")
        manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
    }
}

private fun Context.startReadinessSettingsActivity(action: CgmReadinessAction) {
    val packageUri = Uri.parse("package:$packageName")
    val intent = when (action) {
        CgmReadinessAction.OpenBluetoothSettings -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        CgmReadinessAction.OpenBatterySettings -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        CgmReadinessAction.RequestBatteryExemption -> {
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri)
        }
        CgmReadinessAction.OpenExactAlarmSettings -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri)
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
            }
        }
        CgmReadinessAction.OpenFullScreenIntentSettings -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, packageUri)
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
            }
        }
        CgmReadinessAction.OpenNotificationSettings -> {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        }
        CgmReadinessAction.OpenDndSettings -> {
            Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
        }
        CgmReadinessAction.OpenLocationSettings -> {
            Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        }
        CgmReadinessAction.OpenNfcSettings -> {
            Intent(Settings.ACTION_NFC_SETTINGS)
        }
        CgmReadinessAction.OpenDataSaverSettings -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                Intent(Settings.ACTION_IGNORE_BACKGROUND_DATA_RESTRICTIONS_SETTINGS, packageUri)
            } else {
                Intent(Settings.ACTION_SETTINGS)
            }
        }
        CgmReadinessAction.OpenOverlaySettings -> {
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri)
        }
        CgmReadinessAction.OpenBlePermissions,
        CgmReadinessAction.OpenAppSettings -> {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        }
        CgmReadinessAction.RequestBlePermissions,
        CgmReadinessAction.RequestNotificationPermission,
        CgmReadinessAction.EnableBluetooth -> return
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, getString(R.string.cgm_readiness_settings_unavailable), Toast.LENGTH_LONG).show()
        }
    } catch (_: SecurityException) {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, getString(R.string.cgm_readiness_settings_unavailable), Toast.LENGTH_LONG).show()
        }
    }
}
