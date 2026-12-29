package sh.superspace.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostAddressTest {
    private val token = "0123456789abcdef0123456789abcdef"

    @Test fun readsTheMacsPairingLink() {
        val link = HostAddress.parse("https://my-mac.tail1234.ts.net/#pair-code=$token")!!
        assertEquals("https://my-mac.tail1234.ts.net", link.host.origin)
        assertEquals(token, link.pairToken)
        assertEquals("https://my-mac.tail1234.ts.net/#pair-code=$token", link.url)
    }

    @Test fun readsATypedAddress() {
        assertEquals("https://my-mac.tail1234.ts.net", HostAddress.parse(" My-Mac.tail1234.ts.net ")!!.host.origin)
        assertEquals("https://m.t.ts.net:8443/", HostAddress.parse("m.t.ts.net:8443")!!.url)
        assertEquals("https://m.t.ts.net", HostAddress.parse("https://m.t.ts.net:443/x?y=1")!!.host.origin)
    }

    @Test fun refusesAnythingOutsideATailnet() {
        for (bad in listOf(
            "", "hello", "https://example.com", "http://m.t.ts.net", "https://m.t.ts.net.evil.com",
            "https://evilts.net", "https://m.t.ts.net@evil.com/", "https://user@m.t.ts.net/", "https://192.168.1.4",
            "javascript:alert(1)", "file:///m.t.ts.net", "http://localhost:4317",
        )) assertNull(bad, HostAddress.parse(bad))
    }

    @Test fun knowsThePhonesOwnHost() {
        assertTrue(HostAddress.PHONE.isPhone)
        assertTrue(HostAddress.PHONE.owns("http://127.0.0.1:4317/#s=1"))
        for (bad in listOf("http://localhost:4317/", "http://127.0.0.1:4318/", "https://127.0.0.1:4317/", "http://127.0.0.1.evil.com:4317/")) {
            assertFalse(bad, HostAddress.PHONE.owns(bad))
        }
        assertNull("a link can't choose it", HostAddress.parse("http://127.0.0.1:4317/"))
    }

    @Test fun ownsOnlyItsOwnPages() {
        val host = HostAddress("https://m.t.ts.net")
        assertTrue(host.owns("https://m.t.ts.net/#s=1"))
        assertTrue(host.owns("https://m.t.ts.net"))
        assertFalse(host.owns("https://other.t.ts.net/"))
        assertFalse(host.owns("https://m.t.ts.net:8443/"))
        assertFalse(host.owns("about:blank"))
        assertFalse(host.owns(null))
    }

    /** The same value as `readToken` in server/secret.ts, which test/android.test.ts checks too. */
    @Test fun makesTheHostsReadCookie() {
        assertEquals("superspace-read=9e6059f1cdf07de9e6eb0dd851d3d3fddbda069656b345e1b48e494962c613a3", readCookie("ab".repeat(32)))
    }
}
