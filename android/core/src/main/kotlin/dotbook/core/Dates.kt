package dotbook.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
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
private val TITLE = fmt("EEEE, MMM d")
private val SHORT = fmt("EEE, MMM d")
private val SHORT_YEAR = fmt("MMM d, yyyy")
private val MONTH = fmt("MMMM yyyy")

fun longDay(day: String): String = date(day).format(LONG)

/** The title of a day's page: short enough for one line on a phone. */
fun dayTitle(day: String): String = date(day).format(TITLE)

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

fun timeLabel(time: String): String {
    val h = time.take(2).toInt()
    val m = time.drop(3)
    return "${if (h % 12 == 0) 12 else h % 12}${if (m == "00") "" else ":$m"} ${if (h < 12) "AM" else "PM"}"
}
