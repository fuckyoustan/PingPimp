package org.pingpimp.tweaks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DaemonStateTest {
    @Test
    fun settingsRoundTripAndAppearanceStaysLocal() {
        val wanted = TweakConfig(
            preset = Preset.GAME,
            toggles = mapOf(Toggle.IRQ_AFFINITY to true),
            isolated = setOf("com.a", "com.b"),
            runInBackground = false,
            autoNotify = true,
            floatingNav = true,
        )
        val lines = DaemonState.arguments(wanted).chunked(2).joinToString("\n") { "cfg.${it[0]}=${it[1]}" }
        assertEquals(wanted, DaemonState.parse(lines).config(TweakConfig(floatingNav = true)))
    }

    @Test
    fun untouchedIgnoresOnlyTheBootFlag() {
        assertTrue(DaemonState.parse("cfg.preset=default\ncfg.boot_apply=0").untouched)
        assertFalse(DaemonState.parse("cfg.preset=game").untouched)
    }

    @Test
    fun offlineStatusHasNoStaleNumbers() {
        assertFalse(DaemonState.parse("st.online=0\nst.score=90").status().online)
        assertEquals(Profile.LOW_LATENCY, DaemonState.parse("st.online=1\nst.profile=LOW_LATENCY").status().profile)
    }
}
