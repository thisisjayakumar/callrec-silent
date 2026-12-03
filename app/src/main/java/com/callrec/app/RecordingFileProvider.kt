package com.callrec.app

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

class RecordingFileProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val file = resolveUri(uri) ?: return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val row = Array<Any?>(cols.size) { idx ->
            when (cols[idx]) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> file.length()
                else -> null
            }
        }
        return MatrixCursor(cols, 1).apply { addRow(row) }
    }

    override fun getType(uri: Uri): String? {
        val file = resolveUri(uri) ?: return null
        return mimeTypeFor(file.name)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") {
            throw SecurityException("Read-only provider")
        }
        val file = resolveUri(uri) ?: throw FileNotFoundException("Not found: $uri")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun resolveUri(uri: Uri): File? {
        val ctx = context ?: return null
        val store = Store(ctx)
        val file = resolveSafeFile(
            pathSegments = uri.pathSegments,
            recordingsDir = store.recordingsDir(),
            shareTempDir = store.shareTempDir()
        ) ?: return null
        return if (file.exists() && file.isFile) file else null
    }

    companion object {
        const val AUTHORITY = "com.callrec.app.files"
        const val DIR_RECORDINGS = "recordings"
        const val DIR_SHARE_TMP = "share_tmp"

        fun buildUri(subDir: String, fileName: String): Uri {
            return Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(subDir)
                .appendPath(fileName)
                .build()
        }

        fun resolveSafeFile(
            pathSegments: List<String>,
            recordingsDir: File,
            shareTempDir: File
        ): File? {
            if (pathSegments.size != 2) return null
            val root = when (pathSegments[0]) {
                DIR_RECORDINGS -> recordingsDir
                DIR_SHARE_TMP -> shareTempDir
                else -> return null
            }
            val fileName = pathSegments[1]
            if (fileName.isBlank() || fileName.contains('/') || fileName.contains('\\') || fileName == "." || fileName == "..") {
                return null
            }
            val rootCanonical = root.canonicalFile
            val targetCanonical = File(rootCanonical, fileName).canonicalFile
            if (targetCanonical.parentFile != rootCanonical) {
                return null
            }
            return targetCanonical
        }

        fun mimeTypeFor(name: String): String = when {
            name.endsWith(".m4a", ignoreCase = true) -> "audio/mp4"
            name.endsWith(".zip", ignoreCase = true) -> "application/zip"
            else -> "application/octet-stream"
        }
    }
}
