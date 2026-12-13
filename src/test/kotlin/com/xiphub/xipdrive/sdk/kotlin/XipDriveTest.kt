package com.xiphub.xipdrive.sdk.kotlin

import java.io.IOException
import java.io.InterruptedIOException
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import com.xiphub.xipdrive.sdk.kotlin.infrastructure.ClientException
import com.xiphub.xipdrive.sdk.kotlin.model.CreateUpload
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * The client: it starts only with a key a header can carry, calls https addresses and this machine's
 * alone, sends the key only there, names itself and the version it is made from, prints no key,
 * follows no redirect, sends no call again by itself, stops a call at its time and reads a refusal in
 * the API's words.
 */
class XipDriveTest {

    // An answer given on the client's own side, so that nothing leaves this machine.
    private fun ok(request: Request): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(ITEM.toResponseBody("application/json".toMediaType()))
            .build()

    // A client that answers each call itself, and shows what the call was about to send.
    private fun unsent(see: (Interceptor.Chain) -> Unit): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
                see(chain)
                ok(chain.request())
            }
            .build()

    @Test
    fun refusesToStartWithoutAKey() {
        for (key in listOf("", "  ")) {
            val refused = assertThrows<IllegalArgumentException> { XipDrive(key) }

            assertEquals("xipdrive: no API key", refused.message)
        }
    }

    @Test
    fun refusesAKeyAHeaderCannotCarryWithoutQuotingIt() {
        for (key in listOf("example-key\n", "example key", "example-kéy")) {
            val refused = assertThrows<IllegalArgumentException> { XipDrive(key) }

            assertEquals(
                "xipdrive: the API key holds a space, a line break or a non-ASCII character",
                refused.message,
            )
        }
    }

    @Test
    fun refusesABaseUrlThatIsNotHttps() {
        val refusedOnes = listOf(
            "http://api.xipdrive.com",
            "ftp://api.xipdrive.com",
            "http://localhost.example.com",
            "http://127.0.0.1.example.com",
            "api.xipdrive.com",
            "not an address",
        )
        for (url in refusedOnes) {
            val refused = assertThrows<IllegalArgumentException>(url) { XipDrive(KEY, url) }

            assertEquals("xipdrive: the base URL is not https", refused.message, url)
        }
    }

    @Test
    fun callsTheApisOwnAddressUnlessGivenAnother() {
        val called = mutableListOf<String>()
        val seen = unsent { called.add(it.request().url.toString()) }

        runBlocking {
            XipDrive(KEY, httpClient = seen).getItem(ID)
            XipDrive(KEY, "https://api.example.com/", httpClient = seen).getItem(ID)
            XipDrive(KEY, "http://localhost:8080", httpClient = seen).getItem(ID)
            XipDrive(KEY, "http://[::1]:3000", httpClient = seen).getItem(ID)
        }

        assertEquals(
            listOf(
                "https://api.xipdrive.com/items/$ID",
                "https://api.example.com/items/$ID",
                "http://localhost:8080/items/$ID",
                "http://[::1]:3000/items/$ID",
            ),
            called,
        )
    }

    @Test
    fun eachRequestCarriesTheKeyTheVersionAndTheSdksName() {
        val other = OkHttpClient.Builder()
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder()
                        .header("Authorization", "Bearer another")
                        .header("Xip-Version", "2025-01-01")
                        .header("User-Agent", "another")
                        .build(),
                )
            }
            .build()

        StandIn.answering(200, ITEM).use { standIn ->
            runBlocking { XipDrive(KEY, standIn.origin, httpClient = other).getItem(ID) }

            val sent = standIn.requests[0].headers
            assertEquals(listOf("Bearer $KEY"), sent["Authorization"])
            assertEquals(listOf(XipDrive.API_VERSION), sent["Xip-Version"])
            assertEquals(listOf("xipdrive-kotlin/${ApiVersion.SDK_VERSION}"), sent["User-Agent"])
        }
    }

    @Test
    fun theKeyGoesNowhereButTheApi() {
        val origin = "https://api.xipdrive.com".toHttpUrl()
        val expected = mapOf(
            "https://api.xipdrive.com/items/$ID" to "Bearer $KEY",
            "http://api.xipdrive.com/items" to null,
            "https://api.xipdrive.com.example.com/items" to null,
            "https://api.xipdrive.com:8443/items" to null,
            "https://example.com/items" to null,
        )

        for ((address, authorization) in expected) {
            val leaving = mutableListOf<Request>()
            val client = OkHttpClient.Builder()
                .addInterceptor(XipDrive.signing(origin) { it.header("Authorization", "Bearer $KEY") })
                .addInterceptor { chain ->
                    leaving.add(chain.request())
                    ok(chain.request())
                }
                .build()

            client.newCall(Request.Builder().url(address).build()).execute().use { answer ->
                assertNull(answer.request.header("Authorization"), address)
            }

            assertEquals(authorization, leaving.single().header("Authorization"), address)
        }
    }

    @Test
    fun aFilesContentIsAnsweredAsTheAddressItsRedirectNamesAndNothingFollowsIt() {
        lateinit var standIn: StandIn
        standIn = StandIn { StandIn.Answer(302, location = "${standIn.origin}/content?signature=example") }
        standIn.use {
            val following = OkHttpClient.Builder().followRedirects(true).followSslRedirects(true).build()

            val content = runBlocking { XipDrive(KEY, it.origin, httpClient = following).getFileContent(ID) }

            assertEquals(URI.create("${it.origin}/content?signature=example"), content)
            assertEquals(listOf("/files/$ID/content"), it.requests.map { asked -> asked.path })
        }
    }

    @Test
    fun aRedirectWithNoAddressItCanReadIsAnErrorThatQuotesNone() {
        for (location in listOf(null, "https://example.com/a signature=example")) {
            StandIn { StandIn.Answer(302, location = location) }.use { standIn ->
                val thrown = assertThrows<SerializationException> {
                    runBlocking { XipDrive(KEY, standIn.origin).getFileContent(ID) }
                }

                assertEquals("The answer could not be read.", thrown.message)
                val said = generateSequence<Throwable>(thrown) { it.cause }.joinToString { it.toString() }
                assertFalse("signature" in said, said)
            }
        }
    }

    @Test
    fun aCallThatWasSentIsNotSentAgain() {
        StandIn { asked -> StandIn.Answer(if (asked.method == "GET") 200 else 0, ITEM) }.use { standIn ->
            val client = XipDrive(KEY, standIn.origin)

            // A connection is left open, on which OkHttp would send a dropped call again.
            runBlocking { client.getItem(ID) }
            assertThrows<IOException> {
                runBlocking { client.createFileUpload("open-1", CreateUpload(sizeBytes = 1)) }
            }

            assertEquals(1, standIn.requests.count { it.method == "POST" })
        }
    }

    @Test
    fun aCallWaitsNinetySecondsUnlessToldAnotherTime() {
        val waits = mutableListOf<List<Long>>()
        val seen = unsent {
            waits.add(
                listOf(
                    TimeUnit.NANOSECONDS.toMillis(it.call().timeout().timeoutNanos()),
                    it.readTimeoutMillis().toLong(),
                    it.writeTimeoutMillis().toLong(),
                ),
            )
        }

        runBlocking {
            XipDrive(KEY, httpClient = seen).getItem(ID)
            XipDrive(KEY, timeout = 5.seconds, httpClient = seen).getItem(ID)
        }

        assertEquals(listOf(listOf(90000L, 90000L, 90000L), listOf(5000L, 5000L, 5000L)), waits)
    }

    @Test
    fun aCallWhoseAnswerDoesNotComeStopsAtItsTime() {
        StandIn { StandIn.Answer(StandIn.HOLD) }.use { standIn ->
            val client = XipDrive(KEY, standIn.origin, 50.milliseconds)

            assertThrows<InterruptedIOException> { runBlocking { client.getItem(ID) } }
        }
    }

    @Test
    fun printingTheClientShowsNoKey() {
        assertFalse(KEY in XipDrive(KEY).toString())
    }

    @Test
    fun aRefusalIsReadInTheApisWords() {
        StandIn.answering(401, REFUSAL).use { standIn ->
            val thrown = assertThrows<ClientException> {
                runBlocking { XipDrive(KEY, standIn.origin).getItem(ID) }
            }

            assertEquals(401, thrown.statusCode)
            assertEquals("authentication_failed", XipDrive.refusal(thrown)!!.error.code)
            assertFalse(KEY in thrown.toString())
        }
    }

    @Test
    fun anErrorThatIsNoRefusalReadsAsNone() {
        val bodies = listOf(
            "",
            "<html></html>",
            "{}",
            "null",
            "[]",
            REFUSAL.replace("https://developer.xipdrive.com/docs/api/", "not an address"),
        )
        for (body in bodies) {
            StandIn.answering(502, body).use { standIn ->
                val thrown = assertThrows<Exception> {
                    runBlocking { XipDrive(KEY, standIn.origin).getItem(ID) }
                }

                assertNull(XipDrive.refusal(thrown), body)
            }
        }
    }

    private companion object {
        const val KEY = "xd_key_live_example"
        const val ID = "01JCB5K2M3N4P5Q6R7S8T9V0W1"
        const val ITEM =
            "{\"id\":\"$ID\",\"type\":\"file\",\"space_id\":\"$ID\",\"name\":\"notes.txt\"," +
                "\"created_at\":\"2026-11-02T14:05:09.123Z\"}"
        const val REFUSAL =
            "{\"error\":{\"code\":\"authentication_failed\",\"details\":[],\"request_id\":\"$ID\"," +
                "\"doc_url\":\"https://developer.xipdrive.com/docs/api/\"}}"
    }
}
