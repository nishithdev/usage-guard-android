package dev.nishith.sentinel.sdk

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import java.io.PrintWriter
import java.io.StringWriter
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Companion SDK for the Sentinel hub app. Zero dependencies; this one file is the whole SDK.
 *
 * ```
 * class MyApp : Application() {
 *     override fun onCreate() {
 *         super.onCreate()
 *         Sentinel.init(this, Sentinel.Config(buildInfo = BuildConfig.GIT_SHA))
 *     }
 * }
 * ```
 *
 * Reports go to the hub over a ContentProvider on the same device. If the hub isn't installed,
 * every call is a silent no-op. Nothing leaves the phone.
 */
object Sentinel {
    const val SDK_VERSION = "1.2.0"
    private const val TAG = "SentinelSdk"
    private const val AUTHORITY = "dev.nishith.sentinel.ingest"
    private const val HUB_PACKAGE = "dev.nishith.sentinel"
    private val URI: Uri = Uri.parse("content://$AUTHORITY/event")

    /** SHA-256 of the certificate Sentinel is signed with (~/.android-keys/sentinel.jks). */
    const val SENTINEL_CERT_SHA256 =
        "F5:6E:4C:C0:EE:9F:99:53:57:21:02:BA:43:01:DF:A8:D0:FA:81:9E:5A:ED:D1:5A:EE:12:85:1B:50:2A:60:E1"
    private const val PREFS = "dev.nishith.sentinel.sdk"

    data class Config(
        /** How often a live process says "I'm alive". Drives uptime for always-on apps. */
        val heartbeatSeconds: Int = 300,
        /** This app should be running all the time (e.g. a foreground service). Hub then tracks uptime and alerts on silence. */
        val alwaysOn: Boolean = false,
        /** Anything that pins the build: git SHA, CI build number, build date. */
        val buildInfo: String? = null,
        val captureCrashes: Boolean = true,
        /**
         * Only report to a Sentinel signed with one of these certificates. On a phone without your
         * Sentinel, another app could claim the same provider address; this stops crash traces and
         * logs from going to it. Add a Play app-signing cert here if Sentinel is ever on Play.
         */
        val trustedHubCerts: Set<String> = setOf(SENTINEL_CERT_SHA256),
        /** Android 11+: report why the previous process died (native crash, ANR, low memory...). */
        val reportExitReasons: Boolean = true,
        /**
         * Forward this app's own logcat lines at or above this level to Sentinel on every heartbeat
         * ('W' = warnings and errors). Null turns it off. Needs no permission: an app can always read
         * its own process's logs, so Sentinel doesn't need the adb-only READ_LOGS grant for SDK apps.
         */
        val forwardLogcatLevel: Char? = 'W',
    )

    @Volatile private var app: Application? = null
    private lateinit var config: Config
    private lateinit var worker: Handler
    private val startedActivities = AtomicInteger(0)
    private var versionName: String? = null
    private var versionCode: Long = 0

    /** Unique per process start. */
    val sessionId: String = UUID.randomUUID().toString()

    @JvmStatic
    @JvmOverloads
    fun init(application: Application, config: Config = Config()) {
        if (app != null) return
        app = application
        this.config = config
        worker = Handler(HandlerThread("sentinel-sdk").apply { start() }.looper)
        readVersion(application)

        if (config.captureCrashes) installCrashHandler()
        application.registerActivityLifecycleCallbacks(foregroundTracker)

        val prefs = application.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val previousSession = prefs.getString("session", null)
        val previousStart = prefs.getLong("session_start", 0L)
        val now = System.currentTimeMillis()
        prefs.edit().putString("session", sessionId).putLong("session_start", now).apply()
        processStart = now - 2_000
        logcatSince = processStart

        post(
            values("HELLO").apply {
                put("sdk_version", SDK_VERSION)
                put("version_name", versionName)
                put("build_info", config.buildInfo)
                put("heartbeat_sec", config.heartbeatSeconds)
                put("always_on", config.alwaysOn)
            },
        )
        post(values("SESSION_START").apply { put("foreground", false) })
        if (config.reportExitReasons && Build.VERSION.SDK_INT >= 30) {
            worker.post { reportExitReasons(application, previousSession, previousStart) }
        }
        worker.postDelayed(heartbeat, config.heartbeatSeconds * 1000L)
    }

    // ---------------- public API ----------------

    /** Log line kept by the hub. level: V D I W E. */
    @JvmStatic
    fun log(level: Char, tag: String, message: String) = post(
        values("LOG").apply {
            put("level", level.toString())
            put("tag", tag)
            put("message", message)
        },
    )

    @JvmStatic fun i(tag: String, message: String) = log('I', tag, message)
    @JvmStatic fun w(tag: String, message: String) = log('W', tag, message)
    @JvmStatic fun e(tag: String, message: String) = log('E', tag, message)

    /** A numeric measurement: latency, items synced, battery %, queue depth... */
    @JvmStatic
    @JvmOverloads
    fun metric(name: String, value: Double, unit: String? = null) = post(
        values("METRIC").apply {
            put("name", name)
            put("value", value)
            put("unit", unit)
        },
    )

    /** Times [block] and records it as a metric in ms. */
    inline fun <T> timed(name: String, block: () -> T): T {
        val start = System.nanoTime()
        try {
            return block()
        } finally {
            metric(name, (System.nanoTime() - start) / 1_000_000.0, "ms")
        }
    }

    /** A caught exception you still want to see. Doesn't count against crash-free rate. */
    @JvmStatic
    fun recordError(t: Throwable, message: String? = null) = post(
        values("ERROR").apply {
            put("kind", "ERROR")
            put("message", message ?: "${t.javaClass.name}: ${t.message}")
            put("detail", stackTrace(t))
        },
    )

    // ---------------- internals ----------------

    private val heartbeat = object : Runnable {
        override fun run() {
            forwardOwnLogcat()
            send(values("HEARTBEAT").apply { put("foreground", startedActivities.get() > 0) })
            worker.postDelayed(this, config.heartbeatSeconds * 1000L)
        }
    }

    private val foregroundTracker = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            if (startedActivities.getAndIncrement() == 0) post(values("HEARTBEAT").apply { put("foreground", true) })
        }
        override fun onActivityStopped(activity: Activity) {
            startedActivities.updateAndGet { maxOf(0, it - 1) }
        }
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                // Synchronous: the process is about to die.
                send(
                    values("CRASH").apply {
                        put("kind", "CRASH")
                        put("message", "${error.javaClass.name}: ${error.message}".take(500))
                        val recent = try {
                            readOwnLogcat(processStart, 'I', 150).joinToString("\n") { l ->
                                "${l.getAsString("level")} ${l.getAsString("tag")}: ${l.getAsString("message")}"
                            }
                        } catch (_: Throwable) {
                            ""
                        }
                        put(
                            "detail",
                            "Thread: ${thread.name}\n\n" + stackTrace(error) +
                                if (recent.isNotEmpty()) "\n\n--- Recent log (this process) ---\n$recent" else "",
                        )
                    },
                )
            } catch (_: Throwable) {
            }
            if (previous != null) previous.uncaughtException(thread, error)
            else {
                Process.killProcess(Process.myPid())
                System.exit(10)
            }
        }
    }

    @android.annotation.TargetApi(30)
    private fun reportExitReasons(context: Context, previousSession: String?, previousStart: Long) {
        if (Build.VERSION.SDK_INT < 30) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastReported = prefs.getLong("exit_reported", 0L)
        val am = context.getSystemService(ActivityManager::class.java) ?: return
        val exits = try {
            am.getHistoricalProcessExitReasons(context.packageName, 0, 20)
        } catch (_: Throwable) {
            return
        }
        var newest = lastReported
        for (x in exits.filter { it.timestamp > lastReported }.sortedBy { it.timestamp }) {
            newest = maxOf(newest, x.timestamp)
            val kind = when (x.reason) {
                ApplicationExitInfo.REASON_CRASH -> "CRASH"
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "NATIVE_CRASH"
                ApplicationExitInfo.REASON_ANR -> "ANR"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
                ApplicationExitInfo.REASON_INITIALIZATION_FAILURE,
                ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
                ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "EXIT"
                else -> null // normal exits, user swipes, updates: not incidents
            } ?: continue
            val detail = buildString {
                append("Reason: ").append(reasonName(x.reason)).append('\n')
                append("Description: ").append(x.description ?: "-").append('\n')
                append("Process: ").append(x.processName).append("  pid ").append(x.pid).append('\n')
                append("Importance: ").append(x.importance).append("  PSS ").append(x.pss).append(" kB  RSS ").append(x.rss).append(" kB\n")
                if (x.reason == ApplicationExitInfo.REASON_ANR || x.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                    try {
                        x.traceInputStream?.bufferedReader()?.use { append('\n').append(it.readText().take(48_000)) }
                    } catch (_: Throwable) {
                    }
                }
            }
            val attributed = if (previousSession != null && x.timestamp >= previousStart) previousSession else null
            send(
                ContentValues().apply {
                    put("type", "EXIT")
                    put("ts", x.timestamp)
                    put("session", attributed)
                    put("version_code", versionCode)
                    put("kind", kind)
                    put("source", "exitinfo")
                    put("message", "${reasonName(x.reason)}: ${x.description ?: "process exited"}".take(500))
                    put("detail", detail)
                },
            )
        }
        prefs.edit().putLong("exit_reported", newest).apply()
    }

    @android.annotation.TargetApi(30)
    private fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_CRASH -> "Crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "Native crash"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "Low memory kill"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "Initialization failure"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Excessive resource use"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "Dependency died"
        else -> "Exit($r)"
    }

    private fun readVersion(ctx: Context) {
        try {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            versionName = pi.versionName
            versionCode = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong()
        } catch (_: Throwable) {
        }
    }

    private fun values(type: String) = ContentValues().apply {
        put("type", type)
        put("ts", System.currentTimeMillis())
        put("session", sessionId)
        put("version_code", versionCode)
    }

    private fun stackTrace(t: Throwable) = StringWriter().also { t.printStackTrace(PrintWriter(it)) }.toString().take(64_000)

    // ---------------- own logcat ----------------

    @Volatile private var processStart = 0L
    @Volatile private var logcatSince = 0L

    // "  1734800000.123  1234  1250 W Tag     : message"
    private val LOG_LINE = Regex("""^\s*(\d+)\.(\d{3})\s+(\d+)\s+(\d+)\s+([VDIWEFA])\s+(.*?)\s*: (.*)$""")

    /** Sends new own-process log lines since the last call. Runs on the worker thread. */
    private fun forwardOwnLogcat() {
        val level = config.forwardLogcatLevel ?: return
        val a = app ?: return
        if (!hubTrusted(a)) return
        val rows = try {
            readOwnLogcat(logcatSince, level, 300)
        } catch (_: Throwable) {
            return
        }
        if (rows.isEmpty()) return
        logcatSince = rows.maxOf { it.getAsLong("ts") } + 1
        try {
            a.contentResolver.bulkInsert(URI, rows.toTypedArray())
        } catch (t: Throwable) {
            Log.v(TAG, "hub unreachable: ${t.message}")
        }
    }

    /** This process's logcat since [since], at or above [minLevel]. No permission needed for one's own pid. */
    private fun readOwnLogcat(since: Long, minLevel: Char, max: Int): List<ContentValues> {
        val t = String.format(Locale.US, "%d.%03d", since / 1000, since % 1000)
        val proc = ProcessBuilder(
            "logcat", "-d", "-v", "epoch", "--pid=${Process.myPid()}", "-T", t, "*:$minLevel",
        ).redirectErrorStream(true).start()
        val lines = try {
            proc.inputStream.bufferedReader().use { it.readLines() }
        } finally {
            proc.destroy()
        }
        return lines.mapNotNull { line ->
            val g = LOG_LINE.find(line)?.groupValues ?: return@mapNotNull null
            ContentValues().apply {
                put("type", "LOG")
                put("ts", g[1].toLong() * 1000 + g[2].toLong())
                put("level", g[5])
                put("tag", g[6].take(100))
                put("message", g[7].take(2_000))
                put("source", "logcat")
                put("session", sessionId)
                put("version_code", versionCode)
            }
        }.takeLast(max)
    }

    private fun post(v: ContentValues) {
        if (app == null) return
        worker.post { send(v) }
    }

    @Volatile private var hubTrusted = false
    @Volatile private var hubCheckedAt = 0L

    /**
     * Is the app behind [AUTHORITY] really Sentinel, signed with a trusted key? A yes is cached for the
     * process lifetime; a no is re-checked at most once a minute (Sentinel may get installed later).
     */
    private fun hubTrusted(ctx: Context): Boolean {
        if (hubTrusted) return true
        val now = android.os.SystemClock.elapsedRealtime()
        if (hubCheckedAt != 0L && now - hubCheckedAt < 60_000) return false
        hubCheckedAt = now
        hubTrusted = try {
            val pm = ctx.packageManager
            val provider = pm.resolveContentProvider(AUTHORITY, 0)
            provider != null && provider.packageName == HUB_PACKAGE &&
                signerDigests(pm, HUB_PACKAGE).any { it in config.trustedHubCerts }
        } catch (_: Throwable) {
            false
        }
        return hubTrusted
    }

    private fun signerDigests(pm: PackageManager, pkg: String): List<String> {
        val certs = if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo?.apkContentsSigners
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
        } ?: return emptyList()
        return certs.map { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString(":") { "%02X".format(it) }
        }
    }

    private fun send(v: ContentValues) {
        val a = app ?: return
        if (!hubTrusted(a)) return
        try {
            a.contentResolver.insert(URI, v)
        } catch (t: Throwable) {
            // Hub not installed or not reachable: drop silently.
            Log.v(TAG, "hub unreachable: ${t.message}")
        }
    }
}
