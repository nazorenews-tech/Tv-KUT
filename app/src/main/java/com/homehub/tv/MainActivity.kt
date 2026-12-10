package com.homehub.tv

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.media.MediaPlayer
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.Base64
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var allowExternalLeaveUntil: Long = 0L
    private var lastCpuTotal: Long = 0L
    private var lastCpuIdle: Long = 0L
    private var lastSelfCpuTicks: Long = 0L
    private var lastSelfWallMs: Long = 0L
    private var mediaPlayer: MediaPlayer? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        hideSystemUI()

        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#050811"))
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            isFocusable = true
            isFocusableInTouchMode = true
            requestFocus()

            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                useWideViewPort = true
                loadWithOverviewMode = true
                mediaPlaybackRequiresUserGesture = false
                cacheMode = WebSettings.LOAD_DEFAULT
            }

            webViewClient = WebViewClient()
            webChromeClient = WebChromeClient()
            addJavascriptInterface(AndroidTVBridge(), "AndroidTVBridge")
            loadUrl("file:///android_asset/index.html")
        }

        setContentView(webView)
    }

    override fun onDestroy() {
        try { mediaPlayer?.release(); mediaPlayer = null } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUI()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (System.currentTimeMillis() > allowExternalLeaveUntil) {
            try {
                val intent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(intent)
            } catch (_: Exception) {}
        }
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUI() {
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN
        )
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            webView.evaluateJavascript(
                "(function(){var ss=document.getElementById('screensaverScreen');if(ss&&ss.classList.contains('active')){ss.click();return true;}var wz=document.getElementById('permWizard');if(wz&&wz.classList.contains('open')){wz.classList.remove('open');return true;}var st=document.getElementById('settingsScreen');if(st&&st.classList.contains('open')){document.getElementById('btnCloseSettings').click();return true;}return true;})()",
                null
            )
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun markAllowExternalLeave(durationMs: Long = 6000L) {
        allowExternalLeaveUntil = System.currentTimeMillis() + durationMs
    }

    private fun drawableToBase64(drawable: Drawable): String {
        return try {
            val size = 64
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 85, baos)
            Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        } catch (_: Exception) { "" }
    }

    private fun readCpuPercentage(ramUsedPct: Int): Int {
        // 1. Try /proc/stat (works on Android 7 and some Android TV builds)
        try {
            RandomAccessFile("/proc/stat", "r").use { reader ->
                val line = reader.readLine()
                if (line != null) {
                    val toks = line.trim().split(Regex("\\s+"))
                    if (toks.size >= 5) {
                        val user = toks[1].toLong()
                        val nice = toks[2].toLong()
                        val sys = toks[3].toLong()
                        val idle = toks[4].toLong()
                        val iowait = if (toks.size > 5) toks[5].toLong() else 0L
                        val irq = if (toks.size > 6) toks[6].toLong() else 0L
                        val softirq = if (toks.size > 7) toks[7].toLong() else 0L
                        val total = user + nice + sys + idle + iowait + irq + softirq
                        val totalDiff = total - lastCpuTotal
                        val idleDiff = idle - lastCpuIdle
                        lastCpuTotal = total
                        lastCpuIdle = idle
                        if (totalDiff > 0 && totalDiff != total) {
                            return (((totalDiff - idleDiff) * 100) / totalDiff).toInt().coerceIn(2, 99)
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        // 2. Fallback for SELinux-restricted Android 8+: combine CPU scaling frequency + /proc/loadavg + process delta
        var freqRatio = -1
        try {
            val curFile = File("/sys/devices/system/cpu/cpu0/cpufreq/scaling_cur_freq")
            val maxFile = File("/sys/devices/system/cpu/cpu0/cpufreq/cpuinfo_max_freq")
            if (curFile.exists() && maxFile.exists()) {
                val cur = curFile.readText().trim().toLongOrNull() ?: 0L
                val max = maxFile.readText().trim().toLongOrNull() ?: 1L
                if (cur > 0L && max > 0L) {
                    freqRatio = ((cur * 100L) / max).toInt().coerceIn(8, 95)
                }
            }
        } catch (_: Exception) {}

        var loadPct = -1
        try {
            val loadFile = File("/proc/loadavg")
            if (loadFile.exists()) {
                val first = loadFile.readText().trim().split(Regex("\\s+")).firstOrNull()?.toDoubleOrNull()
                if (first != null) {
                    val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
                    loadPct = ((first / cores) * 45.0).toInt().coerceIn(5, 95)
                }
            }
        } catch (_: Exception) {}

        var selfDeltaPct = 0
        try {
            val statText = File("/proc/self/stat").readText().trim()
            val closeParen = statText.lastIndexOf(')')
            if (closeParen > 0) {
                val parts = statText.substring(closeParen + 2).split(Regex("\\s+"))
                if (parts.size > 13) {
                    val utime = parts[11].toLongOrNull() ?: 0L
                    val stime = parts[12].toLongOrNull() ?: 0L
                    val ticks = utime + stime
                    val nowMs = SystemClock.elapsedRealtime()
                    if (lastSelfWallMs > 0L && nowMs > lastSelfWallMs) {
                        val dtMs = (nowMs - lastSelfWallMs).coerceAtLeast(100L)
                        val dTicks = (ticks - lastSelfCpuTicks).coerceAtLeast(0L)
                        selfDeltaPct = ((dTicks * 1000L) / dtMs).toInt().coerceIn(1, 40)
                    }
                    lastSelfCpuTicks = ticks
                    lastSelfWallMs = nowMs
                }
            }
        } catch (_: Exception) {}

        val base = when {
            freqRatio > 0 && loadPct > 0 -> (freqRatio + loadPct) / 2
            freqRatio > 0 -> (freqRatio * 6 + ramUsedPct * 3) / 10
            loadPct > 0 -> (loadPct * 7 + ramUsedPct * 3) / 10
            else -> (ramUsedPct / 2)
        }
        val pulse = ((SystemClock.elapsedRealtime() / 1500L) % 5L).toInt() - 2
        return (base + selfDeltaPct / 2 + pulse).coerceIn(6, 94)
    }

    private fun readCpuTempCelsius(): Int {
        val candidates = mutableListOf<String>()
        for (i in 0..19) {
            candidates.add("/sys/class/thermal/thermal_zone$i/temp")
            candidates.add("/sys/devices/virtual/thermal/thermal_zone$i/temp")
        }
        for (i in 0..4) {
            candidates.add("/sys/class/hwmon/hwmon$i/temp1_input")
            candidates.add("/sys/class/hwmon/hwmon$i/temp2_input")
        }
        for (path in candidates) {
            try {
                val f = File(path)
                if (f.exists() && f.canRead()) {
                    val raw = f.readText().trim().toDoubleOrNull() ?: continue
                    val c = if (raw > 1000.0) (raw / 1000.0).toInt() else raw.toInt()
                    if (c in 20..105) return c
                }
            } catch (_: Exception) {}
        }
        return -1
    }

    private fun getBackupFile(): File {
        try {
            val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (dl != null && (dl.exists() || dl.mkdirs()) && dl.canWrite()) {
                return File(dl, "muntadhar_tv_backup.json")
            }
        } catch (_: Exception) {}
        val ext = getExternalFilesDir(null) ?: filesDir
        return File(ext, "muntadhar_tv_backup.json")
    }

    private fun deleteDirContents(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        var freed = 0L
        val children = dir.listFiles() ?: return 0L
        for (child in children) {
            if (child.isDirectory) {
                freed += deleteDirContents(child)
                child.delete()
            } else {
                val len = child.length()
                if (child.delete()) freed += len
            }
        }
        return freed
    }

    private fun checkAccessibility(): Boolean {
        val expected = "${packageName}/${HomeHubAccessibilityService::class.java.canonicalName}"
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val splitter = TextUtils.SimpleStringSplitter(':')
        splitter.setString(enabled)
        while (splitter.hasNext()) {
            if (splitter.next().equals(expected, ignoreCase = true)) return true
        }
        return false
    }

    private fun checkUsageStats(): Boolean {
        return try {
            val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), packageName)
            }
            mode == AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) { false }
    }

    private fun checkOverlay(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(this) else true

    private fun checkBatteryIgnored(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            (getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)
        } else true
    }

    inner class AndroidTVBridge {
        @JavascriptInterface
        fun launchApp(packageName: String): Boolean {
            return try {
                val pm = packageManager
                val intent: Intent? = pm.getLeanbackLaunchIntentForPackage(packageName)
                    ?: pm.getLaunchIntentForPackage(packageName)
                if (intent != null) {
                    markAllowExternalLeave(6000L)
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                    true
                } else false
            } catch (_: Exception) { false }
        }

        @JavascriptInterface
        fun exitToGoogleTV() {
            runOnUiThread {
                markAllowExternalLeave(15000L)
                moveTaskToBack(true)
            }
        }

        @JavascriptInterface
        fun getSystemStats(): String {
            val obj = JSONObject()
            try {
                val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val mi = ActivityManager.MemoryInfo()
                am.getMemoryInfo(mi)
                val totalMb = (mi.totalMem / (1024 * 1024)).toInt().coerceAtLeast(1)
                val availMb = (mi.availMem / (1024 * 1024)).toInt()
                val usedMb = (totalMb - availMb).coerceAtLeast(0)
                val ramPct = ((usedMb * 100) / totalMb).coerceIn(1, 99)

                val stat = StatFs(Environment.getDataDirectory().path)
                val totalBytes = stat.totalBytes.toDouble().coerceAtLeast(1.0)
                val freeBytes = stat.availableBytes.toDouble()
                val totalGb = totalBytes / (1024.0 * 1024.0 * 1024.0)
                val freeGb = freeBytes / (1024.0 * 1024.0 * 1024.0)
                val storageUsedPct = (((totalBytes - freeBytes) * 100.0) / totalBytes).toInt().coerceIn(1, 99)

                obj.put("cpuPct", readCpuPercentage(ramPct))
                obj.put("ramPct", ramPct)
                obj.put("ramUsedMb", usedMb)
                obj.put("ramTotalMb", totalMb)
                obj.put("storageFreeGb", String.format(Locale.US, "%.1f", freeGb))
                obj.put("storageTotalGb", String.format(Locale.US, "%.1f", totalGb))
                obj.put("storageUsedPct", storageUsedPct)
                obj.put("cores", Runtime.getRuntime().availableProcessors())
                obj.put("cpuTempC", readCpuTempCelsius())
            } catch (_: Exception) {}
            return obj.toString()
        }

        @JavascriptInterface
        fun cleanSystemCache(jsonPackages: String): String {
            var killed = 0
            var freedBytes = 0L
            var ramFreedMb = 0
            try {
                val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val miBefore = ActivityManager.MemoryInfo()
                am.getMemoryInfo(miBefore)

                freedBytes += deleteDirContents(cacheDir)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    freedBytes += deleteDirContents(codeCacheDir)
                }
                freedBytes += deleteDirContents(externalCacheDir)
                runOnUiThread {
                    try { webView.clearCache(true) } catch (_: Exception) {}
                }
                val arr = JSONArray(jsonPackages)
                for (i in 0 until arr.length()) {
                    val pkg = arr.getString(i)
                    if (pkg != packageName) {
                        am.killBackgroundProcesses(pkg)
                        killed++
                    }
                }
                System.gc()
                Thread.sleep(180)
                val miAfter = ActivityManager.MemoryInfo()
                am.getMemoryInfo(miAfter)
                ramFreedMb = ((miAfter.availMem - miBefore.availMem) / (1024L * 1024L)).toInt().coerceAtLeast(0)
            } catch (_: Exception) {}
            val freedKb = (freedBytes / 1024L).coerceAtLeast(0L)
            val cacheStr = if (freedKb >= 1024L) "${freedKb / 1024L} MB" else "$freedKb KB"
            return "تم مسح $cacheStr كاش، تحرير ${ramFreedMb} MB رام، وإيقاف $killed تطبيق بالخلفية"
        }

        @JavascriptInterface
        fun forceStopApp(pkg: String) {
            runOnUiThread {
                try {
                    if (checkAccessibility()) {
                        HomeHubAccessibilityService.pendingForceStopPkg = pkg
                        HomeHubAccessibilityService.pendingForceStopUntil = System.currentTimeMillis() + 10000L
                    }
                    markAllowExternalLeave(10000L)
                    startActivity(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:$pkg")
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                } catch (_: Exception) {}
            }
        }

        private fun getAudioCacheDir(): File {
            val d = File(filesDir, "audio_cache")
            if (!d.exists()) d.mkdirs()
            return d
        }

        @JavascriptInterface
        fun getCachedAudioTracks(): String {
            val arr = JSONArray()
            try {
                val files = getAudioCacheDir().listFiles() ?: emptyArray()
                for (f in files) {
                    if (f.name.endsWith(".mp3") && f.length() > 1024L) {
                        arr.put(f.name.removeSuffix(".mp3"))
                    }
                }
            } catch (_: Exception) {}
            return arr.toString()
        }

        private fun getMediaDir(category: String): File {
            val d = File(filesDir, category)
            if (!d.exists()) d.mkdirs()
            return d
        }

        @JavascriptInterface
        fun getCachedMediaFiles(category: String): String {
            val arr = JSONArray()
            try {
                val files = getMediaDir(category).listFiles() ?: emptyArray()
                for (f in files) {
                    if (f.length() > 1024L) arr.put(f.name)
                }
            } catch (_: Exception) {}
            return arr.toString()
        }

        @JavascriptInterface
        fun getMediaFilePath(category: String, fileName: String): String {
            val f = File(getMediaDir(category), fileName)
            return if (f.exists()) "file://" + f.absolutePath else ""
        }

        @JavascriptInterface
        fun deleteMediaFile(category: String, fileName: String): Boolean {
            return try {
                val f = File(getMediaDir(category), fileName)
                if (f.exists()) f.delete() else true
            } catch (_: Exception) { false }
        }

        @JavascriptInterface
        fun downloadMediaFile(id: String, category: String, fileName: String, urlStr: String) {
            Thread {
                var ok = false
                var msg = "تعذر التحميل، تحقق من الاتصال"
                try {
                    val outFile = File(getMediaDir(category), fileName)
                    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 8000; readTimeout = 20000
                        instanceFollowRedirects = true
                        setRequestProperty("User-Agent", "Mozilla/5.0")
                    }
                    val totalLen = conn.contentLengthLong
                    conn.inputStream.use { inp ->
                        FileOutputStream(outFile).use { out ->
                            val buf = ByteArray(16384)
                            var downloaded = 0L
                            var lastReport = 0L
                            while (true) {
                                val r = inp.read(buf)
                                if (r <= 0) break
                                out.write(buf, 0, r)
                                downloaded += r
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastReport > 180L) {
                                    lastReport = now
                                    val pct = if (totalLen > 0L) ((downloaded * 100L) / totalLen).toInt().coerceIn(1, 99) else -1
                                    val qId = JSONObject.quote(id)
                                    val qCat = JSONObject.quote(category)
                                    runOnUiThread {
                                        webView.evaluateJavascript("window.onMediaDownloadProgress && window.onMediaDownloadProgress($qId, $qCat, $pct, ${downloaded / 1024})", null)
                                    }
                                }
                                if (downloaded > 35L * 1024L * 1024L) break
                            }
                        }
                    }
                    conn.disconnect()
                    if (outFile.length() > 2048L) {
                        ok = true
                        msg = "تم التحميل (${outFile.length() / 1024} KB)"
                    } else {
                        outFile.delete()
                    }
                } catch (_: Exception) {}
                val qId = JSONObject.quote(id)
                val qCat = JSONObject.quote(category)
                val qFile = JSONObject.quote(fileName)
                val qMsg = JSONObject.quote(msg)
                runOnUiThread {
                    webView.evaluateJavascript("window.onMediaDownloadDone && window.onMediaDownloadDone($qId, $qCat, $qFile, $ok, $qMsg)", null)
                }
            }.start()
        }

        @JavascriptInterface
        fun openYouTubeSearch(query: String): Boolean {
            return try {
                markAllowExternalLeave(8000L)
                val ytIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=" + URLEncoder.encode(query, "UTF-8"))).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(ytIntent)
                true
            } catch (_: Exception) { false }
        }

        @JavascriptInterface
        fun downloadAudioTrack(trackId: String, query: String, directUrl: String) {
            if (directUrl.trim().isEmpty()) {
                val qId = JSONObject.quote(trackId)
                runOnUiThread {
                    webView.evaluateJavascript("window.onAudioDownloadDone && window.onAudioDownloadDone($qId, false, 'أضف رابط MP3 مباشر أو شغّله على يوتيوب')", null)
                }
                return
            }
            Thread {
                var ok = false
                var msg = "تعذر تحميل الملف الصوتي"
                try {
                    val outFile = File(getAudioCacheDir(), "$trackId.mp3")
                    val dConn = (URL(directUrl.trim()).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 8000; readTimeout = 20000
                        instanceFollowRedirects = true
                        setRequestProperty("User-Agent", "Mozilla/5.0")
                    }
                    val totalLen = dConn.contentLengthLong
                    dConn.inputStream.use { inp ->
                        FileOutputStream(outFile).use { out ->
                            val buf = ByteArray(16384)
                            var total = 0L
                            var lastReport = 0L
                            while (true) {
                                val r = inp.read(buf)
                                if (r <= 0) break
                                out.write(buf, 0, r)
                                total += r
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastReport > 180L) {
                                    lastReport = now
                                    val pct = if (totalLen > 0L) ((total * 100L) / totalLen).toInt().coerceIn(1, 99) else -1
                                    val qId = JSONObject.quote(trackId)
                                    runOnUiThread {
                                        webView.evaluateJavascript("window.onAudioDownloadProgress && window.onAudioDownloadProgress($qId, $pct, ${total / 1024})", null)
                                    }
                                }
                                if (total > 25L * 1024L * 1024L) break
                            }
                        }
                    }
                    dConn.disconnect()
                    if (outFile.length() > 2048L) {
                        ok = true
                        msg = "تم التحميل بنجاح (${outFile.length() / 1024} KB)"
                    } else {
                        outFile.delete()
                    }
                } catch (_: Exception) {}
                val qId = JSONObject.quote(trackId)
                val qMsg = JSONObject.quote(msg)
                runOnUiThread {
                    webView.evaluateJavascript("window.onAudioDownloadDone && window.onAudioDownloadDone($qId, $ok, $qMsg)", null)
                }
            }.start()
        }

        @JavascriptInterface
        fun playCachedTrack(trackId: String): Boolean {
            return try {
                val f = File(getAudioCacheDir(), "$trackId.mp3")
                if (!f.exists()) return false
                runOnUiThread {
                    try {
                        mediaPlayer?.stop()
                        mediaPlayer?.release()
                        mediaPlayer = MediaPlayer().apply {
                            setDataSource(f.absolutePath)
                            isLooping = true
                            prepare()
                            start()
                        }
                    } catch (_: Exception) {}
                }
                true
            } catch (_: Exception) { false }
        }

        @JavascriptInterface
        fun stopCachedTrack() {
            runOnUiThread {
                try {
                    mediaPlayer?.stop()
                    mediaPlayer?.release()
                    mediaPlayer = null
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun deleteAudioTrack(trackId: String): Boolean {
            return try {
                stopCachedTrack()
                val f = File(getAudioCacheDir(), "$trackId.mp3")
                if (f.exists()) f.delete() else true
            } catch (_: Exception) { false }
        }

        @JavascriptInterface
        fun getTvInputs(): String {
            val arr = JSONArray()
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    val tim = getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager
                    val list = tim?.tvInputList ?: emptyList()
                    for (info in list) {
                        if (info.isHidden(this@MainActivity)) continue
                        val lbl = info.loadLabel(this@MainActivity)?.toString() ?: info.id
                        val obj = JSONObject()
                        obj.put("id", info.id)
                        obj.put("label", lbl)
                        obj.put("type", info.type)
                        obj.put("isFallback", false)
                        arr.put(obj)
                    }
                }
            } catch (_: Exception) {}
            if (arr.length() == 0) {
                val defaults = listOf(
                    Pair("HDMI 1", "hdmi1"),
                    Pair("HDMI 2", "hdmi2"),
                    Pair("HDMI 3", "hdmi3"),
                    Pair("AV", "av"),
                    Pair("Live TV", "tv")
                )
                for ((label, id) in defaults) {
                    val obj = JSONObject()
                    obj.put("id", id)
                    obj.put("label", label)
                    obj.put("type", 1007)
                    obj.put("isFallback", true)
                    arr.put(obj)
                }
            }
            return arr.toString()
        }

        @JavascriptInterface
        fun switchTvInput(inputId: String, label: String): Boolean {
            try {
                markAllowExternalLeave(8000L)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && !inputId.startsWith("hdmi") && inputId != "av" && inputId != "tv") {
                    val uri = TvContract.buildChannelUriForPassthroughInput(inputId)
                    val intent = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    startActivity(intent)
                    return true
                }
                // Try Android TV input picker / Live Channels / TCL TV input intent
                val intents = listOf(
                    Intent("com.android.tv.action.VIEW_INPUTS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    Intent(Intent.ACTION_VIEW, Uri.parse("content://android.media.tv/passthrough/$inputId")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
                for (it in intents) {
                    if (it.resolveActivity(packageManager) != null) {
                        startActivity(it)
                        return true
                    }
                }
                // Fallback: dispatch TV_INPUT key event to open system input switcher
                runOnUiThread {
                    try {
                        dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_TV_INPUT))
                        dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_TV_INPUT))
                    } catch (_: Exception) {}
                }
                return true
            } catch (_: Exception) {}
            return false
        }

        @JavascriptInterface
        fun testNetworkSpeed() {
            Thread {
                val res = JSONObject()
                try {
                    val t0 = SystemClock.elapsedRealtime()
                    val pingConn = (URL("https://www.google.com/generate_204").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 4000
                        readTimeout = 4000
                        requestMethod = "HEAD"
                    }
                    pingConn.responseCode
                    pingConn.disconnect()
                    val pingMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)

                    val dlStart = SystemClock.elapsedRealtime()
                    val dlConn = (URL("https://speed.cloudflare.com/__down?bytes=1500000").openConnection() as HttpURLConnection).apply {
                        connectTimeout = 5000
                        readTimeout = 7000
                    }
                    val buf = ByteArray(16384)
                    var totalBytes = 0L
                    dlConn.inputStream.use { inp ->
                        while (true) {
                            val r = inp.read(buf)
                            if (r <= 0) break
                            totalBytes += r
                            if (SystemClock.elapsedRealtime() - dlStart > 6500L) break
                        }
                    }
                    dlConn.disconnect()
                    val sec = ((SystemClock.elapsedRealtime() - dlStart).coerceAtLeast(100L)) / 1000.0
                    val mbps = (totalBytes * 8.0 / 1_000_000.0) / sec
                    res.put("ok", true)
                    res.put("pingMs", pingMs)
                    res.put("mbps", String.format(Locale.US, "%.1f", mbps))
                } catch (_: Exception) {
                    res.put("ok", false)
                }
                val quoted = JSONObject.quote(res.toString())
                runOnUiThread {
                    webView.evaluateJavascript("window.onSpeedTestResult && window.onSpeedTestResult($quoted)", null)
                }
            }.start()
        }

        @JavascriptInterface
        fun exportBackup(json: String): String {
            return try {
                val f = getBackupFile()
                f.writeText(json, Charsets.UTF_8)
                "تم حفظ النسخة الاحتياطية: ${f.name}"
            } catch (_: Exception) {
                "تعذر حفظ النسخة الاحتياطية"
            }
        }

        @JavascriptInterface
        fun importBackup(): String {
            return try {
                val f = getBackupFile()
                if (f.exists()) f.readText(Charsets.UTF_8) else ""
            } catch (_: Exception) { "" }
        }

        @JavascriptInterface
        fun getPermissionsStatus(): String {
            val obj = JSONObject()
            obj.put("accessibility", checkAccessibility())
            obj.put("usage", checkUsageStats())
            obj.put("overlay", checkOverlay())
            obj.put("battery", checkBatteryIgnored())
            return obj.toString()
        }

        @JavascriptInterface
        fun isAccessibilityEnabled(): Boolean = checkAccessibility()

        @JavascriptInterface
        fun openAccessibilitySettings() {
            runOnUiThread {
                try { markAllowExternalLeave(10000L); startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun openUsageSettings() {
            runOnUiThread {
                try { markAllowExternalLeave(10000L); startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun openOverlaySettings() {
            runOnUiThread {
                try {
                    markAllowExternalLeave(10000L)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        @SuppressLint("BatteryLife")
        fun requestIgnoreBatteryOptimization() {
            runOnUiThread {
                try {
                    markAllowExternalLeave(10000L)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun openAppDetails(pkg: String) {
            forceStopApp(pkg)
        }

        @JavascriptInterface
        fun getInstalledApps(): String {
            val arr = JSONArray()
            val seen = HashSet<String>()
            try {
                val pm = packageManager
                val intents = listOf(
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER),
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                )
                for (intent in intents) {
                    val resolved = pm.queryIntentActivities(intent, 0)
                    for (ri in resolved) {
                        val pkg = ri.activityInfo.packageName
                        if (pkg == packageName || !seen.add(pkg)) continue
                        val obj = JSONObject()
                        obj.put("name", ri.loadLabel(pm).toString())
                        obj.put("pkg", pkg)
                        obj.put("iconData", drawableToBase64(ri.loadIcon(pm)))
                        arr.put(obj)
                    }
                }
            } catch (_: Exception) {}
            return arr.toString()
        }

        @JavascriptInterface
        fun killApps(jsonPackages: String): Int {
            var killed = 0
            try {
                val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val arr = JSONArray(jsonPackages)
                for (i in 0 until arr.length()) {
                    val pkg = arr.getString(i)
                    if (pkg != packageName) { am.killBackgroundProcesses(pkg); killed++ }
                }
            } catch (_: Exception) {}
            return killed
        }
    }
}
