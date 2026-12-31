package io.traffical.android.internal

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile

/** A small file that is replaced as a whole. All functions block, and throw [IOException]. */
internal class StoredFile(
    /** Differs between the processes of an app, so that they do not write to each other's temporary files. */
    private val processSuffix: () -> String = { "" },
    /** Runs on first use. Finding a directory on Android can touch the disk. */
    locate: () -> File,
) {
    val file: File by lazy(locate)

    /** Returns `null` if there is no file. */
    fun read(): ByteArray? = if (exists()) file.readBytes() else null

    /** Like [read], but at most the last [maxSize] bytes. */
    fun readEnd(maxSize: Int): ByteArray? {
        if (!exists()) return null
        return RandomAccessFile(file, "r").use {
            val size = minOf(it.length(), maxSize.toLong())
            it.seek(it.length() - size)
            ByteArray(size.toInt()).also(it::readFully)
        }
    }

    /** Writes a temporary file and renames it, so a crash leaves the old file or the new one. */
    fun write(content: ByteArray) {
        val temporary = File(ensureDirectory(), "${file.name}${processSuffix()}.tmp")
        // Two clients can share a file. Writes are rare and small, so one lock for all will do.
        synchronized(StoredFile::class.java) {
            try {
                FileOutputStream(temporary).use {
                    it.write(content)
                    it.fd.sync()
                }
                if (!temporary.renameTo(file)) throw IOException("cannot replace ${file.name}")
            } catch (e: IOException) {
                // It takes space that others need.
                temporary.delete()
                throw e
            }
        }
    }

    /** Works where [write] does not, but a crash in between can leave half a file. */
    fun overwrite(content: ByteArray) {
        FileOutputStream(file).use { it.write(content) }
    }

    fun openForAppending(): FileOutputStream {
        ensureDirectory()
        return FileOutputStream(file, true)
    }

    fun delete() {
        if (!file.delete() && file.exists()) throw IOException("cannot delete ${file.name}")
    }

    /**
     * Runs [block] while no other process of the app does the same, or without that guarantee if the
     * system does not provide it. Within a process, the caller has to take care of that.
     */
    fun <T> withProcessLock(block: () -> T): T {
        val lock =
            try {
                FileOutputStream(File(ensureDirectory(), "${file.name}.lock"))
            } catch (_: IOException) {
                return block()
            }
        return lock.use {
            try {
                it.channel.lock()
            } catch (_: IOException) {
                // Not every file system can do it.
            }
            block()
        }
    }

    /** Before the user has unlocked the device, storage looks empty. This throws then. */
    private fun exists(): Boolean = file.exists() || ensureDirectory().let { false }

    private fun ensureDirectory(): File? {
        val directory = file.parentFile
        if (directory != null && !directory.mkdirs() && !directory.isDirectory) throw IOException("cannot create ${directory.name}")
        return directory
    }
}
