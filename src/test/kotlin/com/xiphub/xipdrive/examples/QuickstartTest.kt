package com.xiphub.xipdrive.examples

import com.xiphub.xipdrive.sdk.kotlin.StandIn
import com.xiphub.xipdrive.sdk.kotlin.XipDrive
import com.xiphub.xipdrive.sdk.kotlin.infrastructure.ClientException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/** The quickstart says every item of every page, only reads, and stops at the API's refusal. */
class QuickstartTest {

    private fun page(type: String, name: String, nextCursor: String?): String {
        val next = nextCursor?.let { "\"$it\"" }
        return "{\"data\":[{\"id\":\"$ID\",\"type\":\"$type\",\"space_id\":\"$ID\",\"name\":\"$name\"," +
            "\"created_at\":\"2026-11-02T14:05:09.123Z\"}]," +
            "\"has_more\":${nextCursor != null},\"next_cursor\":$next,\"previous_cursor\":null}"
    }

    @Test
    fun saysEveryItemOfEveryPageAndOnlyReads() {
        StandIn { asked ->
            val second = asked.query.orEmpty().contains("starting_after=next")
            val body = if (second) page("file", "Notes.txt", null) else page("folder", "Board", "next")
            StandIn.Answer(200, body)
        }.use { standIn ->
            val lines = mutableListOf<String>()

            val said = runBlocking {
                quickstart(XipDrive(KEY, standIn.origin), FOLDER) { lines.add(it) }
            }

            assertEquals(2, said)
            assertEquals(listOf("folder\t$ID\tBoard", "file\t$ID\tNotes.txt"), lines)
            assertEquals(
                listOf("limit=20", "limit=20&starting_after=next"),
                standIn.requests.map { it.query },
            )
            for (asked in standIn.requests) {
                assertEquals("GET", asked.method)
                assertEquals("/folders/$FOLDER/items", asked.path)
            }
        }
    }

    @Test
    fun theApisRefusalStopsIt() {
        val refusal = "{\"error\":{\"code\":\"forbidden\",\"details\":[],\"request_id\":\"$ID\"," +
            "\"doc_url\":\"https://developer.xipdrive.com/docs/api/\"}}"
        StandIn.answering(403, refusal).use { standIn ->
            val lines = mutableListOf<String>()

            val thrown = assertThrows<ClientException> {
                runBlocking { quickstart(XipDrive(KEY, standIn.origin), FOLDER) { lines.add(it) } }
            }

            assertEquals("forbidden", XipDrive.refusal(thrown)!!.error.code)
            assertEquals(emptyList<String>(), lines)
        }
    }

    private companion object {
        const val KEY = "xd_key_live_example"
        const val FOLDER = "01JCB6R4M5N6P7Q8R9S0T1V2W3"
        const val ID = "01JCB6S8E9F0G1H2J3K4M5N6P7"
    }
}
