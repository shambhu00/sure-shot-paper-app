package com.sureshot.paper

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.provider.Settings
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private lateinit var web: WebView
    private lateinit var frame: android.widget.FrameLayout
    @Volatile private var streamGen = 0
    private val pool = Executors.newFixedThreadPool(4)

    inner class Bridge {
        /** Runs off the UI thread and answers through window.__native(id, result), so live updates never freeze the screen. */
        @JavascriptInterface
        fun httpAsync(id: String, method: String, url: String, key: String, body: String) {
            pool.execute {
                val res = Net.request(this@MainActivity, method, url, key, body)
                web.post { web.evaluateJavascript("window.__native(" + JSONObject.quote(id) + "," + res + ")", null) }
            }
        }

        @JavascriptInterface
        fun isDark(): Boolean =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

        @JavascriptInterface
        fun setBars(dark: Boolean) { runOnUiThread { paintBars(dark) } }

        @JavascriptInterface
        fun resetPin() { Net.resetPin(this@MainActivity) }

        /** Server address and key for the background notification service. */
        @JavascriptInterface
        fun saveConfig(url: String, key: String) {
            Net.prefs(this@MainActivity).edit().putString("srv", url).putString("key", key).apply()
            runOnUiThread { syncMonitor() }
        }

        @JavascriptInterface
        fun setNotify(on: Boolean) {
            Net.prefs(this@MainActivity).edit().putBoolean("notify", on).apply()
            runOnUiThread { if (on) askNotifPermission(); syncMonitor() }
        }

        /** Live push: one long connection to /stream; every line of data is handed to the page as it arrives. */
        @JavascriptInterface
        fun streamStart(url: String, key: String) {
            val gen = ++streamGen
            Thread {
                while (gen == streamGen) {
                    try {
                        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                        if (c is javax.net.ssl.HttpsURLConnection) Net.pin(this@MainActivity, c)
                        c.connectTimeout = 6000; c.readTimeout = 25000
                        c.setRequestProperty("X-Key", key); c.setRequestProperty("Accept", "text/event-stream")
                        if (c.responseCode == 200) {
                            c.inputStream.bufferedReader().use { r ->
                                while (gen == streamGen) {
                                    val line = r.readLine() ?: break
                                    if (line.startsWith("data: ")) {
                                        val js = org.json.JSONObject.quote(line.substring(6))
                                        runOnUiThread { web.evaluateJavascript("window.__push && window.__push($js)", null) }
                                    }
                                }
                            }
                        }
                        c.disconnect()
                    } catch (_: Exception) {}
                    if (gen == streamGen) try { Thread.sleep(2000) } catch (_: Exception) {}
                }
            }.start()
        }

        @JavascriptInterface
        fun streamStop() { streamGen++ }

        @JavascriptInterface
        fun snapshot(): String = Net.prefs(this@MainActivity).getString("snap", "") ?: ""

        @JavascriptInterface
        fun version(): String = try { "v" + packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "" }

        /** Which rule's trade alerts to show ("" = all rules). */
        @JavascriptInterface
        fun setAlertRule(rule: String) { Net.prefs(this@MainActivity).edit().putString("arule", rule).apply() }

        @JavascriptInterface
        fun notifyState(): String {
            val on = Net.prefs(this@MainActivity).getBoolean("notify", true)
            val allowed = if (Build.VERSION.SDK_INT >= 33) checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                          else getSystemService(NotificationManager::class.java).areNotificationsEnabled()
            return "{\"on\":$on,\"allowed\":$allowed}"
        }

        @JavascriptInterface
        fun openNotifSettings() {
            runOnUiThread {
                val i = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                startActivity(i)
            }
        }
    }

    private fun askNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 7)
    }

    private fun syncMonitor() {
        val p = Net.prefs(this)
        if (p.getBoolean("notify", true) && !p.getString("key", "").isNullOrEmpty()) {
            try { MonitorService.start(this) } catch (_: Exception) {}
        } else MonitorService.stop(this)
    }

    @Suppress("DEPRECATION")
    private fun paintBars(dark: Boolean) {
        val bg = if (dark) Color.BLACK else Color.parseColor("#F2F2F7")
        if (::frame.isInitialized) frame.setBackgroundColor(bg)
        window.statusBarColor = bg
        window.navigationBarColor = bg
        var flags = window.decorView.systemUiVisibility
        flags = if (dark) flags and View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv() else flags or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        if (Build.VERSION.SDK_INT >= 26) {
            flags = if (dark) flags and View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv() else flags or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        window.decorView.systemUiVisibility = flags
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        if (Build.VERSION.SDK_INT >= 23) web.settings.offscreenPreRaster = true   // smoother scrolling: tiles are drawn before they scroll in
        web.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        web.isVerticalScrollBarEnabled = false
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.webViewClient = WebViewClient()
        web.addJavascriptInterface(Bridge(), "Native")
        val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        paintBars(dark)
        web.setBackgroundColor(if (dark) Color.BLACK else Color.parseColor("#F2F2F7"))
        web.loadUrl("file:///android_asset/index.html")
        // Android 15 draws apps under the status and navigation bars: pad the page so nothing hides beneath them.
        frame = android.widget.FrameLayout(this)
        frame.setBackgroundColor(if (dark) Color.BLACK else Color.parseColor("#F2F2F7"))
        frame.addView(web, android.widget.FrameLayout.LayoutParams(-1, -1))
        frame.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                v.setPadding(i.left, i.top, i.right, i.bottom)
            } else {
                @Suppress("DEPRECATION")
                v.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        setContentView(frame)
        MonitorService.channels(this)
        if (Net.prefs(this).getBoolean("notify", true)) askNotifPermission()
        syncMonitor()
    }

    override fun onResume() { super.onResume(); web.evaluateJavascript("window.__resume && window.__resume()", null) }
    override fun onPause() { super.onPause(); web.evaluateJavascript("window.__pause && window.__pause()", null) }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("window.__back ? window.__back() : false") { handled ->
            if (handled != "true") super.onBackPressed()
        }
    }
}
