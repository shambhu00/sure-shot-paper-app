package com.sureshot.paper

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.Duration

/** Foreground service that turns server events (fills, exits, locks, health, daily summary) into phone notifications,
 *  and warns if the server or engine stops answering during market hours. */
class MonitorService : Service() {
    companion object {
        const val CH_ALERTS = "alerts"
        const val CH_STATUS = "status"
        const val ONGOING_ID = 1

        fun start(ctx: Context) {
            val i = Intent(ctx, MonitorService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        }
        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, MonitorService::class.java)) }

        fun channels(ctx: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val nm = ctx.getSystemService(NotificationManager::class.java)
            val a = NotificationChannel(CH_ALERTS, "Trading alerts", NotificationManager.IMPORTANCE_HIGH)
            a.description = "Fills, exits, risk locks, server health and the daily summary"
            a.enableLights(true); a.lightColor = Color.GREEN; a.enableVibration(true)
            nm.createNotificationChannel(a)
            val s = NotificationChannel(CH_STATUS, "Monitoring", NotificationManager.IMPORTANCE_MIN)
            s.description = "Shows while Sure Shot watches your trades"
            nm.createNotificationChannel(s)
        }
    }

    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private var unreachableSince = 0L
    private var warnedUnreachable = false
    private var warnedStale = false
    private val ist = ZoneId.of("Asia/Kolkata")

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        channels(this)
        val n = ongoing("Watching your trades")
        if (Build.VERSION.SDK_INT >= 34) startForeground(ONGOING_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(ONGOING_ID, n)
        thread = HandlerThread("monitor"); thread.start()
        handler = Handler(thread.looper)
        handler.post(loop)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() { handler.removeCallbacksAndMessages(null); thread.quitSafely(); super.onDestroy() }

    private fun openApp(): PendingIntent {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    @Suppress("DEPRECATION")
    private fun builder(channel: String): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channel) else Notification.Builder(this)

    private fun ongoing(text: String): Notification =
        builder(CH_STATUS).setSmallIcon(R.drawable.ic_stat_notify).setContentTitle("Sure Shot")
            .setContentText(text).setOngoing(true).setContentIntent(openApp()).build()

    private fun alert(id: Int, title: String, body: String, level: String) {
        val color = when (level) { "good" -> Color.rgb(52, 199, 89); "bad" -> Color.rgb(255, 59, 48); else -> Color.rgb(0, 122, 255) }
        @Suppress("DEPRECATION")
        val n = builder(CH_ALERTS).setSmallIcon(R.drawable.ic_stat_notify).setColor(color)
            .setContentTitle(title).setContentText(body).setStyle(Notification.BigTextStyle().bigText(body))
            .setAutoCancel(true).setContentIntent(openApp()).setPriority(Notification.PRIORITY_HIGH).build()
        getSystemService(NotificationManager::class.java).notify(id, n)
    }

    private fun marketHours(): Boolean {
        val t = ZonedDateTime.now(ist)
        if (t.dayOfWeek == DayOfWeek.SATURDAY || t.dayOfWeek == DayOfWeek.SUNDAY) return false
        val m = t.hour * 60 + t.minute
        return m in (9 * 60)..(23 * 60 + 40)      // NSE day session plus the MCX evening session
    }

    private val loop = object : Runnable {
        override fun run() {
            try { check() } catch (_: Exception) {}
            try { snapshot() } catch (_: Exception) {}
            handler.postDelayed(this, if (marketHours()) 5000L else 60000L)
        }
    }

    /** Save everything the app shows before the server sleeps (~23:30-23:40 IST), so the night view works
     *  even if the app was never opened. Also refreshed every 30 min during the day. */
    private fun snapshot() {
        val p = Net.prefs(this)
        val t = ZonedDateTime.now(ist); val m = t.hour * 60 + t.minute
        val last = p.getLong("snap_at", 0L); val now = System.currentTimeMillis()
        val nightWindow = m in (23 * 60 + 28)..(23 * 60 + 40)
        if (!(marketHours() && (now - last > 30 * 60_000 || (nightWindow && now - last > 4 * 60_000)))) return
        val (code, body) = Net.get(this, "/snapshot")
        if (code == 200 && body.length < 3_000_000) p.edit().putString("snap", body).putLong("snap_at", now).apply()
    }

    private fun check() {
        val p = Net.prefs(this)
        if (!p.getBoolean("notify", true)) { stopSelf(); return }
        val last = p.getLong("last_event", -1L)
        val (code, body) = Net.get(this, "/events?after=" + (if (last < 0) 0 else last) + "&limit=50")
        val now = System.currentTimeMillis()
        if (code != 200) {
            if (unreachableSince == 0L) unreachableSince = now
            val tm = ZonedDateTime.now(ist).let { it.hour * 60 + it.minute }
            if (marketHours() && tm < 23 * 60 + 30 && !warnedUnreachable && now - unreachableSince > 60_000) {
                alert(9001, "Can't reach the trading server", "No answer for over a minute. Positions on the server are still managed by its rules; check your connection or the server.", "bad")
                warnedUnreachable = true
            }
            return
        }
        if (warnedUnreachable) alert(9001, "Trading server reachable again", "The app is receiving updates.", "good")
        unreachableSince = 0L; warnedUnreachable = false
        val j = JSONObject(body)
        val events = j.getJSONArray("events")
        if (last < 0) {   // first run: start from now, don't replay history
            p.edit().putLong("last_event", j.getLong("last_id")).apply(); return
        }
        var maxId = last
        val onlyRule = p.getString("arule", "") ?: ""          // "" = every rule
        val summaries = ArrayList<String>()
        var sumGood = true
        for (i in 0 until events.length()) {
            val e = events.getJSONObject(i)
            val id = e.getLong("id"); if (id > maxId) maxId = id
            val kind = e.optString("kind"); val scope = e.optString("scope", "global")
            if (kind == "settings") continue
            if (kind == "summary") { summaries.add(e.optString("title") + " · " + e.optString("body")); if (e.optString("level") == "bad") sumGood = false; continue }
            if (onlyRule.isNotEmpty() && scope != "global" && scope != onlyRule) continue
            alert((id % 8000).toInt() + 100, e.optString("title"), e.optString("body"), e.optString("level"))
        }
        if (summaries.isNotEmpty()) alert(9003, "Today's paper trading summary", summaries.joinToString("\n"), if (sumGood) "good" else "bad")
        if (maxId != last) p.edit().putLong("last_event", maxId).apply()
        // engine heartbeat: the engine writes it every second
        val hb = j.optString("heartbeat", "")
        if (hb.isNotEmpty() && hb != "null" && marketHours()) {
            val age = try {
                val t = java.time.LocalDateTime.parse(hb.take(19), DateTimeFormatter.ISO_LOCAL_DATE_TIME).atZone(ZoneId.of("UTC"))
                Duration.between(t, ZonedDateTime.now(ZoneId.of("UTC"))).seconds
            } catch (_: Exception) { 0L }
            if (age > 60 && !warnedStale) { alert(9002, "Trading engine stopped responding", "No heartbeat for " + age + " s. New trades can't be taken until it's back.", "bad"); warnedStale = true }
            if (age <= 60 && warnedStale) { alert(9002, "Trading engine is back", "Heartbeat received.", "good"); warnedStale = false }
        }
    }
}
