package com.ibrahimdans.i18n.plugin.translate

import com.ibrahimdans.i18n.plugin.IdeApplication
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.function.Executable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

@ExtendWith(IdeApplication::class)
class IdeHttpTransportTest {

    private val received = CopyOnWriteArrayList<String>()
    private val engine = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    private val other = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
    @Volatile
    private var status = 200

    private val url get() = "http://127.0.0.1:${engine.address.port}/"

    @BeforeEach
    fun start() {
        engine.createContext("/") { exchange ->
            exchange.requestBody.readAllBytes()
            exchange.responseHeaders.add("Location", "http://127.0.0.1:${other.address.port}/")
            val answer = "answer".toByteArray()
            exchange.sendResponseHeaders(status, answer.size.toLong())
            exchange.responseBody.use { it.write(answer) }
        }
        other.createContext("/") { exchange ->
            received += "${exchange.requestMethod} ${exchange.requestHeaders.entries} ${String(exchange.requestBody.readAllBytes())}"
            exchange.sendResponseHeaders(200, -1)
            exchange.close()
        }
        engine.start()
        other.start()
    }

    @AfterEach
    fun stop() {
        engine.stop(0)
        other.stop(0)
    }

    /** The key is entered for one host: a redirect must not carry it, nor the texts, to another. */
    @Test
    fun `a redirect is not followed`() = assertAll(
        listOf("POST" to 302, "POST" to 307, "POST" to 308, "PUT" to 307, "GET" to 302, "GET" to 308).map { (method, redirect) ->
            Executable {
                received.clear()
                status = redirect
                runCatching { IdeHttpTransport.request(method, url, mapOf("X-Api-Key" to "secret"), if (method == "GET") null else "{}") }
                assertEquals(emptyList<String>(), received.toList(), "$method $redirect")
            }
        }
    )

    @Test
    fun `an answer without a redirect is read`() = assertAll(
        listOf("POST", "PUT", "GET").map { method ->
            Executable { assertEquals(HttpTransport.Response(200, "answer"), IdeHttpTransport.request(method, url, emptyMap(), if (method == "GET") null else "{}")) }
        }
    )
}
