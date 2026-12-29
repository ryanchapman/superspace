package sh.superspace.android

import java.net.URI
import java.net.URISyntaxException
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The host whose page the app shows: the one inside the app ([PHONE]), or a Mac's. A Mac's is
 * always an https name in the owner's tailnet, since Superspace never listens anywhere else.
 */
data class HostAddress(val origin: String) {

    /** What the user typed, pasted or scanned: the address, and the one-time pairing token if it has one. */
    data class Link(val host: HostAddress, val pairToken: String?) {
        /** The page reads the token from the fragment, which is never sent over the network. */
        val url: String get() = host.origin + "/" + (pairToken?.let { "#pair-code=$it" } ?: "")
    }

    val isPhone: Boolean get() = this == PHONE

    /** True for a page of this host, and nothing that only looks like it. */
    fun owns(url: String?): Boolean = url != null && originOf(url) == origin

    companion object {
        /** By number, because another app could answer for the name `localhost` over IPv6. */
        const val PHONE_PORT = 4317
        val PHONE = HostAddress("http://127.0.0.1:$PHONE_PORT")

        private val TAILNET = Regex("""https://([a-z0-9]([a-z0-9-]*[a-z0-9])?\.)+ts\.net(:\d+)?""")
        private val PAIR_TOKEN = Regex("""(?:^|&)pair-code=([0-9a-f]{32})(?:&|$)""", RegexOption.IGNORE_CASE)

        /** A Mac's address or pairing link. */
        fun parse(text: String): Link? {
            val url = text.trim().let { if ("://" in it) it else "https://$it" }
            val origin = originOf(url)?.takeIf(TAILNET::matches) ?: return null
            val token = PAIR_TOKEN.find(url.substringAfter('#', ""))?.groupValues?.get(1)?.lowercase()
            return Link(HostAddress(origin), token)
        }

        private fun originOf(url: String): String? {
            val uri = try {
                URI(url)
            } catch (_: URISyntaxException) {
                return null
            }
            val scheme = uri.scheme?.lowercase() ?: return null
            val name = uri.host?.lowercase() ?: return null
            if (uri.rawUserInfo != null) return null
            val port = if (uri.port == -1 || (scheme == "https" && uri.port == 443)) "" else ":${uri.port}"
            return "$scheme://$name$port"
        }
    }
}

/** Opens the phone host for reading. The host wants it because every app can reach its port (server/secret.ts). */
fun readCookie(pairingKey: String): String {
    val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(pairingKey.toByteArray(), "HmacSHA256")) }
    return "superspace-read=" + mac.doFinal("superspace-read".toByteArray()).joinToString("") { "%02x".format(it) }
}
