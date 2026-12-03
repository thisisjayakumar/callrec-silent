package com.callrec.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RecordingFileProviderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun resolvesFilesInsideAllowedDirectoriesOnly() {
        val recDir = tmp.newFolder("recordings")
        val shareDir = tmp.newFolder("share_tmp")
        val f1 = File(recDir, "20231202-140200-c1.m4a").apply { writeText("audio") }
        val f2 = File(shareDir, "shared.m4a").apply { writeText("temp") }
        val outside = File(tmp.root, "secret.txt").apply { writeText("nope") }

        val resolved1 = RecordingFileProvider.resolveSafeFile(
            pathSegments = listOf("recordings", "20231202-140200-c1.m4a"),
            recordingsDir = recDir,
            shareTempDir = shareDir
        )
        assertNotNull(resolved1)
        assertEquals(f1.canonicalPath, resolved1!!.canonicalPath)

        val resolved2 = RecordingFileProvider.resolveSafeFile(
            pathSegments = listOf("share_tmp", "shared.m4a"),
            recordingsDir = recDir,
            shareTempDir = shareDir
        )
        assertNotNull(resolved2)
        assertEquals(f2.canonicalPath, resolved2!!.canonicalPath)

        // Path traversal must be rejected
        assertNull(
            RecordingFileProvider.resolveSafeFile(
                pathSegments = listOf("recordings", "..", "secret.txt"),
                recordingsDir = recDir,
                shareTempDir = shareDir
            )
        )
        assertNull(
            RecordingFileProvider.resolveSafeFile(
                pathSegments = listOf("other", "secret.txt"),
                recordingsDir = recDir,
                shareTempDir = shareDir
            )
        )
        assertEquals("audio/mp4", RecordingFileProvider.mimeTypeFor("call.m4a"))
        assertEquals("application/octet-stream", RecordingFileProvider.mimeTypeFor("call.m4a.enc"))
        assertEquals("application/zip", RecordingFileProvider.mimeTypeFor("export.zip"))
    }
}
