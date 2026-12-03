package com.callrec.app

import com.callrec.app.ui.RowAdapter
import org.junit.Assert.assertEquals
import org.junit.Test

class FormattingTest {
    @Test
    fun formatsDurationAsHhMmSs() {
        assertEquals("00:00:00", RowAdapter.formatDuration(0))
        assertEquals("00:00:41", RowAdapter.formatDuration(41))
        assertEquals("00:03:12", RowAdapter.formatDuration(192))
        assertEquals("01:02:03", RowAdapter.formatDuration(3723))
    }

    @Test
    fun formatsSizesCleanly() {
        assertEquals("512 B", RowAdapter.formatSize(512))
        assertEquals("300 KB", RowAdapter.formatSize(300 * 1024L))
        assertEquals("1.2 MB", RowAdapter.formatSize((1.2 * 1024 * 1024).toLong()))
    }
}
