package sh.superspace.android

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlin.concurrent.thread

/**
 * The way out for programs on this phone: an HTTPS proxy on 127.0.0.1. Programs built for Linux
 * look for name servers in /etc/resolv.conf, which Android lacks, so here Android resolves the
 * names. It passes encrypted bytes on and can't read them. Every app on the phone can reach the
 * port, so each request must carry a secret that is new every time the app starts.
 */
class NetworkProxy(
    private val connect: (String, Int) -> Socket = { host, port ->
        Socket().apply { connect(InetSocketAddress(host, port), 20_000) }
    },
) : Closeable {
    private val secret = ByteArray(32).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
    private val expected = "Basic " + Base64.getEncoder().encodeToString("agent:$secret".toByteArray())
    private val listener = ServerSocket(0, 64, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))

    /** For HTTPS_PROXY. Holds the secret. */
    val url: String get() = "http://agent:$secret@127.0.0.1:${listener.localPort}"

    init {
        thread(name = "proxy", isDaemon = true) {
            while (true) {
                val client = try {
                    listener.accept()
                } catch (_: IOException) {
                    break
                }
                thread(name = "proxy-client", isDaemon = true) {
                    client.use {
                        try {
                            serve(it)
                        } catch (_: IOException) {
                            // One side went away, or the client sent something that isn't HTTP.
                        }
                    }
                }
            }
        }
    }

    override fun close() = listener.close()

    private fun serve(client: Socket) {
        client.soTimeout = 10_000
        val input = BufferedInputStream(client.getInputStream())
        val request = line(input).split(' ')
        var authorization = ""
        for (n in 0..100) {
            val header = line(input)
            if (header.isEmpty()) break
            if (n == 100) throw IOException("Too many headers")
            if (header.substringBefore(':').trim().equals("proxy-authorization", ignoreCase = true)) {
                authorization = header.substringAfter(':').trim()
            }
        }
        if (!MessageDigest.isEqual(authorization.toByteArray(), expected.toByteArray())) {
            return respond(client, "407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"agent\"")
        }
        val target = request.getOrElse(1) { "" }
        val host = target.substringBeforeLast(':').removeSurrounding("[", "]")
        val port = target.substringAfterLast(':', "").toIntOrNull()?.takeIf { it in 1..65535 }
        if (request.firstOrNull() != "CONNECT" || host.isEmpty() || port == null) return respond(client, "405 Method Not Allowed")
        val upstream = try {
            connect(host, port)
        } catch (_: IOException) {
            return respond(client, "502 Bad Gateway")
        } catch (_: SecurityException) {
            // GrapheneOS: the owner took away the app's Network permission.
            return respond(client, "403 Forbidden")
        }
        upstream.use {
            client.soTimeout = 0
            client.getOutputStream().run {
                write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                flush()
            }
            val back = thread(name = "proxy-back", isDaemon = true) { pump(it.getInputStream(), client, it) }
            pump(input, it, client)
            back.join()
        }
    }

    /** Copies until the end of the stream and passes the end on. If that fails, ends both directions. */
    private fun pump(from: InputStream, to: Socket, source: Socket) {
        try {
            val out = to.getOutputStream()
            val buffer = ByteArray(16384)
            while (true) {
                val n = from.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                out.flush()
            }
            to.shutdownOutput()
        } catch (_: IOException) {
            to.close()
            source.close()
        }
    }

    private fun respond(client: Socket, status: String) = client.getOutputStream().run {
        write("HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
        flush()
    }

    private fun line(input: InputStream): String {
        val text = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) throw IOException("Closed")
            if (c == '\n'.code) return text.toString().trimEnd('\r')
            if (text.length >= 8192) throw IOException("Line too long")
            text.append(c.toChar())
        }
    }
}
