package dotbook.core

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

// Days are "YYYY-MM-DD" and months "YYYY-MM" in the person's own time zone, as in the browser app.

fun date(day: String): LocalDate = LocalDate.parse(day)

fun makeDay(y: Int, m: Int, d: Int): String? = runCatching { LocalDate.of(y, m, d).toString() }.getOrNull()

fun addDays(day: String, n: Int): String = date(day).plusDays(n.toLong()).toString()

fun monthOf(day: String) = day.take(7)

fun addMonths(month: String, n: Int): String = YearMonth.parse(month).plusMonths(n.toLong()).toString()

/** 0 is Sunday. */
fun weekday(day: String) = date(day).dayOfWeek.value % 7

fun weekStart(day: String, first: Int = 1) = addDays(day, -((weekday(day) - first + 7) % 7))

fun daysIn(month: String): List<String> =
    YearMonth.parse(month).let { m -> (1..m.lengthOfMonth()).map { m.atDay(it).toString() } }

/** The days of a month in weeks of seven, with null where a week begins or ends in another month. */
fun monthWeeks(month: String, first: Int = 1): List<List<String?>> {
    val cells = List<String?>((weekday("$month-01") - first + 7) % 7) { null } + daysIn(month)
    return (cells + List((7 - cells.size % 7) % 7) { null }).chunked(7)
}

fun daysBetween(a: String, b: String) = ChronoUnit.DAYS.between(date(a), date(b)).toInt()

private fun fmt(p: String) = DateTimeFormatter.ofPattern(p, Locale.US)

private val LONG = fmt("EEEE, MMMM d")
private val WEEKDAY = fmt("EEEE")
private val MONTH_DAY = fmt("MMMM d")
private val MONTH_DAY_YEAR = fmt("MMMM d, yyyy")
private val MONTH_DAY_SHORT = fmt("MMM d")
private val SHORT = fmt("EEE, MMM d")
private val SHORT_YEAR = fmt("MMM d, yyyy")
private val MONTH = fmt("MMMM yyyy")

fun longDay(day: String): String = date(day).format(LONG)

fun weekdayName(day: String): String = date(day).format(WEEKDAY)

/** What stands under a day's name: the date, with the year when it isn't this one. */
fun dateLine(day: String, today: String): String =
    date(day).format(if (day.take(4) == today.take(4)) MONTH_DAY else MONTH_DAY_YEAR)

/** The title of a week's review: short enough for one line on a phone. */
fun weekTitle(from: String): String = "Week of " + date(from).format(MONTH_DAY_SHORT)

fun monthName(month: String): String = if (month == "someday") "Someday" else YearMonth.parse(month).format(MONTH)

fun weekdayLetter(day: String): String = DayOfWeek.from(date(day)).name.take(1)

/** A week in as few letters as will do: 21–27, or 28–3 where a month ends. */
fun weekRange(from: String) = "${date(from).dayOfMonth}–${date(addDays(from, 6)).dayOfMonth}"

fun dayLabel(day: String, today: String): String =
    when (val n = daysBetween(today, day)) {
        0 -> "Today"
        1 -> "Tomorrow"
        -1 -> "Yesterday"
        else -> date(day).format(if (n > 300 || n < -300) SHORT_YEAR else SHORT)
    }

/**
 * When this device and the server were last known to be the same. Dates in the order that the person's own language has
 * them.
 */
fun syncedLabel(
    at: Long,
    now: Long,
    hours24: Boolean = false,
    locale: Locale = Locale.getDefault(),
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val minutes = Math.floorDiv(now - at, 60_000L)
    if (minutes in -4..0) return "Last synced just now" // a clock may have been set back a little
    if (minutes in 1..4) return "Last synced ${if (minutes == 1L) "1 minute" else "$minutes minutes"} ago"
    val then = Instant.ofEpochMilli(at).atZone(zone)
    val time = then.format(DateTimeFormatter.ofPattern(if (hours24) "HH:mm" else "h:mm a", locale))
    if (minutes in 5 until 24 * 60) return "Last synced at $time"
    return "Last synced on ${then.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.SHORT).withLocale(locale))}, $time"
}

fun timeLabel(time: String, hours24: Boolean = false): String {
    if (hours24) return time
    val h = time.take(2).toInt()
    val m = time.drop(3)
    return "${if (h % 12 == 0) 12 else h % 12}${if (m == "00") "" else ":$m"} ${if (h < 12) "AM" else "PM"}"
}
