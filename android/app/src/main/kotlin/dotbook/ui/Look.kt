package dotbook.ui

import android.content.Context
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dotbook.app.HabitsWidget
import dotbook.app.Look
import dotbook.app.Session
import dotbook.app.TextSize
import dotbook.app.Theme
import dotbook.app.TodayWidget
import dotbook.app.WidgetLookActivity

/** The same choices for the app and for a widget. */
@Composable
fun LookSettings(look: Look, onPick: (Look) -> Unit) {
    Setting("Theme", look.theme, Theme.entries.map { it to it.label }) { onPick(look.copy(theme = it)) }
    Hairline()
    Setting("Text size", look.size, TextSize.entries.map { it to it.label }) { onPick(look.copy(size = it)) }
    Hairline()
    Setting("Spacing", look.compact, listOf(false to "Comfortable", true to "Compact")) {
        onPick(look.copy(compact = it))
    }
    Hairline()
    Setting("Paper", look.dots, listOf(true to "Dots", false to "Plain")) { onPick(look.copy(dots = it)) }
}

/** The way to a widget's settings for a home screen that doesn't open them itself. Nothing without a widget. */
@Composable
fun WidgetLinks() {
    WidgetLinks("Today widget", TodayWidget::ids)
    WidgetLinks("Habits widget", HabitsWidget::ids)
}

@Composable
private fun WidgetLinks(name: String, find: (Context) -> IntArray) {
    val context = LocalContext.current
    val ids = remember { find(context) }
    if (ids.isEmpty()) return
    Panel(if (ids.size == 1) name else name + "s") {
        ids.forEachIndexed { n, id ->
            if (n > 0) Hairline()
            Row(Modifier.padding(vertical = Size.grid / 2), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (ids.size == 1) "Has a look of its own" else "Widget ${n + 1}",
                    Modifier.weight(1f),
                    style = Type.body,
                )
                Btn("Change look") { context.startActivity(WidgetLookActivity.intent(context, id)) }
            }
        }
    }
}

/** How the widget with this [id] looks. The page itself looks like the rest of the app. */
@Composable
fun WidgetLook(session: Session, id: Int, habits: Boolean, onDone: () -> Unit) {
    var look by remember { mutableStateOf(session.widgetLook(id)) }
    val scroll = rememberScrollState()
    DotbookTheme(session.look) {
        Column(
            Modifier.fillMaxSize()
                .paper()
                .safeDrawingPadding()
                .dots(scroll)
                .verticalScroll(scroll)
                .gridColumn()
                .padding(vertical = Size.grid)
        ) {
            Title(if (habits) "Habits widget" else "Today widget")
            Example(look, habits)
            Panel("Look", "Only for this widget.") {
                LookSettings(look) {
                    look = it
                    session.widgetLooksLike(id, it)
                }
            }
            Btn("Done", Modifier.padding(top = Size.grid).fillMaxWidth(), primary = true, onClick = onDone)
        }
    }
}

/** The widget as the home screen would draw it, with made-up content. */
@Composable
private fun Example(look: Look, habits: Boolean) {
    val shape = RoundedCornerShape(28.dp)
    AndroidView(
        ::FrameLayout,
        Modifier.fillMaxWidth()
            .height(Size.grid * 10)
            .background(palette.sheet, shape)
            .border(1.dp, palette.line, shape)
            .clearAndSetSemantics { contentDescription = "Example" },
    ) {
        it.removeAllViews()
        if (habits) HabitsWidget.example(it, look) else TodayWidget.example(it, look)
    }
}
