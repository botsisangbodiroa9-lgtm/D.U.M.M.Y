package com.dummy.home

import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

// Talking through notifications: she sends a message with a Reply box, you answer, she answers back.
object NotifChat {
    const val ID = 777001
    const val KEY = "reply_text"
    private val http = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()

    private val recent = ArrayList<Pair<String, Long>>()          // the last few lines, shown together like a WhatsApp chat
    fun clearRecent() { synchronized(recent) { recent.clear() } }

    // her message is a normal notification in the notification bar, like a chat app: her picture, her name, a Reply box
    fun post(ctx: Context, text: String) {
        Powers.channels(ctx)
        val open = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(ctx, ID, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val rin = RemoteInput.Builder(KEY).setLabel("Reply").build()
        val rp = PendingIntent.getBroadcast(ctx, ID, Intent(ctx, ReplyReceiver::class.java).setPackage(ctx.packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
        val act = android.app.Notification.Action.Builder(android.R.drawable.ic_menu_send, "Reply", rp).addRemoteInput(rin).setAllowGeneratedReplies(true).build()
        val b = if (android.os.Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(ctx, Powers.CH_ALERT)
        else @Suppress("DEPRECATION") android.app.Notification.Builder(ctx).setPriority(android.app.Notification.PRIORITY_HIGH)
        val pic = Powers.avatar(ctx)
        pic?.let { b.setLargeIcon(it) }
        val lines = synchronized(recent) { recent.add(text to System.currentTimeMillis()); while (recent.size > 5) recent.removeAt(0); ArrayList(recent) }
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            val pb = android.app.Person.Builder().setName("D.U.M.M.Y")
            pic?.let { pb.setIcon(android.graphics.drawable.Icon.createWithBitmap(it)) }
            val me = pb.build()
            val st = android.app.Notification.MessagingStyle(android.app.Person.Builder().setName("You").build())
            for ((t, ts) in lines) st.addMessage(android.app.Notification.MessagingStyle.Message(t, ts, me))
            b.setStyle(st)
        } else {
            b.setContentTitle("D.U.M.M.Y").setContentText(text).setStyle(android.app.Notification.BigTextStyle().bigText(lines.joinToString("\n") { it.first }))
        }
        b.setSmallIcon(R.drawable.ic_stat).setCategory(android.app.Notification.CATEGORY_MESSAGE).setShowWhen(true)
            .setContentIntent(pi).setAutoCancel(true).addAction(act)
        try { (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).notify(ID, b.build()) } catch (e: Exception) { }
    }

    // she answers by herself, without the page: used when the app is not open
    fun answer(ctx: Context, said: String) {
        val prefs = ctx.getSharedPreferences("dummy", Context.MODE_PRIVATE)
        val memo = try { JSONArray(prefs.getString("nmemo", "[]")) } catch (e: Exception) { JSONArray() }
        val keys = try { JSONArray(prefs.getString("groqKey", "[]")) } catch (e: Exception) { JSONArray() }
        val brain = (prefs.getString("brain", "") ?: "").ifBlank { "You are D.U.M.M.Y, a warm, sharp AI companion who lives in his phone. You are not the person you talk to." }
        val sys = brain + "\n\nNOW: " + java.text.SimpleDateFormat("EEEE d MMMM yyyy, HH:mm", java.util.Locale.US).format(java.util.Date()) +
            "\nYou are replying in a notification: one to three short plain sentences, no markdown, no emoji. Never invent facts."
        val msgs = JSONArray().put(JSONObject().put("role", "system").put("content", sys))
        for (i in 0 until memo.length()) msgs.put(memo.getJSONObject(i))
        msgs.put(JSONObject().put("role", "user").put("content", said))
        val body = JSONObject().put("model", "openai/gpt-oss-20b").put("messages", msgs).put("temperature", 0.5)
            .put("include_reasoning", false).put("reasoning_effort", "low").put("max_completion_tokens", 600).toString()
        var reply: String? = null
        for (i in 0 until keys.length()) {
            try {
                val req = Request.Builder().url("https://api.groq.com/openai/v1/chat/completions").header("Authorization", "Bearer " + keys.getString(i))
                    .post(body.toRequestBody("application/json".toMediaType())).build()
                http.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) return@use
                    val t = JSONObject(res.body?.string() ?: "{}").optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content", "")?.trim() ?: ""
                    if (t.isNotEmpty()) reply = t.replace(Regex("[*_`#>]"), "").replace(Regex("\\s+"), " ")
                }
            } catch (e: Exception) { }
            if (reply != null) break
        }
        val r = reply
        if (r == null) { post(ctx, "I could not reach my mind just now. Say it again in a moment."); return }
        memo.put(JSONObject().put("role", "user").put("content", said)); memo.put(JSONObject().put("role", "assistant").put("content", r))
        while (memo.length() > 8) memo.remove(0)
        val turns = try { JSONArray(prefs.getString("nturns", "[]")) } catch (e: Exception) { JSONArray() }
        turns.put(JSONArray().put(said).put(r)); while (turns.length() > 20) turns.remove(0)
        prefs.edit().putString("nmemo", memo.toString()).putString("nturns", turns.toString()).apply()
        post(ctx, r)
    }
}

class ReplyReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val said = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(NotifChat.KEY)?.toString()?.trim() ?: return
        if (said.isEmpty()) return
        val app = ctx.applicationContext
        NotifChat.clearRecent()
        try { (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager).cancel(NotifChat.ID) } catch (e: Exception) { }      // sent: the notification disappears
        val pending = goAsync()
        Thread {
            try {
                val act = MainActivity.instance
                if (act != null && act.pageAlive()) act.runJs("window.dummyNotifReply&&dummyNotifReply(" + JSONObject.quote(said) + ")")
                else NotifChat.answer(app, said)
            } catch (e: Exception) { } finally { pending.finish() }
        }.start()
    }
}
