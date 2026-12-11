package com.dummy.home

import android.annotation.TargetApi
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore

// Saves her memory as DUMMY-memory.json in the phone's Downloads folder,
// so an uninstall or a data wipe cannot erase her.
object Backup {
    private const val NAME = "DUMMY-memory.json"

    @TargetApi(29)
    fun write(ctx: Context, json: String) {
        try {
            if (Build.VERSION.SDK_INT < 29) return
            val r = ctx.contentResolver
            val col = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            var uri: Uri? = null
            r.query(
                col, arrayOf(MediaStore.MediaColumns._ID),
                MediaStore.MediaColumns.DISPLAY_NAME + "=? AND " + MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?",
                arrayOf(NAME, "Download/%"), null
            )?.use { c -> if (c.moveToFirst()) uri = ContentUris.withAppendedId(col, c.getLong(0)) }
            if (uri == null) {
                val v = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, NAME)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                uri = r.insert(col, v)
            }
            uri?.let { u -> r.openOutputStream(u, "wt")?.use { it.write(json.toByteArray()) } }
        } catch (e: Exception) {
            // a backup that fails must never crash her
        }
    }
}
