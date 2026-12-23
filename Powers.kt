package com.dummy.home

import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Process
import android.provider.CalendarContract
import android.provider.Settings
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

// Everything D.U.M.M.Y can do on the phone itself.
object Powers {
    const val CH_REMIND = "dummy_remind"
    const val CH_ALERT = "dummy_alert"
    const val ACTION_ALARM = "com.dummy.home.ALARM"
    private const val STORE = "alarms"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("dummy", Context.MODE_PRIVATE)

    // ---- notifications ------------------------------------------------------------

    fun channels(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CH_REMIND, "Reminders", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Reminders you ask Buddy to set"
            enableVibration(true)
        })
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, "Buddy speaks up", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "Battery, screen time, messages and things she wants to tell you"
        })
    }

    // her picture (set from the Persona window), used on notifications and on the call screen
    // her picture: small for notifications (binder limit), full quality for the call screen
    fun avatar(ctx: Context, max: Int = 512): android.graphics.Bitmap? = try {
        val f = java.io.File(ctx.filesDir, "avatar.jpg")
        if (!f.isFile) null else {
            val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(f.absolutePath, o)
            var s = 1; while (o.outWidth / (s * 2) >= max && o.outHeight / (s * 2) >= max) s *= 2
            val bmp = android.graphics.BitmapFactory.decodeFile(f.absolutePath, android.graphics.BitmapFactory.Options().apply { inSampleSize = s })
            if (bmp != null && max <= 512 && Math.max(bmp.width, bmp.height) > max) { val k = max.toFloat() / Math.max(bmp.width, bmp.height); android.graphics.Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt(), (bmp.height * k).toInt(), true) } else bmp
        }
    } catch (e: Throwable) { null }

    fun notify(ctx: Context, id: Int, title: String, text: String, channel: String = CH_ALERT, extra: String? = null) {
        channels(ctx)
        val open = Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        if (extra != null) open.putExtra(extra, text).putExtra("tok", Sec.tok(ctx))
        val pi = PendingIntent.getActivity(ctx, id, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = if (Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(ctx, channel)
        else @Suppress("DEPRECATION") android.app.Notification.Builder(ctx).setPriority(android.app.Notification.PRIORITY_HIGH)
        avatar(ctx)?.let { b.setLargeIcon(it) }
        b.setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(android.app.Notification.BigTextStyle().bigText(text))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setCategory(android.app.Notification.CATEGORY_REMINDER)
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try { nm.notify(id, b.build()) } catch (e: Exception) { }
    }

    // a notification plus her voice (if the app is alive)
    fun alert(ctx: Context, text: String, title: String = "Buddy") {
        notify(ctx, (System.currentTimeMillis() % 100000).toInt() + 9000, title, text)
        MainActivity.instance?.runJs("window.dummyAlert&&dummyAlert(" + JSONObject.quote(text) + ")")
    }

    // ---- reminders and schedules (they survive restarts) ----------------------------

    private fun load(ctx: Context): JSONArray = try { JSONArray(prefs(ctx).getString(STORE, "[]")) } catch (e: Exception) { JSONArray() }
    private fun save(ctx: Context, a: JSONArray) { prefs(ctx).edit().putString(STORE, a.toString()).apply() }

    fun list(ctx: Context): String = load(ctx).toString()

    private fun pending(ctx: Context, id: Long): PendingIntent {
        val i = Intent(ctx, AlarmReceiver::class.java).setAction(ACTION_ALARM).setData(Uri.parse("dummy://alarm/$id")).putExtra("id", id)
        return PendingIntent.getBroadcast(ctx, (id % 1_000_000_000L).toInt(), i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    // setAlarmClock fires exactly on time, even in battery saver and sleep, and needs no special permission
    private fun arm(ctx: Context, a: JSONObject) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val show = PendingIntent.getActivity(ctx, 1, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        am.setAlarmClock(AlarmManager.AlarmClockInfo(a.getLong("at"), show), pending(ctx, a.getLong("id")))
    }

    fun add(ctx: Context, at: Long, title: String, text: String, repeat: String, kind: String, fixedId: Long = 0): Long {
        val id = if (fixedId != 0L) fixedId else System.currentTimeMillis()
        val a = JSONObject().put("id", id).put("at", at).put("title", title).put("text", text).put("repeat", repeat).put("kind", kind)
        val all = load(ctx)
        val keep = JSONArray()
        for (i in 0 until all.length()) if (all.getJSONObject(i).getLong("id") != id) keep.put(all.getJSONObject(i))
        keep.put(a)
        save(ctx, keep)
        arm(ctx, a)
        return id
    }

    fun cancel(ctx: Context, id: Long) {
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        try { am.cancel(pending(ctx, id)) } catch (e: Exception) { }
        val all = load(ctx); val keep = JSONArray()
        for (i in 0 until all.length()) if (all.getJSONObject(i).getLong("id") != id) keep.put(all.getJSONObject(i))
        save(ctx, keep)
    }

    fun cancelAll(ctx: Context) {
        val all = load(ctx)
        for (i in 0 until all.length()) cancel(ctx, all.getJSONObject(i).getLong("id"))
    }

    private fun nextTime(at: Long, repeat: String, now: Long): Long {
        val step = if (repeat == "weekly") 7L * 86_400_000L else 86_400_000L
        var t = at
        while (t <= now) t += step
        return t
    }

    // an alarm time has come
    fun fire(ctx: Context, id: Long) {
        val all = load(ctx)
        var found: JSONObject? = null
        for (i in 0 until all.length()) if (all.getJSONObject(i).getLong("id") == id) found = all.getJSONObject(i)
        val a = found ?: return
        val repeat = a.optString("repeat", "none")
        if (repeat == "none") cancel(ctx, id)
        else { a.put("at", nextTime(a.getLong("at"), repeat, System.currentTimeMillis())); save(ctx, replace(all, a)); arm(ctx, a) }
        val text = a.optString("text", "Reminder")
        when (a.optString("kind", "remind")) {
            "call" -> ring(ctx, text)
            "brief" -> {
                val inst = MainActivity.instance
                if (inst != null) inst.runJs("window.dummyBrief&&dummyBrief()")
                else notify(ctx, id.toInt(), "Good morning", "Tap for your morning brief.", CH_REMIND, "brief")
            }
            else -> {
                notify(ctx, (id % 100000).toInt(), a.optString("title", "Reminder"), text, CH_REMIND)
                MainActivity.instance?.runJs("window.dummyAlert&&dummyAlert(" + JSONObject.quote("Reminder: $text") + ")")
            }
        }
    }

    private fun replace(all: JSONArray, a: JSONObject): JSONArray {
        val out = JSONArray()
        for (i in 0 until all.length()) { val o = all.getJSONObject(i); out.put(if (o.getLong("id") == a.getLong("id")) a else o) }
        return out
    }

    // after a restart or an update: put every alarm back
    fun rearm(ctx: Context) {
        val all = load(ctx); val now = System.currentTimeMillis()
        val keep = JSONArray()
        for (i in 0 until all.length()) {
            val a = all.getJSONObject(i)
            if (a.getLong("at") <= now) {
                val repeat = a.optString("repeat", "none")
                if (repeat == "none") { notify(ctx, (a.getLong("id") % 100000).toInt(), "Missed reminder", a.optString("text", ""), CH_REMIND); continue }
                a.put("at", nextTime(a.getLong("at"), repeat, now))
            }
            keep.put(a); arm(ctx, a)
        }
        save(ctx, keep)
    }

    // ---- the ring ("calls" you) ------------------------------------------------------

    // she calls him. With "display over other apps" allowed the call screen opens by itself and there is no notification at all;
    // only without that permission does she fall back to a call notification.
    fun ring(ctx: Context, reason: String, tries: Int = 0, attempt: Int = 1) {
        if (RingActivity.live != null || RingActivity.ringing) return                  // already on a call or already ringing
        if (tries < 40 && MainActivity.instance?.speakingNow() == true) {         // she never calls while she is talking
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ ring(ctx, reason, tries + 1, attempt) }, 3000); return
        }
        val i = Intent(ctx, RingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
            .putExtra("reason", reason).putExtra("attempt", attempt)
        if (OverlayService.canDraw(ctx)) { try { ctx.startActivity(i); return } catch (e: Exception) { } }
        channels(ctx)
        val pi = PendingIntent.getActivity(ctx, 77, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val b = if (Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(ctx, CH_ALERT)
        else @Suppress("DEPRECATION") android.app.Notification.Builder(ctx).setPriority(android.app.Notification.PRIORITY_MAX)
        avatar(ctx)?.let { b.setLargeIcon(it) }
        b.setSmallIcon(R.drawable.ic_stat).setContentTitle("Buddy").setContentText("Incoming call")
            .setCategory(android.app.Notification.CATEGORY_CALL).setContentIntent(pi).setAutoCancel(true)
            .setFullScreenIntent(pi, true)
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try { nm.notify(7777, b.build()) } catch (e: Exception) { }
        try { ctx.startActivity(i) } catch (e: Exception) { }
    }

    // patient: if he misses or declines, she calls again a few more times, a little later each time
    private val REDIAL_MS = longArrayOf(0, 90_000, 180_000, 300_000, 480_000)
    fun redial(ctx: Context, reason: String, attempt: Int) {
        if (attempt >= REDIAL_MS.size) return
        val next = attempt + 1
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ ring(ctx, reason, 0, next) }, REDIAL_MS[attempt])
    }

    // mobile data / Wi-Fi: Android does not let any normal app flip these switches, so she opens the phone's own Internet panel and
    // (only when her screen control is on) taps the one switch herself. She tells him the real result.
    fun setData(ctx: Context, kind: String, on: Boolean, done: (String) -> Unit) {
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        val name = if (kind == "wifi") "Wi-Fi" else "mobile data"
        try {
            val i = if (Build.VERSION.SDK_INT >= 29) Intent(android.provider.Settings.Panel.ACTION_INTERNET_CONNECTIVITY) else Intent(android.provider.Settings.ACTION_WIRELESS_SETTINGS)
            ctx.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) { done("I could not open the internet panel."); return }
        if (!ScreenService.enabled()) { done("I opened the internet panel. Tap the $name switch. If you switch on my screen control, I can tap it myself."); return }
        var tries = 0
        val step = object : Runnable { override fun run() {
            tries++
            when (ScreenService.setSwitch(kind, on)) {
                "done" -> { h.postDelayed({ ScreenService.back(); done(if (on) "$name is on." else "$name is off.") }, 700) }
                "already" -> { ScreenService.back(); done(if (on) "$name was already on." else "$name was already off.") }
                else -> if (tries < 6) h.postDelayed(this, 700) else done("I opened the panel but could not find the $name switch. Please tap it.")
            }
        } }
        h.postDelayed(step, 1400)
    }

    // ---- opening apps ------------------------------------------------------------------

    private fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9]"), "")
    private val ALIAS = mapOf("yt" to "youtube", "insta" to "instagram", "ig" to "instagram", "fb" to "facebook", "store" to "playstore",
        "maps" to "maps", "texts" to "messages", "sms" to "messages", "browser" to "chrome", "contacts" to "contacts", "recorder" to "soundrecorder",
        "tiktok" to "tiktok", "whatsapp" to "whatsapp", "music" to "musicplayer", "camera" to "camera", "clock" to "clock", "calculator" to "calculator")

    private fun lev(a: String, b: String): Int {
        val d = IntArray(b.length + 1) { it }
        for (i in 1..a.length) { var prev = d[0]; d[0] = i
            for (j in 1..b.length) { val t = d[j]; d[j] = minOf(d[j] + 1, d[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1); prev = t } }
        return d[b.length]
    }

    fun openApp(ctx: Context, name: String): String {
        val pm = ctx.packageManager
        val q0 = norm(name)
        val q = ALIAS[q0] ?: q0
        if (q.isEmpty()) return ""
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        var best: String? = null; var bestLabel = ""; var bestScore = 0
        for (ri in pm.queryIntentActivities(i, 0)) {
            val label = ri.loadLabel(pm).toString(); val l = norm(label)
            val score = when {
                l == q -> 4
                l.startsWith(q) -> 3
                l.contains(q) -> 2
                q.length >= 4 && q.contains(l) && l.length >= 3 -> 1
                else -> 0
            }
            if (score > bestScore || (score == bestScore && score > 0 && label.length < bestLabel.length)) {
                bestScore = score; best = ri.activityInfo.packageName; bestLabel = label
            }
        }
        if (best == null) {                                        // a loose or mis-heard name: closest app label (one or two letters off), or a word in the package name
            var bd = 99
            for (ri in pm.queryIntentActivities(i, 0)) {
                val l = norm(ri.loadLabel(pm).toString()); val pk = norm(ri.activityInfo.packageName)
                val d = minOf(lev(q, l), if (l.length > q.length) lev(q, l.substring(0, q.length)) else 99)
                val limit = if (q.length >= 8) 2 else if (q.length >= 5) 1 else 0
                if (d <= limit && d < bd) { bd = d; best = ri.activityInfo.packageName; bestLabel = ri.loadLabel(pm).toString() }
                else if (bd == 99 && q.length >= 4 && pk.contains(q)) { best = ri.activityInfo.packageName; bestLabel = ri.loadLabel(pm).toString() }
            }
        }
        val pkg = best ?: return ""
        val launch = pm.getLaunchIntentForPackage(pkg) ?: return ""
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { ctx.startActivity(launch); bestLabel } catch (e: Exception) { "" }
    }

    // ---- torch, volume, do not disturb, battery ------------------------------------------

    fun torch(ctx: Context, on: Boolean): Boolean {
        return try {
            val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull {
                val c = cm.getCameraCharacteristics(it)
                c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true && c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: return false
            cm.setTorchMode(id, on); true
        } catch (e: Exception) { false }
    }

    // mode: up, down, set, mute, max. Returns the new media volume in percent.
    fun volume(ctx: Context, mode: String, value: Int): Int {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val step = maxOf(1, max / 5)
        val target = when (mode) {
            "up" -> minOf(max, cur + step)
            "down" -> maxOf(0, cur - step)
            "mute" -> 0
            "max" -> max
            else -> (value.coerceIn(0, 100) * max / 100.0).toInt()
        }
        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
        return if (max == 0) 0 else target * 100 / max
    }

    // "ok", or "needs_access" (it opens the settings page where you allow it once)
    fun dnd(ctx: Context, on: Boolean): String {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (!nm.isNotificationPolicyAccessGranted) {
            ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return "needs_access"
        }
        nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_NONE else NotificationManager.INTERRUPTION_FILTER_ALL)
        return "ok"
    }

    fun battery(ctx: Context): JSONObject {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        return JSONObject().put("level", if (level < 0) -1 else level * 100 / maxOf(1, scale)).put("charging", charging)
    }

    // ---- screen time -------------------------------------------------------------------

    fun hasUsage(ctx: Context): Boolean {
        val ops = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        else @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun skipPkg(ctx: Context, pkg: String): Boolean {
        if (pkg == ctx.packageName || pkg == "com.android.systemui") return true
        val home = ctx.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
        return pkg == home
    }

    // minutes in front per app between two times; also tells which app is in front right now
    private fun foreground(ctx: Context, from: Long, to: Long): Pair<Map<String, Long>, String?> {
        val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val ev = usm.queryEvents(from, to)
        val e = UsageEvents.Event()
        val total = HashMap<String, Long>(); val open = HashMap<String, Long>()
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            val p = e.packageName ?: continue
            if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) open[p] = e.timeStamp
            else if (e.eventType == UsageEvents.Event.ACTIVITY_PAUSED || e.eventType == UsageEvents.Event.ACTIVITY_STOPPED) {
                val s = open.remove(p) ?: continue
                total[p] = (total[p] ?: 0L) + (e.timeStamp - s)
            }
        }
        var current: String? = null
        for ((p, s) in open) { total[p] = (total[p] ?: 0L) + (to - s); if (!skipPkg(ctx, p)) current = p }
        return Pair(total, current)
    }

    private fun label(ctx: Context, pkg: String): String = try {
        val pm = ctx.packageManager; pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg }

    // today's screen time: {"minutes": total, "top": [{"app":..,"min":..}, ...]}
    fun usageToday(ctx: Context): JSONObject {
        val c = Calendar.getInstance(); c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        val (tot, _) = foreground(ctx, c.timeInMillis, System.currentTimeMillis())
        val list = tot.filter { !skipPkg(ctx, it.key) && it.value >= 60_000 }.entries.sortedByDescending { it.value }
        val top = JSONArray()
        for (x in list.take(5)) top.put(JSONObject().put("app", label(ctx, x.key)).put("min", x.value / 60_000))
        return JSONObject().put("minutes", list.sumOf { it.value } / 60_000).put("top", top)
    }

    private val SCROLL = listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill", "com.instagram", "com.facebook.katana", "com.facebook.lite",
        "com.google.android.youtube", "com.twitter.android", "com.snapchat.android", "com.reddit.frontpage", "com.pinterest")

    // an endless-scrolling app that has been in front for a long time: {"app":..,"min":..}, or null
    fun scrolling(ctx: Context, minutes: Int): JSONObject? {
        val now = System.currentTimeMillis()
        val (tot, cur) = foreground(ctx, now - 45 * 60_000L, now)
        val p = cur ?: return null
        if (SCROLL.none { p.startsWith(it) }) return null
        val mins = (tot[p] ?: 0L) / 60_000
        if (mins < minutes) return null
        return JSONObject().put("pkg", p).put("app", label(ctx, p)).put("min", mins)
    }

    // ---- calendar ------------------------------------------------------------------------

    // writes one event into his own calendar (the Google one when there is one), with a pop-up reminder
    fun addEvent(ctx: Context, title: String, startMs: Long, durMin: Int, remindMin: Int): String {
        val g = android.content.pm.PackageManager.PERMISSION_GRANTED
        if (ctx.checkSelfPermission(android.Manifest.permission.WRITE_CALENDAR) != g || ctx.checkSelfPermission(android.Manifest.permission.READ_CALENDAR) != g) return "needs_access"
        var calId = -1L
        try {
            ctx.contentResolver.query(CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.Calendars.IS_PRIMARY),
                CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL + " >= 500 AND " + CalendarContract.Calendars.VISIBLE + " = 1", null, null)?.use { c ->
                var best = -1
                while (c.moveToNext()) { var s = 0; if (c.getString(1) == "com.google") s += 2; if (c.getInt(2) == 1) s += 3; if (s > best) { best = s; calId = c.getLong(0) } }
            }
        } catch (e: Exception) { }
        if (calId < 0) return "no_calendar"
        return try {
            val v = android.content.ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, calId); put(CalendarContract.Events.TITLE, title.take(120))
                put(CalendarContract.Events.DTSTART, startMs); put(CalendarContract.Events.DTEND, startMs + durMin.coerceIn(5, 1440) * 60_000L)
                put(CalendarContract.Events.EVENT_TIMEZONE, java.util.TimeZone.getDefault().id); put(CalendarContract.Events.HAS_ALARM, 1)
            }
            val u = ctx.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v) ?: return "failed"
            ctx.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, android.content.ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, android.content.ContentUris.parseId(u)); put(CalendarContract.Reminders.MINUTES, remindMin.coerceIn(0, 1440)); put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            })
            "ok"
        } catch (e: Exception) { "failed" }
    }

    // where he is: the newest position the phone already knows (GPS, network or passive), with how old it is
    fun location(ctx: Context): String {
        val g = android.content.pm.PackageManager.PERMISSION_GRANTED
        if (ctx.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != g && ctx.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) != g) return "needs_access"
        return try {
            val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
            var best: android.location.Location? = null
            for (pr in lm.getProviders(true)) { val l = try { lm.getLastKnownLocation(pr) } catch (e: SecurityException) { null } ?: continue; if (best == null || l.time > best!!.time) best = l }
            val b = best ?: return "none"
            org.json.JSONObject().put("lat", b.latitude).put("lon", b.longitude).put("acc", b.accuracy.toInt()).put("age", (System.currentTimeMillis() - b.time) / 60000).toString()
        } catch (e: Exception) { "none" }
    }

    fun hasCalendar(ctx: Context) = ctx.checkSelfPermission(android.Manifest.permission.READ_CALENDAR) == android.content.pm.PackageManager.PERMISSION_GRANTED

    // today's and tomorrow's events: [{"title":..,"at":ms,"allDay":bool}]
    fun calendar(ctx: Context): JSONArray {
        val out = JSONArray()
        if (!hasCalendar(ctx)) return out
        val c = Calendar.getInstance(); c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        val from = c.timeInMillis; val to = from + 2 * 86_400_000L
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
        android.content.ContentUris.appendId(uri, from); android.content.ContentUris.appendId(uri, to)
        try {
            ctx.contentResolver.query(uri.build(), arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.ALL_DAY),
                null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { q ->
                while (q.moveToNext() && out.length() < 20)
                    out.put(JSONObject().put("title", q.getString(0) ?: "Event").put("at", q.getLong(1)).put("allDay", q.getInt(2) == 1))
            }
        } catch (e: Exception) { }
        return out
    }

    // events in any range: [{"id":..,"title":..,"at":ms,"end":ms,"allDay":bool}]
    fun calendarRange(ctx: Context, from: Long, to: Long): JSONArray {
        val out = JSONArray()
        if (!hasCalendar(ctx) || to <= from) return out
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
        android.content.ContentUris.appendId(uri, from); android.content.ContentUris.appendId(uri, to)
        try {
            ctx.contentResolver.query(uri.build(), arrayOf(CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY),
                null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { q ->
                while (q.moveToNext() && out.length() < 400)
                    out.put(JSONObject().put("id", q.getLong(0)).put("title", q.getString(1) ?: "Event").put("at", q.getLong(2)).put("end", q.getLong(3)).put("allDay", q.getInt(4) == 1))
            }
        } catch (e: Exception) { }
        return out
    }

    private fun calWriteOk(ctx: Context) = ctx.checkSelfPermission(android.Manifest.permission.WRITE_CALENDAR) == android.content.pm.PackageManager.PERMISSION_GRANTED && hasCalendar(ctx)

    fun deleteEvent(ctx: Context, id: Long): String {
        if (!calWriteOk(ctx)) return "needs_access"
        return try { if (ctx.contentResolver.delete(android.content.ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), null, null) > 0) "ok" else "failed" } catch (e: Exception) { "failed" }
    }

    fun updateEvent(ctx: Context, id: Long, title: String, startMs: Long, durMin: Int): String {
        if (!calWriteOk(ctx)) return "needs_access"
        return try {
            val v = android.content.ContentValues()
            if (title.isNotBlank()) v.put(CalendarContract.Events.TITLE, title.take(120))
            if (startMs > 0) { v.put(CalendarContract.Events.DTSTART, startMs); v.put(CalendarContract.Events.DTEND, startMs + durMin.coerceIn(5, 1440) * 60_000L); v.put(CalendarContract.Events.EVENT_TIMEZONE, java.util.TimeZone.getDefault().id) }
            if (ctx.contentResolver.update(android.content.ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, id), v, null, null) > 0) "ok" else "failed"
        } catch (e: Exception) { "failed" }
    }

    // the screen right now: is it on, how long this session, and how many of the last 60 minutes it was on
    fun screenNow(ctx: Context): JSONObject {
        val now = System.currentTimeMillis(); val hourStart = now - 3_600_000L
        val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val ev = usm.queryEvents(now - 3 * 3_600_000L, now); val e = UsageEvents.Event()
        var since = -1L; var lastOn = 0L; var lastOff = 0L; var ms = 0L; var first = true
        fun add(a: Long, b: Long) { val x = maxOf(a, hourStart); if (b > x) ms += b - x }
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            if (e.eventType == 15) { since = e.timeStamp; lastOn = e.timeStamp }
            else if (e.eventType == 16) { if (since < 0 && first) add(hourStart, e.timeStamp) else if (since >= 0) add(since, e.timeStamp); since = -1L; lastOff = e.timeStamp }
            first = false
        }
        val on = (ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager).isInteractive
        if (on && since >= 0) add(since, now)
        val session = if (on) (if (lastOn > 0) (now - lastOn) / 60_000 else 0L) else 0L
        return JSONObject().put("on", on).put("sessionMin", session).put("hourMin", ms / 60_000).put("lastOn", lastOn).put("lastOff", lastOff)
    }

    // the last days of the phone: screen minutes per day and a sleep guess (the longest time the screen stayed off overnight), plus the busiest apps
    fun usageDays(ctx: Context, days: Int): JSONObject {
        val now = System.currentTimeMillis()
        val c = Calendar.getInstance(); c.set(Calendar.HOUR_OF_DAY, 0); c.set(Calendar.MINUTE, 0); c.set(Calendar.SECOND, 0); c.set(Calendar.MILLISECOND, 0)
        val today0 = c.timeInMillis; val DAY = 86_400_000L
        val from = today0 - (days.toLong() - 1) * DAY - 12 * 3_600_000L
        val usm = ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        val ev = usm.queryEvents(from, now); val e = UsageEvents.Event()
        val on = ArrayList<LongArray>()           // screen-on intervals [start, end]
        var since = -1L
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            if (e.eventType == 15) { if (since < 0) since = e.timeStamp }
            else if (e.eventType == 16) { if (since < 0) since = from; on.add(longArrayOf(since, e.timeStamp)); since = -1L }
        }
        if (since >= 0) on.add(longArrayOf(since, now))
        val out = JSONArray()
        for (d in days - 1 downTo 0) {
            val s = today0 - d * DAY; val en = minOf(s + DAY, now)
            var ms = 0L
            for (iv in on) { val a = maxOf(iv[0], s); val b = minOf(iv[1], en); if (b > a) ms += b - a }
            // sleep: the longest screen-off gap between 18:00 the evening before and 12:00 that day
            val w0 = s - 6 * 3_600_000L; val w1 = minOf(s + 12 * 3_600_000L, now)
            var best = 0L; var bs = 0L; var be = 0L; var cur = w0
            for (iv in on) {
                if (iv[1] <= w0) continue; if (iv[0] >= w1) break
                val gs = maxOf(cur, w0); val ge = minOf(iv[0], w1)
                if (ge - gs > best) { best = ge - gs; bs = gs; be = ge }
                cur = maxOf(cur, iv[1])
            }
            if (w1 - maxOf(cur, w0) > best && cur < w1) { best = w1 - maxOf(cur, w0); bs = maxOf(cur, w0); be = w1 }
            val o = JSONObject().put("day", s).put("screenMin", ms / 60_000)
            if (best >= 2 * 3_600_000L && w1 >= s + 6 * 3_600_000L) o.put("sleepStart", bs).put("sleepEnd", be).put("sleepMin", best / 60_000)
            out.put(o)
        }
        val apps = JSONArray()
        try {
            val (tot, _) = foreground(ctx, today0 - (days.toLong() - 1) * DAY, now)
            for (x in tot.filter { !skipPkg(ctx, it.key) && it.value >= 120_000 }.entries.sortedByDescending { it.value }.take(6)) apps.put(JSONObject().put("app", label(ctx, x.key)).put("min", x.value / 60_000))
        } catch (ex: Exception) { }
        return JSONObject().put("days", out).put("apps", apps)
    }

    // ---- what she is allowed to do (the switches) ----------------------------------------

    fun flag(ctx: Context, name: String, def: Boolean) = prefs(ctx).getBoolean("flag_$name", def)
    fun setFlag(ctx: Context, name: String, on: Boolean) { prefs(ctx).edit().putBoolean("flag_$name", on).apply() }

    fun access(ctx: Context): JSONObject {
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val listener = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")?.contains(ctx.packageName) == true
        val pw = ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        return JSONObject()
            .put("notif", nm.areNotificationsEnabled())
            .put("usage", hasUsage(ctx)).put("listener", listener).put("dnd", nm.isNotificationPolicyAccessGranted)
            .put("calendar", hasCalendar(ctx) && ctx.checkSelfPermission(android.Manifest.permission.WRITE_CALENDAR) == android.content.pm.PackageManager.PERMISSION_GRANTED).put("location", ctx.checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED).put("battery", pw.isIgnoringBatteryOptimizations(ctx.packageName))
            .put("fullscreen", if (Build.VERSION.SDK_INT >= 34) nm.canUseFullScreenIntent() else true)
    }

    // opens the right Android page for each permission
    fun openAccess(act: android.app.Activity, which: String) {
        val i = when (which) {
            "usage" -> Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
            "listener" -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            "notif" -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, act.packageName)
            "dnd" -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
            "battery" -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + act.packageName))
            "fullscreen" -> if (Build.VERSION.SDK_INT >= 34) Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:" + act.packageName)) else null
            else -> null
        }
        if (which == "calendar") { act.requestPermissions(arrayOf(android.Manifest.permission.READ_CALENDAR, android.Manifest.permission.WRITE_CALENDAR), 31); return }
        if (which == "location") { act.requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION), 32); return }
        if (i != null) try { act.startActivity(i) } catch (e: Exception) { }
    }
}
