package io.github.outpacestream.android.core

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream

/** Installs a release from user-selected files without contacting GitHub. */
class EngineImport(private val store: EngineStore, private val cache: File, private val targets: List<String>) {
    fun install(
        name: String,
        archive: () -> InputStream,
        checksum: () -> InputStream,
        cancelled: () -> Boolean = { false },
    ): String {
        val version = versionFromArchive(name)
        if (store.isInstalled(version)) throw IOException("v$version is already installed")
        if (store.installed().size >= EngineStore.MAX_INSTALLED) throw IOException("remove an installed version first")

        val checksumBytes = ByteArrayOutputStream()
        checksum().use { copyBounded(it, checksumBytes, MAX_CHECKSUM_BYTES, cancelled) }
        val checksumText = checksumBytes.toString("UTF-8")
        Sha256.parse(checksumText, name)
        cache.mkdirs()
        val part = File.createTempFile("engine-import-", ".part", cache)
        try {
            archive().use { input ->
                part.outputStream().use { copyBounded(input, it, MAX_ARCHIVE_BYTES, cancelled) }
            }
            store.install(version, part, name, checksumText, MAX_UNPACKED_BYTES, cancelled)
            return version
        } finally {
            part.delete()
        }
    }

    private fun versionFromArchive(name: String): String {
        val version = targets.firstNotNullOfOrNull { target ->
            val suffix = "-$target.tar.gz"
            if (name.startsWith("outpace-") && name.endsWith(suffix)) {
                name.removePrefix("outpace-").removeSuffix(suffix).takeIf(EngineStore::safeVersion)
            } else {
                null
            }
        }
        return version ?: throw IOException("choose an Outpace archive for this device")
    }

    private fun copyBounded(input: InputStream, output: OutputStream, limit: Long, cancelled: () -> Boolean) {
        var remaining = limit
        val buffer = ByteArray(minOf(limit, 64L * 1024).toInt())
        while (true) {
            if (cancelled()) throw InterruptedIOException("import cancelled")
            val count = input.read(buffer)
            if (count < 0) return
            if (count > remaining) throw IOException("selected file is too large")
            output.write(buffer, 0, count)
            remaining -= count
        }
    }

    private companion object {
        const val MAX_CHECKSUM_BYTES = 4096L
        const val MAX_ARCHIVE_BYTES = 128L * 1024 * 1024
        const val MAX_UNPACKED_BYTES = 256L * 1024 * 1024
    }
}
