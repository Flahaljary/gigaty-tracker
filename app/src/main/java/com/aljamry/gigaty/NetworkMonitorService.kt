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
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class NetworkMonitorService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var prevRx: Long = 0
    private var prevTx: Long = 0

    companion object {
        var currentDownSpeedBps: Long = 0
        var currentUpSpeedBps: Long = 0
        var isConnected: Boolean = false
        var isCellularActive: Boolean = false
        var isWifiActive: Boolean = false
        const val CHANNEL_ID = "GigatyChannel"

        private fun getNetworkMode(context: Context): Int {
            // 1 = Cellular only, 2 = Wi-Fi, 0 = None
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return 0
            val capabilities = cm.getNetworkCapabilities(network) ?: return 0
            if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return 0
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return 2
            if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return 1
            return 0
        }

        fun isCellularConnected(context: Context): Boolean {
            return getNetworkMode(context) == 1
        }

        fun isWifiConnected(context: Context): Boolean {
            return getNetworkMode(context) == 2
        }

        private fun recordStatsDelta(context: Context, deltaBytes: Long, isCellular: Boolean) {
            if (deltaBytes <= 0L) return
            val prefs = context.getSharedPreferences("GigatyPrefs", Context.MODE_PRIVATE)
            val now = Date()
            val dayKey = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(now)
            val hourIndex = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

            val rawJson = prefs.getString("statsMapJson", "{}") ?: "{}"
            val root = try {
                JSONObject(rawJson)
            } catch (_: Exception) {
                JSONObject()
            }

            val dayObj = root.optJSONObject(dayKey) ?: JSONObject()
            val hoursArr = dayObj.optJSONArray("hours") ?: JSONArray().apply {
                for (i in 0 until 24) put(0L)
            }
            while (hoursArr.length() < 24) {
                hoursArr.put(0L)
            }

            if (isCellular) {
                val prevDayCell = dayObj.optLong("cell", 0L)
                dayObj.put("cell", prevDayCell + deltaBytes)
                val prevHour = hoursArr.optLong(hourIndex, 0L)
                hoursArr.put(hourIndex, prevHour + deltaBytes)
            } else {
                val prevDayWifi = dayObj.optLong("wifi", 0L)
                dayObj.put("wifi", prevDayWifi + deltaBytes)
            }

            dayObj.put("hours", hoursArr)
            root.put(dayKey, dayObj)

            val keysList = mutableListOf<String>()
            val keysIter = root.keys()
            while (keysIter.hasNext()) {
                keysList.add(keysIter.next())
            }
            keysList.sort()
            if (keysList.size > 35) {
                val toRemove = keysList.subList(0, keysList.size - 35)
                for (k in toRemove) {
                    root.remove(k)
                }
            }

            prefs.edit().putString("statsMapJson", root.toString()).apply()
        }

        fun syncBackgroundUsage(context: Context) {
            val prefs = context.getSharedPreferences("GigatyPrefs", Context.MODE_PRIVATE)
            val rx = TrafficStats.getTotalRxBytes()
            val tx = TrafficStats.getTotalTxBytes()
            if (rx < 0 || tx < 0) return

            val currentSystemTotal = rx + tx
            val mode = getNetworkMode(context)

            if (mode == 1) {
                if (prefs.getBoolean("isActive", false)) {
                    val lastCellCheckpoint = prefs.getLong("lastCheckpointBytes", -1L)
                    if (lastCellCheckpoint > 0 && currentSystemTotal >= lastCellCheckpoint) {
                        val missedBytes = currentSystemTotal - lastCellCheckpoint
                        val currentConsumed = prefs.getLong("consumedBytes", 0L)
                        prefs.edit()
                            .putLong("consumedBytes", currentConsumed + missedBytes)
                            .putLong("lastCheckpointBytes", currentSystemTotal)
                            .apply()
                        recordStatsDelta(context, missedBytes, true)
                    } else {
                        prefs.edit().putLong("lastCheckpointBytes", currentSystemTotal).apply()
                    }
                } else {
                    prefs.edit().putLong("lastCheckpointBytes", currentSystemTotal).apply()
                }
                prefs.edit().putLong("lastWifiCheckpointBytes", currentSystemTotal).apply()
            } else if (mode == 2) {
                val lastWifiCheckpoint = prefs.getLong("lastWifiCheckpointBytes", -1L)
                if (lastWifiCheckpoint > 0 && currentSystemTotal >= lastWifiCheckpoint) {
                    val wifiDelta = currentSystemTotal - lastWifiCheckpoint
                    val currentWifi = prefs.getLong("wifiConsumedBytes", 0L)
                    prefs.edit()
                        .putLong("wifiConsumedBytes", currentWifi + wifiDelta)
                        .putLong("lastWifiCheckpointBytes", currentSystemTotal)
                        .putLong("lastCheckpointBytes", currentSystemTotal)
                        .apply()
                    recordStatsDelta(context, wifiDelta, false)
                } else {
                    prefs.edit()
                        .putLong("lastWifiCheckpointBytes", currentSystemTotal)
                        .putLong("lastCheckpointBytes", currentSystemTotal)
                        .apply()
                }
            } else {
                prefs.edit()
                    .putLong("lastCheckpointBytes", currentSystemTotal)
                    .putLong("lastWifiCheckpointBytes", currentSystemTotal)
                    .apply()
            }
        }
    }

    private val monitorRunnable = object : Runnable {
        override fun run() {
            val mode = getNetworkMode(this@NetworkMonitorService)
            isConnected = mode != 0
            isCellularActive = mode == 1
            isWifiActive = mode == 2

            val rx = TrafficStats.getTotalRxBytes()
            val tx = TrafficStats.getTotalTxBytes()

            if (rx >= 0 && tx >= 0) {
                val totalNow = rx + tx
                if (prevRx > 0 && prevTx > 0) {
                    val dRx = (rx - prevRx).coerceAtLeast(0L)
                    val dTx = (tx - prevTx).coerceAtLeast(0L)
                    val deltaTotal = dRx + dTx

                    if (mode == 1) {
                        currentDownSpeedBps = dRx
                        currentUpSpeedBps = dTx

                        val prefs = getSharedPreferences("GigatyPrefs", Context.MODE_PRIVATE)
                        if (deltaTotal > 0 && prefs.getBoolean("isActive", false)) {
                            val currentConsumed = prefs.getLong("consumedBytes", 0L)
                            prefs.edit()
                                .putLong("consumedBytes", currentConsumed + deltaTotal)
                                .putLong("lastCheckpointBytes", totalNow)
                                .putLong("lastWifiCheckpointBytes", totalNow)
                                .apply()
                            recordStatsDelta(this@NetworkMonitorService, deltaTotal, true)
                        } else {
                            prefs.edit()
                                .putLong("lastCheckpointBytes", totalNow)
                                .putLong("lastWifiCheckpointBytes", totalNow)
                                .apply()
                        }
                    } else if (mode == 2) {
                        currentDownSpeedBps = 0L
                        currentUpSpeedBps = 0L

                        val prefs = getSharedPreferences("GigatyPrefs", Context.MODE_PRIVATE)
                        if (deltaTotal > 0) {
                            val currentWifi = prefs.getLong("wifiConsumedBytes", 0L)
                            prefs.edit()
                                .putLong("wifiConsumedBytes", currentWifi + deltaTotal)
                                .putLong("lastWifiCheckpointBytes", totalNow)
                                .putLong("lastCheckpointBytes", totalNow)
                                .apply()
                            recordStatsDelta(this@NetworkMonitorService, deltaTotal, false)
                        } else {
                            prefs.edit()
                                .putLong("lastWifiCheckpointBytes", totalNow)
                                .putLong("lastCheckpointBytes", totalNow)
                                .apply()
                        }
                    } else {
                        currentDownSpeedBps = 0L
                        currentUpSpeedBps = 0L
                        getSharedPreferences("GigatyPrefs", Context.MODE_PRIVATE)
                            .edit()
                            .putLong("lastCheckpointBytes", totalNow)
                            .putLong("lastWifiCheckpointBytes", totalNow)
                            .apply()
                    }
                }
                prevRx = rx
                prevTx = tx
            }

            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("قيقاتي")
            .setContentText("مراقبة بيانات الجوال والواي فاي في الخلفية")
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
