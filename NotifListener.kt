package com.dummy.home

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

// Lets her see incoming notifications (only if you allowed it) and read new messages aloud.
class NotifListener : NotificationListenerService() {
    companion object {
        private val recent = ArrayList<JSONObject>()
        @Synchronized fun latest(): String { val a = JSONArray(); for (o in recent) a.put(o); return a.toString() }
        @Synchronized fun clear() { recent.clear() }
        @Synchronized private fun add(o: JSONObject) { recent.add(0, o); while (recent.size > 40) recent.removeAt(recent.size - 1) }
    }

    private val lastSpoken = HashMap<String, Long>()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        try {
            if (sbn.packageName == packageName || !sbn.isClearable) return
            val n = sbn.notification
            if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
            val cat = n.category
            if (cat != null && cat !in listOf(Notification.CATEGORY_MESSAGE, Notification.CATEGORY_EMAIL, Notification.CATEGORY_SOCIAL, Notification.CATEGORY_CALL, Notification.CATEGORY_REMINDER, Notification.CATEGORY_EVENT)) return
            val ex = n.extras
            val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
            val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: ""
            if (title.isBlank() && text.isBlank()) return
            val pm = packageManager
            val app = try { pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString() } catch (e: Exception) { sbn.packageName }
            var all = text
            try { val ms = ex.getParcelableArray(Notification.EXTRA_MESSAGES); if (ms != null && ms.isNotEmpty()) all = ms.takeLast(5).joinToString(" | ") { (it as? android.os.Bundle)?.getCharSequence("text")?.toString() ?: "" } } catch (e: Exception) { }
            add(JSONObject().put("app", app).put("pkg", sbn.packageName).put("title", title).put("text", all.take(400)).put("at", sbn.postTime))
            if (!Powers.flag(this, "readNotifs", false)) return
            val key = sbn.packageName + title
            val now = System.currentTimeMillis()
            if (now - (lastSpoken[key] ?: 0L) < 8_000) return
            lastSpoken[key] = now
            val line = app + (if (title.isNotBlank()) " from $title" else "") + (if (text.isNotBlank()) ": " + text.take(160) else "")
            MainActivity.instance?.runJs("window.dummyNotif&&dummyNotif(" + JSONObject.quote(line) + ")")
        } catch (e: Exception) { }
    }
}
