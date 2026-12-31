package tk.glucodata.ui.components

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import tk.glucodata.R
import tk.glucodata.ui.symbols.Symbols
import tk.glucodata.ui.util.GlucoseFormatter

/** The display unit is already chosen app-wide. Keep it available to screen readers. */
@Composable
internal fun GlucoseFieldLabel(label: String) {
    val unit = stringResource(if (GlucoseFormatter.isMmolApp()) R.string.unit_mmol else R.string.unit_mg)
    Text(label, Modifier.semantics { contentDescription = "$label, $unit" })
}

/** Also used directly by the selection-aware template and transformed phone editors. */
internal object ExpressiveFieldDefaults {
    val shape = RoundedCornerShape(16.dp)

    /** Keep the panel distinct from both idle fields and the focused time input. */
    val panelColor: Color
        @Composable get() = MaterialTheme.colorScheme.surfaceContainerHigh

    @Composable
    fun colors(hovered: Boolean = false) = with(MaterialTheme.colorScheme) {
        val fill = if (hovered) onSurface.copy(alpha = 0.08f).compositeOver(surfaceContainer)
            else surfaceContainer
        TextFieldDefaults.colors(
            focusedContainerColor = fill,
            unfocusedContainerColor = fill,
            errorContainerColor = errorContainer,
            errorTextColor = onErrorContainer,
            focusedLabelColor = onSurfaceVariant,
            unfocusedLabelColor = onSurfaceVariant,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
            errorIndicatorColor = Color.Transparent,
        )
    }
}

/**
 * June 2026 filled field. Keep Material's editing, attached label, supporting text and
 * semantics together. The caller owns validation, filtering, selection and persistence.
 * Only offer clear for drafts where an empty edit is safe.
 */
@Composable
internal fun ExpressiveTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    suffix: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    characterLimit: Int? = null,
    clearable: Boolean = false,
) {
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val hovered by interactions.collectIsHoveredAsState()
    val showError = enabled && isError
    TextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        enabled = enabled,
        readOnly = readOnly,
        textStyle = textStyle,
        label = label,
        placeholder = placeholder,
        leadingIcon = leadingIcon,
        trailingIcon = when {
            trailingIcon != null -> trailingIcon
            showError -> ({ Icon(Symbols.Error, contentDescription = null) })
            clearable && enabled && !readOnly && focused && value.isNotEmpty() -> ({
                val clear = stringResource(R.string.clear)
                IconButtonTooltip(clear) {
                    IconButton(onClick = { onValueChange("") }, shapes = IconButtonDefaults.shapes()) {
                        Icon(Symbols.CloseFilled, contentDescription = clear)
                    }
                }
            })
            else -> null
        },
        suffix = suffix,
        supportingText = if (supportingText == null && characterLimit == null && !readOnly) null else ({
            Row(
                Modifier.fillMaxWidth().semantics {
                    if (showError) liveRegion = LiveRegionMode.Polite
                }
            ) {
                Box(Modifier.weight(1f)) {
                    if (supportingText != null) supportingText()
                    else if (readOnly) Text(stringResource(R.string.field_read_only))
                }
                if (characterLimit != null) {
                    Text("${value.length}/$characterLimit", Modifier.padding(start = 16.dp))
                }
            }
        }),
        isError = showError,
        visualTransformation = visualTransformation,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        interactionSource = interactions,
        shape = ExpressiveFieldDefaults.shape,
        colors = ExpressiveFieldDefaults.colors(hovered),
    )
}

/** Keep numeric drafts, labels and suffixes together when the available width shrinks. */
@Composable
internal fun AdaptiveFieldRow(content: @Composable () -> Unit) {
    // FlowRow wraps weighted TextFields at Material's 280dp intrinsic width before
    // distributing space. Measure these short numeric inputs at their actual share.
    Layout(content = content, modifier = Modifier.fillMaxWidth()) { fields, constraints ->
        if (fields.isEmpty()) return@Layout layout(constraints.minWidth, constraints.minHeight) {}
        val gap = 20.dp.roundToPx()
        val share = (constraints.maxWidth - gap * (fields.size - 1)) / fields.size
        val stacked = share < (32.dp + 124.dp * fontScale).roundToPx()
        val width = if (stacked) constraints.maxWidth else share
        val inputs = fields.map { it.measure(constraints.copy(minWidth = width, maxWidth = width, minHeight = 0)) }
        val height = if (stacked) inputs.sumOf { it.height } + gap * (inputs.size - 1)
            else inputs.maxOf { it.height }
        layout(constraints.maxWidth, height) {
            var top = 0
            inputs.forEachIndexed { index, input ->
                input.placeRelative(if (stacked) 0 else index * (width + gap), top)
                if (stacked) top += input.height + gap
            }
        }
    }
}
