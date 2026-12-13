package com.xiphub.xipdrive.examples

import com.xiphub.xipdrive.sdk.kotlin.XipDrive
import com.xiphub.xipdrive.sdk.kotlin.api.XipDriveApi
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient

/**
 * Lists a team folder's folders and files with a key that reaches the folder, from a clone of this
 * repository:
 *
 * ```
 * XIPDRIVE_API_KEY=xd_key_live_… XIPDRIVE_FOLDER_ID=… mvn -q test-compile exec:java
 * ```
 *
 * It only reads.
 */
fun main() {
    val http = OkHttpClient()
    try {
        val client = XipDrive(System.getenv("XIPDRIVE_API_KEY").orEmpty(), httpClient = http)
        val folderId = System.getenv("XIPDRIVE_FOLDER_ID").orEmpty()
        runBlocking { quickstart(client, folderId, ::println) }
    } catch (e: Exception) {
        // The refusal's code where the API refused, and any other error as it is.
        System.err.println(XipDrive.refusal(e)?.let { "refused: ${it.error.code}" } ?: e.message)
        exitProcess(1)
    }
    // OkHttp's threads would otherwise keep the program waiting once it is done.
    http.dispatcher.executorService.shutdown()
}

// Says each item of the folder, oldest first, a page at a time, and answers how many it said.
internal suspend fun quickstart(client: XipDriveApi, folderId: String, say: (String) -> Unit): Int {
    var said = 0
    var cursor: String? = null
    do {
        val page = client.listFolderItems(folderId, startingAfter = cursor)
        for (item in page.`data`) {
            say("${item.type}\t${item.id}\t${item.name}")
            said++
        }
        cursor = page.nextCursor
    } while (page.hasMore && cursor != null)
    return said
}
