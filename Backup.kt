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
    private const val MAGIC = "BUDDYENC1:"
    private fun key(pin: String, salt: ByteArray): javax.crypto.spec.SecretKeySpec {
        val f = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        return javax.crypto.spec.SecretKeySpec(f.generateSecret(javax.crypto.spec.PBEKeySpec(pin.toCharArray(), salt, 120_000, 256)).encoded, "AES")
    }
    // AES-256-GCM, key from the PIN: nobody who copies the file can read it without the PIN
    fun encrypt(json: String, pin: String): String {
        val r = java.security.SecureRandom(); val salt = ByteArray(16).also { r.nextBytes(it) }; val iv = ByteArray(12).also { r.nextBytes(it) }
        val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding"); c.init(javax.crypto.Cipher.ENCRYPT_MODE, key(pin, salt), javax.crypto.spec.GCMParameterSpec(128, iv))
        return MAGIC + android.util.Base64.encodeToString(salt + iv + c.doFinal(json.toByteArray()), android.util.Base64.NO_WRAP)
    }
    fun isLocked(text: String) = text.trim().startsWith(MAGIC)
    fun decrypt(text: String, pin: String): String? = try {
        val raw = android.util.Base64.decode(text.trim().removePrefix(MAGIC), android.util.Base64.DEFAULT)
        val c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        c.init(javax.crypto.Cipher.DECRYPT_MODE, key(pin, raw.copyOfRange(0, 16)), javax.crypto.spec.GCMParameterSpec(128, raw.copyOfRange(16, 28)))
        String(c.doFinal(raw.copyOfRange(28, raw.size)))
    } catch (e: Exception) { null }

    private const val NAME = "DUMMY-memory.json"

    @TargetApi(29)
    fun write(ctx: Context, plain: String) {
        try {
            val pin = PinGate.sessionPin
            // a PIN is set but not typed yet since the app started: keep the old locked file, never write a readable one
            if (pin == null && PinGate.has(ctx)) return
            val json = if (pin != null) encrypt(plain, pin) else plain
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
