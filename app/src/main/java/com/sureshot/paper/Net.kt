package com.sureshot.paper

import android.content.Context
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** Shared HTTPS client for the app and the background monitor. Trusts exactly the server's own certificate
 *  (remembered on first connect, refused if it ever changes). */
object Net {
    fun prefs(ctx: Context) = ctx.getSharedPreferences("cfg", Context.MODE_PRIVATE)

    @Volatile private var factory: javax.net.ssl.SSLSocketFactory? = null

    /** One SSL context for the whole app, so connections are reused (keep-alive) instead of a new handshake per request. */
    private fun pin(ctx: Context, c: HttpsURLConnection) {
        val f = factory ?: synchronized(this) {
            factory ?: run {
                val tls = ctx.applicationContext.getSharedPreferences("tls", Context.MODE_PRIVATE)
                val tm = object : X509TrustManager {
                    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
                    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                        val fp = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded).joinToString("") { "%02x".format(it) }
                        val saved = tls.getString("pin", null)
                        if (saved == null) tls.edit().putString("pin", fp).apply()
                        else if (saved != fp) throw java.security.cert.CertificateException("Server certificate changed - tap Save & Connect in Settings")
                    }
                    override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
                }
                val sc = SSLContext.getInstance("TLS"); sc.init(null, arrayOf(tm), null)
                sc.socketFactory.also { factory = it }
            }
        }
        c.sslSocketFactory = f
        c.setHostnameVerifier { _, _ -> true }
    }

    fun resetPin(ctx: Context) { ctx.getSharedPreferences("tls", Context.MODE_PRIVATE).edit().remove("pin").apply(); factory = null }

    /** Returns {"code":int,"body":string}; code 0 means the server could not be reached. */
    fun request(ctx: Context, method: String, url: String, key: String, body: String): String {
        return try {
            val c = URL(url).openConnection() as HttpURLConnection
            if (c is HttpsURLConnection) pin(ctx, c)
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

    fun get(ctx: Context, path: String): Pair<Int, String> {
        val p = prefs(ctx)
        val url = (p.getString("srv", "") ?: "").trimEnd('/')
        val key = p.getString("key", "") ?: ""
        if (url.isEmpty() || key.isEmpty()) return Pair(0, "not configured")
        val r = JSONObject(request(ctx, "GET", url + path, key, ""))
        return Pair(r.getInt("code"), r.getString("body"))
    }
}
