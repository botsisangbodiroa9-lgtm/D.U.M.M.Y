package com.dummy.home

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// Her eyes and hands on the screen. She only works inside apps you allowed, never touches password fields,
// and every action is checked here, on the phone, whatever the page asks for.
class ScreenService : AccessibilityService() {
    override fun onServiceConnected() { instance = this }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onUnbind(i: android.content.Intent?): Boolean { if (instance === this) instance = null; return super.onUnbind(i) }

    companion object {
        @Volatile var instance: ScreenService? = null
        private val NEVER = listOf("bank", "wallet", "pay", "finance", "authenticator", "password", "vault", "keepass", "lastpass", "bitwarden")

        private val RISKY = Regex("\\b(send|post|pay|buy|purchase|delete|remove|erase|confirm|submit|transfer|order|checkout|publish|share|subscribe|install|uninstall|clear|reset|sign out|log out|tweet|reply|forward|donate|accept|agree|allow|grant|call|dial|withdraw|book|reserve)\\b")
        fun enabled() = instance != null

        fun allowed(ctx: Context): Set<String> = try {
            val a = JSONArray(ctx.getSharedPreferences("dummy", Context.MODE_PRIVATE).getString("screenApps", "[]"))
            (0 until a.length()).map { a.getString(it) }.toSet()
        } catch (e: Exception) { emptySet() }

        private fun ok(ctx: Context, pkg: String?): Boolean {
            if (pkg == null) return false
            if (NEVER.any { pkg.lowercase().contains(it) }) return false
            return pkg == ctx.packageName || allowed(ctx).contains(pkg)
        }

        fun back() { instance?.performGlobalAction(GLOBAL_ACTION_BACK) }

        // inside the phone's own Internet panel only: find the mobile-data (or Wi-Fi) switch and set it. Returns done / already / notfound.
        fun setSwitch(kind: String, on: Boolean): String {
            val s = instance ?: return "notfound"
            val root = s.rootInActiveWindow ?: return "notfound"
            val pkg = root.packageName?.toString() ?: return "notfound"
            if (!(pkg.contains("settings") || pkg.contains("systemui"))) return "notfound"
            val want = if (kind == "wifi") Regex("wi-?fi|wireless") else Regex("mobile data|cellular|mobile network|sim|data")
            val never = if (kind == "wifi") Regex("^$") else Regex("wi-?fi|airplane|flight|hotspot|bluetooth|saver")
            fun texts(n: AccessibilityNodeInfo?, out: StringBuilder, d: Int) {
                if (n == null || d > 6) return
                n.text?.let { out.append(it).append(' ') }; n.contentDescription?.let { out.append(it).append(' ') }
                for (i in 0 until n.childCount) texts(n.getChild(i), out, d + 1)
            }
            var hit: AccessibilityNodeInfo? = null
            fun walk(n: AccessibilityNodeInfo?) {
                if (n == null || hit != null) return
                if (n.isCheckable || (n.className?.toString() ?: "").contains("Switch")) {
                    var p: AccessibilityNodeInfo? = n; var label = ""
                    for (k in 0..2) { p = p?.parent ?: break; val b = StringBuilder(); texts(p, b, 0); label = b.toString().lowercase(); if (label.isNotBlank()) break }
                    if (want.containsMatchIn(label) && !never.containsMatchIn(label)) { hit = n; return }
                }
                for (i in 0 until n.childCount) walk(n.getChild(i))
            }
            walk(root)
            val sw = hit ?: return "notfound"
            if (sw.isChecked == on) return "already"
            var c: AccessibilityNodeInfo? = sw
            while (c != null && !c.isClickable) c = c.parent
            return if (c != null && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) "done" else "notfound"
        }

        // what is on the screen now, as short lines she can read
        fun dump(ctx: Context): String {
            val s = instance ?: return JSONObject().put("error", "Screen control is not switched on.").toString()
            val root = s.rootInActiveWindow ?: return JSONObject().put("error", "I cannot see anything on the screen right now.").toString()
            val pkg = root.packageName?.toString()
            if (!ok(ctx, pkg)) return JSONObject().put("pkg", pkg).put("blocked", true).put("error", "That app is not one you allowed me to use.").toString()
            val out = JSONArray()
            fun walk(n: AccessibilityNodeInfo?, depth: Int) {
                if (n == null || out.length() >= 140 || depth > 30) return
                if (n.isVisibleToUser) {
                    val t = (n.text?.toString() ?: "").take(90); val d = (n.contentDescription?.toString() ?: "").take(90)
                    val interesting = t.isNotEmpty() || d.isNotEmpty() || n.isClickable || n.isEditable || n.isScrollable
                    if (interesting && !n.isPassword) {
                        val r = Rect(); n.getBoundsInScreen(r)
                        out.put(JSONObject().put("i", out.length()).put("t", t).put("d", d).put("click", n.isClickable).put("edit", n.isEditable).put("scroll", n.isScrollable)
                            .put("x", r.centerX()).put("y", r.centerY()))
                    }
                }
                for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
            }
            walk(root, 0)
            val dm = ctx.resources.displayMetrics
            return JSONObject().put("pkg", pkg).put("w", dm.widthPixels).put("h", dm.heightPixels).put("items", out).toString()
        }

        // one action: {"a":"tap","t":"text"} | tapxy x,y | swipe dir | scroll dir | type text | back | home | recents
        fun act(ctx: Context, spec: String): String {
            val s = instance ?: return "Screen control is not switched on."
            val j = try { JSONObject(spec) } catch (e: Exception) { return "I did not understand that action." }
            val a = j.optString("a")
            if (a == "home") return if (s.performGlobalAction(GLOBAL_ACTION_HOME)) "ok" else "failed"
            if (a == "recents") return if (s.performGlobalAction(GLOBAL_ACTION_RECENTS)) "ok" else "failed"
            val root = s.rootInActiveWindow ?: return "I cannot see the screen."
            val pkg = root.packageName?.toString()
            if (!ok(ctx, pkg)) return "blocked: " + pkg
            // anything that sends, pays, posts or deletes needs the PIN, checked here and not in the page
            val risky = a == "tapxy" || (a == "tap" && RISKY.containsMatchIn(j.optString("t").lowercase())) || j.optBoolean("risky")
            if (risky && !PinGate.valid()) return if (PinGate.has(ctx)) "needs pin" else "no pin set"
            when (a) {
                "back" -> return if (s.performGlobalAction(GLOBAL_ACTION_BACK)) "ok" else "failed"
                "tap" -> {
                    val want = j.optString("t").trim()
                    if (want.isEmpty()) return "no target"
                    val hit = find(root, want.lowercase()) ?: return "not found: " + want
                    var n: AccessibilityNodeInfo? = hit
                    while (n != null && !n.isClickable) n = n.parent
                    if (n != null && n.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "ok"
                    val r = Rect(); hit.getBoundsInScreen(r); return if (gesture(s, r.centerX().toFloat(), r.centerY().toFloat(), r.centerX().toFloat(), r.centerY().toFloat(), 60)) "ok" else "failed"
                }
                "tapxy" -> return if (gesture(s, j.optDouble("x").toFloat(), j.optDouble("y").toFloat(), j.optDouble("x").toFloat(), j.optDouble("y").toFloat(), 60)) "ok" else "failed"
                "swipe", "scroll" -> {
                    val dm = ctx.resources.displayMetrics; val w = dm.widthPixels.toFloat(); val h = dm.heightPixels.toFloat()
                    val dir = j.optString("dir", "up")                 // "up" = finger moves up = the page scrolls down
                    val (x1, y1, x2, y2) = when (dir) {
                        "down" -> listOf(w * .5f, h * .3f, w * .5f, h * .75f)
                        "left" -> listOf(w * .8f, h * .5f, w * .2f, h * .5f)
                        "right" -> listOf(w * .2f, h * .5f, w * .8f, h * .5f)
                        else -> listOf(w * .5f, h * .75f, w * .5f, h * .3f)
                    }
                    return if (gesture(s, x1, y1, x2, y2, 320)) "ok" else "failed"
                }
                "type" -> {
                    val f = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: firstEditable(root) ?: return "no text box"
                    if (f.isPassword) return "blocked: password box"
                    val b = Bundle(); b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, j.optString("text"))
                    return if (f.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b)) "ok" else "failed"
                }
            }
            return "unknown action"
        }

        private fun find(n: AccessibilityNodeInfo?, w: String): AccessibilityNodeInfo? {
            if (n == null) return null
            if (n.isVisibleToUser && !n.isPassword) {
                val t = (n.text?.toString() ?: "").lowercase(); val d = (n.contentDescription?.toString() ?: "").lowercase()
                if (t == w || d == w) return n
            }
            for (i in 0 until n.childCount) find(n.getChild(i), w)?.let { return it }
            if (n.isVisibleToUser && !n.isPassword) {
                val t = (n.text?.toString() ?: "").lowercase(); val d = (n.contentDescription?.toString() ?: "").lowercase()
                if (t.contains(w) || d.contains(w)) return n
            }
            return null
        }

        private fun firstEditable(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            if (n.isEditable && n.isVisibleToUser) return n
            for (i in 0 until n.childCount) firstEditable(n.getChild(i))?.let { return it }
            return null
        }

        private fun gesture(s: AccessibilityService, x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean {
            val p = Path().apply { moveTo(x1, y1); if (x1 != x2 || y1 != y2) lineTo(x2, y2) else lineTo(x1 + 1, y1) }
            val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, ms)).build()
            val latch = CountDownLatch(1); var done = false
            val ok = s.dispatchGesture(g, object : AccessibilityService.GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { done = true; latch.countDown() }
                override fun onCancelled(d: GestureDescription?) { latch.countDown() }
            }, null)
            if (!ok) return false
            latch.await(2, TimeUnit.SECONDS)
            return done
        }
    }
}
