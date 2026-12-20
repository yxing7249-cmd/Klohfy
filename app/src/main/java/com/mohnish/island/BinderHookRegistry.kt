package com.mohnish.island

/**
 * Keyed, idempotent registry for Shizuku binder-received hooks
 * (v4.2.7 crash fix).
 *
 * Root cause of the v4.2.6 launch crash: registration appended a
 * fresh lambda on EVERY call and, when Shizuku was already
 * running, invoked the new hook synchronously ("sticky
 * semantics"). `HeadsUpBlock.reapply()` re-registered a hook
 * whose body was `reapply()` itself, so the first startup anchor
 * recursed without a base case -> StackOverflowError (an Error,
 * so `catch (e: Exception)` never caught it) and the hook list
 * grew one entry per level.
 *
 * Contract here:
 *  - One hook per key, ever. Registering an already-registered
 *    key is a no-op that returns false immediately and NEVER
 *    invokes anything, so a self-re-registering hook terminates.
 *  - Sticky semantics only for the first registration of a key:
 *    if Shizuku is already running, that one hook fires once.
 *  - The sticky listener itself is installed at most once; when
 *    the binder arrives later, every registered hook fires.
 *  - Hook invocation catches Throwable: one bad hook can neither
 *    kill the process nor starve the other hooks. This is
 *    defence-in-depth only; the keyed dedupe above is the fix.
 *
 * Pure (no Android types) so the exact production logic is
 * unit-tested headlessly, including the self-re-registering
 * regression case that shipped v4.2.6.
 */
class BinderHookRegistry(
    private val isRunning: () -> Boolean,
    private val onError: (Throwable) -> Unit = {}
) {
    private val lock = Any()
    private val keys = mutableSetOf<String>()
    private val hooks = mutableListOf<() -> Unit>()
    private var listenerRegistered = false
    private var installInProgress = false

    /** Number of registered hooks; capped by distinct keys. */
    val size: Int get() = synchronized(lock) { hooks.size }

    fun registeredKeys(): Set<String> = synchronized(lock) { keys.toSet() }

    /**
     * Register [hook] under [key]. Returns true only for the
     * first registration of that key; repeat/re-entrant calls
     * return false and do nothing.
     *
     * [registerStickyListener] is called at most once (for the
     * first key overall) with a callback that fires all hooks;
     * the platform sticky listener invokes that callback
     * immediately if the binder is already present, and again
     * whenever it is (re-)delivered.
     */
    fun register(
        key: String,
        hook: () -> Unit,
        registerStickyListener: (fireAll: () -> Unit) -> Unit
    ): Boolean {
        val isNew: Boolean
        val needListener: Boolean
        synchronized(lock) {
            isNew = keys.add(key)
            if (isNew) hooks += hook
            // QA v4.2.7: a repeat registration also retries a
            // previously FAILED listener install (otherwise, once
            // both keys exist, a failed install could never be
            // retried and late-Shizuku hooks would be lost).
            // installInProgress makes the retry re-entrancy-safe:
            // a self-re-registering hook fired during install (or
            // during the reconcile below) sees it set and returns.
            needListener = !listenerRegistered && !installInProgress
            if (needListener) {
                listenerRegistered = true
                installInProgress = true
            }
            if (!isNew && !needListener) return false
        }
        if (needListener) {
            val firedDuringRegistration =
                java.util.concurrent.atomic.AtomicBoolean(false)
            try {
                registerStickyListener {
                    firedDuringRegistration.set(true)
                    fireAll()
                }
            } catch (t: Throwable) {
                synchronized(lock) { listenerRegistered = false }
                report(t)
            }
            // Sticky delivery normally already fired the hook
            // above. If it did not (listener failed, or binder
            // present without synchronous sticky delivery), a
            // running Shizuku must still reconcile this hook
            // once. A later async sticky delivery re-firing is
            // harmless: hooks are idempotent reapply anchors and
            // re-registration is a no-op.
            if (!firedDuringRegistration.get() && running()) {
                // New key: reconcile just it. Retry of a failed
                // install: every hook missed the sticky fire.
                if (isNew) invoke(hook) else fireAll()
            }
            synchronized(lock) { installInProgress = false }
        } else if (running()) {
            // Genuinely new late registrant: sticky semantics.
            invoke(hook)
        }
        return isNew
    }

    /** Binder (re-)delivered: fire every registered hook once. */
    fun fireAll() {
        val snapshot = synchronized(lock) { hooks.toList() }
        snapshot.forEach { invoke(it) }
    }

    private fun running(): Boolean = try {
        isRunning()
    } catch (t: Throwable) {
        report(t)
        false
    }

    private fun invoke(hook: () -> Unit) {
        try {
            hook()
        } catch (t: Throwable) {
            report(t)
        }
    }

    private fun report(t: Throwable) {
        try {
            onError(t)
        } catch (ignored: Throwable) {
            // Error reporting must never become the crash.
        }
    }
}
