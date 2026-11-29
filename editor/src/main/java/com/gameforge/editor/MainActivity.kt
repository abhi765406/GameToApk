package com.gameforge.editor

import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.FileProvider
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipFile
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var wv: WebView
    private var game: File? = null
    private var isZip = false
    private var prefix = ""
    private var last: File? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        wv = WebView(this)
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest) = loader.shouldInterceptRequest(r.url)
        }
        wv.settings.javaScriptEnabled = true
        wv.addJavascriptInterface(Bridge(), "Native")
        setContentView(wv)
        wv.loadUrl("https://appassets.androidplatform.net/assets/builder/index.html")
    }

    private fun emit(ev: String, v: Any) {
        val j = if (v is String) JSONObject.quote(v) else v.toString()
        runOnUiThread { wv.evaluateJavascript("window.onNative(${JSONObject.quote(ev)},$j)", null) }
    }

    private fun saveToDownloads(f: File, name: String): String {
        if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)!!
            contentResolver.openOutputStream(uri)!!.use { o -> f.inputStream().use { it.copyTo(o) } }
            return "Downloads/$name"
        }
        val d = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)!!
        f.copyTo(File(d, name), true); return File(d, name).path
    }

    override fun onActivityResult(rc: Int, res: Int, data: Intent?) {
        if (rc != 1 || res != RESULT_OK) return
        val u = data?.data ?: return
        emit("status", "Reading game…")
        thread {
            try {
                var name = "game"
                contentResolver.query(u, null, null, null, null)?.use {
                    if (it.moveToFirst()) { val i = it.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (i >= 0) name = it.getString(i) }
                }
                val f = File(cacheDir, "game.bin")
                contentResolver.openInputStream(u)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
                val zip = name.endsWith(".zip", true)
                var files = 1; var pre = ""
                if (zip) {
                    ZipFile(f).use { z ->
                        val idx = z.entries().asSequence()
                            .filter { !it.isDirectory && !it.name.contains("__MACOSX") && it.name.substringAfterLast('/').equals("index.html", true) }
                            .minByOrNull { it.name.count { c -> c == '/' } }
                            ?: throw Exception("No index.html found in the zip. HTML5 games need an index.html.")
                        pre = idx.name.substring(0, idx.name.length - "index.html".length)
                        files = z.entries().asSequence().count { !it.isDirectory && it.name.startsWith(pre) }
                    }
                } else if (!(name.endsWith(".html", true) || name.endsWith(".htm", true)))
                    throw Exception("Choose a .zip (HTML5 game) or a single .html file")
                game = f; isZip = zip; prefix = pre
                emit("picked", JSONObject().put("name", name).put("files", files).put("size", f.length()))
            } catch (e: Exception) { emit("error", e.message ?: "Could not read file") }
        }
    }

    inner class Bridge {
        @JavascriptInterface fun pickGame() {
            runOnUiThread {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE); type = "*/*"
                    putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/zip", "application/x-zip-compressed", "text/html", "application/octet-stream"))
                }, 1)
            }
        }
        @JavascriptInterface fun build(name: String, pkg: String) {
            val g = game ?: return emit("error", "Choose your game first")
            if (!Regex("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$").matches(pkg))
                return emit("error", "Invalid package name. Use lowercase like com.mystudio.mygame")
            val label = name.trim().ifEmpty { "My Game" }
            thread {
                try {
                    emit("status", "Building APK… (large games take a while)")
                    val tpl = File(cacheDir, "player.apk")
                    assets.open("player.apk").use { i -> tpl.outputStream().use { i.copyTo(it) } }
                    val un = File(cacheDir, "unsigned.apk")
                    ApkTool.buildGame(tpl, un, { ApkTool.patchManifest(it, pkg, label) }, g, isZip, prefix)
                    val safe = label.replace(Regex("[^A-Za-z0-9_-]"), "_")
                    val out = File(cacheDir, "out/$safe.apk")
                    assets.open("sign.p12").use { ApkTool.sign(un, out, it) }
                    last = out
                    val where = saveToDownloads(out, "$safe.apk")
                    emit("built", JSONObject().put("name", "$safe.apk").put("path", where).put("size", out.length()))
                } catch (e: Exception) { emit("error", "Build failed: " + e.message) }
            }
        }
        @JavascriptInterface fun install() {
            runOnUiThread {
                val f = last ?: return@runOnUiThread
                if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                    startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))); return@runOnUiThread
                }
                val u = FileProvider.getUriForFile(this@MainActivity, "$packageName.fp", f)
                startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}
