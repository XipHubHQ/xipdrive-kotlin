package com.xiphub.xipdrive.sdk.kotlin

import com.sun.net.httpserver.Headers
import com.xiphub.xipdrive.sdk.kotlin.api.XipDriveApi
import com.xiphub.xipdrive.sdk.kotlin.infrastructure.Serializer
import com.xiphub.xipdrive.sdk.kotlin.model.CompleteFileUpload
import com.xiphub.xipdrive.sdk.kotlin.model.CompleteUpload
import com.xiphub.xipdrive.sdk.kotlin.model.CreateUpload
import com.xiphub.xipdrive.sdk.kotlin.model.Event
import com.xiphub.xipdrive.sdk.kotlin.model.ImportAutofill
import com.xiphub.xipdrive.sdk.kotlin.model.ImportZip
import com.xiphub.xipdrive.sdk.kotlin.model.RedeliverEvent
import com.xiphub.xipdrive.sdk.kotlin.model.SetKeywords
import com.xiphub.xipdrive.sdk.kotlin.model.SetType
import com.xiphub.xipdrive.sdk.kotlin.model.SignUploadParts
import com.xiphub.xipdrive.sdk.kotlin.model.SpaceChangedEvent
import com.xiphub.xipdrive.sdk.kotlin.model.WebhookTestEvent
import java.lang.reflect.Modifier
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// One call of an operation, given the document's example of its body.
private typealias Call = suspend (XipDriveApi, String) -> Any?

/**
 * Each of the SDK's calls sends the request the API's document asks for: its method and path, the
 * key as a bearer token, the version, and every parameter and body as the document's schemas take
 * them. The calls are typed by the SDK, so they compile only as the generated code allows, and each
 * request they send is read against the document itself. The stand-in answers each with the
 * document's own example, which the SDK reads.
 */
class ContractTest {

    private val json = Serializer.kotlinxSerializationJson

    private inline fun <reified T> body(example: String): T = json.decodeFromString<T>(example)

    // One request of each operation, with arguments the document takes and, where it takes a body,
    // the document's example of it.
    private val calls: Map<String, Call> =
        mapOf(
            call("getSpace") { client, _ -> client.getSpace(ID) },
            call("listSpaceItems") { client, _ -> client.listSpaceItems(ID, 20, "cursor", null) },
            call("listFolderItems") { client, _ -> client.listFolderItems(ID, 20, null, "cursor") },
            call("getItem") { client, _ -> client.getItem(ID) },
            call("getFileContent") { client, _ ->
                client.getFileContent(ID, XipDriveApi.AcknowledgeUnscannableGetFileContent.TRUE)
            },
            call("listAuditEvents") { client, _ -> client.listAuditEvents(41, 500) },
            call("getAuditPublicKey") { client, _ -> client.getAuditPublicKey() },
            call("listEvents") { client, _ ->
                client.listEvents(20, null, null, XipDriveApi.TypeListEvents.SPACE_PERIOD_CHANGED, AT, AT)
            },
            call("getEvent") { client, _ -> client.getEvent(ID) },
            call("redeliverEvent") { client, example ->
                client.redeliverEvent(ID, "redeliver-1", body<RedeliverEvent>(example))
            },
            call("getFileKeywords") { client, _ -> client.getFileKeywords(ID) },
            call("listKeywords") { client, _ -> client.listKeywords(20, null, null) },
            call("listDocTypes") { client, _ -> client.listDocTypes(20, null, null) },
            call("setFileKeywords") { client, example ->
                client.setFileKeywords(ID, "set-1", body<SetKeywords>(example))
            },
            call("setFileType") { client, example -> client.setFileType(ID, "type-1", body<SetType>(example)) },
            call("createUpload") { client, example -> client.createUpload("create-1", body<CreateUpload>(example)) },
            call("signUploadParts") { client, example ->
                client.signUploadParts(ID, "sign-1", body<SignUploadParts>(example))
            },
            call("completeUpload") { client, example ->
                client.completeUpload(ID, "complete-1", body<CompleteUpload>(example))
            },
            call("getPublication") { client, _ -> client.getPublication(ID) },
            call("createFileUpload") { client, example ->
                client.createFileUpload("open-1", body<CreateUpload>(example))
            },
            call("signFileUploadParts") { client, example ->
                client.signFileUploadParts(ID, "sign-2", body<SignUploadParts>(example))
            },
            call("completeFileUpload") { client, example ->
                client.completeFileUpload(ID, "complete-2", body<CompleteFileUpload>(example))
            },
            call("listAutofillSets") { client, _ -> client.listAutofillSets(20, null, null) },
            call("importAutofillSet") { client, example ->
                client.importAutofillSet(ID, "import-1", body<ImportAutofill>(example))
            },
            call("getAutofillImport") { client, _ -> client.getAutofillImport(ID, ID) },
            call("importZip") { client, example -> client.importZip("import-2", body<ImportZip>(example)) },
            call("getImport") { client, _ -> client.getImport(ID) },
        )

    private fun call(name: String, made: Call): Pair<String, Call> = name to made

    @Test
    fun theSdkHasACallForEveryOperationItOffersAndNoOther() {
        val offered = Contract.load().offered().map { it.id }.sorted()

        assertEquals(offered, calls.keys.sorted())
        val generated = XipDriveApi::class.java.declaredMethods
            .filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && it.name.endsWith("RequestConfig") }
            .map { it.name.removeSuffix("RequestConfig") }
            .sorted()
        assertEquals(offered, generated)
    }

    @Test
    fun theVersionTheSdkNamesIsTheDocumentsAndOneXipVersionTakes() {
        val document = Contract.load()

        assertEquals(document.version, XipDrive.API_VERSION)
        for (operation in document.offered()) {
            assertEquals(
                emptyList<String>(), document.versionRefused(operation, XipDrive.API_VERSION), operation.id,
            )
        }
    }

    @Test
    fun eachCallSendsItsRequestAsTheDocumentAsksAndReadsItsExample() {
        val document = Contract.load()
        for (operation in document.offered()) {
            val location = LOCATION.takeIf { operation.success == 302 }
            StandIn {
                StandIn.Answer(operation.success, operation.example, location, operation.type)
            }.use { standIn ->
                runBlocking {
                    calls.getValue(operation.id)(XipDrive(KEY, standIn.origin), operation.requestExample)
                }

                assertEquals(1, standIn.requests.size, operation.id)
                val asked = standIn.requests[0]
                assertEquals(listOf("Bearer $KEY"), asked.headers["Authorization"], operation.id)
                val read = document.readRequest(asked, XipDrive.API_VERSION)
                assertEquals(operation.id, read.id, asked.path)
                assertEquals(emptyList<String>(), read.refused, operation.id)
                assertEquals(
                    emptyList<String>(),
                    document.readAnswer(operation, operation.success, operation.example),
                    operation.id,
                )
            }
        }
    }

    @Test
    fun eachBodyTheWebhooksPostIsTypedByTheSdk() {
        val document = Contract.load()
        val typed: Map<String, (String) -> String> = mapOf(
            "space.changed" to { example: String -> json.encodeToString(body<SpaceChangedEvent>(example)) },
            "webhook.test" to { example: String -> json.encodeToString(body<WebhookTestEvent>(example)) },
        )
        assertEquals(typed.keys.sorted(), document.webhooks.keys.sorted())

        for ((name, written) in typed) {
            val example = document.webhookExamples.getValue(name)
            val sent = document.parsed(written(example))!!

            assertEquals(
                emptyList<String>(),
                document.check(
                    document.webhooks.getValue(name), asInstants(sent, document.parsed(example)!!), name,
                ),
                name,
            )
            assertEquals(name, body<Event>(example).type)
        }
    }

    // Java writes a time with no more decimals than it needs, so each time written is held to the
    // example's at its place as an instant, and the example's own string takes its place.
    private fun asInstants(written: JsonElement, example: JsonElement?): JsonElement = when {
        written is JsonObject -> JsonObject(
            written.mapValues { (name, member) -> asInstants(member, (example as? JsonObject)?.get(name)) },
        )
        written is JsonArray -> JsonArray(
            written.mapIndexed { index, item -> asInstants(item, (example as? JsonArray)?.getOrNull(index)) },
        )
        written is JsonPrimitive && written.isString -> {
            val at = try {
                OffsetDateTime.parse(written.content)
            } catch (notATime: DateTimeParseException) {
                null
            }
            if (at == null) {
                written
            } else {
                val given = (example as JsonPrimitive).content
                assertEquals(at.toInstant(), OffsetDateTime.parse(given).toInstant())
                JsonPrimitive(given)
            }
        }
        else -> written
    }

    // The reader is held to failing too: each thing the document refuses in a request or an answer
    // is refused, by name, so that a spec reading the SDK's requests as fitting can fail.

    @Test
    fun theReaderRefusesWhatARequestGetsWrong() {
        val headers = Headers().apply { add("Xip-Version", "2025-01-01") }

        val read = Contract.load().readRequest(
            StandIn.Asked("GET", "/folders/$ID/items", "limit=101&sort=name", headers, ""),
            XipDrive.API_VERSION,
        )

        assertEquals("listFolderItems", read.id)
        assertEquals(
            listOf(
                "Authorization is not one bearer key",
                "Xip-Version is not ${XipDrive.API_VERSION}",
                "query limit is past its maximum of 100",
                "header Xip-Version is \"2025-01-01\", none of [\"2026-09-26\"]",
                "query sort is no parameter of listFolderItems",
            ),
            read.refused,
        )
    }

    @Test
    fun theReaderRefusesWhatAnAnswerGetsWrong() {
        val document = Contract.load()
        val getSpace = document.offered().first { it.id == "getSpace" }

        val refused = document.readAnswer(getSpace, 200, "{\"id\":\"$ID\",\"x\":1}")

        assertTrue("answer.title is missing" in refused, refused.joinToString("; "))
        assertTrue("answer.x is no member it takes" in refused, refused.joinToString("; "))
    }

    @Test
    fun theReaderRefusesASchemaKeywordItDoesNotRead() {
        val document = Contract.load()

        assertEquals(
            listOf("value: the contract reads no multipleOf, which its schema gives"),
            document.check(document.parsed("{\"multipleOf\":2}")!!, JsonPrimitive(4), "value"),
        )
    }

    private companion object {
        const val ID = "01JCB5K2M3N4P5Q6R7S8T9V0W1"
        const val AT = "2026-11-02T14:05:09.100Z"
        const val KEY = "xd_key_live_example"
        const val LOCATION = "https://storage.example.com/content?signature=example"
    }
}
