package com.sureshot.paper

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

class MainActivity : Activity() {
    private lateinit var web: WebView
    private val pool = Executors.newFixedThreadPool(4)

    /** The VM uses its own certificate. Trust exactly that certificate: remembered on first connect, rejected if it ever changes. */
    private fun pin(c: HttpsURLConnection) {
        val prefs = getSharedPreferences("tls", Context.MODE_PRIVATE)
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val fp = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded).joinToString("") { "%02x".format(it) }
                val saved = prefs.getString("pin", null)
                if (saved == null) prefs.edit().putString("pin", fp).apply()
                else if (saved != fp) throw java.security.cert.CertificateException("Server certificate changed - tap Save & connect in Settings")
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }
        val ctx = SSLContext.getInstance("TLS"); ctx.init(null, arrayOf(tm), null)
        c.sslSocketFactory = ctx.socketFactory
        c.setHostnameVerifier { _, _ -> true }
    }

    private fun request(method: String, url: String, key: String, body: String): String {
        return try {
            val c = URL(url).openConnection() as HttpURLConnection
            if (c is HttpsURLConnection) pin(c)
            c.requestMethod = method
            c.connectTimeout = 6000; c.readTimeout = 12000
            c.setRequestProperty("X-Key", key)
            if (method == "POST") {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            val code = c.responseCode
            val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
            "{\"code\":$code,\"body\":" + JSONObject.quote(text) + "}"
        } catch (e: Exception) {
            "{\"code\":0,\"body\":" + JSONObject.quote(e.message ?: "network error") + "}"
        }
    }

    inner class Bridge {
        /** Runs off the UI thread and answers through window.__native(id, result), so live updates never freeze the screen. */
        @JavascriptInterface
        fun httpAsync(id: String, method: String, url: String, key: String, body: String) {
            pool.execute {
                val res = request(method, url, key, body)
                web.post { web.evaluateJavascript("window.__native(" + JSONObject.quote(id) + "," + res + ")", null) }
            }
        }

        @JavascriptInterface
        fun isDark(): Boolean =
            (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

        @JavascriptInterface
        fun setBars(dark: Boolean) { runOnUiThread { paintBars(dark) } }

        @JavascriptInterface
        fun resetPin() { getSharedPreferences("tls", Context.MODE_PRIVATE).edit().remove("pin").apply() }
    }

    @Suppress("DEPRECATION")
    private fun paintBars(dark: Boolean) {
        val bg = if (dark) Color.BLACK else Color.parseColor("#F2F2F7")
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
        web.setBackgroundColor(Color.TRANSPARENT)
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.webViewClient = WebViewClient()
        web.addJavascriptInterface(Bridge(), "Native")
        val dark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        paintBars(dark)
        web.setBackgroundColor(if (dark) Color.BLACK else Color.parseColor("#F2F2F7"))
        web.loadUrl("file:///android_asset/index.html")
        setContentView(web)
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
