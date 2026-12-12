package com.aljamry.gigaty

import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.net.TrafficStats
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView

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
