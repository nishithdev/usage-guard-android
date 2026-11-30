package com.nishith.usageguard

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID
import kotlin.random.Random

/** Apps that share one session timer and one cooldown. */
data class AppGroup(
    val id: String,
    val name: String,
    val members: List<String>,
    val limitSec: Int,
    val cooldownSec: Int,
)

/**
 * The rule that applies to an app right now.
 * [key] identifies whose timer/lock it is: the package itself, or "g:<id>" for a group.
 */
data class Rule(
    val key: String,
    val limitSec: Int,
    val cooldownSec: Int,
    val group: AppGroup?,
)

/**
 * All settings and lock state, kept on the phone in SharedPreferences.
 * Times are stored in seconds; lock end times as epoch millis.
 */
class GuardPrefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("guard", Context.MODE_PRIVATE)

    var setupDone: Boolean
        get() = sp.getBoolean("setup_done", false)
        set(v) = sp.edit().putBoolean("setup_done", v).apply()

    var guardOn: Boolean
        get() = sp.getBoolean("guard_on", false)
        set(v) = sp.edit().putBoolean("guard_on", v).apply()

    /** When the guard last checked in; tells us roughly when Android stopped it. */
    var heartbeat: Long
        get() = sp.getLong("heartbeat", 0L)
        set(v) = sp.edit().putLong("heartbeat", v).apply()

    // ---------------- timed pause (there is no "off") ----------------
    //
    // Turning the guard off is what led to lost hours, so v0.6 replaces it with a pause that
    // always ends by itself, takes a moment to start, and has a daily budget. The numbers
    // are deliberately not settings: being able to raise them when bored would defeat them.

    /** When the current pause ends (epoch ms), or 0 when not paused. */
    val pausedUntil: Long get() = sp.getLong("paused_until", 0L)

    private val pauseStartedAt: Long get() = sp.getLong("pause_started", 0L)

    fun isPaused(now: Long = System.currentTimeMillis()) = now < pausedUntil

    /** Pause time used today, including the pause that's running now. */
    fun pauseUsedTodayMs(now: Long = System.currentTimeMillis()): Long {
        val done = sp.getLong(dayKey("pause_used"), 0L)
        val running = if (isPaused(now)) (now - maxOf(pauseStartedAt, startOfToday())).coerceAtLeast(0) else 0L
        return done + running
    }

    fun pauseLeftTodayMs(now: Long = System.currentTimeMillis()) =
        (PAUSE_BUDGET_MS - pauseUsedTodayMs(now)).coerceAtLeast(0)

    fun pauseCountToday(): Int = sp.getInt(dayKey("pause_count"), 0)

    /** Starts a pause, capped by what's left of today's budget. Returns when it ends, or 0 if none left. */
    fun startPause(minutes: Int, reason: String, now: Long = System.currentTimeMillis()): Long {
        if (isPaused(now)) return pausedUntil
        val len = minOf(minutes * 60_000L, pauseLeftTodayMs(now))
        if (len < 60_000L) return 0L
        val until = now + len
        val log = JSONArray(sp.getString("pause_log", "[]"))
        val entry = JSONObject().put("at", now).put("min", len / 60_000L).put("reason", reason.take(120))
        val trimmed = JSONArray().put(entry)
        for (i in 0 until minOf(log.length(), 29)) trimmed.put(log.get(i))
        sp.edit()
            .putLong("paused_until", until)
            .putLong("pause_started", now)
            .putInt(dayKey("pause_count"), pauseCountToday() + 1)
            .putString("pause_log", trimmed.toString())
            .apply()
        return until
    }

    /**
     * Ends the pause (early, or when its time is up) and books the time it ran against
     * today's budget. Returns true if a pause was running.
     */
    fun endPause(now: Long = System.currentTimeMillis()): Boolean {
        val started = pauseStartedAt
        if (pausedUntil == 0L && started == 0L) return false
        val end = minOf(now, pausedUntil.takeIf { it > 0 } ?: now)
        val ran = (end - maxOf(started, startOfToday())).coerceAtLeast(0)
        val key = dayKey("pause_used")
        sp.edit()
            .putLong(key, sp.getLong(key, 0L) + ran)
            .putLong("paused_until", 0L)
            .putLong("pause_started", 0L)
            .apply()
        return true
    }

    /** If a pause ran out while nothing was watching (app closed, phone off), close it now. */
    fun settleExpiredPause(now: Long = System.currentTimeMillis()): Boolean =
        pausedUntil in 1..now && endPause(now)

    /** Time spent in limited apps while paused today: the cost of pausing, shown on Today. */
    fun pausedUsageTodayMs(): Long = sp.getLong(dayKey("paused_usage"), 0L)

    fun addPausedUsage(ms: Long) {
        if (ms <= 0) return
        val key = dayKey("paused_usage")
        sp.edit().putLong(key, sp.getLong(key, 0L) + ms).apply()
    }

    /** Most recent pauses, newest first: when, how long, and the reason given. */
    fun pauseLog(): List<Triple<Long, Long, String>> = runCatching {
        val a = JSONArray(sp.getString("pause_log", "[]"))
        (0 until a.length()).map {
            val o = a.getJSONObject(it)
            Triple(o.getLong("at"), o.getLong("min"), o.optString("reason"))
        }
    }.getOrDefault(emptyList())

    private fun dayKey(name: String) = "${name}_${LocalDate.now()}"

    private fun startOfToday(): Long =
        LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()

    /** Continuous time in one app before it locks. */
    var defaultLimitSec: Int
        get() = sp.getInt("default_limit", 120)
        set(v) = sp.edit().putInt("default_limit", v).apply()

    /** How long the app stays locked after the limit. */
    var defaultCooldownSec: Int
        get() = sp.getInt("default_cooldown", 15 * 60)
        set(v) = sp.edit().putInt("default_cooldown", v).apply()

    /** Time away from an app before its session timer starts over. */
    var resetGapSec: Int
        get() = sp.getInt("reset_gap", 30)
        set(v) = sp.edit().putInt("reset_gap", v).apply()

    // ---------------- which apps are limited (opt-in) ----------------

    /** Apps you switched on individually. Apps in a group are limited through the group. */
    var limitedApps: Set<String>
        get() = sp.getStringSet("limited", emptySet())!!.toSet()
        set(v) = sp.edit().putStringSet("limited", v).apply()

    /** Only apps you added (or put in a group) are ever timed and locked. */
    fun isLimited(pkg: String) = pkg in limitedApps || groupOf(pkg) != null

    /** Turning an app off also takes it out of its group. */
    fun setLimited(pkg: String, on: Boolean) {
        limitedApps = if (on) limitedApps + pkg else limitedApps - pkg
        if (!on) groupOf(pkg)?.let { g -> saveGroup(g.copy(members = g.members - pkg)) }
    }

    /**
     * v0.2 limited every app unless excluded. Moving to opt-in: keep only apps that
     * had their own limit set; everything else starts off.
     */
    private fun migrateToOptIn() {
        if (sp.getBoolean("opt_in_migrated", false)) return
        val custom = sp.all.keys
            .filter { it.startsWith("limit_") || it.startsWith("cooldown_") }
            .map { it.substringAfter('_') }
            .toSet()
        val excluded = sp.getStringSet("excluded", emptySet())!!
        sp.edit()
            .putStringSet("limited", custom - excluded)
            .remove("excluded")
            .putBoolean("opt_in_migrated", true)
            .apply()
    }

    /** v0.6 removed the off switch: if the guard was left off, turn it back on. */
    private fun migrateToAlwaysOn() {
        if (sp.getBoolean("always_on_migrated", false)) return
        val edit = sp.edit().putBoolean("always_on_migrated", true)
        if (sp.getBoolean("setup_done", false)) edit.putBoolean("guard_on", true)
        edit.apply()
    }

    init {
        migrateToOptIn()
        migrateToAlwaysOn()
    }

    // ---------------- per-app overrides (null = default) ----------------

    fun customLimit(pkg: String): Int? = sp.getInt("limit_$pkg", -1).takeIf { it > 0 }
    fun customCooldown(pkg: String): Int? = sp.getInt("cooldown_$pkg", -1).takeIf { it > 0 }

    fun setCustomLimit(pkg: String, sec: Int?) =
        sp.edit().apply { if (sec == null) remove("limit_$pkg") else putInt("limit_$pkg", sec) }.apply()

    fun setCustomCooldown(pkg: String, sec: Int?) =
        sp.edit().apply { if (sec == null) remove("cooldown_$pkg") else putInt("cooldown_$pkg", sec) }.apply()

    fun limitFor(pkg: String) = customLimit(pkg) ?: defaultLimitSec
    fun cooldownFor(pkg: String) = customCooldown(pkg) ?: defaultCooldownSec

    // ---------------- groups ----------------

    private var cachedRaw: String? = null
    private var cachedGroups: List<AppGroup> = emptyList()

    var groups: List<AppGroup>
        get() {
            val raw = sp.getString("groups", "[]") ?: "[]"
            if (raw != cachedRaw) {
                cachedGroups = parseGroups(raw)
                cachedRaw = raw
            }
            return cachedGroups
        }
        set(v) = sp.edit().putString("groups", groupsToJson(v)).apply()

    fun groupOf(pkg: String): AppGroup? = groups.firstOrNull { pkg in it.members }

    fun groupById(id: String): AppGroup? = groups.firstOrNull { it.id == id }

    /** Adds or replaces a group. An app lives in one group at most, so members move here. */
    fun saveGroup(g: AppGroup) {
        val others = groups.filter { it.id != g.id }.map { it.copy(members = it.members - g.members.toSet()) }
        groups = (others + g).sortedBy { it.name.lowercase() }
    }

    fun deleteGroup(id: String) {
        groups = groups.filter { it.id != id }
    }

    fun newGroupId(): String = UUID.randomUUID().toString().take(8)

    /** Which timer, limit and cooldown apply to this app. */
    fun ruleFor(pkg: String): Rule {
        val g = groupOf(pkg)
        return if (g != null) Rule("g:${g.id}", g.limitSec, g.cooldownSec, g)
        else Rule(pkg, limitFor(pkg), cooldownFor(pkg), null)
    }

    /** First launch: create a Social group from the social apps that are installed. */
    fun seedDefaults(ctx: Context) {
        if (sp.getBoolean("seeded_social", false)) return
        val pm = ctx.packageManager
        val members = SOCIAL_APPS.filter { pm.getLaunchIntentForPackage(it) != null }
        if (groups.none { it.name.equals("Social", ignoreCase = true) }) {
            saveGroup(AppGroup(newGroupId(), "Social", members, defaultLimitSec, defaultCooldownSec))
        }
        sp.edit().putBoolean("seeded_social", true).apply()
    }

    // ---------------- cooldown lock state (by rule key) ----------------

    fun lockedUntil(key: String): Long = sp.getLong("locked_$key", 0L)

    fun lockedLength(key: String): Long = sp.getLong("locklen_$key", 0L)

    fun startCooldown(key: String, cooldownSec: Int, now: Long): Long {
        val lenMs = cooldownSec * 1000L
        val until = now + lenMs
        val countKey = countKey(key)
        sp.edit()
            .putLong("locked_$key", until)
            .putLong("locklen_$key", lenMs)
            .putInt(countKey, sp.getInt(countKey, 0) + 1)
            .apply()
        return until
    }

    fun cooldownsToday(key: String): Int = sp.getInt(countKey(key), 0)

    fun totalCooldownsToday(): Int {
        val prefix = "cd_${LocalDate.now()}_"
        return sp.all.filterKeys { it.startsWith(prefix) }.values.sumOf { (it as? Int) ?: 0 }
    }

    private fun countKey(key: String) = "cd_${LocalDate.now()}_$key"

    // ---------------- motivational videos ----------------

    var videoOn: Boolean
        get() = sp.getBoolean("video_on", false)
        set(v) = sp.edit().putBoolean("video_on", v).apply()

    var videoShuffle: Boolean
        get() = sp.getBoolean("video_shuffle", true)
        set(v) = sp.edit().putBoolean("video_shuffle", v).apply()

    /** Whether the lock-screen video starts with the sound off. */
    var videoMuted: Boolean
        get() = sp.getBoolean("video_muted", false)
        set(v) = sp.edit().putBoolean("video_muted", v).apply()

    /** Content URIs of the chosen gallery videos, in the order picked. */
    var videos: List<String>
        get() = runCatching {
            val a = JSONArray(sp.getString("videos", "[]"))
            (0 until a.length()).map { a.getString(it) }
        }.getOrDefault(emptyList())
        set(v) = sp.edit().putString("videos", JSONArray(v).toString()).apply()

    /** Which video to start with: random when shuffling, otherwise the next one in turn. */
    fun nextVideoIndex(count: Int): Int {
        if (count <= 0) return -1
        if (videoShuffle) return Random.nextInt(count)
        val i = sp.getInt("video_idx", 0).mod(count)
        sp.edit().putInt("video_idx", i + 1).apply()
        return i
    }

    // ---------------- json ----------------

    private fun parseGroups(raw: String): List<AppGroup> = runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val m = o.getJSONArray("members")
            AppGroup(
                id = o.getString("id"),
                name = o.getString("name"),
                members = (0 until m.length()).map { m.getString(it) },
                limitSec = o.getInt("limit"),
                cooldownSec = o.getInt("cooldown"),
            )
        }
    }.getOrDefault(emptyList())

    private fun groupsToJson(list: List<AppGroup>): String = JSONArray().apply {
        list.forEach { g ->
            put(JSONObject().apply {
                put("id", g.id)
                put("name", g.name)
                put("members", JSONArray(g.members))
                put("limit", g.limitSec)
                put("cooldown", g.cooldownSec)
            })
        }
    }.toString()

    companion object {
        /** Total pause time allowed per day. */
        const val PAUSE_BUDGET_MS = 60 * 60_000L

        /** Pause lengths on offer, in minutes. There is no "until I turn it back on". */
        val PAUSE_OPTIONS = listOf(15, 30, 60)

        /** Seconds the Pause button stays locked after opening the dialog. */
        const val PAUSE_WAIT_SEC = 30

        /** While paused, nudge after this much time in limited apps. */
        const val CHECKIN_MS = 15 * 60_000L

        val SOCIAL_APPS = listOf(
            "com.instagram.android",
            "com.instagram.barcelona", // Threads
            "com.facebook.katana",
            "com.facebook.lite",
            "com.twitter.android", // X
            "com.snapchat.android",
            "com.zhiliaoapp.musically", // TikTok
            "com.ss.android.ugc.trill", // TikTok (some regions)
            "com.reddit.frontpage",
            "com.pinterest",
            "com.linkedin.android",
        )
    }
}
