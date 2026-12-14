package com.xiphub.xipdrive.sdk.kotlin

import com.xiphub.xipdrive.sdk.kotlin.api.XipDriveApi
import com.xiphub.xipdrive.sdk.kotlin.infrastructure.ClientError
import com.xiphub.xipdrive.sdk.kotlin.infrastructure.ClientException
import com.xiphub.xipdrive.sdk.kotlin.infrastructure.ServerError
import com.xiphub.xipdrive.sdk.kotlin.infrastructure.ServerException
import com.xiphub.xipdrive.sdk.kotlin.model.CompleteFileUpload
import com.xiphub.xipdrive.sdk.kotlin.model.CompleteFileUploadPartsInner
import com.xiphub.xipdrive.sdk.kotlin.model.CreateUpload
import com.xiphub.xipdrive.sdk.kotlin.model.SetKeywords
import com.xiphub.xipdrive.sdk.kotlin.model.SetKeywordsSetInner
import com.xiphub.xipdrive.sdk.kotlin.model.SetType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * What is sent and what is read: an answer that has gained a member or a value is still read, a
 * member set to null is sent apart from one left out, a part's upload address isn't printed, and an
 * answer that can't be read is quoted by no error.
 */
class AnswersTest {

    // Runs a call against a stand-in that answers it so, and gives back what the call answered with.
    private fun <T> answered(
        status: Int,
        body: String,
        type: String = "application/json",
        call: suspend (XipDriveApi) -> T,
    ): T = StandIn { StandIn.Answer(status, body, type = type) }.use { standIn ->
        runBlocking { call(XipDrive(KEY, standIn.origin)) }
    }

    // What each call of those made sent as its body.
    private fun sent(status: Int, answer: String, calls: suspend (XipDriveApi) -> Unit): List<JsonObject> =
        StandIn.answering(status, answer).use { standIn ->
            runBlocking { calls(XipDrive(KEY, standIn.origin)) }
            standIn.requests.map { Json.parseToJsonElement(it.body).jsonObject }
        }

    private fun item(type: String, more: String = "") =
        "{\"id\":\"$ID\",\"type\":\"$type\",\"space_id\":\"$ID\",\"parent_id\":null," +
            "\"name\":\"notes.txt\",\"created_at\":\"$AT\"$more}"

    private fun upload(docTypeId: kotlinx.serialization.json.JsonElement? = null) = CompleteFileUpload(
        name = "notes.txt",
        parts = listOf(CompleteFileUploadPartsInner(partNumber = 1, etag = "example")),
        docTypeId = docTypeId,
    )

    @Test
    fun anAnswerThatGainsAMemberAndAValueIsRead() {
        val item = answered(200, item("shortcut", ",\"scan\":\"quarantined\",\"starred\":true")) {
            it.getItem(ID)
        }

        assertEquals("shortcut", item.type)
        assertEquals("quarantined", item.scan)
        assertNull(item.parentId)
    }

    @Test
    fun aSizePast32BitsIsReadAndSent() {
        val item = answered(200, item("file", ",\"size_bytes\":5368709120")) { it.getItem(ID) }

        assertEquals(5368709120L, item.sizeBytes)
        val opened = sent(201, UPLOAD) { it.createFileUpload("open-1", CreateUpload(sizeBytes = 5368709120L)) }
        assertEquals(JsonPrimitive(5368709120L), opened[0]["size_bytes"])
    }

    @Test
    fun anEventOfATypeTheSdkWasMadeBeforeIsReadWithItsData() {
        val body = "{\"id\":\"$ID\",\"type\":\"file.signed\",\"api_version\":\"2026-09-26\"," +
            "\"created_at\":\"$AT\",\"data\":{\"file_id\":\"$ID\"}}"

        val event = answered(200, body) { it.getEvent(ID) }

        assertEquals("file.signed", event.type)
        assertEquals(buildJsonObject { put("file_id", ID) }, event.`data`)
    }

    @Test
    fun theAuditTrailsLinesAreAnsweredAsTheyCame() {
        val lines = "{\"kind\":\"event\",\"seq\":41}\n{\"kind\":\"checkpoint\",\"seq\":41}\n"

        assertEquals(lines, answered(200, lines, NDJSON) { it.listAuditEvents(40, 500) })
        assertEquals("", answered(200, "", NDJSON) { it.listAuditEvents(41, 500) })
    }

    @Test
    fun aKeywordOfEveryKindIsReadAndOfOneTheSdkWasMadeBefore() {
        val body = "{\"data\":[" +
            "{\"id\":\"$ID\",\"name\":\"Amount\",\"kind\":\"money\",\"currency\":\"USD\"}," +
            "{\"id\":\"$ID\",\"name\":\"State\",\"kind\":\"list\"," +
            "\"options\":[{\"id\":\"$ID\",\"name\":\"Open\"}]}," +
            "{\"id\":\"$ID\",\"name\":\"Stars\",\"kind\":\"rating\"}]," +
            "\"has_more\":false,\"next_cursor\":null,\"previous_cursor\":null}"

        val keywords = answered(200, body) { it.listKeywords() }

        assertEquals("USD", keywords.`data`[0].currency)
        assertEquals("Open", keywords.`data`[1].options!![0].name)
        assertEquals("rating", keywords.`data`[2].kind)
    }

    @Test
    fun aFilesKeywordIsItsValueOrItsMask() {
        val body = "{\"values\":[" +
            "{\"keyword_id\":\"$ID\",\"name\":\"Amount\",\"kind\":\"money\"," +
            "\"value\":{\"amount_minor\":1250,\"currency\":\"USD\"}}," +
            "{\"keyword_id\":\"$ID\",\"name\":\"Account\",\"kind\":\"text\",\"masked\":\"0001\"}]}"

        val keywords = answered(200, body) { it.getFileKeywords(ID) }

        assertEquals(
            buildJsonObject {
                put("amount_minor", 1250)
                put("currency", "USD")
            },
            keywords.propertyValues[0].`value`,
        )
        assertEquals("0001", keywords.propertyValues[1].masked)
        assertNull(keywords.propertyValues[1].`value`)
    }

    @Test
    fun aKeywordsValueIsSentAsItIsGiven() {
        val money = buildJsonObject {
            put("amount_minor", 1250)
            put("currency", "USD")
        }

        val body = sent(200, "{\"values\":[]}") {
            it.setFileKeywords(
                ID,
                "set-1",
                SetKeywords(
                    set = listOf(
                        SetKeywordsSetInner(ID, JsonPrimitive("AC0001")),
                        SetKeywordsSetInner(ID, JsonPrimitive(12)),
                        SetKeywordsSetInner(ID, money),
                    ),
                ),
            )
        }

        val values = body[0]["set"]!!.jsonArray.map { it.jsonObject["value"] }
        assertEquals(listOf(JsonPrimitive("AC0001"), JsonPrimitive(12), money), values)
    }

    @Test
    fun aCompletedUploadNamesNoTypeOnlyWhenTold() {
        val bodies = sent(201, item("file")) {
            it.completeFileUpload(ID, "complete-1", upload())
            it.completeFileUpload(ID, "complete-2", upload(JsonNull))
            it.completeFileUpload(ID, "complete-3", upload(JsonPrimitive(ID)))
        }

        assertFalse("doc_type_id" in bodies[0])
        assertEquals(JsonNull, bodies[1]["doc_type_id"])
        assertEquals(JsonPrimitive(ID), bodies[2]["doc_type_id"])
    }

    @Test
    fun aTypeSetToNoneIsSentAsNull() {
        val body = sent(200, "{\"values\":[]}") { it.setFileType(ID, "type-1", SetType(JsonNull)) }

        assertEquals(JsonNull, body[0]["doc_type_id"])
    }

    @Test
    fun aPartsUploadAddressIsNotPrinted() {
        val upload = answered(201, UPLOAD) { it.createFileUpload("open-1", CreateUpload(sizeBytes = 1)) }

        assertTrue("signature=example" in upload.parts[0].url.toString())
        assertFalse("signature=example" in upload.toString())
        assertFalse("signature=example" in upload.parts[0].toString())
    }

    @Test
    fun anAnswerThatCannotBeReadIsQuotedByNoError() {
        val unread = listOf(
            "application/json" to "<html>signature=example</html>",
            "application/json" to "",
            "application/json" to "null",
            "text/html" to "<html>signature=example</html>",
            "application/json" to UPLOAD.replace("part-1?", "part 1?"),
        )
        for ((type, body) in unread) {
            val thrown = assertThrows<UnreadableAnswer>(body) {
                answered(201, body, type) { it.createFileUpload("open-1", CreateUpload(sizeBytes = 1)) }
            }

            assertEquals("The answer could not be read.", thrown.message, body)
            assertEquals(201, thrown.statusCode, body)
            // Neither the error nor any cause behind it quotes what was answered.
            val said = generateSequence<Throwable>(thrown) { it.cause }.joinToString { it.toString() }
            assertFalse("signature" in said, said)
        }
    }

    @Test
    fun anErrorThatIsNoRefusalKeepsItsStatusAndNothingOfTheAnswer() {
        for (status in listOf(401, 502)) {
            val thrown = assertThrows<RuntimeException> {
                answered(status, "<html>signature=example</html>", "text/html") { it.getItem(ID) }
            }
            val (code, body) = when (thrown) {
                is ClientException -> thrown.statusCode to (thrown.response as? ClientError<*>)?.body
                is ServerException -> thrown.statusCode to (thrown.response as? ServerError<*>)?.body
                else -> throw thrown
            }

            assertEquals(status, code)
            assertNull(body)
            val said = generateSequence<Throwable>(thrown) { it.cause }.joinToString { it.toString() }
            assertFalse("signature" in said, said)
        }
    }

    @Test
    fun aRedirectThatIsNoDownloadCannotBeReadAndKeepsItsStatus() {
        val thrown = assertThrows<UnreadableAnswer> {
            answered(307, "") { it.getItem(ID) }
        }

        assertEquals("The answer could not be read.", thrown.message)
        assertEquals(307, thrown.statusCode)
    }

    private companion object {
        const val ID = "01JCB5K2M3N4P5Q6R7S8T9V0W1"
        const val AT = "2026-11-02T14:05:09.123Z"
        const val KEY = "xd_key_live_example"
        const val NDJSON = "application/x-ndjson"
        const val UPLOAD =
            "{\"id\":\"$ID\",\"size_bytes\":1,\"part_size_bytes\":16777216,\"part_count\":1," +
                "\"expires_at\":\"$AT\",\"parts\":[{\"part_number\":1," +
                "\"url\":\"https://uploads.example.com/part-1?signature=example\",\"expires_at\":\"$AT\"}]}"
    }
}
