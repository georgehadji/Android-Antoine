package antoine.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import antoine.app.R

/** The pieces every screen is built from: Apple's grouped lists, pill buttons and quiet fields. */

private val CARD = 20.dp
internal val CardShape = RoundedCornerShape(CARD)

/** The size of an icon beside text: [size] dp, and larger when the user has larger text. */
@Composable
fun Modifier.iconSize(size: Int): Modifier = size(with(LocalDensity.current) { size.sp.toDp() })

/** A phone on its side: what matters has to fit without scrolling (480 dp is Material's compact height). */
@Composable
internal fun lowWindow(): Boolean = LocalWindowInfo.current.containerDpSize.height < 480.dp

enum class Kind { Accent, Quiet, Plain }

/** A pill button. It sinks a little under the finger. [about]: what it acts on, for a screen reader, when several buttons say the same. */
@Composable
fun Pill(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: Kind = Kind.Quiet,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    about: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, spring(dampingRatio = 0.7f, stiffness = 900f), label = "press")
    val (fill, ink) = when (kind) {
        Kind.Accent -> scheme.primaryContainer to scheme.onPrimaryContainer
        Kind.Quiet -> scheme.secondaryContainer to scheme.onSecondaryContainer
        Kind.Plain -> Color.Transparent to scheme.primary
    }
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = if (kind == Kind.Plain) 48.dp else 52.dp).graphicsLayer { scaleX = scale; scaleY = scale }
            .semantics { if (about != null) contentDescription = "$text, $about" },
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(containerColor = fill, contentColor = ink),
        elevation = null,
        contentPadding = PaddingValues(horizontal = if (kind == Kind.Plain) 12.dp else 22.dp, vertical = 8.dp),
        interactionSource = press,
    ) {
        if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.padding(end = 8.dp).iconSize(20))
        Text(text, textAlign = TextAlign.Center)
    }
}

/** "‹ Back" at the top of a screen that was opened from another. On a wide screen it stays over the column it belongs to. */
@Composable
fun BackBar(text: String, onBack: () -> Unit) {
    Row(Modifier.widthIn(max = COLUMN).fillMaxWidth().padding(horizontal = 8.dp)) { Pill(text, onBack, kind = Kind.Plain, icon = Icons.Back) }
}

/** The line where a list scrolls under what is above it. It keeps its place when it isn't [shown], so nothing moves. */
@Composable
fun EdgeLine(shown: Boolean) = HorizontalDivider(color = if (shown) MaterialTheme.colorScheme.outlineVariant else Color.Transparent)

/** A small heading over a group. */
@Composable
fun GroupLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp).semantics { heading() },
    )
}

/** The explanation under a group. */
@Composable
fun GroupNote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
    )
}

/** Centred text that supports what is above it. */
@Composable
internal fun Quiet(text: String, style: TextStyle = MaterialTheme.typography.bodyLarge) {
    Text(text, style = style, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
}

@Composable
fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(CardShape).background(MaterialTheme.colorScheme.surfaceContainer), content = content)
}

/** The card behind row [index] of [count] in a lazy list, where the rows can't share one parent. */
@Composable
fun Modifier.groupRow(index: Int, count: Int): Modifier {
    val top = if (index == 0) CARD else 0.dp
    val bottom = if (index == count - 1) CARD else 0.dp
    return clip(RoundedCornerShape(top, top, bottom, bottom)).background(MaterialTheme.colorScheme.surfaceContainer)
}

/** One row of a group, 52 dp or taller. [action] makes it tappable; [first] leaves out the line above. */
@Composable
fun Cell(first: Boolean, action: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val line = MaterialTheme.colorScheme.outlineVariant
    Row(
        Modifier
            .fillMaxWidth()
            .then(action)
            .drawWithContent {
                drawContent()
                if (!first) drawLine(line, Offset(16.dp.toPx(), 0f), Offset(size.width, 0f), 1.dp.toPx())
            }
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

/** A row that opens something. */
@Composable
fun LinkCell(text: String, first: Boolean, onClick: () -> Unit) {
    Cell(first, Modifier.clickable(role = Role.Button, onClick = onClick)) {
        Text(text, Modifier.weight(1f))
        Chevron()
    }
}

/** At the end of a row that opens something. */
@Composable
fun Chevron() = Icon(Icons.Forward, contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.iconSize(18))

/** A saved file: a tap opens it, and Share is at the end. [about]: its name, for a screen reader. */
@Composable
fun FileCell(
    audio: Boolean,
    about: String,
    onOpen: () -> Unit,
    onShare: () -> Unit,
    first: Boolean = true,
    text: @Composable ColumnScope.() -> Unit,
) {
    val blue = MaterialTheme.colorScheme.primary
    Cell(first, Modifier.clickable(onClickLabel = stringResource(R.string.open), role = Role.Button, onClick = onOpen)) {
        Icon(if (audio) Icons.Music else Icons.Film, contentDescription = null, tint = blue, modifier = Modifier.iconSize(24))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp), content = text)
        // the picture, not its larger touch area, ends where the other rows end
        IconButton(onShare, Modifier.offset(x = 12.dp)) {
            Icon(Icons.Share, contentDescription = "${stringResource(R.string.share)}, $about", tint = blue, modifier = Modifier.iconSize(22))
        }
    }
}

/** The mark of the picked row. The row itself says "selected" to a screen reader. */
@Composable
fun Chosen(on: Boolean) {
    Box(Modifier.iconSize(22)) {
        if (on) Icon(Icons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.iconSize(22))
    }
}

/** The round tick of a row in a list where many can be picked. */
@Composable
fun Tick(on: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val look = if (on) Modifier.background(scheme.primaryContainer, CircleShape) else Modifier.border(1.5.dp, scheme.outline, CircleShape)
    Box(Modifier.iconSize(24).then(look), contentAlignment = Alignment.Center) {
        if (on) Icon(Icons.Check, contentDescription = null, tint = scheme.onPrimaryContainer, modifier = Modifier.iconSize(15))
    }
}

@Composable
fun Field(
    value: String,
    onValue: (String) -> Unit,
    label: String,
    hint: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    wrong: Boolean = false,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
    onKeyboard: KeyboardActions = KeyboardActions.Default,
) {
    val scheme = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val shape = RoundedCornerShape(18.dp)
    val edge = when {
        wrong -> scheme.error
        focused -> scheme.primaryContainer
        // not outlineVariant: the edge shows where to type, so it needs 3:1
        else -> scheme.outline
    }
    TextField(
        value = value,
        onValueChange = onValue,
        label = { Text(label) },
        placeholder = { Text(hint) },
        leadingIcon = icon?.let { { Icon(it, contentDescription = null, modifier = Modifier.iconSize(20)) } },
        singleLine = true,
        isError = wrong,
        keyboardOptions = keyboard,
        keyboardActions = onKeyboard,
        interactionSource = source,
        shape = shape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = scheme.surfaceContainer,
            unfocusedContainerColor = scheme.surfaceContainer,
            errorContainerColor = scheme.surfaceContainer,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            errorIndicatorColor = Color.Transparent,
        ),
        modifier = modifier.border(if (focused || wrong) 2.dp else 1.dp, edge, shape),
    )
}

/** The progress bar; without a [fraction] it only shows that work goes on. */
@Composable
fun Bar(fraction: Float?, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val look = modifier.fillMaxWidth().height(6.dp)
    if (fraction == null) {
        LinearProgressIndicator(look, color = scheme.primaryContainer, trackColor = scheme.secondaryContainer, gapSize = 0.dp)
    } else {
        // progress comes 4 times a second; the bar glides between the steps
        val shown by animateFloatAsState(fraction, tween(250), label = "progress")
        LinearProgressIndicator(
            progress = { shown },
            modifier = look,
            color = scheme.primaryContainer,
            trackColor = scheme.secondaryContainer,
            gapSize = 0.dp,
            drawStopIndicator = {},
        )
    }
}

/** The round mark over a result: saved, or not. */
@Composable
fun Mark(icon: ImageVector, ink: Color, fill: Color) {
    Box(Modifier.size(72.dp).background(fill, CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(34.dp))
    }
}

/** What is wrong with an entry, said once by a screen reader when it appears. */
@Composable
fun Problem(text: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Alert, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.iconSize(18))
        Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
    }
}
