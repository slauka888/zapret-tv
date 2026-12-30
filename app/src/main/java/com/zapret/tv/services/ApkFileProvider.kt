package com.zapret.tv.services

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Read-only provider for the APK updater and the user-requested diagnostics ZIP.
 * Only fixed filenames are exposed; arbitrary paths cannot be requested.
 */
class ApkFileProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    private fun sharedFile(uri: Uri): File? {
        val ctx = context ?: return null
        return when (uri.lastPathSegment) {
            "update.apk" -> File(File(ctx.filesDir, "updates"), "update.apk")
            "smarttube.apk" -> File(File(ctx.filesDir, "updates"), "smarttube.apk")
            "diagnostics.zip" -> File(File(ctx.cacheDir, "diagnostic-share"), "zapret-diagnostics.zip")
            else -> null
        }
    }

    override fun getType(uri: Uri): String = when (uri.lastPathSegment) {
        "update.apk", "smarttube.apk" -> "application/vnd.android.package-archive"
        "diagnostics.zip" -> "application/zip"
        else -> "application/octet-stream"
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("Read-only")
        val file = sharedFile(uri) ?: throw FileNotFoundException("Unknown path")
        if (!file.isFile) throw FileNotFoundException("File not found")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val file = sharedFile(uri) ?: return null
        if (!file.isFile) return null
        val displayName = when (uri.lastPathSegment) {
            "update.apk" -> "zapret-tv-update.apk"
            "smarttube.apk" -> "SmartTube.apk"
            "diagnostics.zip" -> "zapret-tv-diagnostics.zip"
            else -> return null
        }
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(cols)
        val row = cols.map { col ->
            when (col) {
                OpenableColumns.DISPLAY_NAME -> displayName
                OpenableColumns.SIZE -> file.length()
                else -> null
            }
        }.toTypedArray()
        cursor.addRow(row)
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException("read-only")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("read-only")

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("read-only")
}
