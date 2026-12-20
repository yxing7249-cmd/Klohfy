package com.mohnish.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.2.25: clean notification card, long-press action reveal. */
class Logic437Test {
    @Test fun defaultCardHasNoButtons() {
        val p = ReplyLayoutLogic.plan(
            false, false, "", 2, 2, true, replyFieldOpen = false
        )
        assertFalse(p.showActionRow)
        assertFalse(p.showReplyBar)
        assertFalse(p.showChoiceRow)
        assertEquals(126, p.heightDp) // +14 hint dots
    }

    @Test fun revealedShowsOptionsRow() {
        val p = ReplyLayoutLogic.plan(
            false, false, "", 2, 2, true,
            replyFieldOpen = false, actionsRevealed = true
        )
        assertTrue(p.showActionRow)
        assertFalse(p.showReplyBar)
        assertEquals(164, p.heightDp)
    }

    @Test fun replyTapOpensField() {
        val p = ReplyLayoutLogic.plan(
            false, false, "", 2, 2, true,
            replyFieldOpen = true, actionsRevealed = true
        )
        assertTrue(p.showActionRow)
        assertTrue(p.showReplyBar)
        assertEquals(216, p.heightDp)
    }

    @Test fun choicesOnlyWhenRevealed() {
        val hidden = ReplyLayoutLogic.plan(
            false, false, "", 1, 0, true,
            hasChoices = true, replyFieldOpen = false
        )
        assertFalse(hidden.showChoiceRow)
        val shown = ReplyLayoutLogic.plan(
            false, false, "", 1, 0, true,
            hasChoices = true, replyFieldOpen = false,
            actionsRevealed = true
        )
        assertTrue(shown.showChoiceRow)
        assertTrue(shown.heightDp > hidden.heightDp)
    }

    @Test fun noActionsNoHint() {
        val p = ReplyLayoutLogic.plan(
            false, false, "", 2, 0, false, replyFieldOpen = false
        )
        assertEquals(112, p.heightDp)
    }
}
