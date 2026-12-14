package com.sureshot.paper

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.webkit.WebView
import android.webkit.WebViewClient
import java.net.HttpURLConnection
import java.net.URL
import android.webkit.JavascriptInterface

class MainActivity : Activity() {
    private lateinit var web: WebView

    /** Native HTTP so the dashboard can reach the VM without browser CORS/mixed-content limits. */
    inner class Bridge {
        @JavascriptInterface
        fun http(method: String, url: String, key: String, body: String): String {
            return try {
                val c = URL(url).openConnection() as HttpURLConnection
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

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = WebViewClient()
        web.addJavascriptInterface(Bridge(), "Native")
        web.loadUrl("file:///android_asset/index.html")
        setContentView(web)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (web.canGoBack()) web.goBack() else super.onBackPressed() }
}
