package com.xiphub.xipdrive.sdk.kotlin

import java.io.File
import java.net.URI
import java.net.URLDecoder
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Reads what the SDK sends and is answered against the API's document, openapi.json, as the
 * repository holds it: the operation a request is, and each thing in it the document refuses, from
 * its path, its key and its version to each parameter and its body; and what in an answer or an
 * event's body the document's schema refuses. It reads the schema keywords the document uses, and
 * refuses a schema with one it doesn't read, so that a document that comes to say more than this
 * reads fails the specs rather than passing unread.
 */
class Contract private constructor(private val raw: JsonObject) {

    /** One operation of the document. */
    class Operation(
        val id: String,
        val method: String,
        val path: String,
        /** The first status of 2xx or 3xx it answers. */
        val success: Int,
        /** The body the document gives as that answer's example, empty where it carries none. */
        val example: String,
        /** The media type the document gives that answer, JSON where it gives none. */
        val type: String,
        /** The example the document gives of the body it takes, empty where it takes none. */
        val requestExample: String,
        /** Whether a team's API key is what it takes. */
        val takesKey: Boolean,
        val parameters: Map<String, JsonObject>,
        val names: List<String>,
        val body: JsonElement?,
        val responses: JsonObject,
        val pattern: Regex,
    )

    /** What a request reads as: its operation's id, and what the document refuses in it. */
    class Reading(val id: String, val refused: List<String>)

    /** The document's info.version, the version of the API it is. */
    val version: String = text(member(member(raw, "info"), "version"))

    private val server: URI = URI(text(member((raw.getValue("servers") as JsonArray)[0], "url")))

    /** The document's operations, by their paths in order and the method within each. */
    val operations: List<Operation> =
        members(member(raw, "paths")).flatMap { (route, item) ->
            METHODS.filter { it in (item as JsonObject) }
                .map { operation(route, it, item as JsonObject, item.getValue(it) as JsonObject) }
        }

    /** The schema of the body each event posts, by the event's name. */
    val webhooks: Map<String, JsonElement> =
        members(member(raw, "webhooks")).associate { (name, item) ->
            name to bodySchema(member(item, "post") as JsonObject)
        }

    /** The example of each of those bodies, by the event's name. */
    val webhookExamples: Map<String, String> =
        members(member(raw, "webhooks")).associate { (name, item) ->
            name to example(member(member(item, "post"), "requestBody"))
        }

    /**
     * The operations the SDK offers: each one a team's API key can call, by the document's security,
     * but those of the pinning standard at /pins, which its own clients speak.
     */
    fun offered(): List<Operation> =
        operations.filter { it.takesKey && it.path != "/pins" && !it.path.startsWith("/pins/") }

    private fun operation(route: String, method: String, item: JsonObject, entry: JsonObject): Operation {
        val security = (entry["security"] ?: raw["security"]) as JsonArray
        val parameters = linkedMapOf<String, JsonObject>()
        for (owner in listOf(item, entry)) {
            for (value in (owner["parameters"] as JsonArray?).orEmpty()) {
                val parameter = resolve(value) as JsonObject
                parameters[text(parameter.getValue("in")) + ":" + text(parameter.getValue("name"))] =
                    parameter
            }
        }
        val responses = entry.getValue("responses") as JsonObject
        val success = responses.keys.filter { SUCCESS.matches(it) }.minOf { it.toInt() }
        val names = PATH_PARAMETER.findAll(route).map { it.groupValues[1] }.toList()
        val pattern = PATH_PARAMETER.split(server.path + route).joinToString("([^/]+)") { Regex.escape(it) }
        return Operation(
            id = text(entry.getValue("operationId")),
            method = method.uppercase(),
            path = route,
            success = success,
            example = example(responses.getValue(success.toString())),
            type = content(responses.getValue(success.toString())).firstOrNull()?.first ?: "application/json",
            requestExample = entry["requestBody"]?.let { example(it) }.orEmpty(),
            takesKey = security.size == 1 && "apiKey" in (security[0] as JsonObject),
            parameters = parameters,
            names = names,
            body = entry["requestBody"]?.let { bodySchema(entry) },
            responses = responses,
            pattern = Regex(pattern),
        )
    }

    // The example an answer or a body gives: a text as it is, any other value as the JSON it writes.
    private fun example(holder: JsonElement): String {
        for ((_, media) in content(holder)) {
            val example = (media as JsonObject)["example"] ?: continue
            return if (example is JsonPrimitive && example.isString) example.content else example.toString()
        }
        return ""
    }

    // The media types an answer or a body carries, each with what the document says of it.
    private fun content(holder: JsonElement): List<Pair<String, JsonElement>> =
        members((resolve(holder) as JsonObject)["content"] ?: JsonNull)

    private fun bodySchema(entry: JsonObject): JsonElement {
        val content = member(resolve(member(entry, "requestBody")), "content")
        val media = checkNotNull((content as JsonObject)["application/json"]) {
            "a body in openapi.json is not JSON"
        }
        return member(media, "schema")
    }

    // The object a $ref names, if the value holds one, or the value.
    private fun resolve(value: JsonElement): JsonElement {
        var found = value
        while (found is JsonObject && "\$ref" in found) {
            found = pointer(text(found.getValue("\$ref")))
        }
        return found
    }

    private fun pointer(ref: String): JsonElement {
        var found: JsonElement? = raw.takeIf { ref.startsWith("#/") }
        for (name in ref.removePrefix("#/").split("/")) {
            found = (found as? JsonObject)?.get(name)
        }
        return checkNotNull(found as? JsonObject) { "$ref names nothing in the document" }
    }

    private fun decoded(text: String): String = URLDecoder.decode(text, Charsets.UTF_8)

    /**
     * Reads a request against the document, version the version its Xip-Version must name. No refusal
     * where it fits.
     */
    fun readRequest(asked: StandIn.Asked, version: String): Reading {
        val refused = mutableListOf<String>()
        val values = mutableMapOf<String, String>()
        val operation = operations.firstOrNull { operation ->
            val match = operation.pattern.matchEntire(asked.path)
            if (operation.method != asked.method || match == null) return@firstOrNull false
            operation.names.forEachIndexed { index, name -> values[name] = decoded(match.groupValues[index + 1]) }
            true
        }
        if (operation == null) {
            refused.add("${asked.method} ${asked.path} is no operation of the document")
            return Reading("", refused)
        }
        val keys = asked.headers["Authorization"].orEmpty()
        if (keys.size != 1 || !BEARER.matches(keys[0])) refused.add("Authorization is not one bearer key")
        if (asked.headers["Xip-Version"].orEmpty() != listOf(version)) refused.add("Xip-Version is not $version")

        val query = sortedMapOf<String, MutableList<String>>()
        asked.query?.split("&")?.forEach { pair ->
            val sides = pair.split("=", limit = 2)
            query.getOrPut(decoded(sides[0])) { mutableListOf() }.add(decoded(sides.getOrElse(1) { "" }))
        }
        val takesQuery = mutableSetOf<String>()
        for (parameter in operation.parameters.values) {
            val name = text(parameter.getValue("name"))
            val place = text(parameter.getValue("in"))
            val given: List<String> = when (place) {
                "query" -> query[name].orEmpty().also { takesQuery.add(name) }
                "header" -> asked.headers[name].orEmpty()
                else -> listOfNotNull(values[name])
            }
            val at = "$place $name"
            if (given.isEmpty()) {
                if (parameter["required"] == JsonPrimitive(true)) refused.add("$at is missing")
            } else if (given.size > 1) {
                refused.add("$at is sent ${given.size} times")
            } else {
                refused.addAll(checkText(parameter.getValue("schema"), given[0], at))
            }
        }
        for (name in query.keys) {
            if (name !in takesQuery) refused.add("query $name is no parameter of ${operation.id}")
        }

        if (operation.body != null) {
            if (asked.headers.getFirst("Content-Type")?.startsWith("application/json") != true) {
                refused.add("the body is not sent as JSON")
            }
            val value = parsed(asked.body)
            if (value == null) {
                refused.add("the body is no JSON")
            } else {
                refused.addAll(check(operation.body, value, "body"))
            }
        } else if (asked.body.isNotEmpty()) {
            refused.add("a body the operation takes none of")
        }
        return Reading(operation.id, refused)
    }

    /**
     * Reads an answer against the document: what in it the operation's answer for its status refuses.
     * An empty body is an answer that carries none.
     */
    fun readAnswer(operation: Operation, status: Int, body: String): List<String> {
        val answer = operation.responses[status.toString()] ?: return listOf("${operation.id} gives no $status")
        val content = (resolve(answer) as JsonObject)["content"] as JsonObject?
            ?: return if (body.isEmpty()) emptyList() else listOf("${operation.id} carries no body")
        val lines = content["application/x-ndjson"]
        if (lines != null) {
            val schema = member(lines, "schema")
            return body.split("\n").dropLastWhile { it.isEmpty() }.flatMapIndexed { index, line ->
                val value = parsed(line)
                if (value == null) {
                    listOf("line ${index + 1} is no JSON")
                } else {
                    check(schema, value, "line ${index + 1}")
                }
            }
        }
        val value = parsed(body) ?: return listOf("${operation.id}'s answer is no JSON")
        return check(member(content.getValue("application/json"), "schema"), value, "answer")
    }

    /** The value a text writes as JSON, or null where it writes none. */
    fun parsed(text: String): JsonElement? {
        val value = try {
            Json.parseToJsonElement(text)
        } catch (unread: SerializationException) {
            return null
        }
        return value.takeIf { isJson(it) }
    }

    // The reader of JSON takes a bare word as a value, which JSON doesn't.
    private fun isJson(value: JsonElement): Boolean = when (value) {
        is JsonNull -> true
        is JsonObject -> value.values.all { isJson(it) }
        is JsonArray -> value.all { isJson(it) }
        is JsonPrimitive ->
            value.isString || value.content == "true" || value.content == "false" ||
                value.content.toBigDecimalOrNull() != null
    }

    /** What the operation's Xip-Version parameter refuses in version. */
    fun versionRefused(operation: Operation, version: String): List<String> {
        val parameter = operation.parameters["header:Xip-Version"]
            ?: return listOf("${operation.id} takes no Xip-Version")
        return checkText(parameter.getValue("schema"), version, "header Xip-Version")
    }

    // A parameter's text, read as its schema's type, against the schema.
    private fun checkText(schema: JsonElement, text: String, at: String): List<String> {
        if ((resolve(schema) as JsonObject)["type"] == JsonPrimitive("integer")) {
            val number = text.toLongOrNull() ?: return listOf("$at is $text, no integer")
            return check(schema, JsonPrimitive(number), at)
        }
        return check(schema, JsonPrimitive(text), at)
    }

    /** What the schema refuses in value, each at its place from at; none where it fits. */
    fun check(schema: JsonElement, value: JsonElement, at: String): List<String> {
        val refused = mutableListOf<String>()
        val rules = schema as JsonObject
        val number = (value as? JsonPrimitive)?.takeUnless { it.isString }?.content?.toBigDecimalOrNull()
        val word = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
        for ((keyword, rule) in members(rules)) {
            when (keyword) {
                "\$ref" -> refused.addAll(check(pointer(text(rule)), value, at))
                "type" -> {
                    val names = if (rule is JsonArray) rule.map { text(it) } else listOf(text(rule))
                    if (names.none { isType(it, value) }) refused.add("$at is not of the type $rule")
                }
                "enum" -> if (value !in (rule as JsonArray)) refused.add("$at is $value, none of $rule")
                "const" -> if (rule != value) refused.add("$at is $value, not $rule")
                "minLength", "maxLength" -> if (word != null) {
                    val length = word.codePointCount(0, word.length)
                    val bound = text(rule).toInt()
                    if (if (keyword == "minLength") length < bound else length > bound) {
                        refused.add("$at is past its $keyword of $rule")
                    }
                }
                "pattern" -> if (word != null && !Regex(text(rule)).containsMatchIn(word)) {
                    refused.add("$at is not of the pattern $rule")
                }
                "minimum", "maximum", "exclusiveMinimum" -> if (number != null) {
                    val order = number.compareTo(text(rule).toBigDecimal())
                    val past = when (keyword) {
                        "minimum" -> order < 0
                        "maximum" -> order > 0
                        else -> order <= 0
                    }
                    if (past) refused.add("$at is past its $keyword of $rule")
                }
                "minItems", "maxItems" -> if (value is JsonArray) {
                    val bound = text(rule).toInt()
                    if (if (keyword == "minItems") value.size < bound else value.size > bound) {
                        refused.add("$at is past its $keyword of $rule")
                    }
                }
                "items" -> if (value is JsonArray) {
                    value.forEachIndexed { index, item -> refused.addAll(check(rule, item, "$at[$index]")) }
                }
                "properties" -> if (value is JsonObject) {
                    for ((name, member) in members(rule)) {
                        value[name]?.let { refused.addAll(check(member, it, "$at.$name")) }
                    }
                }
                "required" -> if (value is JsonObject) {
                    for (name in (rule as JsonArray).map { text(it) }) {
                        if (name !in value) refused.add("$at.$name is missing")
                    }
                }
                "additionalProperties" -> if (value is JsonObject) {
                    val named = rules["properties"] as JsonObject?
                    for ((name, member) in members(value)) {
                        if (named != null && name in named) continue
                        if (rule is JsonObject) {
                            refused.addAll(check(rule, member, "$at.$name"))
                        } else if (rule == JsonPrimitive(false)) {
                            refused.add("$at.$name is no member it takes")
                        }
                    }
                }
                "propertyNames" -> if (value is JsonObject) {
                    for (name in value.keys.sorted()) {
                        refused.addAll(check(rule, JsonPrimitive(name), "$at name $name"))
                    }
                }
                "anyOf", "oneOf" -> {
                    val fits = (rule as JsonArray).count { check(it, value, at).isEmpty() }
                    if (if (keyword == "anyOf") fits == 0 else fits != 1) {
                        refused.add("$at fits $fits of its $keyword")
                    }
                }
                !in ANNOTATIONS -> refused.add("$at: the contract reads no $keyword, which its schema gives")
            }
        }
        return refused
    }

    private fun isType(name: String, value: JsonElement): Boolean {
        val bare = (value as? JsonPrimitive)?.takeUnless { it.isString || it is JsonNull }?.content
        return when (name) {
            "null" -> value is JsonNull
            "boolean" -> bare == "true" || bare == "false"
            "string" -> value is JsonPrimitive && value.isString
            "number" -> bare?.toBigDecimalOrNull() != null
            "integer" -> bare?.toBigDecimalOrNull()?.let { it.stripTrailingZeros().scale() <= 0 } == true
            "array" -> value is JsonArray
            "object" -> value is JsonObject
            else -> false
        }
    }

    companion object {
        private val BEARER = Regex("""Bearer \S+""")
        private val PATH_PARAMETER = Regex("""\{([^}]+)}""")
        private val SUCCESS = Regex("""[23][0-9]{2}""")
        private val ANNOTATIONS = setOf("description", "title", "default", "examples", "format")
        private val METHODS = listOf("get", "put", "post", "delete", "options", "head", "patch", "trace")

        fun load(): Contract =
            Contract(Json.parseToJsonElement(File("openapi.json").readText()) as JsonObject)

        private fun text(value: JsonElement): String = (value as JsonPrimitive).content

        private fun member(value: JsonElement, name: String): JsonElement =
            (value as JsonObject).getValue(name)

        // An object's members in the order of their names, none where it is no object.
        private fun members(value: JsonElement): List<Pair<String, JsonElement>> =
            (value as? JsonObject)?.entries?.sortedBy { it.key }?.map { it.key to it.value }.orEmpty()
    }
}
