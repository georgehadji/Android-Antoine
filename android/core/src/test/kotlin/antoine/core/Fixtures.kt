package antoine.core

import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/** The shared test cases (`fixtures/`), the same files the desktop's `npm test` reads. */
object Fixtures {
    private val dir = File(System.getProperty("fixtures.dir") ?: error("fixtures.dir is not set"))

    fun text(name: String): String = File(dir, name).readText()

    fun bytes(name: String): ByteArray = File(dir, name).readBytes()

    fun json(name: String): JsonObject = Json.parseToJsonElement(text(name)) as JsonObject

    /** The cases under `key` of a fixture file. */
    fun cases(file: String, key: String): List<JsonObject> = (json(file)[key] as JsonArray).map { it as JsonObject }
}

fun JsonObject.str(key: String): String = (getValue(key) as JsonPrimitive).content

fun JsonObject.strOrNull(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { this[key] !is JsonNull }

fun JsonObject.num(key: String): Double? = (this[key] as? JsonPrimitive)?.doubleOrNull

fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

fun JsonElement?.isNullOrAbsent(): Boolean = this == null || this is JsonNull
