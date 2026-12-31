package tk.glucodata.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.text.format.DateFormat
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tk.glucodata.R
import tk.glucodata.WearClonePeer
import tk.glucodata.WearCloneSource
import tk.glucodata.WearCloneSourceController
import tk.glucodata.ui.WearNavigationRow
import tk.glucodata.ui.WearSectionTitle
import tk.glucodata.util.MDnsManager
import org.json.JSONObject
import java.util.Date
import kotlin.math.floor
import kotlin.math.min

private data class CloneSourceLoad(val peers: List<WearClonePeer>? = null, val failed: Boolean = false)

/** Active-screen status only; no background poll or secondary native sender. */
@Composable
private fun cloneSourceLoad(refresh: Int = 0, pollIntervalMs: Long = 4_000L): CloneSourceLoad {
    var result by remember(refresh) { mutableStateOf(CloneSourceLoad()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(refresh, lifecycle, pollIntervalMs) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (isActive) {
                result = withContext(Dispatchers.IO) {
                    runCatching { WearCloneSource.controller.list() }
                        .fold({ CloneSourceLoad(it) }, { CloneSourceLoad(failed = true) })
                }
                delay(pollIntervalMs)
            }
        }
    }
    return result
}

@Composable
private fun CloneSourceHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun CloneSourceError() {
    Text(stringResource(R.string.wear_clone_source_error), color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun peerName(peer: WearClonePeer): String =
    peer.alias ?: stringResource(R.string.connection_number, peer.displayNumber)

@Composable
private fun sourceTransport(peer: WearClonePeer): String = stringResource(
    if (peer.hybrid) R.string.clone_code_any_network else R.string.clone_code_wifi_only,
)

@Composable
internal fun WearCloneSourceScreen(onAdd: () -> Unit, onPeer: (String) -> Unit) {
    val load = cloneSourceLoad()
    val peers = load.peers
    ScreenScaffold(timeText = { TimeText() }) {
        ScalingLazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { WearSectionTitle(stringResource(R.string.wear_clone_source_title)) }
            if (load.failed) item { CloneSourceError() }
            else if (peers == null) item { CloneSourceHint(stringResource(R.string.loading_data)) }
            if (peers != null) {
                items(peers, key = { it.id }) { peer ->
                    val status = stringResource(if (peer.enabled) R.string.enabled_status else R.string.disabled_status)
                    WearNavigationRow(
                        title = peerName(peer),
                        subtitle = "${sourceTransport(peer)} · $status",
                        onClick = { onPeer(peer.id) },
                    )
                }
                item {
                    Button(
                        onClick = onAdd,
                        label = { Text(stringResource(R.string.clone_connect_title)) },
                        colors = if (peers.isEmpty()) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            item { CloneSourceHint(stringResource(R.string.wear_clone_source_description)) }
        }
    }
}

@Composable
internal fun WearCloneAddScreen(onAdded: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun create(hybrid: Boolean) {
        if (busy) return
        // Factory runs once per deliberate tap, never from a lifecycle effect.
        busy = true
        failed = false
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { WearCloneSource.controller.add(hybrid) } }
            busy = false
            result.fold(onAdded, { failed = true })
        }
    }
    ScreenScaffold(timeText = { TimeText() }) {
        ScalingLazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { WearSectionTitle(stringResource(R.string.clone_connect_title)) }
            item {
                Button(
                    onClick = { create(true) }, enabled = !busy,
                    label = { Text(stringResource(R.string.clone_code_any_network)) },
                    colors = ButtonDefaults.filledTonalButtonColors(), modifier = Modifier.fillMaxWidth(),
                )
            }
            item {
                Button(
                    onClick = { create(false) }, enabled = !busy,
                    label = { Text(stringResource(R.string.clone_code_wifi_only)) },
                    colors = ButtonDefaults.filledTonalButtonColors(), modifier = Modifier.fillMaxWidth(),
                )
            }
            if (busy) item { CloneSourceHint(stringResource(R.string.loading_data)) }
            if (failed) item { CloneSourceError() }
        }
    }
}

@Composable
internal fun WearClonePeerScreen(id: String, onQr: () -> Unit, onRemoved: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    val load = cloneSourceLoad(refresh, pollIntervalMs = 1_000L)
    val peer = load.peers?.firstOrNull { it.id == id }
    var busy by remember(id) { mutableStateOf(false) }
    var actionFailed by remember(id) { mutableStateOf(false) }
    var confirmingRemoval by remember(id) { mutableStateOf(false) }
    var editingName by remember(id) { mutableStateOf(false) }
    var nameDraft by remember(id) { mutableStateOf("") }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var announcement by remember(id) { mutableStateOf<MDnsManager?>(null) }
    var announcedName by remember(id) { mutableStateOf<String?>(null) }
    fun stopAnnouncing() {
        announcement?.unregisterService()
        announcement = null
        announcedName = null
    }
    val offerPending = peer?.let { it.enabled && it.pending } == true && !busy && !confirmingRemoval && !editingName
    LaunchedEffect(id, lifecycle, offerPending) {
        if (!offerPending) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // One manager per live pairing screen session. A late cancellation
            // from an earlier screen cannot unregister a newer invitation.
            val mdns = runCatching { MDnsManager(context.applicationContext) }.getOrNull()
                ?: return@repeatOnLifecycle
            announcement = mdns
            try {
                val invitation = withContext(Dispatchers.IO) {
                    runCatching {
                        val qr = WearCloneSource.controller.qr(id)
                        val current = WearCloneSource.controller.list().firstOrNull { it.id == id }
                        if (current?.let { it.enabled && it.pending } != true) return@runCatching null
                        val json = JSONObject(qr.removeSuffix(" MirrorJuggluco"))
                        qr to json.optInt("port", 8795).takeIf { it in 1..65535 }.let { it ?: 8795 }
                    }.getOrNull()
                } ?: return@repeatOnLifecycle
                ensureActive()
                if (announcement !== mdns) return@repeatOnLifecycle
                if (mdns.registerService(
                        deviceName = Build.MODEL ?: "Glucy",
                        port = invitation.second,
                        mirrorJson = invitation.first,
                        onRegistered = { name -> if (announcement === mdns) announcedName = name },
                        onFailed = { if (announcement === mdns) announcedName = null },
                    )) awaitCancellation()
            } finally {
                mdns.unregisterService()
                if (announcement === mdns) {
                    announcement = null
                    announcedName = null
                }
            }
        }
    }
    fun edit(remove: Boolean, enabled: Boolean = false) {
        if (busy) return
        stopAnnouncing()
        busy = true
        actionFailed = false
        scope.launch {
            val success = withContext(Dispatchers.IO) {
                runCatching {
                    if (remove) WearCloneSource.controller.remove(id)
                    else WearCloneSource.controller.setEnabled(id, enabled)
                }.getOrDefault(false)
            }
            busy = false
            confirmingRemoval = false
            refresh++
            if (success && remove) onRemoved()
            else actionFailed = !success
        }
    }
    fun saveName() {
        if (busy) return
        busy = true
        actionFailed = false
        scope.launch {
            val success = withContext(Dispatchers.IO) {
                runCatching { WearCloneSource.controller.rename(id, nameDraft) }.getOrDefault(false)
            }
            busy = false
            actionFailed = !success
            if (success) {
                editingName = false
                refresh++
            }
        }
    }
    ScreenScaffold(timeText = { TimeText() }) {
        ScalingLazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { WearSectionTitle(when {
                confirmingRemoval -> stringResource(R.string.mirror_delete_connection_title)
                editingName -> stringResource(R.string.label)
                peer?.pending == true -> stringResource(R.string.clone_connect_title)
                peer != null -> peerName(peer)
                else -> stringResource(R.string.clone_other_phone)
            }) }
            if (load.failed) item { CloneSourceError() }
            else if (load.peers == null) item { CloneSourceHint(stringResource(R.string.loading_data)) }
            else if (peer == null) item { CloneSourceError() }
            if (peer != null) {
                if (confirmingRemoval) {
                    item { CloneSourceHint(stringResource(R.string.mirror_delete_connection_message, peerName(peer))) }
                    item {
                        Button(onClick = { edit(remove = true) }, enabled = !busy,
                            label = { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) },
                            colors = ButtonDefaults.filledTonalButtonColors(), modifier = Modifier.fillMaxWidth())
                    }
                    item {
                        Button(onClick = { confirmingRemoval = false }, enabled = !busy,
                            label = { Text(stringResource(R.string.cancel)) }, modifier = Modifier.fillMaxWidth())
                    }
                } else if (editingName) {
                    item {
                        val focus = remember { FocusRequester() }
                        val label = stringResource(R.string.label)
                        BasicTextField(
                            value = nameDraft,
                            onValueChange = { nameDraft = it.take(WearCloneSourceController.MAX_ALIAS_LENGTH) },
                            enabled = !busy,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                            modifier = Modifier.fillMaxWidth().focusRequester(focus)
                                .semantics { contentDescription = label }
                                .background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.large),
                            decorationBox = { field ->
                                Box(
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
                                        .padding(horizontal = 16.dp, vertical = 8.dp),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    if (nameDraft.isEmpty()) CloneSourceHint(stringResource(R.string.connection_number, peer.displayNumber))
                                    field()
                                }
                            },
                        )
                        LaunchedEffect(Unit) { focus.requestFocus() }
                    }
                    item {
                        Button(onClick = ::saveName, enabled = !busy,
                            label = { Text(stringResource(R.string.save)) }, modifier = Modifier.fillMaxWidth())
                    }
                    item {
                        Button(onClick = { editingName = false }, enabled = !busy,
                            label = { Text(stringResource(R.string.cancel)) },
                            colors = ButtonDefaults.filledTonalButtonColors(), modifier = Modifier.fillMaxWidth())
                    }
                } else {
                    if (peer.enabled && peer.pending) {
                        item {
                            CloneSourceHint(stringResource(R.string.clone_qr_instruction,
                                stringResource(R.string.mirror), stringResource(R.string.clone_get_readings)))
                        }
                        item {
                            CloneSourceHint(announcedName?.let { name ->
                                stringResource(R.string.clone_pairing_announced, name)
                            } ?: stringResource(R.string.clone_pairing_waiting))
                        }
                    }
                    if (peer.pending) item {
                        Button(onClick = { stopAnnouncing(); onQr() }, enabled = peer.enabled && !busy,
                            label = { Text(stringResource(R.string.qr_code)) }, colors = ButtonDefaults.filledTonalButtonColors(),
                            modifier = Modifier.fillMaxWidth())
                    }
                    if (peer.enabled && peer.pending) item {
                        CloneSourceHint(stringResource(R.string.wear_clone_source_nearby_private))
                    }
                    item {
                        WearNavigationRow(
                            title = stringResource(R.string.label),
                            subtitle = peerName(peer),
                            onClick = {
                                if (!busy) {
                                    stopAnnouncing()
                                    nameDraft = peer.alias.orEmpty()
                                    editingName = true
                                }
                            },
                        )
                    }
                    item { CloneSourceHint(sourceTransport(peer)) }
                    if (peer.updatedAtMs > 0) {
                        item {
                            val date = Date(peer.updatedAtMs)
                            val formatted = DateFormat.getDateFormat(context).format(date) + " " + DateFormat.getTimeFormat(context).format(date)
                            CloneSourceHint(stringResource(R.string.wear_clone_source_last_contact, formatted))
                        }
                    }
                    item {
                        SwitchButton(checked = peer.enabled, onCheckedChange = { edit(remove = false, enabled = it) },
                            enabled = !busy, label = { Text(stringResource(R.string.clone_send_readings)) },
                            modifier = Modifier.fillMaxWidth())
                    }
                    item {
                        Button(onClick = { stopAnnouncing(); confirmingRemoval = true }, enabled = !busy,
                            label = { Text(stringResource(R.string.remove)) }, colors = ButtonDefaults.filledTonalButtonColors(),
                            modifier = Modifier.fillMaxWidth())
                    }
                }
            }
            if (actionFailed) item { CloneSourceError() }
        }
    }
}

/** Render the standard pairing code without carrying its password in nav arguments or saved state. */
@Composable
internal fun WearCloneQrScreen(id: String) {
    val window = LocalContext.current.findActivity()?.window
    var secure by remember(window) { mutableStateOf(false) }
    var matrix by remember(id) { mutableStateOf<BitMatrix?>(null) }
    var failed by remember(id) { mutableStateOf(false) }
    DisposableEffect(window) {
        val wasSecure = window != null && window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        secure = window != null
        onDispose {
            if (window != null && !wasSecure) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
    LaunchedEffect(id, secure) {
        if (!secure) return@LaunchedEffect
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val raw = WearCloneSource.controller.qr(id)
                QRCodeWriter().encode(raw, BarcodeFormat.QR_CODE, 0, 0, mapOf(
                    EncodeHintType.CHARACTER_SET to "UTF-8",
                    EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                    EncodeHintType.MARGIN to 4,
                ))
            }
        }
        matrix = result.getOrNull()
        failed = result.isFailure
    }
    val state = rememberScalingLazyListState(initialCenterItemIndex = 1)
    ScreenScaffold(timeText = { TimeText() }) {
        ScalingLazyColumn(
            modifier = Modifier.fillMaxSize(),
            state = state,
            contentPadding = PaddingValues(horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { WearSectionTitle(stringResource(R.string.qr_code)) }
            item {
                val code = matrix
                if (window == null || failed) CloneSourceError()
                else if (!secure || code == null) CloneSourceHint(stringResource(R.string.loading_data))
                else Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val qrSize = minOf(LocalConfiguration.current.screenWidthDp.dp * 0.68f, 176.dp)
                    val description = stringResource(R.string.qr_code)
                    // Integer physical pixels per module; no antialiasing or clipped quiet zone.
                    Canvas(Modifier.size(qrSize).semantics { contentDescription = description }) {
                        val module = floor(min(size.width, size.height) / code.width)
                        if (module < 1f) return@Canvas
                        val side = module * code.width
                        val x0 = floor((size.width - side) / 2f)
                        val y0 = floor((size.height - side) / 2f)
                        drawRect(Color.White, Offset(x0, y0), Size(side, side))
                        for (y in 0 until code.height) for (x in 0 until code.width) {
                            if (code[x, y]) drawRect(Color.Black, Offset(x0 + x * module, y0 + y * module), Size(module, module))
                        }
                    }
                }
            }
            item {
                CloneSourceHint(stringResource(R.string.clone_qr_instruction,
                    stringResource(R.string.mirror), stringResource(R.string.clone_get_readings)))
            }
            item { CloneSourceHint(stringResource(R.string.wear_clone_source_qr_private)) }
        }
    }
}

private fun Context.findActivity(): Activity? {
    var current = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        val base = current.baseContext
        if (base === current) return null
        current = base
    }
    return null
}
