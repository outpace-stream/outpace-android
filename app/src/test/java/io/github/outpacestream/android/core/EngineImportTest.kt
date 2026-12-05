package io.github.outpacestream.android.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException

class EngineImportTest {
    @get:Rule val tmp = TemporaryFolder()

    private val name = "outpace-1.6.0-rc.1-aarch64-linux-android.tar.gz"
    private val engine = "engine".toByteArray()
    private val targets = listOf("aarch64-linux-android", "armv7-linux-androideabi")

    private fun archive(): File = TarFixture()
        .file("outpace-1.6.0-rc.1-aarch64-linux-android/outpace", engine)
        .write(tmp.newFile(name))

    @Test fun importsReleaseWithMatchingChecksum() {
        val store = EngineStore(tmp.newFolder())
        val cache = tmp.newFolder()
        val archive = archive()
        val checksum = "${Sha256.of(archive)}  $name\n"
        val version = EngineImport(store, cache, targets).install(name, archive::inputStream, { checksum.byteInputStream() })

        assertEquals("1.6.0-rc.1", version)
        assertArrayEquals(engine, store.binary(version).readBytes())
        assertTrue(store.binary(version).canExecute())
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test fun rejectsAnArchiveForAnotherTargetBeforeReadingFiles() {
        val store = EngineStore(tmp.newFolder())
        val importer = EngineImport(store, tmp.newFolder(), targets)
        assertThrows(IOException::class.java) {
            importer.install("outpace-1.6.0-x86_64-linux-android.tar.gz", { error("archive read") }, { error("checksum read") })
        }
        assertTrue(store.installed().isEmpty())
    }

    @Test fun checksumMismatchLeavesNoInstallOrTemporaryFile() {
        val store = EngineStore(tmp.newFolder())
        val cache = tmp.newFolder()
        val archive = archive()
        assertThrows(IOException::class.java) {
            EngineImport(store, cache, targets).install(name, archive::inputStream, {
                "${"0".repeat(64)}  $name\n".byteInputStream()
            })
        }
        assertFalse(store.isInstalled("1.6.0-rc.1"))
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test fun rejectsImportOverAnInstalledVersion() {
        val store = EngineStore(tmp.newFolder())
        val archive = archive()
        val checksum = "${Sha256.of(archive)}  $name\n"
        val bin = store.install("1.6.0-rc.1", archive, name, checksum)

        assertThrows(IOException::class.java) {
            EngineImport(store, tmp.newFolder(), targets).install(name, { error("archive read") }, { error("checksum read") })
        }
        assertArrayEquals(engine, bin.readBytes())
    }

    @Test fun cancellationLeavesNoInstallOrTemporaryFile() {
        val store = EngineStore(tmp.newFolder())
        val cache = tmp.newFolder()
        val archive = archive()
        val checksum = "${Sha256.of(archive)}  $name\n"
        var cancelled = false
        assertThrows(InterruptedIOException::class.java) {
            EngineImport(store, cache, targets).install(name, {
                cancelled = true
                archive.inputStream()
            }, { checksum.byteInputStream() }, cancelled = { cancelled })
        }
        assertTrue(store.installed().isEmpty())
        assertTrue(cache.listFiles()!!.isEmpty())
    }
}
