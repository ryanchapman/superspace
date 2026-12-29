package sh.superspace.android

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.util.Base64
import kotlin.concurrent.thread

class NetworkProxyTest {
    /** Sends back what it gets, in capitals, once the sender is done. */
    private val server = ServerSocket(0).also { listener ->
        thread(isDaemon = true) {
            while (true) {
                val s = try { listener.accept() } catch (_: java.io.IOException) { break }
                s.use { it.getOutputStream().write(it.getInputStream().readBytes().decodeToString().uppercase().toByteArray()) }
            }
        }
    }
    private val asked = mutableListOf<String>()
    private val proxy = NetworkProxy { host, port ->
        asked += "$host:$port"
        if (host == "down.example") throw ConnectException()
        Socket("127.0.0.1", server.localPort)
    }

    @After fun close() {
        proxy.close()
        server.close()
    }

    private fun ask(request: String, body: String = "", user: String? = URI(proxy.url).userInfo): String =
        Socket("127.0.0.1", URI(proxy.url).port).use { s ->
            s.soTimeout = 5000
            val auth = user?.let { "Proxy-Authorization: Basic ${Base64.getEncoder().encodeToString(it.toByteArray())}\r\n" }.orEmpty()
            s.getOutputStream().write("$request HTTP/1.1\r\nHost: x\r\n$auth\r\n$body".toByteArray())
            s.shutdownOutput()
            s.getInputStream().readBytes().decodeToString()
        }

    @Test fun connectsBothWays() {
        val answer = ask("CONNECT api.example.com:443", "hello")
        assertTrue(answer, answer.startsWith("HTTP/1.1 200 ") && answer.endsWith("\r\n\r\nHELLO"))
        assertEquals(listOf("api.example.com:443"), asked)
    }

    @Test fun refusesOtherAppsOnThePhone() {
        for (user in listOf(null, "agent:", "agent:wrong")) assertTrue(ask("CONNECT a.example:443", user = user).startsWith("HTTP/1.1 407 "))
        assertEquals(emptyList<String>(), asked)
    }

    @Test fun saysWhatWentWrong() {
        assertTrue(ask("CONNECT down.example:443").startsWith("HTTP/1.1 502 "))
        assertTrue(ask("GET http://a.example/").startsWith("HTTP/1.1 405 "))
        assertTrue(ask("CONNECT a.example").startsWith("HTTP/1.1 405 "))
    }
}
