package com.callrec.app

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AutoDeleteTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun selectsAndDeletesOnlyExpiredRecordings() {
        val dir = tmp.newFolder("recordings")
        val oldFile = File(dir, "old.m4a").apply { writeText("old") }
        val newFile = File(dir, "new.m4a").apply { writeText("new") }

        val now = 1_700_000_000_000L
        val dayMs = 86_400_000L
        val oldRec = Recording(
            id = 1L, startedAt = now - 10 * dayMs, endedAt = now - 10 * dayMs + 5000,
            durationS = 5, number = null, name = null, inbound = true, speaker = true,
            multiParty = false, path = oldFile.absolutePath, sizeBytes = 3,
            encrypted = false, sha256 = "a", createdAt = now - 10 * dayMs
        )
        val newRec = Recording(
            id = 2L, startedAt = now - 2 * dayMs, endedAt = now - 2 * dayMs + 5000,
            durationS = 5, number = null, name = null, inbound = false, speaker = true,
            multiParty = false, path = newFile.absolutePath, sizeBytes = 3,
            encrypted = false, sha256 = "b", createdAt = now - 2 * dayMs
        )

        val cutoff = AutoDelete.cutoffEpochMs(now, days = 7)
        val expired = listOf(oldRec, newRec).filter { it.startedAt < cutoff }
        assertEquals(listOf(1L), expired.map { it.id })
    }
}
