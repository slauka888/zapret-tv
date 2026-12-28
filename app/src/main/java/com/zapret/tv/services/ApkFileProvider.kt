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

/** Minimal read-only provider used to hand downloaded APKs (app update, SmartTube) to the installer. */
class ApkFileProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    private fun updatesDir(): File? {
        val ctx = context ?: return null
        return File(ctx.filesDir, "updates")
    }

    private fun apkFile(name: String): File? {
        val dir = updatesDir() ?: return null
        return if (name == "update.apk") File(dir, "update.apk") else File(dir, name)
    }

    override fun getType(uri: Uri): String = "application/vnd.android.package-archive"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val name = uri.lastPathSegment ?: throw FileNotFoundException("Unknown path")
        if (name != "update.apk" && name != "smarttube.apk") throw FileNotFoundException("Unknown path")
        val file = apkFile(name)
        if (file == null || !file.exists()) throw FileNotFoundException("APK not downloaded")
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        val name = uri.lastPathSegment ?: return null
        if (name != "update.apk" && name != "smarttube.apk") return null
        val file = apkFile(name) ?: return null
        if (!file.exists()) return null
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(cols)
        val row = cols.map { col ->
            when (col) {
                OpenableColumns.DISPLAY_NAME -> when (name) {
                    "update.apk" -> "zapret-tv-update.apk"
                    else -> "SmartTube.apk"
                }
                OpenableColumns.SIZE -> file.length()
                else -> null
            }
        }.toTypedArray()
        cursor.addRow(row)
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("read-only")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("read-only")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("read-only")
}
