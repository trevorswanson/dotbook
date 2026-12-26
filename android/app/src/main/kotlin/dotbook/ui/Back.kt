package dotbook.ui

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** A page in the [Stack]. What is on screen, and what it remembers, belongs to the [id]. */
data class Layer(val id: Int, val route: Route)

/** The pages that Back goes through, the one on screen last. */
class Stack(layers: List<Layer>) {
    val layers = layers.toMutableStateList()
    private var ids = layers.maxOf { it.id } + 1

    constructor(start: Route) : this(listOf(Layer(0, start)))

    fun back() {
        layers.removeAt(layers.lastIndex)
    }

    /**
     * Replaces the pages. One that is still at its place stays as it is. From one day to another the page on screen
     * stays too, so that a finger can already be pulling at it to turn the next day.
     */
    fun show(routes: List<Route>) {
        val turned = layers.last().takeIf { it.route is Route.Day && routes.last() is Route.Day }
        val next = routes.mapIndexed { n, route ->
            if (turned != null && n == routes.lastIndex) turned.copy(route = route)
            else layers.getOrNull(n)?.takeIf { it.route == route && it != turned } ?: Layer(ids++, route)
        }
        layers.clear()
        layers += next
    }

    companion object {
        val Kept =
            Saver<Stack, ArrayList<String>>(
                { s -> ArrayList(s.layers.map { "${it.id} ${it.route.name}" }) },
                { l ->
                    // Pages kept by an older version of the app have no id.
                    Stack(
                        l.mapIndexed { n, s ->
                            Layer(s.substringBefore(' ').toIntOrNull() ?: n, Route.parse(s.substringAfter(' ')))
                        }
                    )
                },
            )
    }
}

private val ease = CubicBezierEasing(.1f, .1f, 0f, 1f)

/** How much smaller a page gets when swiped back. */
private const val SHRINK = .4f

/** The corners of a page that is swiped back, before it shrinks. */
private val CORNER = 40.dp

/**
 * The page on top of [stack]. Swiping back shrinks it and shows the page that Back leads to, just as it was left. The
 * page shrinks into the bottom corner on the side it is pushed to, because every page has its title at the top and
 * starts its lines at the left: that is what tells one from another.
 */
@Composable
fun PageStack(stack: Stack, page: @Composable (Route) -> Unit) {
    val saved = rememberSaveableStateHolder()
    val scope = rememberCoroutineScope()
    val pull = remember { Animatable(0f) } // how far the finger has come
    val exit = remember { Animatable(0f) } // how far the page has faded after letting go
    var settling by remember { mutableStateOf<Job?>(null) }
    var side by remember { mutableFloatStateOf(1f) }
    var leaving by remember { mutableStateOf<Layer?>(null) }

    PredictiveBackHandler(stack.layers.size > 1) { events ->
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
        if (stack.layers.size > 1) {
            if (swiped) leaving = stack.layers.last()
            stack.back()
        }
        if (swiped)
            settling = scope.launch {
                exit.animateTo(1f, tween(150))
                pull.snapTo(0f)
                exit.snapTo(0f)
                leaving = null
            }
    }

    val edge = palette.line
    val all = stack.layers.toList()
    val gone = leaving?.takeIf { l -> all.none { it.id == l.id } }
    val swiping by remember { derivedStateOf { pull.value > 0f } }
    val shown =
        when {
            gone != null -> listOf(all.last(), gone)
            swiping && leaving == null -> all.takeLast(2)
            else -> all.takeLast(1)
        }
    for (layer in shown) key(layer.id) {
        val under = layer != shown.last()
        val moves = !under && shown.size > 1
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer {
                    if (!moves) return@graphicsLayer
                    val p = ease.transform(pull.value)
                    scaleX = 1 - SHRINK * p
                    scaleY = scaleX
                    val gap = 8.dp.toPx()
                    translationX = side * (p * (size.width * SHRINK / 2 - gap) + exit.value * size.width / 10)
                    translationY = p * (size.height * SHRINK / 2 - gap)
                    alpha = 1 - exit.value
                    shape = RoundedCornerShape(CORNER * p)
                    clip = true
                }
                .drawWithContent {
                    drawContent()
                    if (under) drawRect(Color.Black, alpha = .1f * (1 - exit.value))
                    if (moves) {
                        val p = ease.transform(pull.value)
                        // Half of the line is cut off with the corners.
                        drawRoundRect(
                            edge,
                            cornerRadius = CornerRadius((CORNER * p).toPx()),
                            style = Stroke(4.dp.toPx() * p),
                        )
                    }
                }
                .paper()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)
                )
        ) {
            saved.SaveableStateProvider(layer.id) { page(layer.route) }
        }
    }

    // A page that was backed out of starts afresh next time.
    val live = (all + listOfNotNull(gone)).map { it.id }.toSet()
    val known = remember { mutableSetOf<Int>() }
    LaunchedEffect(live) {
        (known - live).forEach(saved::removeState)
        known.clear()
        known += live
    }
}
