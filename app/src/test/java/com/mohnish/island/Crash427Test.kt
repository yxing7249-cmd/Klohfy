package com.mohnish.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.2.7 regression tests for the v4.2.6 launch crash
 * (CRASH427 audits A/B): Shizuku binder-hook infinite recursion.
 *
 * The exact shipped failure: a hook whose body re-registers
 * itself (HeadsUpBlock.reapply) while Shizuku is running must
 * terminate, and the hook list must stay capped at the distinct
 * keys ("headsup" / "companion") no matter how many startup
 * anchors fire.
 */
class BinderHookRegistryTest {

    /** Fake sticky listener: fires immediately iff running. */
    private class FakeSticky(private val running: () -> Boolean) {
        var installCount = 0
        var fireAll: (() -> Unit)? = null
        val installer: ((() -> Unit) -> Unit) = { fire ->
            installCount++
            fireAll = fire
            if (running()) fire()
        }
    }

    @Test fun selfReRegisteringHookTerminatesWhileRunning() {
        var running = true
        val registry = BinderHookRegistry(isRunning = { running })
        val sticky = FakeSticky { running }
        var invocations = 0
        // Mirrors the v4.2.6 HeadsUp hook: body re-registers
        // itself unconditionally (reapply -> addBinderReceivedHook).
        lateinit var hook: () -> Unit
        hook = {
            invocations++
            registry.register("headsup", hook, sticky.installer)
        }
        assertTrue(registry.register("headsup", hook, sticky.installer))
        // Terminated (no StackOverflowError), fired exactly once
        // via sticky delivery, list capped at one entry.
        assertEquals(1, invocations)
        assertEquals(1, registry.size)
        assertEquals(setOf("headsup"), registry.registeredKeys())
        assertEquals(1, sticky.installCount)
    }

    @Test fun selfReRegisteringHookTerminatesOnLateBinderArrival() {
        var running = false
        val registry = BinderHookRegistry(isRunning = { running })
        val sticky = FakeSticky { running }
        var invocations = 0
        lateinit var hook: () -> Unit
        hook = {
            invocations++
            registry.register("headsup", hook, sticky.installer)
        }
        registry.register("headsup", hook, sticky.installer)
        assertEquals(0, invocations)
        // Shizuku starts later: binder delivery fires the hook,
        // whose re-registration must be a no-op.
        running = true
        sticky.fireAll!!.invoke()
        assertEquals(1, invocations)
        assertEquals(1, registry.size)
    }

    @Test fun repeatAnchorsNeverGrowOrRefire() {
        val registry = BinderHookRegistry(isRunning = { true })
        val sticky = FakeSticky { true }
        var invocations = 0
        assertTrue(
            registry.register(
                "headsup", { invocations++ }, sticky.installer
            )
        )
        // Every startup anchor (service-create, app-open,
        // listener-connect, heartbeat, ...) re-registering the
        // same key: all no-ops, no extra fire, no growth.
        repeat(100) {
            assertFalse(
                registry.register(
                    "headsup", { invocations++ }, sticky.installer
                )
            )
        }
        assertEquals(1, invocations)
        assertEquals(1, registry.size)
        assertEquals(1, sticky.installCount)
    }

    @Test fun bothKeysFireOnBinderArrivalAndListStaysCapped() {
        var running = false
        val registry = BinderHookRegistry(isRunning = { running })
        val sticky = FakeSticky { running }
        var headsup = 0
        var companion = 0
        registry.register("headsup", { headsup++ }, sticky.installer)
        registry.register("companion", { companion++ }, sticky.installer)
        assertEquals(0, headsup)
        assertEquals(0, companion)
        running = true
        sticky.fireAll!!.invoke()
        assertEquals(1, headsup)
        assertEquals(1, companion)
        assertEquals(2, registry.size)
        assertEquals(
            setOf("headsup", "companion"), registry.registeredKeys()
        )
        // Binder re-delivery re-fires both once, still capped.
        sticky.fireAll!!.invoke()
        assertEquals(2, headsup)
        assertEquals(2, companion)
        assertEquals(2, registry.size)
    }

    @Test fun lateRegistrantGetsStickyFireOnce() {
        var running = false
        val registry = BinderHookRegistry(isRunning = { running })
        val sticky = FakeSticky { running }
        var headsup = 0
        var companion = 0
        registry.register("headsup", { headsup++ }, sticky.installer)
        // Shizuku already running when the second key registers:
        // only the new hook fires immediately (sticky semantics
        // preserved for genuinely new keys).
        running = true
        assertTrue(
            registry.register(
                "companion", { companion++ }, sticky.installer
            )
        )
        assertEquals(0, headsup)
        assertEquals(1, companion)
        assertEquals(2, registry.size)
        assertEquals(1, sticky.installCount)
    }

    @Test fun hookThrowingErrorDoesNotBreakOtherHooks() {
        val errors = mutableListOf<Throwable>()
        val registry = BinderHookRegistry(
            isRunning = { false },
            onError = { errors += it }
        )
        val sticky = FakeSticky { false }
        var companion = 0
        registry.register(
            "headsup",
            { throw StackOverflowError("simulated") },
            sticky.installer
        )
        registry.register("companion", { companion++ }, sticky.installer)
        sticky.fireAll!!.invoke()
        assertEquals(1, companion)
        assertEquals(1, errors.size)
        assertTrue(errors[0] is StackOverflowError)
        assertEquals(2, registry.size)
    }

    @Test fun listenerInstallFailureStillReconcilesAndCanRetry() {
        val errors = mutableListOf<Throwable>()
        val registry = BinderHookRegistry(
            isRunning = { true },
            onError = { errors += it }
        )
        var headsup = 0
        // Sticky install throws: hook still reconciles once
        // because Shizuku is running, error is reported, and
        // the next new key retries listener installation.
        registry.register("headsup", { headsup++ }) {
            throw IllegalStateException("no binder")
        }
        assertEquals(1, headsup)
        assertEquals(1, errors.size)
        val sticky = FakeSticky { true }
        var companion = 0
        registry.register("companion", { companion++ }, sticky.installer)
        assertEquals(1, sticky.installCount)
        assertEquals(2, registry.size)
    }

    @Test fun failedInstallRetriedByRepeatRegistration() {
        // QA v4.2.7: both keys registered while install fails;
        // a later repeat anchor must retry the install, or
        // late-Shizuku hooks would be lost forever.
        var running = false
        val registry = BinderHookRegistry(isRunning = { running })
        var headsup = 0
        var companion = 0
        val failing: ((() -> Unit) -> Unit) = {
            throw IllegalStateException("no binder")
        }
        registry.register("headsup", { headsup++ }, failing)
        registry.register("companion", { companion++ }, failing)
        assertEquals(2, registry.size)
        val sticky = FakeSticky { running }
        assertFalse(
            registry.register("headsup", { headsup++ }, sticky.installer)
        )
        assertEquals(1, sticky.installCount)
        assertEquals(2, registry.size)
        running = true
        sticky.fireAll!!.invoke()
        assertEquals(1, headsup)
        assertEquals(1, companion)
    }

    @Test fun selfReRegisterWithFailingInstallWhileRunningTerminates() {
        val registry = BinderHookRegistry(isRunning = { true })
        var invocations = 0
        lateinit var hook: () -> Unit
        hook = {
            invocations++
            registry.register("headsup", hook) {
                throw IllegalStateException("no binder")
            }
        }
        registry.register("headsup", hook) {
            throw IllegalStateException("no binder")
        }
        assertEquals(1, invocations)
        assertEquals(1, registry.size)
    }
}
