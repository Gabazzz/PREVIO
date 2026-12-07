package app.previo.financas

import android.content.Context

/**
 * Prevents the same system notification from being logged as a transaction
 * more than once. Android can call onNotificationPosted() again for a
 * notification that hasn't changed from the user's perspective — e.g. Gmail
 * reposting the same message notification when its read/unread state or
 * grouping changes — and sbn.key stays stable across those reposts, so
 * tracking a small set of recently-seen keys is enough to make the listener
 * idempotent without needing to understand why a repost happened.
 */
object NotificationDedup {
    private const val PREFS_NAME = "previo_notif_dedup"
    private const val KEY_PROCESSED = "processed_keys"
    private const val MAX_KEPT = 200

    fun alreadyProcessed(context: Context, key: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return key in (prefs.getStringSet(KEY_PROCESSED, emptySet()) ?: emptySet())
    }

    fun markProcessed(context: Context, key: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val current = (prefs.getStringSet(KEY_PROCESSED, emptySet()) ?: emptySet()).toMutableSet()
        current.add(key)
        // SharedPreferences string sets are unordered, so this is a crude cap
        // rather than a true "oldest first" eviction — good enough to stop
        // unbounded growth without needing a real queue/database here.
        val capped = if (current.size > MAX_KEPT) current.toList().takeLast(MAX_KEPT).toSet() else current
        prefs.edit().putStringSet(KEY_PROCESSED, capped).apply()
    }
}
