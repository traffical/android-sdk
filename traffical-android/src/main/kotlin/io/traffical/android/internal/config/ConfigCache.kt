package io.traffical.android.internal.config

import io.traffical.android.internal.StoredFile
import io.traffical.core.internal.hash.AssignmentHash
import io.traffical.core.internal.json.JsonReader
import io.traffical.core.internal.json.JsonSyntaxException
import io.traffical.core.internal.json.JsonWriter
import java.io.ByteArrayOutputStream

/** A config exactly as the server sent it. */
internal class StoredConfig(
    val body: String,
    val etag: String?,
) {
    /** Tells configs apart without keeping all of them in memory. */
    val hash: Long by lazy { AssignmentHash.hash64(body) }
}

/**
 * The last good config on disk.
 *
 * The file has a line of JSON with the metadata, followed by the untouched response body. Keeping
 * both in one file means that an ETag can never belong to another body. The hash finds damage that
 * leaves the body valid, which would stay forever otherwise: the server answers its ETag with "not
 * modified".
 */
internal class ConfigCache(
    private val file: StoredFile,
) {
    /** Returns `null` if there is none. Removes one that is damaged or from another version of the format. */
    fun read(): StoredConfig? {
        val content = file.read() ?: return null
        val config =
            try {
                parse(content)
            } catch (_: JsonSyntaxException) {
                null
            }
        if (config == null) delete()
        return config
    }

    private fun parse(content: ByteArray): StoredConfig? {
        val headerEnd = content.indexOf('\n'.code.toByte())
        if (headerEnd < 0) return null
        val header = JsonReader.parse(content.decodeToString(0, headerEnd)) as? Map<*, *> ?: return null
        val config = StoredConfig(content.decodeToString(headerEnd + 1), header["etag"] as? String)
        return config.takeIf { header["format"] == FORMAT && header["hash"] == it.hash.toString() }
    }

    fun write(config: StoredConfig) {
        val body = config.body.toByteArray()
        val header = JsonWriter.write(mapOf("format" to FORMAT, "hash" to config.hash.toString(), "etag" to config.etag))
        val content = ByteArrayOutputStream(header.length + 1 + body.size)
        content.write(header.toByteArray())
        content.write('\n'.code)
        content.write(body)
        file.write(content.toByteArray())
    }

    fun delete() = file.delete()

    private companion object {
        const val FORMAT = 1.0
    }
}
