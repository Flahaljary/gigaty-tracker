package com.aljamry.gigaty

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat

class NetworkMonitorService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var prevRx: Long = 0
    private var prevTx: Long = 0

    companion object {
        var currentDownSpeedBps: Long = 0
        var currentUpSpeedBps: Long = 0
        var isConnected: Boolean = false
        var isCellularActive: Boolean = false
        const val CHANNEL_ID = "GigatyChannel"

        fun isCellularConnected(context: Context): Boolean {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return false
            val capabilities = cm.getNetworkCapabilities(network) ?: return false
            val hasInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val isCellular = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            val isWifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            return hasInternet && isCellular && !isWifi
        }

        fun syncBackgroundUsage(context: Context) {
            val prefs = context.getSharedPreferences("GigatyPrefs", Context.MODE_PRIVATE)
            if (!prefs.getBoolean("isActive", false)) return

            val rx = TrafficStats.getTotalRxBytes()
            val tx = TrafficStats.getTotalTxBytes()
            if (rx < 0 || tx < 0) return

            val currentSystemTotal = rx + tx

            // إذا كنا على واي فاي أو غير متصلين ببيانات الجوال، نحدّث النقطة المرجعية فقط ولا نخصم من الباقة
            if (!isCellularConnected(context)) {
                prefs.edit().putLong("lastCheckpointBytes", currentSystemTotal).apply()
                return
            }

            val lastCheckpoint = prefs.getLong("lastCheckpointBytes", -1L)
            if (lastCheckpoint > 0 && currentSystemTotal >= lastCheckpoint) {
                val missedBytes = currentSystemTotal - lastCheckpoint
                val currentConsumed = prefs.getLong("consumedBytes", 0L)
                prefs.edit()
                    .putLong("consumedBytes", currentConsumed + missedBytes)
                    .putLong("lastCheckpointBytes", currentSystemTotal)
                    .apply()
            } else {
                prefs.edit().putLong("lastCheckpointBytes", currentSystemTotal).apply()
            }
        }
    }

    private val monitorRunnable = object : Runnable {
        override fun run() {
            isConnected = checkAnyNetworkConnection()
            isCellularActive = isCellularConnected(this@NetworkMonitorService)

            val rx = TrafficStats.getTotalRxBytes()
            val tx = TrafficStats.getTotalTxBytes()

            if (isCellularActive && rx >= 0 && tx >= 0) {
                if (prevRx > 0 && prevTx > 0) {
                    val dRx = (rx - prevRx).coerceAtLeast(0)
                    val dTx = (tx - prevTx).coerceAtLeast(0)

                    currentDownSpeedBps = dRx
                    currentUpSpeedBps = dTx

                    val deltaTotal = dRx + dTx
                    if (deltaTotal > 0) {
                        val prefs = getSharedPreferences("GigatyPrefs", Context.MODE_PRIVATE)
                        if (prefs.getBoolean("isActive", false)) {
                            val currentConsumed = prefs.getLong("consumedBytes", 0L)
                            prefs.edit()
                                .putLong("consumedBytes", currentConsumed + deltaTotal)
                                .putLong("lastCheckpointBytes", rx + tx)
                                .apply()
                        }
                    }
                }
                prevRx = rx
                prevTx = tx
            } else {
                // عند الاتصال بالواي فاي أو انقطاع بيانات الجوال: تصفير عداد السرعة وتحديث النقطة المرجعية دون خصم
                currentDownSpeedBps = 0
                currentUpSpeedBps = 0
                if (rx >= 0 && tx >= 0) {
                    prevRx = rx
                    prevTx = tx
                    getSharedPreferences("GigatyPrefs", Context.MODE_PRIVATE)
                        .edit()
                        .putLong("lastCheckpointBytes", rx + tx)
                        .apply()
                }
            }

            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("قيقاتي")
            .setContentText("مراقبة استهلاك بيانات الجوال فقط")
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setOngoing(true)
            .build()

        startForeground(1, notification)
        syncBackgroundUsage(this)

        prevRx = TrafficStats.getTotalRxBytes()
        prevTx = TrafficStats.getTotalTxBytes()
        handler.post(monitorRunnable)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        syncBackgroundUsage(this)
        super.onTaskRemoved(rootIntent)
    }

    private fun checkAnyNetworkConnection(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "مراقب استهلاك قيقاتي",
                NotificationManager.IMPORTANCE_LOW
            )
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        syncBackgroundUsage(this)
        handler.removeCallbacks(monitorRunnable)
        super.onDestroy()
    }
}
