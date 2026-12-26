package dotbook.ui

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private data class Layer(val depth: Int, val route: Route) {
    val key
        get() = "$depth:${route.name}"
}

private val ease = CubicBezierEasing(.1f, .1f, 0f, 1f)

/** The page on top of [stack]. Swiping back shrinks it and shows the page that Back leads to, just as it was left. */
@Composable
fun PageStack(stack: SnapshotStateList<Route>, page: @Composable (Route) -> Unit) {
    val saved = rememberSaveableStateHolder()
    val scope = rememberCoroutineScope()
    val pull = remember { Animatable(0f) } // how far the finger has come
    val exit = remember { Animatable(0f) } // how far the page has faded after letting go
    var settling by remember { mutableStateOf<Job?>(null) }
    var side by remember { mutableFloatStateOf(1f) }
    var leaving by remember { mutableStateOf<Layer?>(null) }

    PredictiveBackHandler(stack.size > 1) { events ->
        var swiped = false
        try {
            events.collect {
                if (!swiped) {
                    swiped = true
                    settling?.cancel()
                    leaving = null
                    exit.snapTo(0f)
                }
                side = if (it.swipeEdge == BackEventCompat.EDGE_RIGHT) -1f else 1f
                pull.snapTo(it.progress)
            }
        } catch (e: CancellationException) {
            settling = scope.launch { pull.animateTo(0f) }
            throw e
        }
        if (stack.size > 1) {
            if (swiped) leaving = Layer(stack.lastIndex, stack.last())
            stack.removeAt(stack.lastIndex)
        }
        if (swiped)
            settling = scope.launch {
                exit.animateTo(1f, tween(150))
                pull.snapTo(0f)
                exit.snapTo(0f)
                leaving = null
            }
    }

    val all = stack.mapIndexed(::Layer)
    val gone = leaving?.takeIf { it !in all }
    val swiping by remember { derivedStateOf { pull.value > 0f } }
    val shown =
        when {
            gone != null -> listOf(all.last(), gone)
            swiping && leaving == null -> all.takeLast(2)
            else -> all.takeLast(1)
        }
    for (layer in shown) key(layer.key) {
        val under = layer != shown.last()
        val moves = !under && shown.size > 1
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer {
                    if (!moves) return@graphicsLayer
                    val p = ease.transform(pull.value)
                    scaleX = 1 - .1f * p
                    scaleY = scaleX
                    translationX = side * (p * (size.width / 20 - 8.dp.toPx()) + exit.value * size.width / 10)
                    alpha = 1 - exit.value
                    shape = RoundedCornerShape(28.dp * p)
                    clip = true
                }
                .drawWithContent {
                    drawContent()
                    if (under) drawRect(Color.Black, alpha = .2f * (1 - exit.value))
                }
                .paper()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
                )
        ) {
            saved.SaveableStateProvider(layer.key) { page(layer.route) }
        }
    }

    // A page that was backed out of starts afresh next time.
    val live = (all + listOfNotNull(gone)).map { it.key }.toSet()
    val known = remember { mutableSetOf<String>() }
    LaunchedEffect(live) {
        (known - live).forEach(saved::removeState)
        known.clear()
        known += live
    }
}
