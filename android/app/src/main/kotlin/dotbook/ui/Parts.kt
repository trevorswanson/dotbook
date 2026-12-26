package dotbook.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** A shape from the design system, drawn with the round 2 px pen. [draw] makes the pen move. */
@Composable
fun GlyphIcon(
    glyph: Glyph,
    modifier: Modifier = Modifier,
    color: Color = LocalContentColor.current,
    size: Dp = Size.grid,
    draw: Boolean = false,
) = PathIcon(glyph.path, modifier, color, size, glyph.filled, draw)

@Composable
fun PathIcon(
    data: String,
    modifier: Modifier = Modifier,
    color: Color = LocalContentColor.current,
    size: Dp = Size.grid,
    filled: Boolean = false,
    draw: Boolean = false,
) {
    val path = remember(data) { PathParser().parsePathString(data).toPath() }
    val pen = remember(data) { Animatable(if (draw) 0f else 1f) }
    LaunchedEffect(data, draw) { if (draw) pen.animateTo(1f, tween(DRAW_MS)) }
    Canvas(modifier.size(size)) {
        scale(this.size.width / 24f, pivot = Offset.Zero) {
            if (filled) drawPath(path, color)
            else {
                val length = 40f
                val dash =
                    if (pen.value < 1f)
                        PathEffect.dashPathEffect(floatArrayOf(length, length), length * (1 - pen.value))
                    else null
                drawPath(
                    path,
                    color,
                    style = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round, pathEffect = dash),
                )
            }
        }
    }
}

object Icons {
    const val back = "M14.5 6l-6 6l6 6"
    const val next = "M9.5 6l6 6l-6 6"
    const val calendar = "M5 7h14v12H5zM5 11h14M9 4.5V8M15 4.5V8"
    const val open = "M8 10l4 4l4-4"
    const val add = "M12 6v12M6 12h12"
    const val close = "M7 7l10 10M17 7L7 17"
    const val edit = "M5 19l1-4L15.5 5.5l3 3L9 18zM13.5 7.5l3 3"
    const val today = "M6 4.5h12v15H6zM9.5 9h5M9.5 12.5h5"
    const val month = "M5 6h14v13H5zM5 10h14M9 4v3M15 4v3"
    const val future = "M5 12h13M13 7l5 5l-5 5"
    const val collections = "M5 7h14M5 12h14M5 17h9"
    const val settings =
        "M5 8h7M16 8h3M12 8a2 2 0 1 0 4 0a2 2 0 1 0-4 0M5 16h3M12 16h7M8 16a2 2 0 1 0 4 0a2 2 0 1 0-4 0"
    const val review = "M19 12a7 7 0 1 1-2.2-5.1M19 4.5v3.5h-3.5"
}

private val control = RoundedCornerShape(Radius.control)

@Composable
fun Btn(
    text: String,
    modifier: Modifier = Modifier,
    glyph: Glyph? = null,
    on: Boolean? = null,
    primary: Boolean = false,
    danger: Boolean = false,
    quiet: Boolean = false,
    enabled: Boolean = true,
    pad: Dp = Space.m,
    onClick: () -> Unit,
) {
    val p = palette
    val back =
        when {
            primary -> p.pen
            on == true -> p.penSoft
            quiet -> Color.Transparent
            else -> p.sheet
        }
    val ink =
        when {
            primary -> p.onPen
            danger -> p.red
            quiet -> p.ink2
            else -> p.ink
        }
    Row(
        modifier
            .clip(control)
            .background(back)
            .then(if (quiet || primary) Modifier else Modifier.border(1.dp, if (on == true) p.pen else p.line, control))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (on != null) Modifier.semantics { selected = on } else Modifier)
            .heightIn(min = Size.row)
            .padding(pad, Size.grid / 2),
        Arrangement.spacedBy(Space.s, Alignment.CenterHorizontally),
        Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalContentColor provides if (enabled) ink else ink.copy(alpha = .45f)) {
            glyph?.let { GlyphIcon(it, size = 20.dp) }
            Text(text, style = if (primary) Type.strong else Type.body, textAlign = TextAlign.Center)
        }
    }
}

@Composable
fun IconBtn(
    icon: String,
    label: String,
    modifier: Modifier = Modifier,
    color: Color = palette.ink2,
    width: Dp = Size.row,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .size(width, Size.row)
            .clip(control)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
        Alignment.Center,
    ) {
        PathIcon(icon, color = color)
    }
}

@Composable
fun Quiet(text: String, modifier: Modifier = Modifier, color: Color = palette.ink2) =
    Text(text, modifier, color, style = Type.small)

@Composable
fun Heading(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(top = Size.grid).semantics { heading() }, style = Type.title)

/** On a sheet. */
@Composable
fun SubHeading(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier.padding(top = Space.l, bottom = Space.s).semantics { heading() }, style = Type.strong)

@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    hint: String = "",
    style: TextStyle = Type.body,
    lines: Int = 1,
    most: Int = Int.MAX_VALUE,
    single: Boolean = true,
    options: KeyboardOptions = KeyboardOptions.Default,
    actions: KeyboardActions = KeyboardActions.Default,
    secret: Boolean = false,
    bare: Boolean = false,
) {
    val p = palette
    BasicTextField(
        value,
        onChange,
        modifier.fillMaxWidth().semantics { contentDescription = label },
        textStyle = style.copy(color = p.ink),
        singleLine = single,
        minLines = lines,
        maxLines = if (single) 1 else most,
        cursorBrush = SolidColor(p.pen),
        keyboardOptions = options,
        keyboardActions = actions,
        visualTransformation =
            if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation()
            else androidx.compose.ui.text.input.VisualTransformation.None,
        decorationBox = { inner ->
            Box(
                (if (bare) Modifier else Modifier.clip(control).background(p.page).border(1.dp, p.line, control))
                    .heightIn(min = Size.row)
                    .padding(Space.m, Size.grid / 2),
                Alignment.CenterStart,
            ) {
                if (value.isEmpty() && hint.isNotEmpty())
                    Text(
                        hint,
                        color = p.ink2,
                        style = style,
                        maxLines = if (single || bare) 1 else 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                inner()
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.sheet,
        contentColor = palette.ink,
        shape = RoundedCornerShape(topStart = Radius.sheet, topEnd = Radius.sheet),
        dragHandle = null,
    ) {
        TextScale {
            Column(
                Modifier.verticalScroll(rememberScrollState())
                    .padding(horizontal = Space.l)
                    .padding(top = Space.xl, bottom = Space.l),
                content = content,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Chips(modifier: Modifier = Modifier, content: @Composable FlowRowScope.() -> Unit) =
    FlowRow(modifier.fillMaxWidth(), Arrangement.spacedBy(Space.s), Arrangement.spacedBy(Space.s), content = content)

@Composable
fun <T> Choice(value: T, options: List<Triple<T, String, Glyph?>>, gap: Dp = Space.m, onPick: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = gap), Arrangement.spacedBy(Space.xs)) {
        for ((v, text, glyph) in options) Btn(text, Modifier.weight(1f), glyph, on = v == value, pad = Space.xs) {
            onPick(v)
        }
    }
}

/** A group of settings. */
@Composable
fun Panel(title: String, note: String = "", content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(Radius.sheet)
    Heading(title)
    Column(
        Modifier.fillMaxWidth()
            .background(palette.sheet, shape)
            .border(1.dp, palette.line, shape)
            .padding(horizontal = Space.l),
        content = content,
    )
    if (note.isNotEmpty()) Quiet(note, Modifier.padding(horizontal = Space.l))
}

/** Takes no room, so that what follows stays on the grid. */
@Composable
fun Hairline(modifier: Modifier = Modifier) {
    val color = palette.line
    Canvas(modifier.fillMaxWidth()) { drawLine(color, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx()) }
}

/** One choice in a [Panel], picked at once. */
@Composable
fun <T> Setting(name: String, value: T, options: List<Pair<T, String>>, onPick: (T) -> Unit) {
    Column(Modifier.padding(vertical = Size.grid / 2)) {
        Text(name, style = Type.body)
        Choice(value, options.map { Triple(it.first, it.second, null) }, 0.dp, onPick)
    }
}

/** Like [Setting], for more options than fit side by side. */
@Composable
fun <T> PickSetting(name: String, value: T, options: List<Pair<T, String>>, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val now = options.firstOrNull { it.first == value }?.second.orEmpty()
    Row(
        Modifier.padding(vertical = Size.grid / 2),
        Arrangement.spacedBy(Space.m),
        Alignment.CenterVertically,
    ) {
        Text(name, Modifier.weight(1f), style = Type.body)
        Box {
            Row(
                Modifier.clip(control)
                    .border(1.dp, palette.line, control)
                    .clickable(role = Role.DropdownList) { open = true }
                    .semantics(mergeDescendants = true) { contentDescription = name }
                    .heightIn(min = Size.row)
                    .padding(start = Space.m, end = Space.s),
                Arrangement.spacedBy(Space.xs),
                Alignment.CenterVertically,
            ) {
                Text(now, style = Type.body)
                PathIcon(Icons.open, color = palette.ink2)
            }
            DropdownMenu(open, { open = false }) {
                TextScale {
                    for ((v, text) in options) DropdownMenuItem(
                        { Text(text, style = if (v == value) Type.strong else Type.body) },
                        {
                            open = false
                            onPick(v)
                        },
                        Modifier.background(if (v == value) palette.penSoft else Color.Transparent).semantics {
                            selected = v == value
                        },
                    )
                }
            }
        }
    }
}

/** A row in a list of places to go. Ruled: the words stand on the line, which runs through a row of dots. */
@Composable
fun ListLink(text: String, detail: String = "", lead: String = "", above: Dp = Size.grid, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)) {
        Row(
            Modifier.fillMaxWidth().padding(top = above),
            Arrangement.spacedBy(Space.s),
            Alignment.Bottom,
        ) {
            if (lead.isNotEmpty()) Text(lead, style = Type.strong)
            Text(text, Modifier.weight(1f), style = Type.body)
            if (detail.isNotEmpty()) Quiet(detail)
        }
        Hairline()
    }
}

@Composable
fun Banner(text: String, verb: String, onClick: () -> Unit) {
    val p = palette
    Row(
        Modifier.padding(bottom = Size.grid)
            .fillMaxWidth()
            .clip(control)
            .background(p.penSoft)
            .border(1.dp, p.pen, control)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(Space.m, Size.grid / 2),
        Arrangement.spacedBy(Space.s),
        Alignment.CenterVertically,
    ) {
        GlyphIcon(Glyph.migrated, color = p.pen)
        Text(text, Modifier.weight(1f), style = Type.body)
        Text(verb, color = p.pen, style = Type.strong)
    }
}
