package no.nav.arbeidsgiver.min_side.infrastruktur

import io.ktor.client.request.get
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals

class HttpTest {

    @Test
    fun `retry når server lukker tilkoblingen uten å svare`() {
        val antallKall = AtomicInteger(0)
        ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val socket = runCatching { server.accept() }.getOrNull() ?: break
                    socket.use {
                        val reader = it.getInputStream().bufferedReader()
                        while (reader.readLine()?.isNotEmpty() == true) Unit
                        if (antallKall.incrementAndGet() > 1) {
                            it.getOutputStream().write(
                                "HTTP/1.1 200 OK\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()
                            )
                            it.getOutputStream().flush()
                        }
                    }
                }
            }

            val status = runBlocking {
                defaultHttpClient().use { client ->
                    client.get("http://127.0.0.1:${server.localPort}/").status
                }
            }

            assertEquals(HttpStatusCode.OK, status)
            assertEquals(2, antallKall.get())
        }
    }
}
