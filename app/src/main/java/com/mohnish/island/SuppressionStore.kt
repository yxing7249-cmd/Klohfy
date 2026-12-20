package com.mohnish.island

import android.content.Context
import android.content.SharedPreferences

/**
 * Persisted dismissal records (v4.2.4): fingerprint tombstones for
 * clearable notifications + session-hide records for live cards
 * (FIX424-NOTIF-HIDE §3 + FIX424-LIVE-DISMISS §5.1, one store).
 * Records are hashes/identity only — no message content stored.
 * v2 schema with v1 migration; v1 key kept untouched one release.
 */
object SuppressionStore {
    private const val PREFS = "mohnish_island_suppression"
    private const val KEY_V2 = "records_v2"
    private const val KEY_V1 = "records_v1"
    private val lock = Any()
    private var sp: SharedPreferences? = null
    private var cache: MutableList<SuppressionRecord>? = null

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
        val now = System.currentTimeMillis()
        val rawV2 = sp?.getString(KEY_V2, null)
        val parsed: List<SuppressionRecord>
        val migrated: Boolean
        if (rawV2 != null) {
            parsed = SuppressionCodec.decodeAll(rawV2)
            migrated = false
        } else {
            val rawV1 = sp?.getString(KEY_V1, "") ?: ""
            parsed = SuppressionCodec.decodeAll(rawV1, v1 = true)
            migrated = rawV1.isNotBlank()
        }
        val pruned = SuppressionLogic.prune(parsed, now)
        cache = pruned.toMutableList()
        if (migrated || pruned.size != parsed.size) persistLocked()
        DiagLog.log(
            DiagLog.NOTIF,
            "suppression loaded count=${pruned.size} " +
                "sessionRecords=${pruned.count { it.kind == SuppressionKind.SESSION_HIDE }} " +
                "expired=${parsed.size - pruned.size} migrated=$migrated"
        )
    }

    private fun persistLocked() {
        // commit(), not apply(): the record must survive a process
        // kill mid-commit (FIX423-SWIPE §3.3 step 1).
        sp?.edit()?.putString(
            KEY_V2, SuppressionCodec.encodeAll(cache ?: emptyList())
        )?.commit()
    }

    fun records(): List<SuppressionRecord> = synchronized(lock) {
        if (cache == null) loadLocked()
        (cache ?: emptyList()).toList()
    }

    fun count(): Int = records().size

    fun sessionCount(): Int =
        records().count { it.kind == SuppressionKind.SESSION_HIDE }

    /**
     * Record before any cancel/removal. Dedupe by key: a session
     * record and fingerprint record for the same key never coexist
     * (newest swipe wins, FIX424-NOTIF-HIDE §4.1).
     */
    fun add(record: SuppressionRecord) {
        synchronized(lock) {
            if (cache == null) loadLocked()
            val list = cache ?: mutableListOf()
            list.removeAll { it.key == record.key }
            list.add(record)
            cache = SuppressionLogic.prune(
                list, System.currentTimeMillis()
            ).toMutableList()
            persistLocked()
        }
        DiagLog.log(
            DiagLog.NOTIF,
            "suppression record keyHash=${DiagLog.idHash(record.key)} " +
                "pkg=${record.pkg} type=${record.typeKey} " +
                "kind=${record.kind} fp=${record.fingerprint.take(12)} " +
                "mode=${record.mode} count=${count()}"
        )
    }

    fun remove(record: SuppressionRecord) {
        synchronized(lock) {
            if (cache == null) loadLocked()
            cache?.removeAll {
                it.key == record.key && it.kind == record.kind &&
                    it.sessionKeyHash == record.sessionKeyHash &&
                    (record.kind == SuppressionKind.SESSION_HIDE ||
                        it.fingerprint == record.fingerprint)
            }
            persistLocked()
        }
    }

    fun removeByKey(key: String) {
        synchronized(lock) {
            if (cache == null) loadLocked()
            if (cache?.removeAll { it.key == key } == true) {
                persistLocked()
            }
        }
    }

    /** Replace a record in place (auxFlag / un-stamp updates). */
    fun update(record: SuppressionRecord) {
        synchronized(lock) {
            if (cache == null) loadLocked()
            val list = cache ?: return
            val idx = list.indexOfFirst {
                it.key == record.key && it.kind == record.kind
            }
            if (idx >= 0) {
                list[idx] = record
                persistLocked()
            }
        }
    }

    fun recordForKey(key: String): SuppressionRecord? =
        records().firstOrNull { it.key == key }

    /** Own-source live-hide record by type (charging/media/torch). */
    fun liveRecord(typeKey: String): SuppressionRecord? =
        records().firstOrNull {
            it.kind == SuppressionKind.SESSION_HIDE &&
                it.typeKey == typeKey && it.sessionKeyHash.isNotEmpty()
        }

    fun clearLive(typeKey: String, reason: String) {
        val record = liveRecord(typeKey) ?: return
        remove(record)
        DiagLog.log(
            DiagLog.NOTIF,
            "liveHide cleared type=$typeKey " +
                "session=${record.sessionKeyHash.take(12)} reason=$reason"
        )
    }

    /** Shade removal observed: stamp first time only, never delete
     *  here (session clear-check owns deletion after grace). */
    fun stampRemoved(key: String, nowMs: Long = System.currentTimeMillis()) {
        var stamped = false
        synchronized(lock) {
            if (cache == null) loadLocked()
            val list = cache ?: return
            for (i in list.indices) {
                val r = list[i]
                if (r.key == key && r.removedAtWallMs == 0L) {
                    list[i] = r.copy(removedAtWallMs = nowMs)
                    stamped = true
                }
            }
            if (stamped) persistLocked()
        }
        if (stamped) {
            DiagLog.log(
                DiagLog.NOTIF,
                "suppression removed-stamp keyHash=${DiagLog.idHash(key)}"
            )
        }
    }

    /** Reconnect rescan: stamp records whose key left the shade.
     *  Own-source live records (live:* keys) are not shade keys and
     *  must never be stamped absent. */
    fun stampAbsent(
        activeKeys: Set<String>, nowMs: Long = System.currentTimeMillis()
    ) {
        synchronized(lock) {
            if (cache == null) loadLocked()
            val list = cache ?: return
            var changed = false
            for (i in list.indices) {
                val r = list[i]
                if (!r.key.startsWith("live:") &&
                    r.key !in activeKeys && r.removedAtWallMs == 0L
                ) {
                    list[i] = r.copy(removedAtWallMs = nowMs)
                    changed = true
                }
            }
            val pruned = SuppressionLogic.prune(list, nowMs)
            if (changed || pruned.size != list.size) {
                cache = pruned.toMutableList()
                persistLocked()
            }
        }
    }

    fun hasKey(key: String): Boolean = records().any { it.key == key }

    // ---- Own-source epochs (charging plug / torch on) ----
    fun epoch(name: String): Int = synchronized(lock) {
        sp?.getInt("epoch_$name", 0) ?: 0
    }

    fun bumpEpoch(name: String): Int = synchronized(lock) {
        val next = (sp?.getInt("epoch_$name", 0) ?: 0) + 1
        sp?.edit()?.putInt("epoch_$name", next)?.commit()
        next
    }

    fun lastPlugType(): Int = synchronized(lock) {
        sp?.getInt("last_plug_type", 0) ?: 0
    }

    fun setLastPlugType(v: Int) {
        synchronized(lock) {
            sp?.edit()?.putInt("last_plug_type", v)?.commit()
        }
    }
}
