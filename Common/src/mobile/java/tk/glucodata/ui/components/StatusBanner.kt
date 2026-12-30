@file:OptIn(ExperimentalMaterial3Api::class)

package tk.glucodata.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import tk.glucodata.R
import tk.glucodata.ui.symbols.Symbols
import tk.glucodata.ui.util.readableOn
import tk.glucodata.ui.util.semanticReadableOn

internal data class BannerAction(val label: String, val onClick: () -> Unit)

/** Shared status and recovery prompt for System check and app updates. */
@Composable
internal fun StatusBanner(
    title: String,
    body: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    container: Color = MaterialTheme.colorScheme.secondaryContainer,
    accent: Color = MaterialTheme.colorScheme.secondary,
    titleColor: Color = contentColorFor(container),
    onAccent: Color = contentColorFor(accent),
    status: String? = null,
    onDismiss: (() -> Unit)? = null,
    primary: BannerAction? = null,
    secondary: BannerAction? = null,
    progress: (@Composable (Color) -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val illustration = rememberVectorPainter(icon)
    val ink = accent.copy(alpha = 0.12f)
    val illustrated = ink.compositeOver(container)
    val foreground = titleColor.readableOn(container, colors.onSurface, otherBackground = illustrated)
    val supporting = colors.onSurfaceVariant.readableOn(container, foreground, otherBackground = illustrated)
    val actionColor = accent.semanticReadableOn(container, minRatio = 3f, otherBackground = illustrated)
    val onActionColor = onAccent.readableOn(actionColor, colors.surface)

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = DeviceCardDefaults.Shape,
        color = container,
    ) {
        Column(
            modifier = Modifier.drawBehind {
                // Fit the tilted artwork inside the card and above stacked actions on tall banners.
                val inset = 8.dp.toPx()
                val side = minOf(size.height - 2 * inset, size.width * 0.48f).coerceAtLeast(0f)
                val direction = if (layoutDirection == LayoutDirection.Ltr) 1f else -1f
                val pivot = Offset(center.x + direction * (center.x - side / 2), inset + side * 0.54f)
                withTransform({
                    rotate(-18f * direction, pivot)
                    translate(pivot.x - side / 2, pivot.y - side / 2)
                }) {
                    with(illustration) { draw(Size(side, side), colorFilter = ColorFilter.tint(ink)) }
                }
            }.padding(top = 4.dp, bottom = 12.dp),
        ) {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val largeTitle = maxWidth >= 64.dp + 192.dp * LocalDensity.current.fontScale
                Row(modifier = Modifier.padding(start = 16.dp, end = 4.dp)) {
                    Text(
                        text = title,
                        style = if (largeTitle) MaterialTheme.typography.titleLargeEmphasized
                            else MaterialTheme.typography.titleMediumEmphasized,
                        color = foreground,
                        modifier = Modifier.weight(1f).padding(top = 12.dp, end = 12.dp).semantics {
                            heading()
                            if (status != null) stateDescription = status
                        },
                    )
                    if (onDismiss != null) {
                        val dismiss = stringResource(R.string.cgm_readiness_dismiss_action)
                        IconButtonTooltip(dismiss) {
                            IconButton(onClick = onDismiss, shapes = IconButtonDefaults.shapes()) {
                                Icon(Symbols.CloseFilled, contentDescription = dismiss, tint = supporting)
                            }
                        }
                    }
                }
            }
            Text(
                text = body,
                style = MaterialTheme.typography.bodyLarge,
                color = supporting,
                modifier = Modifier.padding(horizontal = 16.dp).padding(top = if (onDismiss == null) 4.dp else 0.dp),
            )
            if (progress != null) {
                Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) { progress(actionColor) }
            }
            if (primary != null || secondary != null) {
                AdaptiveButtonRow(modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
                    if (primary != null) {
                        FilledTonalButton(
                            onClick = primary.onClick,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = actionColor,
                                contentColor = onActionColor,
                            ),
                            shapes = ButtonDefaults.shapes(),
                        ) {
                            Text(primary.label, textAlign = TextAlign.Center)
                        }
                    }
                    if (secondary != null) {
                        TextButton(
                            onClick = secondary.onClick,
                            modifier = Modifier.wrapContentWidth(),
                            shapes = ButtonDefaults.shapes(),
                            colors = ButtonDefaults.textButtonColors(contentColor = supporting),
                        ) {
                            Text(secondary.label, textAlign = TextAlign.Center)
                        }
                    }
                }
            }
        }
    }
}
