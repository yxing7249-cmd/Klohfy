package com.mohnish.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.2.23: message expand, icon actions, compact cards. */
class Logic435Test {
    @Test fun canExpandLongText() {
        assertFalse(ReplyLayoutLogic.canExpand(emptyList(), "hi"))
        assertTrue(ReplyLayoutLogic.canExpand(
            emptyList(), "x".repeat(200)))
        assertTrue(ReplyLayoutLogic.canExpand(
            listOf("a: 1", "b: 2", "c: 3"), ""))
    }

    @Test fun expandedPlanFullLines() {
        val p = ReplyLayoutLogic.plan(
            false, false, "", 2, 2, true,
            expanded = true, fullLines = 6, canExpand = true,
            replyFieldOpen = false
        )
        assertEquals(6, p.bubbleMaxLines)
        assertEquals(6, p.bubbleEntryMaxLines)
        assertFalse(p.showReplyBar)
        // v4.2.25 clean default: 68 + (6+114) + 20 chevron
        assertEquals(208, p.heightDp)
    }

    @Test fun replyClosedWhenActionsPresent() {
        val p = ReplyLayoutLogic.plan(
            false, false, "", 2, 2, true, replyFieldOpen = false
        )
        assertFalse(p.showReplyBar)
        assertFalse(p.showActionRow)
        assertEquals(126, p.heightDp)
    }

    @Test fun compactCardHeights() {
        assertEquals(84, CardType.SCREEN_RECORDING.heightDp)
        assertEquals(276, CardType.SPORTS.heightDp)
        assertEquals(104, CardType.VOLUME.heightDp)
        assertEquals(112, CardType.PROGRESS.heightDp)
    }
}
