package com.minutesock.localekt.gradle

import org.gradle.api.GradleException
import kotlin.test.*

class CatalogCoverageCheckerTest {
    private val definitions = """
        package example
        import com.minutesock.localekt.*
        enum class Copy(override val template: String) : TextTemplate { Back("Back"), Welcome("Welcome") }
        enum class Extra(override val template: String) : TextTemplate { Name("Name") }
        enum class Quantity(override val forms: Map<PluralCategory, String>) : PluralTemplate {
            Items(mapOf(PluralCategory.Other to "items"))
        }
    """.trimIndent()

    private fun source(block: String, templates: String = "Copy.entries", plurals: String = "Quantity.entries") = """
        package example
        import com.minutesock.localekt.*
        val spanish = languageCatalog(Language.Spanish, templates = $templates, pluralTemplates = $plurals) {
            $block
        }
    """.trimIndent()

    private fun validate(catalog: String, extra: String = definitions) = ResourceGenerator().generate(listOf(
        SourceInput("Templates.kt", extra), SourceInput("Spanish.kt", catalog),
    ))

    private val complete = """
        Copy.Back("Volver")
        Copy.Welcome.useFallback()
        Quantity.Items { one("one"); other("others") }
    """.trimIndent()

    @Test
    fun completeAndExplicitFallbackCatalogsPassIncludingMultipleEnumGroups() {
        validate(source(complete))
        validate(source(complete.replace("Quantity.Items { one(\"one\"); other(\"others\") }", "Quantity.Items.useFallback()")))
        validate(source(complete + "\nExtra.Name.useFallback()", "Copy.entries + Extra.entries"))
        validate(source("", "emptyList()", "emptyList()"))
    }

    @Test
    fun missingTextAndPluralEntriesHaveCatalogAndSourceDiagnostics() {
        val text = assertFailsWith<GradleException> { validate(source(complete.replace("Copy.Welcome.useFallback()", ""))) }
        assertContains(text.message!!, "Spanish.kt:")
        assertContains(text.message!!, "Catalog spanish: missing entries")
        assertContains(text.message!!, "example.Copy.Welcome")
        val plural = assertFailsWith<GradleException> { validate(source("Copy.Back.useFallback(); Copy.Welcome.useFallback()")) }
        assertContains(plural.message!!, "example.Quantity.Items")
    }

    @Test
    fun duplicateUnknownAndConflictingEntriesAreRejected() {
        for (entry in listOf("Copy.Back(\"again\")", "Copy.Back.useFallback()", "Extra.Name(\"unknown\")", "Copy.Missing.useFallback()")) {
            assertFailsWith<GradleException> { validate(source(complete + "\n" + entry)) }
        }
        assertFailsWith<GradleException> { validate(source(complete, "Copy.entries + Copy.entries")) }
        assertFailsWith<GradleException> { validate(source(complete, "Quantity.entries", "Copy.entries")) }
    }

    @Test
    fun newEnumEntriesInvalidateExistingCoverage() {
        val changed = definitions.replace("Welcome(\"Welcome\")", "Welcome(\"Welcome\"), Added(\"Added\")")
        assertContains(assertFailsWith<GradleException> { validate(source(complete), changed) }.message!!, "example.Copy.Added")
    }

    @Test
    fun aliasesFullyQualifiedNamesAndComputedTranslationValuesWork() {
        val catalog = source(complete).replace("import com.minutesock.localekt.*", """
            import com.minutesock.localekt.languageCatalog as catalog
            import com.minutesock.localekt.Language
            import example.Copy as Texts
        """.trimIndent()).replace("languageCatalog(", "catalog(")
            .replace("Copy.", "Texts.").replace("Quantity.", "example.Quantity.")
            .replace("\"Volver\"", "\"Vol\" + \"ver\"")
        validate(catalog)
        validate(source(complete).replace("languageCatalog(", "com.minutesock.localekt.languageCatalog("))
    }

    @Test
    fun dynamicListsBlocksHelpersAndConditionalEntriesAreNotSilentlySkipped() {
        for (body in listOf("if (true) Copy.Back(\"Back\")", "for (x in Copy.entries) x.useFallback()", "translateAll()")) {
            assertFailsWith<GradleException> { validate(source(body)) }
        }
        assertContains(assertFailsWith<GradleException> { validate(source(complete, "keys")) }.message!!, "dynamic lists cannot be checked")
        assertContains(assertFailsWith<GradleException> { validate(source(complete).replace("val spanish =", "fun spanish() =")) }.message!!, "top-level property")
        assertFailsWith<GradleException> { validate(source(complete).replace("Quantity.Items { one(\"one\"); other(\"others\") }", "Quantity.Items { other(\"first\"); other(\"again\") }")) }
        assertContains(assertFailsWith<GradleException> { validate(source(complete).replace("other(\"others\")", "")) }.message!!, "requires other()")
    }
}
