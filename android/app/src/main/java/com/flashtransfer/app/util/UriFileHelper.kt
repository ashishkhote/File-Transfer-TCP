package com.flashtransfer.app.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import com.flashtransfer.app.model.SelectedFile

object UriFileHelper {

    fun resolveSelectedFiles(context: Context, uris: List<Uri>): List<SelectedFile> {
        return uris.distinct().map { uri -> resolveSingleFile(context, uri) }
    }

    private fun resolveSingleFile(context: Context, uri: Uri): SelectedFile {
        try {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        } catch (_: SecurityException) {
            // Share intents and transient picker URIs may not allow persistable grants.
        }

        var displayName: String? = null
        var sizeBytes = -1L

        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                    displayName = cursor.getString(nameIdx)
                }
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    sizeBytes = cursor.getLong(sizeIdx)
                }
            }
        }

        if (sizeBytes < 0L) {
            sizeBytes = try {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                    afd.length
                } ?: -1L
            } catch (_: Exception) {
                -1L
            }
        }

        if (sizeBytes < 0L) {
            sizeBytes = countStreamBytes(context, uri)
        }

        val safeName = displayName?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "file_${System.currentTimeMillis()}"

        return SelectedFile(
            uri = uri,
            name = safeName,
            sizeBytes = sizeBytes,
        )
    }

    private fun countStreamBytes(context: Context, uri: Uri): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        context.contentResolver.openInputStream(uri)?.use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                total += read
            }
        } ?: throw IllegalStateException("Unable to read selected file: $uri")
        return total
    }
}
