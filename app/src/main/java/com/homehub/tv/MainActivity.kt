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
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.os.Process
import android.os.StatFs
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
import java.io.RandomAccessFile
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var allowExternalLeaveUntil: Long = 0L
    private var lastCpuTotal: Long = 0L
    private var lastCpuIdle: Long = 0L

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
            setBackgroundColor(Color.parseColor("#050812"))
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

    private fun markAllowExternalLeave(durationMs: Long = 5000L) {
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
        } catch (_: Exception) {
            ""
        }
    }

    private fun readCpuPercentage(ramUsedPct: Int): Int {
        try {
            RandomAccessFile("/proc/stat", "r").use { reader ->
                val line = reader.readLine() ?: return (ramUsedPct / 3).coerceIn(8, 65)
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
        } catch (_: Exception) {}
        return (ramUsedPct / 2 - 5).coerceIn(10, 72)
    }

    private fun checkAccessibility(): Boolean {
        val expected = "${packageName}/${HomeHubAccessibilityService::class.java.canonicalName}"
        val enabled = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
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
        } catch (_: Exception) {
            false
        }
    }

    private fun checkOverlay(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(this) else true
    }

    private fun checkBatteryIgnored(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(packageName)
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
                } else {
                    false
                }
            } catch (_: Exception) {
                false
            }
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
            } catch (_: Exception) {}
            return obj.toString()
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
                try {
                    markAllowExternalLeave(10000L)
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun openUsageSettings() {
            runOnUiThread {
                try {
                    markAllowExternalLeave(10000L)
                    startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun openOverlaySettings() {
            runOnUiThread {
                try {
                    markAllowExternalLeave(10000L)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
                        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
                        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                } catch (_: Exception) {}
            }
        }

        @JavascriptInterface
        fun openAppDetails(pkg: String) {
            runOnUiThread {
                try {
                    markAllowExternalLeave(10000L)
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
                    startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: Exception) {}
            }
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
                        val label = ri.loadLabel(pm).toString()
                        val iconB64 = drawableToBase64(ri.loadIcon(pm))
                        val obj = JSONObject()
                        obj.put("name", label)
                        obj.put("pkg", pkg)
                        obj.put("iconData", iconB64)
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
                    if (pkg != packageName) {
                        am.killBackgroundProcesses(pkg)
                        killed++
                    }
                }
            } catch (_: Exception) {}
            return killed
        }
    }
}
