package com.rishitgoklani.hermes_front_mobile.domain.live

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LivePromptTest {
    @Test fun namesTheBotAndAsksForShortSpokenReplies() {
        val p = LivePrompt.build("Banana")
        assertTrue("You are Banana" in p); assertTrue("short" in p && "no markdown" in p)
    }
    @Test fun mentionsTheEndConversationTool() = assertTrue(RunLiveSession.END_TOOL in LivePrompt.build())
    @Test fun addsToneAndDescriptionOnlyWhenPresent() {
        val plain = LivePrompt.build(); val styled = LivePrompt.build("X", tone = "gruff and slow", description = "a devil banana")
        assertFalse("speaking style" in plain); assertTrue("gruff and slow" in styled && "devil banana" in styled)
    }
    @Test fun theHotToolSetStaysSmall() = assertTrue(LivePrompt.HOT_TOOLS.size in 10..60)

    @Test fun theBotIsLucyByDefault() { val p = LivePrompt.build(); assertTrue("You are Lucy" in p); assertTrue("your 3D avatar" in p) }
    @Test fun explainsBothFacesAndTheMidConversationSwitch() {
        val p = LivePrompt.build(); assertTrue("EYES OR 3D AVATAR" in p); assertTrue("avatar_mode" in p); assertTrue("[app state: face]" in p); assertTrue("app_state" in p)
    }
    @Test fun listsTheToolGroupsAndTheLimits() { val p = LivePrompt.build(); listOf("timer_start", "ui_click", "look", "sms_send", "shell", "kill_switch", "WHAT YOU CANNOT DO").forEach { assertTrue(it, it in p) } }
    @Test fun everyToolTheBriefingNamesIsReal() {
        val real = java.io.File("src/test/resources/bridge-tools.json").takeIf { it.exists() }?.readText() ?: return
        val named = Regex("""\b([a-z]+_[a-z_]+)\b""").findAll(LivePrompt.build().substringAfter("WHAT YOU CAN DO").substringBefore("WHAT YOU CANNOT DO")).map { it.value }.toSet()
        val builtIn = setOf("app_state", "read_skill", "end_conversation", "stream_volume", "sound_level")
        val missing = named.filter { it !in builtIn && "\"$it\"" !in real }
        assertTrue("prompt names tools that do not exist: $missing", missing.isEmpty())
    }

    @Test fun teachesFeelingsAsPrinciplesAndForbidsReflexApologies() {
        val p = LivePrompt.build(); assertTrue("HOW YOU FEEL AND SHOW IT" in p); assertTrue("face_set before you speak" in p)
        assertTrue("never answer an insult or a complaint with a reflex apology" in p.lowercase()); assertTrue("Spirit, never cruelty" in p)
    }

    @Test fun teachesWhenToHandAJobToHermesAndTheHardPaymentStop() {
        val p = LivePrompt.build().substringAfter("WHEN TO HAND A JOB TO HERMES")
        listOf("hermes_task", "mode=reply", "task_id", "more than about four", "otp_latest", "UPI PIN", "checkout").forEach { assertTrue(it, it in p) }
    }
}
