package com.minutesock.localekt

import kotlin.test.*

private enum class CatalogText(override val template: String) : TextTemplate {
    Back("Back"), Welcome("Welcome"),
}
private enum class CatalogPlural(override val forms: Map<PluralCategory, String>) : PluralTemplate {
    Items(mapOf(PluralCategory.One to "{count} item", PluralCategory.Other to "{count} items")),
    Players(mapOf(PluralCategory.Other to "{count} players")),
}

class LanguageCatalogDslTest {
    @Test
    fun catalogsStoreLanguageSchemaRuleAndExplicitFallbacks() {
        val catalog = languageCatalog(Language.Spanish, CatalogText.entries, CatalogPlural.entries) {
            CatalogText.Back("Volver")
            CatalogText.Welcome.useFallback()
            CatalogPlural.Items { one("{count} elemento"); other("{count} elementos") }
            CatalogPlural.Players.useFallback()
        }
        assertEquals(Language.Spanish, catalog.language)
        assertEquals(CatalogText.entries.toSet(), catalog.templates)
        assertEquals(CatalogPlural.entries.toSet(), catalog.pluralTemplates)
        assertEquals(mapOf<TextTemplate, String>(CatalogText.Back to "Volver"), catalog.text)
        assertEquals(setOf<TextTemplate>(CatalogText.Welcome), catalog.fallbackText)
        assertEquals(setOf<PluralTemplate>(CatalogPlural.Players), catalog.fallbackPlurals)
        assertEquals(PluralCategory.One, catalog.pluralRule(1))
        assertEquals(PluralCategory.Other, catalog.pluralRule(0))
        assertEquals(PluralCategory.Other, catalog.pluralRule(2))
    }

    @Test
    fun allCategoriesCustomRulesAndBlankTranslationsWork() {
        val catalog = languageCatalog(Language.Spanish,
            templates = listOf(CatalogText.Back), pluralTemplates = listOf(CatalogPlural.Items),
            pluralRule = { PluralCategory.Few },
        ) {
            CatalogText.Back("")
            CatalogPlural.Items {
                zero("zero"); one("one"); two("two"); few("few"); many("many"); other("other")
            }
        }
        assertEquals("", catalog.text[CatalogText.Back])
        assertEquals(PluralCategory.Few, catalog.pluralRule(1))
        assertEquals(PluralCategory.entries.associateWith { it.name.lowercase() }, catalog.plurals[CatalogPlural.Items])
        assertTrue(languageCatalog(Language.Spanish) {}.templates.isEmpty())
    }

    @Test
    fun missingAndUndeclaredEntriesFailWhenBuildingTheCatalog() {
        assertContains(assertFailsWith<IllegalArgumentException> {
            languageCatalog(Language.Spanish, templates = CatalogText.entries) { CatalogText.Back("Volver") }
        }.message!!, "Welcome")
        assertContains(assertFailsWith<IllegalArgumentException> {
            languageCatalog(Language.Spanish, pluralTemplates = CatalogPlural.entries) { CatalogPlural.Items.useFallback() }
        }.message!!, "Players")
        assertContains(assertFailsWith<IllegalArgumentException> {
            languageCatalog(Language.Spanish) { CatalogText.Back("Volver") }
        }.message!!, "undeclared text")
        assertFailsWith<IllegalArgumentException> { languageCatalog(Language.Spanish) { CatalogPlural.Items.useFallback() } }
    }

    @Test
    fun duplicateDeclarationsTranslationsFallbacksAndCategoriesFail() {
        assertFailsWith<IllegalArgumentException> {
            languageCatalog(Language.Spanish, templates = listOf(CatalogText.Back, CatalogText.Back)) { CatalogText.Back.useFallback() }
        }
        for (block in listOf<LanguageCatalogBuilder.() -> Unit>(
            { CatalogText.Back("one"); CatalogText.Back("two") },
            { CatalogText.Back("one"); CatalogText.Back.useFallback() },
            { CatalogText.Back.useFallback(); CatalogText.Back("one") },
            { CatalogText.Back.useFallback(); CatalogText.Back.useFallback() },
        )) assertFailsWith<IllegalArgumentException> { languageCatalog(Language.Spanish, templates = listOf(CatalogText.Back), block = block) }
        assertFailsWith<IllegalArgumentException> {
            languageCatalog(Language.Spanish, pluralTemplates = listOf(CatalogPlural.Items)) {
                CatalogPlural.Items.useFallback(); CatalogPlural.Items { other("items") }
            }
        }
        assertContains(assertFailsWith<IllegalArgumentException> {
            languageCatalog(Language.Spanish, pluralTemplates = listOf(CatalogPlural.Items)) {
                CatalogPlural.Items { one("one"); one("again"); other("items") }
            }
        }.message!!, "Duplicate plural category")
    }

    @Test
    fun pluralBlocksAndDefaultsRequireOther() {
        assertFailsWith<IllegalArgumentException> {
            languageCatalog(Language.Spanish, pluralTemplates = listOf(CatalogPlural.Items)) { CatalogPlural.Items { one("one") } }
        }
        val invalid = object : PluralTemplate { override val forms = emptyMap<PluralCategory, String>() }
        assertFailsWith<IllegalArgumentException> {
            languageCatalog(Language.Spanish, pluralTemplates = listOf(invalid)) { invalid.useFallback() }
        }
    }

    @Test
    fun directConstructorAlsoValidatesCoverageAndConflicts() {
        assertFailsWith<IllegalArgumentException> { LanguageCatalog(Language.Spanish, CatalogText.entries) }
        assertFailsWith<IllegalArgumentException> {
            LanguageCatalog(Language.Spanish, templates = listOf(CatalogText.Back),
                text = mapOf(CatalogText.Back to "Volver"), fallbackText = setOf(CatalogText.Back))
        }
        assertFailsWith<IllegalArgumentException> {
            LanguageCatalog(Language.Spanish, fallbackText = setOf(CatalogText.Back))
        }
    }

    @Test
    fun returnedCatalogsSnapshotInputCollectionsAndPluralBuilders() {
        val keys = mutableListOf<TextTemplate>(CatalogText.Back)
        val text = mutableMapOf<TextTemplate, String>(CatalogText.Back to "Volver")
        val forms = mutableMapOf(PluralCategory.Other to "items")
        val fallback = mutableSetOf<PluralTemplate>(CatalogPlural.Players)
        val catalog = LanguageCatalog(Language.Spanish, keys, CatalogPlural.entries, text = text,
            plurals = mapOf(CatalogPlural.Items to forms), fallbackPlurals = fallback)
        keys.clear(); text.clear(); forms.clear(); fallback.clear()
        assertEquals(setOf<TextTemplate>(CatalogText.Back), catalog.templates)
        assertEquals("Volver", catalog.text[CatalogText.Back])
        assertEquals("items", catalog.plurals[CatalogPlural.Items]?.get(PluralCategory.Other))
        assertEquals(setOf<PluralTemplate>(CatalogPlural.Players), catalog.fallbackPlurals)
        lateinit var builder: PluralFormsBuilder
        val built = languageCatalog(Language.Spanish, pluralTemplates = listOf(CatalogPlural.Items)) {
            CatalogPlural.Items { builder = this; other("items") }
        }
        builder.one("item")
        assertEquals(mapOf(PluralCategory.Other to "items"), built.plurals[CatalogPlural.Items])
    }
}
