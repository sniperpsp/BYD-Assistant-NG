package com.bydassistantng.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordsTest {
    @Test
    fun `the name is a whole word, not Claudio or Claudia`() {
        assertTrue(WakeWords.contains("claudinho abre o youtube"))
        assertFalse(WakeWords.contains("o cláudio chegou cedo"))
        assertFalse(WakeWords.contains("pizza com a claudia"))
    }

    @Test
    fun `the request is what comes after the last time the name was said`() {
        assertEquals("abre o youtube", WakeWords.after("claudinho abre o youtube"))
        assertEquals("liga o ar", WakeWords.after("ei claudinho liga o ar"))
        assertEquals("", WakeWords.after("claudinho"))
        assertEquals("", WakeWords.after("nada aqui"))
    }
}
