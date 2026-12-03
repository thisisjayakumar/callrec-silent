package com.callrec.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RobustnessTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun lowStorageThresholdIsFiftyMegabytes() {
        val fiftyMb = 50L * 1024L * 1024L
        assertFalse(RecorderService.hasEnoughStorage(fiftyMb - 1L))
        assertTrue(RecorderService.hasEnoughStorage(fiftyMb))
        assertTrue(RecorderService.hasEnoughStorage(fiftyMb + 1024L))
    }

    @Test
    fun pendingSessionMetadataRoundTripsForCrashRecovery() {
        val dir = tmp.newFolder("recordings")
        val audio = File(dir, "20231202-140200-c1.m4a").apply { writeBytes(ByteArray(128)) }
        val meta = RecorderService.PendingMeta(
            callId = "c1",
            startedAtMs = 1_700_000_000_000L,
            inbound = true,
            number = "+919876543210",
            multiParty = false,
            speakerUsed = true
        )

        val sidecar = RecorderService.writePendingMeta(audio, meta)
        assertTrue(sidecar.exists())

        val parsed = RecorderService.readPendingMeta(sidecar)
        assertNotNull(parsed)
        assertEquals("c1", parsed!!.callId)
        assertEquals(1_700_000_000_000L, parsed.startedAtMs)
        assertTrue(parsed.inbound)
        assertEquals("+919876543210", parsed.number)
        assertFalse(parsed.multiParty)
        assertTrue(parsed.speakerUsed)
    }
}
