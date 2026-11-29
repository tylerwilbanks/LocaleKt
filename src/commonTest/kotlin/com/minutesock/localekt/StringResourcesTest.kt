package com.minutesock.localekt

import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.*

private enum class Copy(override val template: String) : TextTemplate {
    Back("Back"), Welcome("Welcome"), Greeting("{label}: {count}"),
}
private enum class Quantity(override val forms: Map<PluralCategory, String>) : PluralTemplate {
    Items(mapOf(PluralCategory.One to "{count} item", PluralCategory.Other to "{count} items")),
}
private enum class CustomLanguage(override val code: String) : LocaleLanguage {
    Pirate("pirate"), BrazilianPortuguese("pt-BR"), EnglishAlias("EN"),
}

class StringResourcesTest {
    private fun catalog(
        language: LocaleLanguage,
        text: Map<TextTemplate, String> = emptyMap(),
        plurals: Map<PluralTemplate, Map<PluralCategory, String>> = emptyMap(),
        rule: (Int) -> PluralCategory = ::defaultPluralRule,
    ) = LanguageCatalog(
        language, Copy.entries, Quantity.entries, rule, text, plurals,
        Copy.entries.toSet() - text.keys, Quantity.entries.toSet() - plurals.keys,
    )

    @Test
    fun catalogLanguagesAndFallbackInferSupportAndEnumDefaults() {
        val strings = StringResources(Language.English, listOf(catalog(Language.Spanish)))
        assertEquals(setOf<LocaleLanguage>(Language.Spanish, Language.English), strings.supportedLanguages)
        assertEquals(Language.English, strings.language.value)
        strings.setLanguage(Language.Spanish)
        assertEquals("Welcome", strings.text(Copy.Welcome))
        assertEquals("1 item", strings.plural(Quantity.Items, 1))
        assertEquals("0 items", strings.plural(Quantity.Items, 0))
        assertEquals("2 items", strings.plural(Quantity.Items, 2))
    }

    @Test
    fun explicitFallbackUsesFallbackCatalogOverridesThenDefaults() {
        val strings = StringResources(Language.English, listOf(
            catalog(Language.English, text = mapOf(Copy.Back to "Go back")),
            catalog(Language.Spanish, text = mapOf(Copy.Welcome to "Bienvenido")),
        ))
        strings.setLanguage(Language.Spanish)
        assertEquals("Bienvenido", strings.text(Copy.Welcome))
        assertEquals("Go back", strings.text(Copy.Back))
        assertEquals("Welcome", strings.text(Copy.Welcome, language = Language.English))
        strings.setLanguage(Language.French)
        assertEquals(Language.English, strings.language.value)
        assertEquals("Go back", strings.text(Copy.Back))
    }

    @Test
    fun customLanguagesNonEnglishDefaultsAndExplicitOverridesWork() {
        val hola = object : TextTemplate { override val template = "Hola" }
        val spanish = languageCatalog(Language.Spanish, templates = listOf(hola)) { hola.useFallback() }
        val pirate = languageCatalog(CustomLanguage.Pirate, templates = listOf(hola)) { hola("Ahoy") }
        val strings = StringResources(Language.Spanish, listOf(spanish, pirate), initialLanguage = CustomLanguage.Pirate)
        assertEquals("Ahoy", strings.text(hola))
        assertEquals("Hola", strings.text(hola, language = Language.English))
        assertEquals(CustomLanguage.Pirate, strings.language.value)
        strings.setLanguage(CustomLanguage.BrazilianPortuguese)
        assertEquals(Language.Spanish, strings.language.value)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun languageFlowPublishesEffectiveSelectionAndCanonicalLanguage() = runTest {
        val strings = StringResources(Language.English, listOf(catalog(Language.Spanish)))
        val seen = mutableListOf<LocaleLanguage>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { strings.language.take(3).toList(seen) }
        strings.setLanguage(Language.Spanish)
        strings.setLanguage(Language.French)
        job.join()
        assertEquals(listOf<LocaleLanguage>(Language.English, Language.Spanish, Language.English), seen)
        strings.setLanguage(CustomLanguage.EnglishAlias)
        assertEquals(Language.English, strings.language.value)
        val alias = StringResources(CustomLanguage.EnglishAlias, listOf(catalog(Language.English)))
        assertEquals(Language.English, alias.fallbackLanguage)
    }

    @Test
    fun nestedResourcesKeepEffectiveLanguageAndMissingArgumentsFail() {
        val strings = StringResources(Language.English, listOf(catalog(Language.Spanish, text = mapOf(Copy.Back to "Volver"))))
        val resource = StringRes(Copy.Greeting, mapOf(
            "label" to StringArg.Resource(StringRes(Copy.Back)), "count" to StringArg.Number(3),
        ))
        assertEquals("Volver: 3", strings.resolve(resource, Language.Spanish))
        assertEquals("Back: 3", strings.resolve(resource, Language.French))
        assertEquals("Player: 4", strings.text(Copy.Greeting, mapOf(
            "label" to StringArg.Literal("Player"), "count" to StringArg.Number(4),
        )))
        assertContains(assertFailsWith<IllegalStateException> { strings.text(Copy.Greeting) }.message!!, "label")
        val foreign = object : TextTemplate { override val template = "Foreign" }
        assertFailsWith<IllegalArgumentException> { strings.text(foreign) }
    }

    @Test
    fun translatedPluralsUseTheirCatalogRuleAndOtherForm() {
        val strings = StringResources(Language.English, listOf(catalog(Language.Spanish,
            plurals = mapOf(Quantity.Items to mapOf(PluralCategory.Few to "{count} pocos", PluralCategory.Other to "{count} elementos")),
            rule = { if (it == 1) PluralCategory.Few else PluralCategory.Many },
        )))
        assertEquals("1 pocos", strings.plural(Quantity.Items, 1, language = Language.Spanish))
        assertEquals("2 elementos", strings.plural(Quantity.Items, 2, language = Language.Spanish))
        assertEquals("1 item", strings.plural(Quantity.Items, 1))
    }

    @Test
    fun fallbackPluralsUseFallbackCatalogRuleIncludingEnumDefaultForms() {
        val fallback = catalog(Language.English,
            plurals = mapOf(Quantity.Items to mapOf(PluralCategory.Few to "{count} things", PluralCategory.Other to "{count} others")),
            rule = { PluralCategory.Few },
        )
        val strings = StringResources(Language.English, listOf(fallback, catalog(Language.Spanish, rule = { PluralCategory.One })))
        assertEquals("2 things", strings.plural(Quantity.Items, 2, language = Language.Spanish))
        assertEquals("2 things", strings.plural(Quantity.Items, 2, mapOf("count" to StringArg.Number(99))))
        val defaults = StringResources(Language.English, listOf(
            catalog(Language.English, rule = { PluralCategory.One }), catalog(Language.Spanish),
        ))
        assertEquals("2 item", defaults.plural(Quantity.Items, 2, language = Language.Spanish))
    }

    @Test
    fun emptyCatalogListsDuplicateCodesAndMismatchingSchemasAreRejected() {
        assertFailsWith<IllegalArgumentException> { StringResources(Language.English, emptyList()) }
        assertFailsWith<IllegalArgumentException> {
            StringResources(Language.English, listOf(catalog(Language.English), catalog(CustomLanguage.EnglishAlias)))
        }
        val partialSchema = languageCatalog(Language.Spanish, templates = listOf(Copy.Back)) { Copy.Back.useFallback() }
        assertFailsWith<IllegalArgumentException> {
            StringResources(Language.English, listOf(catalog(Language.English), partialSchema))
        }
        val blank = object : LocaleLanguage { override val code = " " }
        assertFailsWith<IllegalArgumentException> { StringResources(blank, listOf(catalog(Language.Spanish))) }
        assertFailsWith<IllegalArgumentException> { catalog(blank) }
    }
}
