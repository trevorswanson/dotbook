package dotbook.core

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeAddressTest {
    @Test
    fun homeAndNot() {
        val home =
            listOf(
                "192.168.1.20",
                "10.0.2.2",
                "172.16.0.1",
                "172.31.9.9",
                "100.64.0.1",
                "100.127.1.1",
                "169.254.1.1",
                "fe80::1",
                "fd12:3456::1",
            )
        val not =
            listOf(
                "127.0.0.1",
                "::1",
                "8.8.8.8",
                "172.32.0.1",
                "100.128.0.1",
                "100.63.0.1",
                "192.169.1.1",
                "2606:4700::1111",
            )
        for (a in home) assertEquals(a, true, isHomeAddress(InetAddress.getByName(a)))
        for (a in not) assertEquals(a, false, isHomeAddress(InetAddress.getByName(a)))
    }
}
