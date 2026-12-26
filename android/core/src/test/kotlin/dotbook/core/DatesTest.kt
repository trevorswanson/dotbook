package dotbook.core

import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class DatesTest {
    private val minute = 60_000L
    private val now = Instant.parse("2027-03-10T15:05:00Z").toEpochMilli()

    private fun label(ago: Long, hours24: Boolean = false, locale: Locale = Locale.US) =
        syncedLabel(now - ago, now, hours24, locale, ZoneOffset.UTC)

    @Test
    fun theLastSync() {
        assertEquals("Last synced just now", label(0))
        assertEquals("Last synced just now", label(-9000))
        assertEquals("Last synced 1 minute ago", label(minute))
        assertEquals("Last synced 4 minutes ago", label(5 * minute - 1))
        assertEquals("Last synced at 3:00 PM", label(5 * minute))
        assertEquals("Last synced at 15:05", label(24 * 60 * minute - 1, true))
        assertEquals("Last synced at 00:05", label(15 * 60 * minute, true))
        assertEquals("Last synced on 3/9/27, 3:05 PM", label(24 * 60 * minute))
        assertEquals("Last synced on 09/03/2027, 15:05", label(24 * 60 * minute, true, Locale.UK))
        assertEquals("Last synced on 09.03.27, 15:05", label(24 * 60 * minute, true, Locale.GERMANY))
    }
}
