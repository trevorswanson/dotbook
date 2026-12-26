// Made by design/build.mjs from design/tokens.json. Change it there.
package dotbook.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

class Palette(
    /** The paper */
    val page: Color,
    /** Anything raised off the paper: capture bar, dialogs */
    val sheet: Color,
    /** The dot grid */
    val dot: Color,
    /** Hairlines and quiet borders */
    val line: Color,
    /** Text and open bullets */
    val ink: Color,
    /** Finished bullets, dates, hints */
    val ink2: Color,
    /** The one accent: things to press, and marks left by migration */
    val pen: Color,
    /** Selected and suggested */
    val penSoft: Color,
    /** Text on pen */
    val onPen: Color,
    /** Priority star, due dates that have passed, removing things */
    val red: Color,
)

val LightPalette = Palette(
    page = Color(0xFFF6F7F9),
    sheet = Color(0xFFFFFFFF),
    dot = Color(0xFFCBD1DB),
    line = Color(0xFFDCE0E7),
    ink = Color(0xFF1B2230),
    ink2 = Color(0xFF566074),
    pen = Color(0xFF2B4ACB),
    penSoft = Color(0xFFE3E8FB),
    onPen = Color(0xFFFFFFFF),
    red = Color(0xFFB3261E),
)

val DarkPalette = Palette(
    page = Color(0xFF12161D),
    sheet = Color(0xFF1B212B),
    dot = Color(0xFF2F3846),
    line = Color(0xFF2A323F),
    ink = Color(0xFFE7EAF0),
    ink2 = Color(0xFF9AA5B8),
    pen = Color(0xFF9DB0FF),
    penSoft = Color(0xFF26305A),
    onPen = Color(0xFF101838),
    red = Color(0xFFFF9A90),
)

object Space {
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 24.dp
    val xxl = 32.dp
}

object Radius {
    val control = 8.dp
    val sheet = 16.dp
}

/** size is the distance between two dots at the normal text size, and one line of text. It grows with the text. The others count in it: control is the height of what can be pressed, column the widest page. */
object GridTokens {
    const val size = 24
    const val control = 2
    const val column = 28
}

const val DRAW_MS = 180

/** [rows]: how many rows of the grid a line of it takes. */
class TypeToken(val size: Int, val rows: Int, val weight: Int)

object TypeTokens {
    val display = TypeToken(28, 2, 700)
    val title = TypeToken(19, 1, 650)
    val body = TypeToken(17, 1, 400)
    val strong = TypeToken(17, 1, 600)
    val small = TypeToken(14, 1, 400)
}

enum class Glyph(val path: String, val filled: Boolean) {
    task("M12 8.4a3.6 3.6 0 1 0 0 7.2a3.6 3.6 0 1 0 0-7.2z", true),
    event("M12 6.8a5.2 5.2 0 1 0 0 10.4a5.2 5.2 0 1 0 0-10.4z", false),
    note("M6.5 12h11", false),
    done("M7 7l10 10M17 7L7 17", false),
    migrated("M8.5 6l7 6l-7 6", false),
    scheduled("M15.5 6l-7 6l7 6", false),
    star("M12 6v12M6.8 9l10.4 6M17.2 9L6.8 15", false),
    idea("M12 5.5v8M12 18v.1", false),
}

/** For buttons, not for bullets. Drawn like the glyphs, as lines. */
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
    const val review = "M19 12a7 7 0 1 1-2.2-5.1M19 4.5v3.5h-3.5"
    const val settings = "M5 8h7M16 8h3M12 8a2 2 0 1 0 4 0a2 2 0 1 0-4 0M5 16h3M12 16h7M8 16a2 2 0 1 0 4 0a2 2 0 1 0-4 0"
}
