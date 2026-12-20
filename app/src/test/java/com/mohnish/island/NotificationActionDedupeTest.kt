package com.mohnish.island

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Duplicate "Mark as read" fix: WhatsApp posts normal actions
 * (semanticAction=0) plus WearableExtender copies (semantic set,
 * different PendingIntent/RemoteInput key). Earlier replyDiag:
 * actions=5 remote=2 wearableRemote=1 — Mark as read + Reply +
 * Mute, plus wearable Mark as read + Reply.
 */
class NotificationActionDedupeTest {

    private fun input(
        label: String,
        semantic: Int = 0,
        remoteKey: String? = null,
        wearable: Boolean = false,
        freeForm: Boolean = true,
        choices: Int = 0,
        iconName: String = ""
    ) = NotificationActionDedupe.Input(
        label = label,
        semanticAction = semantic,
        iconName = iconName,
        hasRemoteInput = remoteKey != null,
        remoteInputKey = remoteKey,
        allowFreeForm = freeForm,
        choiceCount = choices,
        fromWearable = wearable
    )

    private fun keptLabels(
        actions: List<NotificationActionDedupe.Input>
    ): List<String> =
        NotificationActionDedupe.keptPositions(actions)
            .map { actions[it].label }

    @Test fun whatsappWearableDuplicatesCollapse() {
        val actions = listOf(
            input("Mark as read"),                              // normal
            input("Reply", remoteKey = "extra_remote_reply"),   // normal
            input("Mute"),                                      // normal
            input("Mark as read", semantic = 2, wearable = true),
            input(
                "Reply", semantic = 1,
                remoteKey = "wearable_reply", wearable = true
            )
        )
        // Exactly the three normal actions survive, in order; the
        // kept Reply is the normal copy with its RemoteInput.
        assertEquals(
            listOf(0, 1, 2),
            NotificationActionDedupe.keptPositions(actions)
        )
        assertEquals(
            listOf("Mark as read", "Reply", "Mute"),
            keptLabels(actions)
        )
    }

    @Test fun whatsappCardSelectionShowsReadAndMuteOnce() {
        fun action(
            index: Int, label: String, semantic: Int = 0,
            remoteKey: String? = null, wearable: Boolean = false
        ) = ReplyLayoutLogic.ActionInput(
            index = index,
            kind = ActionMatch.classify(label, semantic),
            hasRemoteInput = remoteKey != null,
            hasPendingIntent = true,
            labelBlank = label.isBlank(),
            label = label,
            semanticAction = semantic,
            remoteInputKey = remoteKey,
            fromWearable = wearable
        )
        val sel = ReplyLayoutLogic.select(
            listOf(
                action(0, "Mark as read"),
                action(1, "Reply", remoteKey = "extra_remote_reply"),
                action(2, "Mute"),
                action(3, "Mark as read", semantic = 2, wearable = true),
                action(
                    4, "Reply", semantic = 1,
                    remoteKey = "wearable_reply", wearable = true
                )
            ),
            isCall = false
        )
        // One Mark as read pill, Mute no longer pushed to overflow,
        // normal reply bar, duplicate remote not "swallowed".
        assertEquals(1, sel.replyIndex)
        assertEquals(listOf(0, 2), sel.secondaryIndices)
        assertEquals(0, sel.overflowCount)
        assertEquals(0, sel.swallowedRemoteCount)
    }

    @Test fun semanticAndLabelVariantsAreDuplicates() {
        // Localised wearable label, semantic carries the purpose.
        assertEquals(
            listOf("Mark as read"),
            keptLabels(
                listOf(
                    input("Mark as read"),
                    input("Marcar como leído", semantic = 2, wearable = true)
                )
            )
        )
        // Both semantic-tagged, labels differ.
        assertEquals(
            1,
            NotificationActionDedupe.keptPositions(
                listOf(
                    input("Mark as read", semantic = 2),
                    input("Als gelesen markieren", semantic = 2, wearable = true)
                )
            ).size
        )
        // Case/whitespace/punctuation label variants, no semantic.
        assertEquals(
            listOf("Mark as read"),
            keptLabels(
                listOf(
                    input("Mark as read"),
                    input("  MARK  AS READ. ", wearable = true)
                )
            )
        )
        // Duplicate inside the normal list itself.
        assertEquals(
            listOf("Mark as read", "Mute"),
            keptLabels(
                listOf(
                    input("Mark as read"),
                    input("Mark as read", semantic = 2),
                    input("Mute")
                )
            )
        )
    }

    @Test fun distinctActionsAllKeep() {
        val actions = listOf(
            input("Mark as read"),
            input("Mute"),
            input("Archive"),
            input("Mark as unread", semantic = 3),
            input("Snooze 1h"),
            input("Snooze 8h"),
            input("Reply", remoteKey = "extra_remote_reply")
        )
        assertEquals(
            actions.indices.toList(),
            NotificationActionDedupe.keptPositions(actions)
        )
        // Mute vs Unmute, thumbs up vs down (blank, semantic only).
        assertEquals(
            2,
            NotificationActionDedupe.keptPositions(
                listOf(input("Mute"), input("Unmute", semantic = 7))
            ).size
        )
        assertEquals(
            2,
            NotificationActionDedupe.keptPositions(
                listOf(
                    input("", semantic = 8),
                    input("", semantic = 9, wearable = true)
                )
            ).size
        )
        // Blank icon-only actions with different icons keep; a
        // blank wearable mirror of a blank normal action drops.
        assertEquals(
            2,
            NotificationActionDedupe.keptPositions(
                listOf(
                    input("", iconName = "ic_mic_off"),
                    input("", iconName = "ic_speaker")
                )
            ).size
        )
        assertEquals(
            1,
            NotificationActionDedupe.keptPositions(
                listOf(input(""), input("", wearable = true))
            ).size
        )
    }

    @Test fun replyRemoteInputPreference() {
        // Plain normal Reply + wearable RemoteInput Reply: the
        // working RemoteInput copy must win or reply breaks.
        assertEquals(
            listOf(1),
            NotificationActionDedupe.keptPositions(
                listOf(
                    input("Reply"),
                    input(
                        "Reply", semantic = 1, remoteKey = "r",
                        wearable = true
                    )
                )
            )
        )
        // Unusable normal RemoteInput (no free-form, no choices)
        // loses to a usable wearable one.
        assertEquals(
            listOf(1),
            NotificationActionDedupe.keptPositions(
                listOf(
                    input("Reply", remoteKey = "r", freeForm = false),
                    input(
                        "Reply", semantic = 1, remoteKey = "r2",
                        wearable = true
                    )
                )
            )
        )
        // Both usable: normal copy wins.
        assertEquals(
            listOf(0),
            NotificationActionDedupe.keptPositions(
                listOf(
                    input("Reply", remoteKey = "r"),
                    input(
                        "Reply", semantic = 1, remoteKey = "r2",
                        wearable = true
                    )
                )
            )
        )
        // Wearable-only reply (no normal reply at all) keeps.
        assertEquals(
            listOf("Mark as read", "Reply"),
            keptLabels(
                listOf(
                    input("Mark as read"),
                    input(
                        "Reply", semantic = 1, remoteKey = "r",
                        wearable = true
                    )
                )
            )
        )
        // Same RemoteInput key, localised labels (kind OTHER):
        // one reply, normal copy kept.
        assertEquals(
            listOf(0),
            NotificationActionDedupe.keptPositions(
                listOf(
                    input("Responder", remoteKey = "extra_remote_reply"),
                    input(
                        "Reply", remoteKey = "extra_remote_reply",
                        wearable = true
                    )
                )
            )
        )
    }

    @Test fun nonReplyPlainPillBeatsRemoteCopy() {
        // A RemoteInput copy of Mark as read would be swallowed by
        // reply selection; the plain pill must be the one kept.
        assertEquals(
            listOf(0),
            NotificationActionDedupe.keptPositions(
                listOf(
                    input("Mark as read"),
                    input(
                        "Mark as read", semantic = 2,
                        remoteKey = "r", wearable = true
                    )
                )
            )
        )
        assertTrue(
            NotificationActionDedupe.isDuplicate(
                input("Mark as read"),
                input("Mark as read", semantic = 2, wearable = true)
            )
        )
    }
}
