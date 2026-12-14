package com.xiphub.xipdrive.sdk.kotlin

import com.xiphub.xipdrive.sdk.kotlin.api.XipDriveApi
import com.xiphub.xipdrive.sdk.kotlin.infrastructure.ClientError
import com.xiphub.xipdrive.sdk.kotlin.infrastructure.ClientException
import com.xiphub.xipdrive.sdk.kotlin.infrastructure.Serializer
import com.xiphub.xipdrive.sdk.kotlin.infrastructure.ServerError
import com.xiphub.xipdrive.sdk.kotlin.infrastructure.ServerException
import com.xiphub.xipdrive.sdk.kotlin.model.ApiError
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.SerializationException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink

/**
 * Calls XipDrive's API. Each request to the API carries the key as Authorization, and Xip-Version
 * with the version of the document. A call that makes something takes the caller's
 * Idempotency-Key; the client makes up none.
 *
 * ```
 * val client = XipDrive(System.getenv("XIPDRIVE_API_KEY"))
 * val item = client.getItem(itemId)
 * ```
 */
object XipDrive {

    /** The version of XipDrive's API this SDK was made for. */
    const val API_VERSION: String = ApiVersion.API_VERSION

    // How long a call waits unless it is given another time.
    private val DEFAULT_TIMEOUT: Duration = 90.seconds

    // A loopback address written out, so that no name is looked up.
    private val LOOPBACK = Regex("""127(\.[0-9]{1,3}){3}""")

    /**
     * Makes a client.
     *
     * @param apiKey your API key
     * @param baseUrl where the API answers: https://api.xipdrive.com unless you name another. Your
     *   key is sent to that address alone, over https, or over http on localhost.
     * @param timeout how long a call waits for its answer
     * @param httpClient your own OkHttp client; the SDK sends with a copy that follows no redirect
     * @return the client, whose methods are the API's
     * @throws IllegalArgumentException when no key is given, a header can't carry it, or the base
     *   URL is not https
     */
    operator fun invoke(
        apiKey: String,
        baseUrl: String = ApiVersion.ORIGIN,
        timeout: Duration = DEFAULT_TIMEOUT,
        httpClient: OkHttpClient = OkHttpClient(),
    ): XipDriveApi {
        val sign = bearing(apiKey)
        val origin = address(baseUrl)
        val wait = timeout.inWholeMilliseconds
        val client = httpClient.newBuilder()
            .addInterceptor(signing(origin, sign))
            .followRedirects(false)
            .followSslRedirects(false)
            .callTimeout(wait, TimeUnit.MILLISECONDS)
            .readTimeout(wait, TimeUnit.MILLISECONDS)
            .writeTimeout(wait, TimeUnit.MILLISECONDS)
            .build()
        return XipDriveApi(baseUrl.removeSuffix("/"), client)
    }

    /**
     * Reads what the API said when it refused a call: its code and details.
     *
     * @param error what a call threw
     * @return the refusal, or null where the error is not one
     */
    fun refusal(error: Throwable): ApiError? {
        val body = when (error) {
            is ClientException -> (error.response as? ClientError<*>)?.body
            is ServerException -> (error.response as? ServerError<*>)?.body
            else -> null
        } as? String ?: return null
        return readRefusal(body)
    }

    // The one place the API key is kept: inside the function that puts it on a request. No field is
    // declared for it.
    private fun bearing(apiKey: String): (Request.Builder) -> Unit {
        require(apiKey.isNotBlank()) { "xipdrive: no API key" }
        // A key is printable ASCII with no space, whole.
        require(apiKey.all { it in '!'..'~' }) {
            "xipdrive: the API key holds a space, a line break or a non-ASCII character"
        }
        return { request -> request.header("Authorization", "Bearer $apiKey") }
    }

    // Where a client calls: https, or http on this machine, by its name or a loopback address.
    private fun address(baseUrl: String): HttpUrl {
        val url = baseUrl.toHttpUrlOrNull()
        val local = url != null &&
            (url.host == "localhost" || url.host == "::1" || LOOPBACK.matches(url.host))
        require(url != null && (url.isHttps || local)) { "xipdrive: the base URL is not https" }
        return url
    }

    // What each request gets as it leaves: the SDK's name and the version, and the key only where it
    // goes to the API. The answer is given back with the request as it was asked for, and without
    // what OkHttp keeps of the request it sent, so nothing that holds the answer holds the key.
    internal fun signing(origin: HttpUrl, sign: (Request.Builder) -> Unit): Interceptor =
        Interceptor { chain ->
            val asked = chain.request()
            val leaving = asked.newBuilder()
                .header("User-Agent", "xipdrive-kotlin/${ApiVersion.SDK_VERSION}")
                .header("Xip-Version", API_VERSION)
            asked.body?.let { leaving.method(asked.method, sentOnce(it)) }
            val to = asked.url
            if (to.scheme == origin.scheme && to.host == origin.host && to.port == origin.port) {
                sign(leaving)
            }
            chain.proceed(leaving.build())
                .newBuilder()
                .request(asked)
                .networkResponse(null)
                .cacheResponse(null)
                .priorResponse(null)
                .build()
        }

    // OkHttp sends a request again by itself when a connection fails, unless its body can be sent
    // once alone. A call that was sent is left for the caller to send again.
    private fun sentOnce(body: RequestBody): RequestBody =
        object : RequestBody() {
            override fun contentType() = body.contentType()

            override fun contentLength() = body.contentLength()

            override fun writeTo(sink: BufferedSink) = body.writeTo(sink)

            override fun isOneShot() = true
        }
}

/**
 * The answer could not be read: a body that isn't the API's, or a status its document doesn't give.
 * It holds the status, and nothing else of the answer.
 */
class UnreadableAnswer(val statusCode: Int) : SerializationException("The answer could not be read.")

// The API's refusal in a body, read by its schema; none where the body is anything else. An error
// keeps a body only where this reads it.
@PublishedApi
internal fun readRefusal(body: String): ApiError? =
    try {
        Serializer.kotlinxSerializationJson.decodeFromString(ApiError.serializer(), body)
    } catch (unread: Exception) {
        null
    }
