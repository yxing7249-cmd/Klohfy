package com.mohnish.island

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** Media-session source (spec §2.1). Polls + callbacks.
 *  v4.2.19 locked rule: live pill NEVER auto-hides. Paused media
 *  stays until dismiss / session end (the old inactive timeout
 *  removed a paused Spotify pill after seconds — removed). */
object MediaSource {
    private var controller: MediaController? = null
    private var callback: MediaController.Callback? = null
    private val handler = Handler(Looper.getMainLooper())
    private var lastLaunchAt: Long = 0
    private var started = false
    private var lastLoggedSession: String? = null
    private var lastSecurityLogMs = 0L

    @Volatile var currentPackage: String = ""; private set
    private var appContext: Context? = null
    // v4.2.3 optimistic seek hold (FIX423-SEEK §3.2).
    private var pendingSeek: SeekScrubLogic.State = SeekScrubLogic.Idle
    private var pendingTrackKey: String = ""
    private var artCacheKey: String = ""
    private var artCache: Bitmap? = null
    // v4.2.26: last published visible signature (position excluded,
    // derived locally from the anchor) + tick state for backoff.
    private var lastPublishedSig: String? = null
    private var hasSession = false
    private var artMissing = false
    private var tickRunnable: Runnable? = null

    fun start(context: Context) {
        appContext = context.applicationContext
        if (started) return
        val app = context.applicationContext
        val tick = object : Runnable {
            override fun run() {
                refresh(app)
                // v4.2.26 backoff: callbacks carry track/play
                // changes; poll only discovers session switches
                // and late art. Gate-hidden/master-off/no-session
                // all slow down (screen-on refreshes instantly
                // via refreshNow from the gate receiver).
                handler.postDelayed(
                    this,
                    PollBackoffLogic.mediaDelayMs(
                        masterEnabled = Prefs.masterEnabled,
                        integrationEnabled =
                            Prefs.integrationEnabled("media"),
                        gateHidden = IslandState.state.value.gateHidden,
                        hasSession = hasSession,
                        artMissing = artMissing
                    )
                )
            }
        }
        tickRunnable = tick
        // Latch only once the poll is actually posted (v4.2.1).
        if (handler.post(tick)) {
            started = true
            DiagLog.log(DiagLog.SOURCE, "media poll started")
        }
    }

    /** Immediate refresh (screen-on / transport notification):
     *  the backed-off tick must never delay a visible pill. */
    fun refreshNow() {
        val app = appContext ?: return
        handler.post { refresh(app) }
    }

    private fun activeSessions(context: Context): List<MediaController> {
        val msm = context.getSystemService(
            MediaSessionManager::class.java
        ) ?: return emptyList()
        return try {
            msm.getActiveSessions(
                ComponentName(
                    context,
                    GravlNotificationListenerService::class.java
                )
            )
        } catch (e: SecurityException) {
            val now = System.currentTimeMillis()
            if (now - lastSecurityLogMs > 60_000) {
                lastSecurityLogMs = now
                DiagLog.log(
                    DiagLog.SOURCE,
                    "media getActiveSessions SecurityException " +
                        "(notification access not granted)"
                )
            }
            emptyList()
        }
    }

    /** The one session refresh() renders: playing first, else
     *  first with metadata. Shared with willRender so the twin
     *  suppression can never drift from what is rendered. */
    private fun chosenSession(context: Context): MediaController? {
        val sessions = activeSessions(context)
        return sessions.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: sessions.firstOrNull { it.metadata != null }
    }

    private fun titleOf(meta: MediaMetadata?): String =
        meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: ""

    private fun artistOf(meta: MediaMetadata?): String =
        // YouTube: artist/author carries the channel name.
        meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_AUTHOR)
            ?: meta?.getString(
                MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE
            )
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: ""

    /**
     * QA v4.2.19: will this source actually render [pkg]'s media
     * session as the media card? The listener suppresses the
     * generic transport-notification twin only when this is true
     * (Music integration on + this package is the chosen session
     * + renderable metadata + not live-hide suppressed);
     * otherwise the notification must show.
     */
    fun willRender(context: Context, pkg: String): Boolean {
        Prefs.init(context)
        val master = Prefs.masterEnabled
        val music = Prefs.integrationEnabled("media")
        if (!master || !music) return false
        // Ensure the poll that renders it is running, and refresh
        // now: the no-session tick backs off to 4s (v4.2.26), a
        // just-posted transport notification must not wait for it.
        start(context)
        refreshNow()
        val chosen = chosenSession(context)
        val meta = chosen?.metadata
        val title = titleOf(meta)
        val artist = artistOf(meta)
        val renderable = title.isNotBlank() || artist.isNotBlank()
        val liveHideSuppressing = if (chosen != null && renderable) {
            LiveHide.init(context)
            val duration =
                meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
            val playing = chosen.playbackState?.state ==
                PlaybackState.STATE_PLAYING ||
                chosen.playbackState?.state ==
                PlaybackState.STATE_BUFFERING
            val session = LiveHideLogic.sessionHash(
                "media:${chosen.packageName}|$title|$artist|$duration"
            )
            // Pure decision read: publish() applies side effects.
            LiveHideLogic.mediaDecision(
                SuppressionStore.liveRecord("media"), session, playing
            ).decision == LiveHideLogic.OwnDecision.SUPPRESS
        } else false
        return MediaTwinLogic.shouldSuppress(
            masterEnabled = master,
            musicIntegrationEnabled = music,
            chosenSessionPackage = chosen?.packageName,
            notificationPackage = pkg,
            hasRenderableMetadata = renderable,
            liveHideSuppressing = liveHideSuppressing
        )
    }

    private fun refresh(context: Context) {
        // A media preview must survive the tick with no live session
        // (v4.0.1: preview died in ~0.6s).
        if (IslandState.hasPreview(CardType.MEDIA)) return
        if (!Prefs.integrationEnabled("media") || !Prefs.masterEnabled) {
            hasSession = false
            lastPublishedSig = null
            IslandState.removeType(CardType.MEDIA); return
        }
        // Screen off / gate hidden: nothing visible to update.
        // Screen-on calls refreshNow(), so wake is never stale.
        if (IslandState.state.value.gateHidden) return
        val chosen = chosenSession(context)

        if (chosen == null) {
            hasSession = false
            artMissing = false
            lastPublishedSig = null
            if (lastLoggedSession != "none") {
                lastLoggedSession = "none"
                DiagLog.log(DiagLog.SOURCE, "media session none -> removeCard")
            }
            controller = null
            currentPackage = ""
            LiveHide.clear("media", "sessionGone")
            IslandState.removeType(CardType.MEDIA)
            return
        }
        val sessionKey = "${chosen.packageName}|" +
            "${chosen.playbackState?.state == PlaybackState.STATE_PLAYING}"
        if (sessionKey != lastLoggedSession) {
            lastLoggedSession = sessionKey
            DiagLog.log(
                DiagLog.SOURCE,
                "media session pkg=${chosen.packageName} playing=" +
                    "${chosen.playbackState?.state == PlaybackState.STATE_PLAYING}"
            )
        }
        if (controller?.sessionToken != chosen.sessionToken) {
            callback?.let { try { controller?.unregisterCallback(it) } catch (e: Exception) {} }
            controller = chosen
            val cb = object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) =
                    safeCallback("mediaMetadata") { publish(context) }
                override fun onPlaybackStateChanged(state: PlaybackState?) =
                    safeCallback("mediaPlayback") { publish(context) }
                override fun onSessionDestroyed() =
                    safeCallback("mediaDestroyed") { onSessionDestroyedInner() }
                private fun onSessionDestroyedInner() {
                    controller = null
                    currentPackage = ""
                    hasSession = false
                    lastPublishedSig = null
                    LiveHide.clear("media", "sessionDestroyed")
                    if (!IslandState.hasPreview(CardType.MEDIA)) {
                        IslandState.removeType(CardType.MEDIA)
                    }
                }
            }
            callback = cb
            try { chosen.registerCallback(cb, handler) } catch (e: Exception) { /* ignore */ }
        }
        hasSession = true
        publish(context)
    }

    private fun publish(context: Context, force: Boolean = false) {
        val c = controller ?: return
        val meta = c.metadata
        val state = c.playbackState
        val title = titleOf(meta)
        val artist = artistOf(meta)
        if (title.isBlank() && artist.isBlank()) return
        val duration = meta?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        val playing = state?.state == PlaybackState.STATE_PLAYING ||
            state?.state == PlaybackState.STATE_BUFFERING
        var position = state?.position ?: 0L
        if (playing && state != null) {
            val elapsed = SystemClock.elapsedRealtime() - state.lastPositionUpdateTime
            position += (elapsed * state.playbackSpeed).toLong()
        }
        if (duration > 0) position = position.coerceIn(0, duration)
        // Optimistic hold: never regress to the stale pre-seek
        // session position while the player confirms (or times out).
        val trackKey = "$title|$artist"
        val pending = pendingSeek
        if (pending is SeekScrubLogic.PendingSeek) {
            if (pendingTrackKey.isNotEmpty() && pendingTrackKey != trackKey) {
                pendingSeek = SeekScrubLogic.onTrackChanged(pending)
                DiagLog.log(DiagLog.SOURCE, "seek pending cleared track-change")
            } else {
                val now = SystemClock.elapsedRealtime()
                position = SeekScrubLogic.displayedPositionMs(
                    pending, position, duration, now, playing
                )
                // Confirm/timeout is judged on the raw session
                // position, not the optimistic displayed one:
                val rawSession = state?.position?.let { raw ->
                    var r = raw
                    if (playing && state != null) {
                        r += ((SystemClock.elapsedRealtime() -
                            state.lastPositionUpdateTime) *
                            state.playbackSpeed).toLong()
                    }
                    if (duration > 0) r.coerceIn(0, duration) else r
                } ?: position
                val transitioned = SeekScrubLogic.onSessionPosition(
                    pending, rawSession, now
                )
                if (transitioned is SeekScrubLogic.Idle) {
                    val confirmed = kotlin.math.abs(
                        rawSession - pending.targetMs
                    ) <= SeekScrubLogic.CONFIRM_TOLERANCE_MS
                    DiagLog.log(
                        DiagLog.SOURCE,
                        "seek ${if (confirmed) "confirm" else "timeout"} " +
                            "target=${pending.targetMs} after=${now - pending.sinceMs}ms"
                    )
                }
                pendingSeek = transitioned
            }
        }

        // Live-hide gate before the inactive timeout: seek/buffer/
        // art never resurrect; track change / pause->play does.
        LiveHide.init(context)
        val mediaSession = LiveHideLogic.sessionHash(
            "media:${c.packageName}|$title|$artist|$duration"
        )
        if (!LiveHide.mediaGate(mediaSession, playing)) {
            lastPublishedSig = null
            IslandState.removeType(CardType.MEDIA)
            return
        }

        // No inactive timeout: paused stays (locked rule above).

        currentPackage = c.packageName ?: ""
        val cacheKey = "${c.packageName}|$title|$artist"
        // Cache only real art: caching a null froze the generic
        // placeholder for the whole track even when the thumbnail
        // arrived a second later (YouTube, v4.2.19).
        val art = if (cacheKey == artCacheKey && artCache != null) artCache
        else loadArt(context, meta, c).also {
            if (it != null) {
                artCacheKey = cacheKey
                artCache = it
            }
        }
        artMissing = art == null
        // v4.2.26 dedupe: identical visible state (position-only
        // change) never republishes — expanded card derives the
        // position from the anchor below. Seek pending / forced
        // publishes always go through (optimistic thumb).
        val sig = MediaPositionLogic.signature(
            pkg = c.packageName ?: "", title = title, artist = artist,
            durationMs = duration, playing = playing,
            spoken = isSpokenAudio(c),
            artKey = art?.let { "${it.width}x${it.height}" } ?: "none"
        )
        val seekPending = pending is SeekScrubLogic.PendingSeek
        if (!force && !seekPending && sig == lastPublishedSig &&
            IslandState.cardOf(CardType.MEDIA) != null
        ) {
            return
        }
        lastPublishedSig = sig
        val mediaIsNew = IslandState.cardOf(CardType.MEDIA) == null
        IslandState.upsertCard(
            CardData(
                type = CardType.MEDIA,
                title = title,
                subtitle = artist,
                packageName = c.packageName ?: "",
                artBitmap = art,
                isPlaying = playing,
                positionMs = position,
                durationMs = duration,
                progress = if (duration > 0) position.toFloat() / duration else -1f,
                extra = mapOf(
                    "spoken" to isSpokenAudio(c).toString(),
                    "liveSession" to mediaSession,
                    "liveState" to if (playing) "playing" else "paused",
                    // Position anchor: card adds elapsed time
                    // locally while playing (v4.2.26).
                    "posAnchorElapsedMs" to
                        SystemClock.elapsedRealtime().toString()
                )
            )
        )
        // Music starting is user-initiated: show its pill. (Recording/
        // stopwatch starting does NOT steal from charging — 2026-12-14.)
        if (mediaIsNew && playing) IslandState.bringToTopId(CardType.MEDIA.key)
    }

    private fun isSpokenAudio(c: MediaController): Boolean {
        val pkg = (c.packageName ?: "").lowercase()
        return listOf("audible", "podcast", "pocketcasts", "spotify").any { pkg.contains(it) } &&
            (c.metadata?.getString(MediaMetadata.METADATA_KEY_GENRE)
                ?.contains("podcast", true) == true || pkg.contains("audible"))
    }

    /**
     * Artwork (v4.2.2): album art first; DISPLAY_ICON only when large
     * (>=128px — it is the usual placeholder-disc source); placeholder
     * art (near-monochrome disc) and app-icon fallback are treated as
     * NO art, so the card shows slate gradient + glyph instead of a
     * giant disc. See FIX422-MEDIA-CARDS §3.2.
     */
    private fun loadArt(context: Context, meta: MediaMetadata?, c: MediaController): Bitmap? {
        if (meta == null) {
            return MediaArtBridge.artFor(c.packageName ?: "")
                ?.takeUnless { isPlaceholderArt(it) }
        }
        meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?.takeUnless { isPlaceholderArt(it) }?.let { return it }
        meta.getBitmap(MediaMetadata.METADATA_KEY_ART)
            ?.takeUnless { isPlaceholderArt(it) }?.let { return it }
        // Notification large icon = the real video thumbnail for
        // YouTube when metadata art is absent (bridge from listener).
        MediaArtBridge.artFor(c.packageName ?: "")
            ?.takeUnless { isPlaceholderArt(it) }?.let { return it }
        meta.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
            ?.takeIf { it.width >= 64 && it.height >= 64 }
            ?.takeUnless { isPlaceholderArt(it) }?.let { return it }
        val uriString = meta.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
            ?: meta.getString(MediaMetadata.METADATA_KEY_ART_URI)
        if (!uriString.isNullOrBlank()) {
            try {
                context.contentResolver.openInputStream(Uri.parse(uriString))?.use { input ->
                    android.graphics.BitmapFactory.decodeStream(input)
                        ?.takeUnless { isPlaceholderArt(it) }?.let { return it }
                }
            } catch (e: Exception) { /* no art */ }
        }
        return null
    }

    private fun isPlaceholderArt(bitmap: Bitmap): Boolean {
        // A wide bitmap is a real video thumbnail even when dark /
        // low-chroma (title cards); placeholder discs are square.
        if (bitmap.width >= 320 && bitmap.width > bitmap.height) {
            return false
        }
        return try {
        val small = Bitmap.createScaledBitmap(bitmap, 16, 16, true)
        val pixels = IntArray(16 * 16)
        small.getPixels(pixels, 0, 16, 0, 0, 16, 16)
        MediaArtLogic.isPlaceholder(pixels).also {
            if (it) DiagLog.log(
                DiagLog.SOURCE,
                "art placeholder rejected ${bitmap.width}x${bitmap.height}"
            )
        }
        } catch (e: Exception) {
            false
        }
    }

    fun playPause() {
        val c = controller ?: return
        val state = c.playbackState
        if (state?.state == PlaybackState.STATE_PLAYING) {
            c.transportControls.pause()
        } else {
            c.transportControls.play()
        }
    }

    fun next() { controller?.transportControls?.skipToNext() }
    fun previous() { controller?.transportControls?.skipToPrevious() }

    fun seekFraction(fraction: Float) {
        val c = controller ?: return
        val duration = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        if (duration <= 0) return
        val target = (fraction.coerceIn(0f, 1f) * duration).toLong()
            .coerceIn(0L, duration)
        val meta = c.metadata
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: ""
        val artist = meta?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: meta?.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: ""
        pendingTrackKey = "$title|$artist"
        pendingSeek = SeekScrubLogic.PendingSeek(
            target, SystemClock.elapsedRealtime()
        )
        DiagLog.log(
            DiagLog.SOURCE,
            "seek target=$target duration=$duration frac=${fraction.coerceIn(0f, 1f)}"
        )
        c.transportControls.seekTo(target)
        // Publish the optimistic position immediately so the thumb
        // stays where it was dropped (no snap-back frame).
        appContext?.let { publish(it, force = true) }
    }

    fun seekBy(deltaMs: Long) {
        val c = controller ?: return
        val pos = c.playbackState?.position ?: 0L
        val duration = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: Long.MAX_VALUE
        c.transportControls.seekTo((pos + deltaMs).coerceIn(0, duration))
    }

    fun openApp(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastLaunchAt < 750) return // 750ms throttle (spec)
        lastLaunchAt = now
        val pkg = currentPackage
        if (pkg.isNotBlank()) {
            val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                try { context.startActivity(intent); return } catch (e: Exception) { /* fall */ }
            }
        }
        try { controller?.sessionActivity?.send() } catch (e: Exception) { /* ignore */ }
    }
}


/**
 * Notification-thumbnail bridge (v4.2.19): the listener stashes the
 * media notification's large icon per package; MediaSource uses it
 * when session metadata carries no artwork (YouTube). One bitmap,
 * replaced on each post, cleared on removal. No titles stored.
 */
object MediaArtBridge {
    @Volatile private var pkg: String = ""
    @Volatile private var art: Bitmap? = null

    fun offer(packageName: String, bitmap: Bitmap?) {
        if (bitmap == null) return
        pkg = packageName
        art = bitmap
    }

    fun artFor(packageName: String): Bitmap? =
        if (packageName.isNotBlank() && packageName == pkg) art else null

    fun clear(packageName: String) {
        if (packageName == pkg) {
            pkg = ""
            art = null
        }
    }
}
