package com.aljamry.gigaty

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.net.TrafficStats
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var windowManager: WindowManager? = null
    private var floatingView: View? = null
    private var floatingParams: WindowManager.LayoutParams? = null
    private var isFloatingVisible = false
    private val floatingHandler = Handler(Looper.getMainLooper())

    private val floatingUpdater = object : Runnable {
        override fun run() {
            if (isFloatingVisible && floatingView != null) {
                val downTv = floatingView?.findViewById<TextView>(1001)
                val upTv = floatingView?.findViewById<TextView>(1002)
                val cellularNow = NetworkMonitorService.isCellularConnected(this@MainActivity)
                val downStr = if (cellularNow) formatSpeedBytes(NetworkMonitorService.currentDownSpeedBps) else "0 B/s"
                val upStr = if (cellularNow) formatSpeedBytes(NetworkMonitorService.currentUpSpeedBps) else "0 B/s"
                downTv?.text = "↓ $downStr"
                upTv?.text = "↑ $upStr"
                floatingHandler.postDelayed(this, 1000)
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!hasUsageStatsPermission()) {
            requestUsageStatsPermission()
        }

        try {
            val serviceIntent = Intent(this, NetworkMonitorService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(serviceIntent)
            } else {
                startService(serviceIntent)
            }
        } catch (_: Exception) {
        }

        webView = WebView(this)
        setContentView(webView)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = true
            databaseEnabled = true
        }

        webView.webViewClient = WebViewClient()
        webView.webChromeClient = WebChromeClient()
        webView.addJavascriptInterface(WebAppInterface(this), "AndroidBridge")
        webView.loadUrl("file:///android_asset/index.html")
    }

    private fun formatSpeedBytes(bytesPerSec: Long): String {
        val b = bytesPerSec.coerceAtLeast(0L)
        if (b < 1024) return "$b B/s"
        val kb = b / 1024.0
        if (kb < 1024) return String.format("%.1f KB/s", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format("%.2f MB/s", mb)
        return String.format("%.2f GB/s", mb / 1024.0)
    }

    private fun canDrawOverlays(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(this)
    }

    private fun requestOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun toggleFloatingCounter() {
        if (isFloatingVisible) {
            hideFloatingCounter()
            return
        }

        if (!canDrawOverlays()) {
            requestOverlayPermission()
            return
        }

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        windowManager = wm

        val bg = GradientDrawable().apply {
            setColor(Color.parseColor("#CC0F172A"))
            cornerRadius = 28f
            setStroke(2, Color.parseColor("#334155"))
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg
            setPadding(22, 14, 22, 14)
        }

        val downView = TextView(this).apply {
            id = 1001
            text = "↓ 0 B/s"
            setTextColor(Color.parseColor("#4ADE80"))
            textSize = 11f
        }

        val upView = TextView(this).apply {
            id = 1002
            text = "↑ 0 B/s"
            setTextColor(Color.parseColor("#60A5FA"))
            textSize = 11f
        }

        container.addView(downView)
        container.addView(upView)

        val typeFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            typeFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 30
            y = 180
        }

        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f

        container.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = params.x
                    initialY = params.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initialX + (event.rawX - initialTouchX).toInt()
                    params.y = initialY + (event.rawY - initialTouchY).toInt()
                    wm.updateViewLayout(container, params)
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(container, params)
            floatingView = container
            floatingParams = params
            isFloatingVisible = true
            floatingHandler.post(floatingUpdater)
        } catch (_: Exception) {
        }
    }

    private fun hideFloatingCounter() {
        isFloatingVisible = false
        floatingHandler.removeCallbacks(floatingUpdater)
        floatingView?.let { view ->
            try {
                windowManager?.removeView(view)
            } catch (_: Exception) {
            }
        }
        floatingView = null
    }

    override fun onDestroy() {
        hideFloatingCounter()
        super.onDestroy()
    }

    private fun hasUsageStatsPermission(): Boolean {
        val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS,
                Process.myUid(),
                packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun requestUsageStatsPermission() {
        AlertDialog.Builder(this)
            .setTitle("صلاحية مراقبة البيانات")
            .setMessage("لحساب استهلاك باقة الإنترنت بدقة من النظام، يرجى تفعيل صلاحية الوصول للاستخدام لتطبيق قيقاتي.")
            .setPositiveButton("فتح الإعدادات") { _, _ ->
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
            .setNegativeButton("لاحقاً", null)
            .show()
    }

    inner class WebAppInterface(private val context: Context) {

        @JavascriptInterface
        fun toggleFloating() {
            runOnUiThread {
                toggleFloatingCounter()
            }
        }

        @JavascriptInterface
        fun isFloatingActive(): Boolean {
            return isFloatingVisible
        }

        @JavascriptInterface
        fun savePackageData(totalMB: Double, startDate: String, endDate: String) {
            val rx = TrafficStats.getTotalRxBytes().coerceAtLeast(0L)
            val tx = TrafficStats.getTotalTxBytes().coerceAtLeast(0L)
            val prefs = context.getSharedPreferences("GigatyPrefs", Context.MODE_PRIVATE)
            prefs.edit().apply {
                putFloat("totalMB", totalMB.toFloat())
                putLong("consumedBytes", 0L)
                putLong("lastCheckpointBytes", rx + tx)
                putString("startDate", startDate)
                putString("endDate", endDate)
                putBoolean("isActive", true)
                apply()
            }
        }

        @JavascriptInterface
        fun resetPackageData() {
            val prefs = context.getSharedPreferences("GigatyPrefs", Context.MODE_PRIVATE)
            prefs.edit().clear().apply()
        }

        @JavascriptInterface
        fun getRealTimeStats(): String {
            NetworkMonitorService.syncBackgroundUsage(context)

            val prefs = context.getSharedPreferences("GigatyPrefs", Context.MODE_PRIVATE)
            val totalMB = prefs.getFloat("totalMB", 0f).toDouble()
            val consumedBytes = prefs.getLong("consumedBytes", 0L)
            val consumedMB = consumedBytes / (1024.0 * 1024.0)
            val startDate = prefs.getString("startDate", "") ?: ""
            val endDate = prefs.getString("endDate", "") ?: ""

            val cellularNow = NetworkMonitorService.isCellularConnected(context)

            val json = JSONObject()
            json.put("isConnected", cellularNow)
            json.put("downKBps", if (cellularNow) NetworkMonitorService.currentDownSpeedBps / 1024.0 else 0.0)
            json.put("upKBps", if (cellularNow) NetworkMonitorService.currentUpSpeedBps / 1024.0 else 0.0)
            json.put("totalMB", totalMB)
            json.put("consumedMB", consumedMB)
            json.put("startDate", startDate)
            json.put("endDate", endDate)
            return json.toString()
        }
    }
}
