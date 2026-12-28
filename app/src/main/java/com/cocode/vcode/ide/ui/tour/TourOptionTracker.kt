package com.cocode.vcode.ide.ui.tour

import android.content.Context

/**
 * Tracks seen option IDs per dynamic toolbar tour so Focora `1.0.6`'s integer `<tutorialKey>_count`
 * never skips unseen options when different symbols expose different option subsets.
 */
object TourOptionTracker {

    private const val PREFS_NAME = "vcode_tour_options"

    @JvmStatic
    fun getSeenOptions(
        context: Context,
        tourKey: String,
        sessionSeen: Set<String>
    ): Set<String> {
        if (TourDebugConfig.isAlwaysShowEnabled(context)) {
            return HashSet(sessionSeen)
        }
        val persisted = readPersistedSet(context, tourKey)
        if (sessionSeen.isEmpty()) {
            return persisted
        }
        val merged = HashSet<String>(persisted.size + sessionSeen.size)
        merged.addAll(persisted)
        merged.addAll(sessionSeen)
        return merged
    }

    @JvmStatic
    fun <T> filterUnseen(
        context: Context,
        tourKey: String,
        sessionSeen: Set<String>,
        items: List<T>,
        idExtractor: (T) -> String
    ): List<T> {
        if (items.isEmpty()) {
            return emptyList()
        }
        val seen = getSeenOptions(context, tourKey, sessionSeen)
        if (seen.isEmpty()) {
            return ArrayList(items)
        }
        val unseen = ArrayList<T>(items.size)
        for (item in items) {
            if (!seen.contains(idExtractor(item))) {
                unseen.add(item)
            }
        }
        return unseen
    }

    @JvmStatic
    fun markSeen(
        context: Context,
        tourKey: String,
        sessionSeen: MutableSet<String>,
        optionIds: Collection<String>
    ) {
        if (optionIds.isEmpty()) {
            return
        }
        sessionSeen.addAll(optionIds)
        if (TourDebugConfig.isAlwaysShowEnabled(context)) {
            return
        }
        val merged = readPersistedSet(context, tourKey)
        merged.addAll(optionIds)
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(tourKey, merged)
            .apply()
    }

    private fun readPersistedSet(context: Context, tourKey: String): HashSet<String> {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getStringSet(tourKey, null)
        // Always copy the set returned by SharedPreferences.getStringSet before mutating it.
        return if (raw != null) HashSet(raw) else HashSet()
    }
}
