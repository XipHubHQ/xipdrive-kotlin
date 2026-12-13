package com.xiphub.xipdrive.sdk.kotlin

import com.sun.net.httpserver.Headers
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/** Stands in for the API on this machine: it keeps each request and answers as it is told. */
class StandIn(private val answer: (Asked) -> Answer) : AutoCloseable {

    /** A request as it arrived, its path and query as they were written. */
    class Asked(
        val method: String,
        val path: String,
        val query: String?,
        val headers: Headers,
        val body: String,
    )

    /**
     * What the stand-in answers: a status of 0 drops the connection without an answer, and one of
     * [HOLD] leaves the answer unsent past any short time a spec gives a call.
     */
    class Answer(
        val status: Int,
        val body: String = "",
        val location: String? = null,
        val type: String = "application/json",
    )

    val requests = CopyOnWriteArrayList<Asked>()

    private val server =
        HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)

    val origin: String

    init {
        server.createContext("/") { exchange ->
            val asked = Asked(
                exchange.requestMethod,
                exchange.requestURI.rawPath,
                exchange.requestURI.rawQuery,
                exchange.requestHeaders,
                exchange.requestBody.readBytes().decodeToString(),
            )
            requests.add(asked)
            val told = answer(asked)
            if (told.status == HOLD) {
                Thread.sleep(HELD_MILLIS)
            } else if (told.status != 0) {
                val bytes = told.body.encodeToByteArray()
                exchange.responseHeaders.add("Content-Type", told.type)
                told.location?.let { exchange.responseHeaders.add("Location", it) }
                exchange.sendResponseHeaders(told.status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
                exchange.responseBody.write(bytes)
            }
            exchange.close()
        }
        server.start()
        val host = server.address.address.hostAddress
        origin = "http://" + (if (':' in host) "[$host]" else host) + ":" + server.address.port
    }

    override fun close() = server.stop(0)

    companion object {
        const val HOLD = -1
        private const val HELD_MILLIS = 1000L

        fun answering(status: Int, body: String) = StandIn { Answer(status, body) }
    }
}
