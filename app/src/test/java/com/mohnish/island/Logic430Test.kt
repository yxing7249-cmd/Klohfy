package com.mohnish.island
import org.junit.Assert.*
import org.junit.Test
class Logic430Test {
    private val pkg = "com.mohnish.island"
    @Test fun parseAllProtected() {
        val out = "exit=0\n==WL==\nuser,$pkg,10234\n==OPS==\n" +
            "RUN_IN_BACKGROUND: allow\n" +
            "RUN_ANY_IN_BACKGROUND: allow\n" +
            "START_FOREGROUND: allow\n"
        val r = ShizukuProtect.parse(out, pkg)!!
        assertTrue(r.protected)
        assertEquals(true, r.startForeground)
    }
    @Test fun parsePartialAndInvalidOp() {
        val out = "exit=0\n==WL==\ncom.other.app\n==OPS==\n" +
            "RUN_IN_BACKGROUND: ignore\n" +
            "RUN_ANY_IN_BACKGROUND: allow\n" +
            "Error: Unknown operation START_FOREGROUND\n"
        val r = ShizukuProtect.parse(out, pkg)!!
        assertFalse(r.protected)
        assertFalse(r.whitelist)
        assertTrue(r.runAnyInBackground)
    }
    @Test fun parseNullAndScript() {
        assertNull(ShizukuProtect.parse(null, pkg))
        val s = ShizukuProtect.script(pkg)
        assertTrue(s.contains("deviceidle whitelist +$pkg"))
        assertTrue(s.contains("RUN_ANY_IN_BACKGROUND allow"))
    }
}
