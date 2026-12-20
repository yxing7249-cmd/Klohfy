package com.mohnish.island

import android.content.Context
import android.content.SharedPreferences

/**
 * Seen/expired registry (FIX426-A §5.3): hash-only memory so an
 * expired or freshness-suppressed transient card cannot resurrect
 * on repost/rescan. Cap 500, TTL 7 days, commit-on-write.
 */
object SeenStore {
    private const val PREFS = "mohnish_island_seen"
    private const val KEY = "seen_v1"
    private val lock = Any()
    private var sp: SharedPreferences? = null
    private var cache: MutableList<SeenRecord>? = null

    fun init(context: Context) {
        synchronized(lock) {
            if (sp == null) {
                sp = context.applicationContext
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                loadLocked()
            }
        }
    }

    private fun loadLocked() {
        val raw = sp?.getString(KEY, "") ?: ""
        val parsed = SeenLogic.decodeAll(raw)
        val pruned = SeenLogic.prune(parsed, System.currentTimeMillis())
        cache = pruned.toMutableList()
        if (pruned.size != parsed.size) persistLocked()
    }

    private fun persistLocked() {
        sp?.edit()?.putString(
            KEY, SeenLogic.encodeAll(cache ?: emptyList())
        )?.commit()
    }

    fun find(identityHash: String): SeenRecord? = synchronized(lock) {
        if (cache == null) loadLocked()
        cache?.firstOrNull { it.identityHash == identityHash }
    }

    fun record(record: SeenRecord) {
        synchronized(lock) {
            if (cache == null) loadLocked()
            val existing = cache?.firstOrNull {
                it.identityHash == record.identityHash
            }
            // QA v4.2.6: identical reposts (WhatsApp every few
            // seconds) update memory only — no synchronous disk
            // commit per repost. Core-field changes still commit.
            val identical = existing != null &&
                existing.stableFp == record.stableFp &&
                existing.latestMsgTs == record.latestMsgTs &&
                existing.msgCount == record.msgCount &&
                existing.lastDecision == record.lastDecision
            cache = SeenLogic.upsert(
                cache ?: emptyList(), record, System.currentTimeMillis()
            ).toMutableList()
            if (!identical) persistLocked()
        }
    }

    fun count(): Int = synchronized(lock) {
        if (cache == null) loadLocked()
        cache?.size ?: 0
    }
}
