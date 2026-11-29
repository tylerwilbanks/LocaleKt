package com.minutesock.localekt

import kotlin.test.*

class LanguageTest {
    @Test
    fun builtInLanguagesHaveUniqueTwoLetterCodes() {
        assertEquals(183, Language.entries.size)
        assertEquals(Language.entries.size, Language.entries.map { it.code }.toSet().size)
        assertTrue(Language.entries.all { it.code.matches(Regex("[a-z]{2}")) })
        assertEquals("en", Language.English.code)
        assertEquals("es", Language.Spanish.code)
    }
}
