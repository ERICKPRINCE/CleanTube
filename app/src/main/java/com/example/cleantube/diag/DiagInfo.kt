package com.example.cleantube.diag

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.webkit.WebView
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.cleantube.EngineFiles
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Reads the facts that go into the header of a report: the build, the phone, storage, memory, network and the settings that
 * decide whether Android lets the app run in the background. Each reading is independent and wrapped, so a phone that refuses
 * one answer still gives the others ("(unavailable: SecurityException)").
 */
object DiagInfo {
    private class Lines {
        val text = StringBuilder()

        fun put(name: String, block: () -> Any?) {
            val value = try {
                block()?.toString() ?: "n/a"
            } catch (t: Throwable) {
                "(unavailable: ${t.javaClass.simpleName})"
            }
            text.append(name).append(": ").append(value).append('\n')
        }
    }

    // ---- build -------------------------------------------------------------------------------------------------

    @Suppress("DEPRECATION")
    private fun packageInfo(context: Context): PackageInfo =
        context.packageManager.getPackageInfo(context.packageName, 0)

    fun versionName(context: Context): String =
        try {
            packageInfo(context).versionName ?: "?"
        } catch (_: Throwable) {
            "?"
        }

    @Suppress("DEPRECATION")
    private fun versionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()

    fun isDebuggable(): Boolean = DiagRuntime.debuggable

    /** The few lines at the top of a crash file: short, and cheap enough to build while the app is dying. */
    fun shortHeader(context: Context): String {
        val l = Lines()
        l.put("App") { "${context.packageName} ${versionName(context)}" }
        l.put("Process") { "pid ${android.os.Process.myPid()}, up ${duration(ProcessInfo.uptimeMs())}" }
        l.put("Device") { "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})" }
        return l.text.toString()
    }

    fun buildAndDevice(context: Context): String {
        val l = Lines()
        val formatter = DiagRuntime.formatter
        l.put("App") {
            val info = packageInfo(context)
            "${context.packageName} ${info.versionName} (code ${versionCode(info)})"
        }
        l.put("Build type") {
            if (isDebuggable()) "debug (debuggable)" else "release (the Debug tools and StrictMode are in the debug build only)"
        }
        l.put("Installed") {
            val info = packageInfo(context)
            "first ${formatter.time(info.firstInstallTime)}, last update ${formatter.time(info.lastUpdateTime)}"
        }
        l.put("Process") {
            val app = context.applicationContext as android.app.Application
            "pid ${android.os.Process.myPid()}, ${ProcessInfo.name(app)}, up ${duration(ProcessInfo.uptimeMs())}"
        }
        l.put("Device") { "${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}, ${Build.BRAND})" }
        l.put("Android") {
            "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), security patch ${Build.VERSION.SECURITY_PATCH}, build ${Build.DISPLAY}"
        }
        l.put("ABIs") { Build.SUPPORTED_ABIS.joinToString(", ") }
        l.put("Locale and time zone") {
            "${Locale.getDefault()}, ${ZoneId.systemDefault()} (UTC${ZonedDateTime.now().offset})"
        }
        l.put("Screen") {
            val m = context.resources.displayMetrics
            "${m.widthPixels}x${m.heightPixels} px, density ${m.density}"
        }
        l.put("Picture-in-picture") { context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) }
        l.put("WebView") { webViewVersion() }
        // read from the file, no process is started; the build is only replaced when Logs > Update yt-dlp is used
        l.put("yt-dlp") {
            EngineFiles.readVersion(EngineFiles.ytDlpFile(context.noBackupFilesDir))?.detail
                ?: "version unknown (the installed copy could not be read)"
        }
        return l.text.toString()
    }

    /** `package version` of the installed WebView, or null before Android 8 or when none is installed. */
    fun webViewVersion(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        val info = WebView.getCurrentWebViewPackage() ?: return null
        return "${info.packageName} ${info.versionName}"
    }

    // ---- storage and memory ------------------------------------------------------------------------------------

    class Space(val freeBytes: Long, val totalBytes: Long)

    fun internalSpace(context: Context): Space {
        val stat = StatFs(context.filesDir.absolutePath)
        return Space(stat.availableBytes, stat.totalBytes)
    }

    fun storageAndMemory(context: Context): String {
        val l = Lines()
        l.put("Internal storage") {
            val s = internalSpace(context)
            "${Sizes.human(s.freeBytes)} free of ${Sizes.human(s.totalBytes)}"
        }
        l.put("Offline library folder") {
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "CleanTubeDownloads")
            val files = dir.listFiles() ?: emptyArray<File>()
            val library = File(dir, "offline-items.json")
            "${files.size} files, ${Sizes.human(files.sumOf { it.length() })}; library file " +
                (if (library.exists()) Sizes.human(library.length()) else "missing")
        }
        l.put("Diagnostics files") {
            val s = Diag.stats()
            if (s == null) "not started" else
                "event log ${Sizes.human(s.bytesOnDisk)} in ${s.filesOnDisk} file(s), ${DiagRuntime.crashStore.count()} crash file(s)"
        }
        l.put("Device memory") {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.MemoryInfo()
            am.getMemoryInfo(info)
            "${Sizes.human(info.availMem)} available of ${Sizes.human(info.totalMem)}, " +
                "low-memory flag ${info.lowMemory}, threshold ${Sizes.human(info.threshold)}, " +
                "low-RAM device ${am.isLowRamDevice}, heap class ${am.memoryClass} MB (large ${am.largeMemoryClass} MB)"
        }
        l.put("App memory") {
            val rt = Runtime.getRuntime()
            "Java heap ${Sizes.human(rt.totalMemory() - rt.freeMemory())} used of ${Sizes.human(rt.maxMemory())}, " +
                "native heap ${Sizes.human(Debug.getNativeHeapAllocatedSize())}, " +
                "whole app (PSS) ${Sizes.human(appPssBytes())}"
        }
        return l.text.toString()
    }

    /** The app's share of RAM in bytes (PSS), or -1 when the phone does not say. Reading it takes tens of milliseconds, so not on the main thread. */
    private fun appPssBytes(): Long =
        try {
            val kilobytes = Debug.getPss()
            if (kilobytes > 0) kilobytes * 1024L else -1L
        } catch (_: Throwable) {
            -1L
        }

    /**
     * One short line for the memory samples: the app's Java and native heap, its whole share of RAM, and what is left on the
     * phone. Samples are written every minute and when the app leaves the screen, so a report shows the trend before the
     * system ends the process.
     */
    fun memoryLine(context: Context): String {
        val rt = Runtime.getRuntime()
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return "java ${Sizes.human(rt.totalMemory() - rt.freeMemory())}, native ${Sizes.human(Debug.getNativeHeapAllocatedSize())}, " +
            "app total (PSS) ${Sizes.human(appPssBytes())}, phone free ${Sizes.human(info.availMem)} of ${Sizes.human(info.totalMem)}, " +
            "low=${info.lowMemory}"
    }

    // ---- network and power -------------------------------------------------------------------------------------

    fun networkAndPower(context: Context): String {
        val l = Lines()
        l.put("Network") { network(context) }
        l.put("Data Saver") {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) SystemNames.dataSaver(dataSaver(context)) else "n/a"
        }
        l.put("Battery") {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            "${bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%, charging ${bm.isCharging}"
        }
        l.put("Battery optimisation") {
            when (ignoringBatteryOptimisation(context)) {
                true -> "this app is exempt"
                false -> "this app is NOT exempt (Android may limit it in the background)"
                null -> "n/a"
            }
        }
        l.put("Power saver") { powerManager(context).isPowerSaveMode }
        l.put("Doze (device idle)") { powerManager(context).isDeviceIdleMode }
        l.put("App standby bucket") {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) SystemNames.standbyBucket(standbyBucket(context)) else "n/a"
        }
        l.put("Background restricted") {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) backgroundRestricted(context) else "n/a"
        }
        l.put("Notifications") { notifications(context) }
        return l.text.toString()
    }

    class NetworkState(
        val connected: Boolean,
        val kind: String,
        val validated: Boolean,
        val metered: Boolean,
        val vpn: Boolean
    )

    fun networkState(context: Context): NetworkState {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork ?: return NetworkState(false, "none", false, false, false)
        val caps = cm.getNetworkCapabilities(net) ?: return NetworkState(false, "none", false, false, false)
        val kind = when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile data"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "Bluetooth"
            else -> "other"
        }
        return NetworkState(
            connected = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
            kind = kind,
            validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
            vpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        )
    }

    private fun network(context: Context): String {
        val n = networkState(context)
        if (!n.connected) return "not connected"
        return "${n.kind}, internet validated ${n.validated}, metered ${n.metered}, VPN ${n.vpn}"
    }

    fun dataSaver(context: Context): Int {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        return cm.restrictBackgroundStatus
    }

    private fun powerManager(context: Context): PowerManager =
        context.getSystemService(Context.POWER_SERVICE) as PowerManager

    fun ignoringBatteryOptimisation(context: Context): Boolean? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) powerManager(context).isIgnoringBatteryOptimizations(context.packageName) else null

    fun powerSaveOn(context: Context): Boolean = powerManager(context).isPowerSaveMode

    @RequiresApi(Build.VERSION_CODES.P)
    fun standbyBucket(context: Context): Int {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
        return usm.appStandbyBucket
    }

    @RequiresApi(Build.VERSION_CODES.P)
    fun backgroundRestricted(context: Context): Boolean {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return am.isBackgroundRestricted
    }

    class NotificationState(val enabled: Boolean, val permissionGranted: Boolean?, val blockedChannels: List<String>, val channels: String)

    fun notificationState(context: Context): NotificationState {
        val enabled = NotificationManagerCompat.from(context).areNotificationsEnabled()
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            null
        }
        val blocked = ArrayList<String>()
        var summary = "none created yet"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channels = nm.notificationChannels
            if (channels.isNotEmpty()) {
                summary = channels.joinToString(", ") { "${it.id}=${SystemNames.notificationImportance(it.importance)}" }
            }
            for (channel in channels) if (channel.importance == NotificationManager.IMPORTANCE_NONE) blocked.add(channel.id)
        }
        return NotificationState(enabled, permission, blocked, summary)
    }

    private fun notifications(context: Context): String {
        val s = notificationState(context)
        return "enabled ${s.enabled}, permission ${s.permissionGranted ?: "n/a"}, channels: ${s.channels}"
    }

    fun duration(ms: Long): String {
        val seconds = ms / 1000
        return when {
            seconds < 60 -> "${seconds}s"
            seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s"
            else -> "${seconds / 3600}h ${(seconds % 3600) / 60}m"
        }
    }
}
