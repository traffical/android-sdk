package io.traffical.android.internal

import java.io.IOException
import java.util.UUID

/**
 * The anonymous ID of the installation and the ID of the identified user.
 *
 * The anonymous ID lives in the part of the app's storage that is backed up. A user who moves to a
 * new device therefore keeps their assignments, as far as the app allows backups. The user ID is
 * not backed up: the app knows it better than an old backup does.
 */
internal class IdentityStore(
    private val stableIdFile: StoredFile,
    private val userIdFile: StoredFile,
    private val errors: ErrorReporter,
) {
    /**
     * Whether everything could be read and stored. If not, it is worth trying again:
     * storage is not there before the user has unlocked the device for the first time, for example.
     */
    var isComplete = false
        private set

    /** Reads the identity, and creates the anonymous ID on the first launch. Never replaces an ID that it cannot read. */
    fun load(): Identity {
        isComplete = true
        return Identity(attempt { loadStableId() } ?: knownStableId(), attempt { read(userIdFile) })
    }

    fun saveUserId(userId: String?) {
        errors.contain(TAG) {
            // Many apps identify the same user on every start. There is no point in risking the file for that.
            if (userId != null && storedUserId() == userId) return
            try {
                if (userId == null) userIdFile.delete() else userIdFile.write(userId.toByteArray())
            } catch (e: IOException) {
                isComplete = false
                // The next start must not take this user for the one before.
                userIdFile.delete()
                throw e
            }
        }
    }

    private fun storedUserId(): String? =
        try {
            read(userIdFile)
        } catch (_: IOException) {
            null
        }

    private inline fun attempt(read: () -> String?): String? =
        errors.contain(
            tag = TAG,
            fallback = {
                isComplete = false
                null
            },
            block = read,
        )

    /** All clients and processes of an app share the ID, and can be created at the same moment. */
    private fun loadStableId(): String =
        synchronized(stableIds) {
            read(stableIdFile)?.also { stableIds[pathOf(stableIdFile)] = it }
                ?: stableIdFile.withProcessLock {
                    read(stableIdFile) ?: knownStableId().also { stableIdFile.write(it.toByteArray()) }
                }
        }

    /** The one that was read before, or a new one. Always the same, whether it can be stored or not. */
    private fun knownStableId(): String =
        synchronized(stableIds) { stableIds.getOrPut(pathOf(stableIdFile)) { UUID.randomUUID().toString() } }

    /** Some devices cannot even say where the storage is. */
    private fun pathOf(file: StoredFile): String = errors.contain(TAG, fallback = { "" }) { file.file.path }

    private fun read(file: StoredFile): String? = file.read()?.decodeToString()?.takeIf { it.isNotBlank() }

    private companion object {
        const val TAG = "identity"

        /** By file. */
        val stableIds = HashMap<String, String>()
    }
}
