package io.traffical.android.internal

import io.traffical.android.TrafficalClientOptions
import io.traffical.android.internal.platform.Storage
import io.traffical.core.internal.hash.AssignmentHash
import java.io.File

/**
 * Where a client keeps its data.
 *
 * The anonymous ID belongs to the installation. Everything else belongs to one environment of one
 * project, so that switching between staging and production mixes nothing up. The API key is not
 * part of that, so that it can be replaced.
 */
internal class ClientFiles(
    private val storage: Storage,
    options: TrafficalClientOptions,
) {
    private val processSuffix by lazy { storage.processSuffix() }
    private val directory by lazy {
        val scope = AssignmentHash.hash64("${options.baseUrl}\n${options.projectId}\n${options.env}")
        File(storage.privateDirectory(), java.lang.Long.toHexString(scope))
    }

    val stableId = StoredFile(::processSuffix) { File(storage.backedUpDirectory(), "stable-id") }
    val userId = StoredFile(::processSuffix) { File(directory, "user-id") }
    val config = StoredFile(::processSuffix) { File(directory, "config") }

    /** These two change all the time, so each process of the app has its own. */
    val exposures = StoredFile(::processSuffix) { File(directory, "exposures$processSuffix.json") }
    val events = StoredFile(::processSuffix) { File(directory, "events$processSuffix.jsonl") }
}
