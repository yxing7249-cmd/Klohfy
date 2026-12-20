package com.mohnish.island

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

enum class CapsulePhase { HIDDEN, APPEARING, VISIBLE, DISAPPEARING }

/**
 * v4.2.0 structural split (BUG-ROOT-CAUSE.md §A): status activities and
 * transient notifications are separate stores merged at render.
 * Notification arrival/removal/auto-hide code cannot touch the status
 * store — the display-time timer only ever calls [IslandState.expireNotification],
 * which operates on [notificationActivities] alone. When a notification
 * expires or is removed, current falls back to the highest-priority
 * status activity (charging resurfaces).
 */
data class IslandUiState(
    val statusActivities: Map<String, CardData> = emptyMap(),
    val notificationActivities: Map<String, CardData> = emptyMap(),
    val currentCardId: String? = null,
    val expanded: Boolean = false,
    val sheet: CardType? = null,
    val capsule: CapsuleData? = null,
    val capsulePhase: CapsulePhase = CapsulePhase.HIDDEN,
    val masterEnabled: Boolean = true,
    val gateHidden: Boolean = false,
    val replyCardId: String? = null,
    val calibrationTick: Int = 0,
    /** One live-reveal at a time (FIX424-LIVE-DISMISS §3.5): card
     *  id + session identity. Hoisted here so slider/scroll/root can
     *  close it; tick resets the 4s timeout on touch. */
    val revealedCardKey: String? = null,
    val revealTouchTick: Int = 0,
    /** Message cards expanded to full text (v4.2.23 chevron). */
    val expandedMessageIds: Set<String> = emptySet(),
    /** Message cards with inline reply field open (v4.2.23). */
    val replyOpenIds: Set<String> = emptySet(),
    /** Notification cards with long-press actions revealed
     *  (v4.2.25): default card is clean, no visible buttons. */
    val actionsRevealedIds: Set<String> = emptySet()
) {
    // v4.2.26: merged/sorted views cached per state instance.
    // cards was re-sorted on EVERY access (IslandRoot reads it
    // many times per recomposition). Cache key includes the
    // Prefs.cardOrder list identity, so a reorder in settings
    // invalidates instantly. Body vars: not in equals/copy.
    @Transient private var cardsCache: List<CardData>? = null
    @Transient private var cardsCacheOrder: List<String>? = null
    @Transient private var orderedCache: List<CardData>? = null
    @Transient private var orderedCacheFor: List<CardData>? = null

    /** Merged view, priority order (Prefs.cardOrder). */
    val cards: List<CardData>
        get() {
            val order = try { Prefs.cardOrder }
            catch (e: Exception) { emptyList() }
            val hit = cardsCache
            if (hit != null && cardsCacheOrder === order) return hit
            val sorted = (statusActivities.values +
                notificationActivities.values)
                .sortedBy { IslandState.priorityIndex(it) }
            cardsCache = sorted
            cardsCacheOrder = order
            return sorted
        }
    val currentCard: CardData?
        get() = cards.firstOrNull { it.id == currentCardId }
            ?: statusActivities.values.minByOrNull { IslandState.priorityIndex(it) }
            ?: cards.firstOrNull()
    val currentType: CardType? get() = currentCard?.type
    /** Stack order: shown/tapped activity full on top, rest below. */
    val orderedCards: List<CardData>
        get() {
            val all = cards
            val hit = orderedCache
            if (hit != null && orderedCacheFor === all) return hit
            val cur = currentCard
            val ordered = if (cur == null) all
            else listOf(cur) + all.filter { it.id != cur.id }
            orderedCache = ordered
            orderedCacheFor = all
            return ordered
        }
    val hasActivity: Boolean
        get() = statusActivities.isNotEmpty() ||
            notificationActivities.isNotEmpty() || capsule != null || sheet != null
}

/**
 * Single source of truth. v4.1 reliability rules kept: previews immune to
 * source removeType; top/last removal while expanded collapses first;
 * current tracked by id; sheet dismissal atomic.
 * v4.2.0: dual-store separation, no status-arrival current-stealing
 * (Expressive keeps the charging pill when recording/stopwatch starts;
 * swipe swaps), state-change callback so window visibility is
 * state-driven, diagnostic logging on every mutation.
 */
object IslandState {
    private val _state = MutableStateFlow(IslandUiState())
    val state: StateFlow<IslandUiState> = _state
    private val handler = Handler(Looper.getMainLooper())
    private var pendingCapsule: CapsuleData? = null
    /** Newest live card id: expiry fallback lands here first. */
    @Volatile private var lastStatusArrivalId: String? = null
    private var capsuleGeneration: Int = 0
    private var capsuleRunnable: Runnable? = null
    private var lastGuardLogAtMs: Long = 0L
    private val pendingRemovals = mutableSetOf<String>()

    fun toggleMessageExpanded(id: String) {
        _state.update {
            it.copy(expandedMessageIds =
                if (id in it.expandedMessageIds) {
                    it.expandedMessageIds - id
                } else it.expandedMessageIds + id)
        }
    }

    fun setActionsRevealed(id: String, revealed: Boolean) {
        _state.update {
            it.copy(actionsRevealedIds =
                if (revealed) it.actionsRevealedIds + id
                else it.actionsRevealedIds - id)
        }
    }

    fun toggleReplyOpen(id: String) {
        _state.update {
            it.copy(replyOpenIds =
                if (id in it.replyOpenIds) it.replyOpenIds - id
                else it.replyOpenIds + id)
        }
    }

    /** OverlayController hooks this: card arrival re-shows a GONE window. */
    @Volatile var onStateChanged: (() -> Unit)? = null

    /** Last swipe-dismissed card + time. The stack exit animation
     *  must not retain a ghost for a card whose exit slide already
     *  played (mid-stack remove animation, study §4). */
    @Volatile var lastDismissedId: String? = null
        private set
    @Volatile var lastDismissedAtMs: Long = 0L
        private set

    private fun notifyChanged() {
        try { onStateChanged?.invoke() } catch (e: Exception) {
            DiagLog.log(DiagLog.STATE, "onStateChanged failed: ${e.javaClass.simpleName}")
        }
    }

    fun refreshMaster() {
        _state.update { it.copy(masterEnabled = Prefs.masterEnabled) }
        notifyChanged()
    }

    fun setGateHidden(hidden: Boolean) {
        val before = _state.value.gateHidden
        _state.update { if (it.gateHidden == hidden) it else it.copy(gateHidden = hidden) }
        if (before != hidden) {
            DiagLog.log(DiagLog.GATE, "gateHidden $before -> $hidden")
            notifyChanged()
        }
    }

    fun bumpCalibration() {
        _state.update { it.copy(calibrationTick = it.calibrationTick + 1) }
        notifyChanged() // profile on/off flip re-evaluates the gate
    }

    internal fun priorityIndex(card: CardData): Int {
        val idx = try { Prefs.cardOrderIndex(card.type.key) }
        catch (e: Exception) { -1 }
        if (idx >= 0) return idx
        val size = try { Prefs.cardOrder.size }
        catch (e: Exception) { 0 }
        return size + card.type.ordinal
    }

    private fun sortedIds(map: Map<String, CardData>): List<String> =
        map.values.sortedBy { priorityIndex(it) }.map { it.id }

    /** Re-point current if it vanished: status first, then notifications. */
    private fun IslandUiState.withValidCurrent(): IslandUiState {
        val all = statusActivities + notificationActivities
        if (currentCardId != null && all.containsKey(currentCardId)) return this
        return copy(
            currentCardId = ActivityStores.fallbackId(
                sortedIds(statusActivities), sortedIds(notificationActivities)
            )
        )
    }

    fun upsertCard(card: CardData, stealIfNew: Boolean = true) {
        // Defence-in-depth (FIX424-LIVE-DISMISS §5.2): a stamped
        // card whose session is live-hidden never re-enters, even
        // if a producer gate is bypassed. Preview cards unstamped.
        val stamped = card.extra["liveSession"]
        if (!stamped.isNullOrEmpty() && !card.isPreview) {
            val hidden = try {
                SuppressionStore.liveRecord(card.type.key)
            } catch (e: Exception) { null }
            if (hidden != null && hidden.sessionKeyHash == stamped) {
                val now = System.currentTimeMillis()
                if (now - lastGuardLogAtMs > 60_000L) {
                    lastGuardLogAtMs = now
                    DiagLog.log(
                        DiagLog.STATE,
                        "upsert guard dropped type=${card.type.key} " +
                            "session=${stamped.take(12)}"
                    )
                }
                return
            }
        }
        pendingRemovals.remove(card.id)
        val store = ActivityStores.storeFor(
            card.type.key, card.isOngoing,
            isCall = card.extra["call"] == "true"
        )
        var isNew = false
        var stole = false
        _state.update { s ->
            isNew = !s.statusActivities.containsKey(card.id) &&
                !s.notificationActivities.containsKey(card.id)
            val (status, notif) = ActivityStores.upsert(
                s.statusActivities, s.notificationActivities, card.id, card, store
            )
            // Newest live alert takes the collapsed pill (v4.2.19):
            // a NEW status card steals unless a guard applies
            // (expanded / call / fresh transient notification).
            // Updates never steal; swipe-swap still cycles all.
            val current = s.currentCard
            stole = stealIfNew && LivePriorityLogic.shouldSteal(
                isNewCard = isNew,
                isStatusStore =
                    store == ActivityStores.Store.STATUS,
                isPreview = card.isPreview,
                expanded = s.expanded,
                currentIsCall = current?.extra?.get("call") == "true",
                newIsCall = card.extra["call"] == "true",
                currentIsTransientNotif = current != null &&
                    current.id in s.notificationActivities &&
                    !current.isOngoing,
                currentAgeMs = current?.let {
                    System.currentTimeMillis() - it.updatedAt
                } ?: Long.MAX_VALUE,
                notifDisplayMs = NotifDisplayLogic.displayMs(
                    Prefs.notificationAutoHideSeconds
                )
            )
            if (isNew && store == ActivityStores.Store.STATUS &&
                !card.isPreview
            ) {
                lastStatusArrivalId = card.id
            }
            val currentId = when {
                stole -> card.id
                s.currentCardId != null &&
                    (status.containsKey(s.currentCardId) ||
                        notif.containsKey(s.currentCardId)) -> s.currentCardId
                else -> ActivityStores.fallbackId(sortedIds(status), sortedIds(notif))
            }
            s.copy(
                statusActivities = status,
                notificationActivities = notif,
                currentCardId = currentId
            )
        }
        if (isNew) {
            val s = _state.value
            DiagLog.log(
                DiagLog.STATE,
                "upsert new ${DiagLog.idField(card.id)} type=${card.type.key} store=$store stole=$stole " +
                    "status=${DiagLog.idsHash(s.statusActivities.keys)} " +
                    "notif=${DiagLog.idsHash(s.notificationActivities.keys)} " +
                    "current=${DiagLog.idHash(s.currentCardId)}"
            )
        }
        notifyChanged()
    }

    private fun removeFromStores(s: IslandUiState, id: String): IslandUiState =
        s.copy(
            statusActivities = s.statusActivities - id,
            notificationActivities = s.notificationActivities - id,
            replyCardId = if (s.replyCardId == id) null else s.replyCardId
        ).withValidCurrent().let {
            if (it.statusActivities.isEmpty() &&
                it.notificationActivities.isEmpty() && it.sheet == null
            ) it.copy(expanded = false) else it
        }

    fun removeCardNow(id: String) {
        pendingRemovals.remove(id)
        val existed = _state.value.let {
            it.statusActivities.containsKey(id) ||
                it.notificationActivities.containsKey(id)
        }
        _state.update { removeFromStores(it, id) }
        drainPendingCapsule()
        if (existed) {
            val s = _state.value
            DiagLog.log(
                DiagLog.STATE,
                "remove ${DiagLog.idField(id)} " +
                    "status=${DiagLog.idsHash(s.statusActivities.keys)} " +
                    "notif=${DiagLog.idsHash(s.notificationActivities.keys)} " +
                    "current=${DiagLog.idHash(s.currentCardId)}"
            )
        }
        notifyChanged()
    }

    /**
     * Display-time expiry: notification store ONLY. Structurally cannot
     * remove a status pill. Current falls back to status (charging).
     */
    fun expireNotification(id: String) {
        pendingRemovals.remove(id)
        val wasCurrent = _state.value.currentCardId == id
        _state.update { s ->
            val next = s.copy(
                notificationActivities =
                    ActivityStores.expireNotification(s.notificationActivities, id),
                replyCardId = if (s.replyCardId == id) null else s.replyCardId
            )
            // Land on the newest live pill, not priority order.
            val newest = lastStatusArrivalId
            if (wasCurrent && newest != null &&
                newest in next.statusActivities
            ) {
                next.copy(currentCardId = newest)
            } else {
                next.withValidCurrent()
            }
        }
        val s = _state.value
        DiagLog.log(
            DiagLog.STATE,
            "expireNotification ${DiagLog.idField(id)} wasCurrent=$wasCurrent " +
                "status=${DiagLog.idsHash(s.statusActivities.keys)} " +
                "current=${DiagLog.idHash(s.currentCardId)}"
        )
        notifyChanged()
    }

    /**
     * Notification removed by the system: remove only cards carrying that
     * exact sbnKey (clock/voice/nav/progress/sports are status-store but
     * notification-backed). Synthetic status cards have no sbnKey and
     * can never match.
     */
    fun removeBySbnKey(key: String) {
        val victims = _state.value.cards
            .filter { it.extra["sbnKey"] == key }
            .map { it.id }
        DiagLog.log(DiagLog.STATE, "removeBySbnKey hash=${DiagLog.idHash(key)} victims=${DiagLog.idsHash(victims)}")
        victims.forEach { removeCard(it) }
    }

    /** Twin removal: every card matching a session identity. */
    fun removeCardsMatchingSession(
        identity: SessionHideLogic.SessionIdentity,
        excludeId: String? = null
    ) {
        val records = listOf(
            SuppressionRecord(
                key = identity.key, pkg = identity.pkg,
                typeKey = identity.typeKey, fingerprint = "",
                mode = SwipeDismissLogic.DismissMode.HIDE,
                dismissedAtWallMs = 0, postTimeMs = 0,
                transient = false, kind = SuppressionKind.SESSION_HIDE,
                channelId = identity.channelId,
                category = identity.category,
                notifId = identity.notifId, tagHash = identity.tagHash
            )
        )
        val victims = _state.value.cards.filter { card ->
            if (card.id == excludeId) return@filter false
            val key = card.extra["sbnKey"] ?: return@filter false
            val cardIdentity = SessionHideLogic.SessionIdentity(
                key = key, pkg = card.packageName ?: "",
                notifId = card.extra["notifId"]?.toIntOrNull() ?: 0,
                tagHash = card.extra["tagHash"] ?: "",
                channelId = card.extra["channelId"] ?: "",
                category = card.extra["category"] ?: "",
                typeKey = card.type.key
            )
            SessionHideLogic.sessionMatch(records[0], cardIdentity) != null
        }.map { it.id }
        victims.forEach { dismissCard(it) }
    }

    /** Listener reconnect prune: drop notification-backed cards whose
     *  notification died while disconnected. Synthetic cards untouched. */
    fun pruneStaleNotificationCards(activeSbnKeys: Set<String>) {
        val victims = _state.value.cards
            .filter { card ->
                val key = card.extra["sbnKey"]
                key != null && key !in activeSbnKeys && !card.isPreview
            }
            .map { it.id }
        if (victims.isNotEmpty()) {
            DiagLog.log(DiagLog.STATE, "prune stale notification cards ${DiagLog.idsHash(victims)}")
            victims.forEach { removeCardNow(it) }
        }
    }

    /** Collapse-then-remove when the expanded top/last card leaves. */
    fun removeCard(id: String) {
        val s = _state.value
        if (s.cards.none { it.id == id }) return
        val isTop = s.orderedCards.firstOrNull()?.id == id
        if (s.expanded && (isTop || s.cards.size == 1)) {
            if (!pendingRemovals.add(id)) return
            setExpanded(false)
            handler.postDelayed({ removeCardNow(id) }, 450)
        } else {
            removeCardNow(id)
        }
    }

    /**
     * Swipe-dismiss removal (v4.2.2): immediate, stack stays
     * expanded, current = next card below (not status-first
     * fallback — dismissing [Notif A, Notif B, Charging] must glide
     * B up, not reshuffle). Never collapse-then-delay; that is
     * removeCard's job for system-initiated removal.
     */
    fun dismissCard(id: String): Boolean {
        pendingRemovals.remove(id)
        var removed = false
        _state.update { s ->
            if (s.cards.none { it.id == id }) return@update s
            removed = true
            val orderedIds = s.orderedCards.map { it.id }
            val nextCurrent = SwipeDismissLogic.nextCurrentId(
                orderedIds, id, s.currentCard?.id
            )
            val status = s.statusActivities - id
            val notif = s.notificationActivities - id
            s.copy(
                statusActivities = status,
                notificationActivities = notif,
                currentCardId = nextCurrent,
                replyCardId = if (s.replyCardId == id) null else s.replyCardId,
                expanded = if (status.isEmpty() && notif.isEmpty() &&
                    s.sheet == null
                ) false else s.expanded
            )
        }
        if (removed) {
            drainPendingCapsule()
            lastDismissedId = id
            lastDismissedAtMs = System.currentTimeMillis()
            DiagLog.log(
                DiagLog.STATE,
                "dismissCard ${DiagLog.idField(id)} " +
                    "current=${DiagLog.idHash(_state.value.currentCardId)} " +
                    "expanded=${_state.value.expanded}"
            )
            notifyChanged()
        }
        return removed
    }

    /** Live sources delete by type; previews are immune. Status store
     *  only in practice (these types classify as status). */
    fun removeType(type: CardType) {
        val s = _state.value
        val victims = s.cards.filter { it.type == type && !it.isPreview }
        if (victims.isEmpty()) return
        DiagLog.log(DiagLog.STATE, "removeType ${type.key} victims=${DiagLog.idsHash(victims.map { it.id })}")
        val topId = s.orderedCards.firstOrNull()?.id
        val topVictim = victims.firstOrNull { it.id == topId }
        if (s.expanded && topVictim != null) {
            victims.filter { it.id != topVictim.id }.forEach { removeCardNow(it.id) }
            removeCard(topVictim.id)
        } else {
            victims.forEach { removeCardNow(it.id) }
        }
    }

    /** Master-off: preview cards never resurrect on master-on.
     *  Live cards stay; their sources re-validate on restart. */
    fun removePreviewCards() {
        _state.value.cards.filter { it.isPreview }
            .forEach { removeCardNow(it.id) }
    }

    fun cardOf(type: CardType): CardData? =
        _state.value.cards.firstOrNull { it.type == type && !it.isPreview }
            ?: _state.value.cards.firstOrNull { it.type == type }

    fun hasPreview(type: CardType): Boolean =
        _state.value.cards.any { it.type == type && it.isPreview }

    fun setExpanded(expanded: Boolean) {
        _state.update { s ->
            var status = s.statusActivities
            var notif = s.notificationActivities
            if (!expanded) {
                // Off-state flashlight card leaves on collapse (scoped).
                status = status.filterValues {
                    !(it.type == CardType.FLASHLIGHT && !it.isOn && !it.isPreview)
                }
                notif = notif.filterValues {
                    !(it.type == CardType.FLASHLIGHT && !it.isOn && !it.isPreview)
                }
            }
            s.copy(
                statusActivities = status,
                notificationActivities = notif,
                expanded = expanded,
                replyCardId = if (expanded) s.replyCardId else null
            ).withValidCurrent()
        }
        if (!expanded) setRevealed(null)
        notifyChanged()
        if (!expanded) drainPendingCapsule()
    }

    fun setSheet(sheet: CardType?) {
        _state.update { it.copy(sheet = sheet, expanded = sheet != null || it.expanded) }
        notifyChanged()
    }

    /** Atomic sheet dismissal (no resurrect race). */
    fun collapseSheet() {
        _state.update { s ->
            val sheet = s.sheet
            if (sheet == null) {
                s.copy(expanded = false, replyCardId = null)
            } else {
                s.copy(
                    statusActivities = s.statusActivities.filterValues {
                        it.type != sheet || it.isPreview
                    },
                    notificationActivities = s.notificationActivities.filterValues {
                        it.type != sheet || it.isPreview
                    },
                    sheet = null, expanded = false, replyCardId = null
                ).withValidCurrent()
            }
        }
        setRevealed(null)
        notifyChanged()
        drainPendingCapsule()
    }

    fun bringToTop(type: CardType) {
        _state.update { s ->
            val target = s.cards.firstOrNull { it.type == type } ?: return@update s
            s.copy(currentCardId = target.id)
        }
        notifyChanged()
    }

    fun bringToTopId(id: String) {
        _state.update { s ->
            if (s.statusActivities.containsKey(id) ||
                s.notificationActivities.containsKey(id)
            ) s.copy(currentCardId = id) else s
        }
        notifyChanged()
    }

    fun swapCurrent(direction: Int) {
        var from: String? = null
        var to: String? = null
        _state.update { s ->
            // Rotate over s.cards (stable priority order, both stores:
            // charging/status/notification pills all included). NOT
            // orderedCards — see PillRotation. Resolve the shown card
            // via currentCard (fallback-aware), not raw currentCardId,
            // so a null/stale id still steps from the pill on screen.
            // Computed inside update{} so a card removed concurrently
            // cannot leave currentCardId pointing at a dead card.
            from = s.currentCard?.id
            to = PillRotation.nextId(s.cards.map { it.id }, from, direction)
            if (to == null || to == s.currentCardId) s
            else s.copy(currentCardId = to)
        }
        if (to != null && to != from) {
            DiagLog.log(
                DiagLog.STATE,
                "swap dir=$direction from=${DiagLog.idHash(from)} " +
                    "to=${DiagLog.idHash(to)}"
            )
        }
        notifyChanged()
    }

    fun setReplyCard(id: String?) {
        _state.update { it.copy(replyCardId = id, expanded = id != null || it.expanded) }
        notifyChanged()
    }

    fun setRevealed(key: String?) {
        _state.update {
            if (it.revealedCardKey == key) it
            else it.copy(revealedCardKey = key)
        }
    }

    fun touchReveal() {
        _state.update { it.copy(revealTouchTick = it.revealTouchTick + 1) }
    }

    fun showCapsule(data: CapsuleData) {
        // Marshal to main: network callbacks arrive off-thread and
        // raced the queue (FIX424-QUICK-ALERT §1.2).
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { showCapsule(data) }
            return
        }
        val s = _state.value
        val action = CapsulePreemptLogic.decide(
            showingEvent = s.capsule?.event?.name,
            expanded = s.expanded,
            incomingEvent = data.event.name,
            enabled = Prefs.capsuleEventEnabled(data.event.key),
            masterEnabled = Prefs.masterEnabled
        )
        when (action) {
            CapsulePreemptLogic.Action.IGNORE -> return
            CapsulePreemptLogic.Action.PEND -> {
                pendingCapsule = data
                DiagLog.log(
                    DiagLog.STATE,
                    "capsule PEND ${data.event} (latest-only)"
                )
            }
            CapsulePreemptLogic.Action.PRESENT -> presentCapsule(data, false)
            CapsulePreemptLogic.Action.REPLACE -> {
                DiagLog.log(
                    DiagLog.STATE,
                    "capsule REPLACE ${s.capsule?.event} -> ${data.event}"
                )
                presentCapsule(data, true)
            }
            CapsulePreemptLogic.Action.REFRESH -> {
                DiagLog.log(
                    DiagLog.STATE, "capsule REFRESH ${data.event}"
                )
                // Capsule->capsule restarts arc + bounce even
                // for the same event: present the fresh data
                // (new identity) and reset the timer.
                presentCapsule(data, replaced = true)
            }
        }
    }

    private fun presentCapsule(data: CapsuleData, replaced: Boolean) {
        DiagLog.log(
            DiagLog.STATE,
            "capsule ${data.event} replaced=$replaced visibleMs=" +
                CapsulePreemptLogic.visibleMs(
                    data.event.name, Prefs.capsuleDurationSeconds
                )
        )
        _state.update {
            it.copy(
                capsule = data,
                capsulePhase = if (replaced) CapsulePhase.VISIBLE
                else CapsulePhase.APPEARING
            )
        }
        notifyChanged()
        scheduleCapsuleExpiry(data, replaced)
    }

    private fun scheduleCapsuleExpiry(data: CapsuleData, replaced: Boolean) {
        capsuleGeneration++
        val generation = capsuleGeneration
        capsuleRunnable?.let { handler.removeCallbacks(it) }
        val settingSeconds = Prefs.capsuleDurationSeconds
        val disappearAt = CapsulePreemptLogic.disappearAtMs(
            0L, data.event.name, settingSeconds, replaced
        )
        val disappearMs = CapsulePreemptLogic.disappearMs(data.event.name)
        val toDisappear = Runnable {
            if (generation != capsuleGeneration) return@Runnable
            _state.update {
                it.copy(capsulePhase = CapsulePhase.DISAPPEARING)
            }
            notifyChanged()
            val toHidden = Runnable {
                if (generation != capsuleGeneration) return@Runnable
                _state.update {
                    it.copy(
                        capsule = null,
                        capsulePhase = CapsulePhase.HIDDEN
                    )
                }
                notifyChanged()
                drainPendingCapsule()
            }
            capsuleRunnable = toHidden
            handler.postDelayed(toHidden, disappearMs)
        }
        capsuleRunnable = toDisappear
        handler.postDelayed(toDisappear, disappearAt)
        if (!replaced) {
            val toVisible = Runnable {
                if (generation != capsuleGeneration) return@Runnable
                if (_state.value.capsulePhase == CapsulePhase.APPEARING) {
                    _state.update {
                        it.copy(capsulePhase = CapsulePhase.VISIBLE)
                    }
                    notifyChanged()
                }
            }
            handler.postDelayed(
                toVisible, CapsulePreemptLogic.appearMs(data.event.name)
            )
        }
    }

    /** Drain the single pending alert on every collapse path. */
    fun drainPendingCapsule() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { drainPendingCapsule() }
            return
        }
        val pending = pendingCapsule ?: return
        val s = _state.value
        if (s.expanded) return
        pendingCapsule = null
        if (!Prefs.capsuleEventEnabled(pending.event.key) ||
            !Prefs.masterEnabled
        ) return
        if (s.capsule != null) {
            // Fresh identity either way: arc + bounce restart.
            presentCapsule(pending, replaced = true)
        } else {
            presentCapsule(pending, replaced = false)
        }
    }

    fun dismissCapsule() {
        capsuleGeneration++
        capsuleRunnable?.let { handler.removeCallbacks(it) }
        pendingCapsule = null
        _state.update {
            it.copy(capsule = null, capsulePhase = CapsulePhase.HIDDEN)
        }
        notifyChanged()
    }
}
