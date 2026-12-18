package com.bydassistantng.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordsTest {
    @Test
    fun `Claudinho answers to how the model writes it, accents ignored`() {
        WakeWords.names = WakeNames.variants("Claudinho")
        for (heard in listOf("claudinho abre o youtube", "cláudio liga o ar", "cláudia toca música", "claude pausa")) {
            assertTrue(heard, WakeWords.contains(heard))
        }
        assertFalse(WakeWords.contains("pizza com a família"))
    }

    @Test
    fun `a typed name is matched as written`() {
        WakeWords.names = WakeNames.variants("Zeca")
        assertTrue(WakeWords.contains("zeca abre o waze"))
        assertFalse(WakeWords.contains("claudinho abre o waze"))
        WakeWords.names = WakeNames.variants("bruno")
        assertTrue(WakeWords.contains("bruno liga o ar"))
    }

    @Test
    fun `the request is what comes after the last time the name was said`() {
        WakeWords.names = WakeNames.variants("Claudinho")
        assertEquals("abre o youtube", WakeWords.after("claudinho abre o youtube"))
        assertEquals("liga o ar", WakeWords.after("ei cláudio liga o ar"))
        assertEquals("", WakeWords.after("claudinho"))
        assertEquals("", WakeWords.after("nada aqui"))
    }
}
