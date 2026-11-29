package com.minutesock.localekt

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class LanguageInventoryTest {
    @Test
    fun enumMatchesCheckedInSourceInventory() {
        val inventory = File("language-codes.tsv").readLines().drop(1).filter { it.isNotBlank() }
            .map { it.substringBefore('\t') }.toSet()
        assertEquals(inventory, Language.entries.map { it.code }.toSet())
    }
}
