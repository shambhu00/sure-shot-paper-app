package com.sureshot.paper

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.webkit.WebView
import android.webkit.WebViewClient
import java.net.HttpURLConnection
import java.net.URL
import android.webkit.JavascriptInterface
import android.content.Context
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

class MainActivity : Activity() {
    private lateinit var web: WebView

    /** Native HTTP so the dashboard can reach the VM without browser CORS/mixed-content limits. */
    inner class Bridge {
        @JavascriptInterface
        fun http(method: String, url: String, key: String, body: String): String {
            return try {
                val c = URL(url).openConnection() as HttpURLConnection
                if (c is HttpsURLConnection) pin(c)
                c.requestMethod = method
                c.connectTimeout = 8000; c.readTimeout = 15000
                c.setRequestProperty("X-Key", key)
                if (method == "POST") {
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/json")
                    c.outputStream.use { it.write(body.toByteArray()) }
                }
                val code = c.responseCode
                val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText() ?: ""
                "{\"code\":$code,\"body\":" + org.json.JSONObject.quote(text) + "}"
            } catch (e: Exception) {
                "{\"code\":0,\"body\":" + org.json.JSONObject.quote(e.message ?: "network error") + "}"
            }
        }
    }

    /** The VM uses its own certificate. Trust exactly that certificate: remembered on first connect, rejected if it ever changes. */
    private fun pin(c: HttpsURLConnection) {
        val prefs = getSharedPreferences("tls", Context.MODE_PRIVATE)
        val tm = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                val fp = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded).joinToString("") { "%02x".format(it) }
                val saved = prefs.getString("pin", null)
                if (saved == null) prefs.edit().putString("pin", fp).apply()
                else if (saved != fp) throw java.security.cert.CertificateException("Server certificate changed - reset in Settings")
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        }
        val ctx = SSLContext.getInstance("TLS"); ctx.init(null, arrayOf(tm), null)
        c.sslSocketFactory = ctx.socketFactory
        c.setHostnameVerifier { _, _ -> true }
    }

    inner class Pins {
        @JavascriptInterface
        fun reset() { getSharedPreferences("tls", Context.MODE_PRIVATE).edit().remove("pin").apply() }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = WebViewClient()
        web.addJavascriptInterface(Bridge(), "Native")
        web.addJavascriptInterface(Pins(), "Pins")
        web.loadUrl("file:///android_asset/index.html")
        setContentView(web)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (web.canGoBack()) web.goBack() else super.onBackPressed() }
}
