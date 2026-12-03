package com.callrec.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class AudioRecorderTest {

    @Test
    fun buildsFilenameWithoutNumberByDefault() {
        val name = AudioRecorder.buildFilename(
            startedAtMs = 1701525720000L, // deterministic epoch
            callId = "c42",
            number = "+91 98765-43210",
            includeNumber = false,
            encrypted = false,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertTrue(name.endsWith("-c42.m4a"))
        assertFalse(name.contains("98765"))
    }

    @Test
    fun buildsFilenameWithSanitizedNumberAndEncSuffixWhenEnabled() {
        val name = AudioRecorder.buildFilename(
            startedAtMs = 1701525720000L,
            callId = "c42",
            number = "+91 98765-43210",
            includeNumber = true,
            encrypted = true,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertEquals("20231202-140200-+919876543210-c42.m4a.enc", name)
    }
}
