package com.dummy.home

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.TrafficStats
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import org.json.JSONObject
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// Her PIN gate: the PIN is checked here on the phone and never goes through the page or the AI.
// whole-app lock: the page stays alive for her ears, but the screen asks for the PIN on open and after 30 seconds away
object AppLock { @Volatile var unlockedAt = 0L; @Volatile var stoppedAt = 0L }

// a secret stamp on our own intents: another app cannot start her with a fake "reply" or "answered" call
object Sec {
    fun tok(c: Context): String {
        val p = c.getSharedPreferences("dummy", Context.MODE_PRIVATE)
        var t = p.getString("intentTok", "") ?: ""
        if (t.isEmpty()) { t = java.util.UUID.randomUUID().toString() + java.util.UUID.randomUUID().toString(); p.edit().putString("intentTok", t).apply() }
        return t
    }
    fun ok(c: Context, i: Intent?): Boolean = i != null && i.getStringExtra("tok") == tok(c)
}

object PinGate {
    @Volatile var sessionPin: String? = null   // only in memory, only while the app lives: used to lock her backup file
    @Volatile var until = 0L                 // a correct PIN opens the gate for 60 seconds
    @Volatile private var fails = 0
    @Volatile private var lockedUntil = 0L

    private fun p(c: Context) = c.getSharedPreferences("dummy", Context.MODE_PRIVATE)
    private fun hash(salt: String, pin: String): String =
        MessageDigest.getInstance("SHA-256").digest((salt + ":" + pin).toByteArray()).joinToString("") { "%02x".format(it) }

    fun has(c: Context) = !(p(c).getString("pinHash", "") ?: "").isEmpty()
    fun valid() = System.currentTimeMillis() < until

    fun check(c: Context, pin: String): String {
        val now = System.currentTimeMillis()
        if (now < lockedUntil) return "locked"
        val ok = hash(p(c).getString("pinSalt", "") ?: "", pin) == p(c).getString("pinHash", "")
        if (ok) { fails = 0; until = now + 60_000; sessionPin = pin; return "ok" }
        fails++
        if (fails >= 3) { fails = 0; lockedUntil = now + 5 * 60_000; return "locked" }
        return "wrong"
    }

    // set or change the PIN (changing needs the old one)
    fun set(c: Context, old: String, new: String): String {
        if (!Regex("^\\d{4,8}$").matches(new)) return "bad"
        if (has(c)) { val r = check(c, old); if (r != "ok") return r; until = 0 }
        val salt = java.util.UUID.randomUUID().toString()
        p(c).edit().putString("pinSalt", salt).putString("pinHash", hash(salt, new)).apply(); sessionPin = new
        return "ok"
    }

    // ---- data used by this app (Android's own count for the app, kept per day) ----
    fun data(c: Context): String {
        val pr = p(c); val uid = android.os.Process.myUid()
        val cur = (TrafficStats.getUidRxBytes(uid).coerceAtLeast(0) + TrafficStats.getUidTxBytes(uid).coerceAtLeast(0))
        val last = pr.getLong("dataLast", -1L)
        val delta = if (last < 0) 0L else if (cur >= last) cur - last else cur      // the counter restarts when the phone restarts
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val days = try { JSONObject(pr.getString("dataDays", "{}")) } catch (e: Exception) { JSONObject() }
        days.put(day, days.optLong(day, 0L) + delta)
        val keep = JSONObject(); val names = days.keys().asSequence().sorted().toList().takeLast(7)
        for (k in names) keep.put(k, days.getLong(k))
        pr.edit().putLong("dataLast", cur).putString("dataDays", keep.toString()).apply()
        var week = 0L; for (k in names) week += keep.getLong(k)
        return JSONObject().put("today", keep.optLong(day, 0L)).put("week", week).toString()
    }
}

class PinActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setShowWhenLocked(true)
        val lock = intent.getBooleanExtra("lock", false)
        val box = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD; hint = "PIN"; setPadding(48, 32, 48, 32) }
        val d = AlertDialog.Builder(this).setTitle("Buddy needs your PIN").setMessage(if (lock) "Enter your PIN to open Buddy." else (intent.getStringExtra("why") ?: "For this step she needs your PIN."))
            .setView(box).setCancelable(false)
            .setPositiveButton("OK") { _, _ ->
                val r = PinGate.check(this, box.text.toString())
                if (lock) {
                    if (r == "ok") { AppLock.unlockedAt = System.currentTimeMillis(); AppLock.stoppedAt = 0L; finish() }
                    else { android.widget.Toast.makeText(this, if (r == "locked") "Too many tries. Wait 5 minutes." else "Wrong PIN", android.widget.Toast.LENGTH_LONG).show(); recreate() }
                } else { MainActivity.instance?.runJs("window.dummyPin&&dummyPin(" + org.json.JSONObject.quote(r) + ")"); finish() }
            }
            .setNegativeButton("Cancel") { _, _ ->
                if (lock) { startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish() }
                else { MainActivity.instance?.runJs("window.dummyPin&&dummyPin('cancel')"); finish() }
            }
            .create()
        d.show()
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }
}
