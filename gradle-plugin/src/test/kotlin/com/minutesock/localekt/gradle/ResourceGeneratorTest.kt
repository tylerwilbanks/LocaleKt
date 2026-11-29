package com.minutesock.localekt.gradle

import org.gradle.api.GradleException
import kotlin.test.*

class ResourceGeneratorTest {
    private fun source(entries: String, constructor: String = "override val template: String") = """
        package example
        import com.minutesock.localekt.*
        @TextRes
        enum class AppText($constructor) : TextTemplate {
            $entries
        }
    """.trimIndent()

    private fun generate(text: String) = ResourceGenerator().generate(listOf(SourceInput("Templates.kt", text))).values.single()

    @Test
    fun generatesNamedParametersAndDeduplicatesInFirstAppearanceOrder() {
        val code = generate(source("Greeting(\"Hello, {name}, {count}, {name}\"), Back(\"Back\")"))
        assertContains(code, "public object `AppTextRes`")
        assertContains(code, "fun `greeting`(`name`: _LocaleKtString, `count`: _LocaleKtString)")
        assertContains(code, "fun `greeting`(`name`: _LocaleKtStringArg, `count`: _LocaleKtStringArg)")
        assertContains(code, "\"name\" to _LocaleKtStringArg.Literal(`name`)")
        assertContains(code, "fun `back`()")
        assertEquals(1, Regex("fun `back`").findAll(code).count())
    }

    @Test
    fun parsesNamedArgumentsMultilineAndEscapedStrings() {
        val entries = "Greeting(ignored = 1, template = \"Hello, {na\\u006de}\\n\")," +
            " Multiline(2, \"\"\"First {first}\nSecond {second}\"\"\")"
        val code = generate(source(entries, "val ignored: Int, override val template: String"))
        assertContains(code, "fun `greeting`(`name`: _LocaleKtString)")
        assertContains(code, "fun `multiline`(`first`: _LocaleKtString, `second`: _LocaleKtString)")
    }

    @Test
    fun supportsAnnotationAliasesQualifiedInterfacesAndKeywordParameters() {
        val code = generate("""
            package example
            import com.minutesock.localekt.TextRes as Generate
            @Generate
            enum class Text(override val template: String) : com.minutesock.localekt.TextTemplate {
                `When`("{when} {com} {kotlin} {Text}")
            }
        """.trimIndent())
        assertContains(code, "fun `when`(`when`: _LocaleKtString, `com`: _LocaleKtString, `kotlin`: _LocaleKtString, `Text`: _LocaleKtString)")
        assertContains(code, "_LocaleKtTemplateEnum.`When`")
    }

    @Test
    fun rejectsUnsupportedTemplateExpressionsWithSourceLocation() {
        for (expression in listOf("DEFAULT", "\"Hello\" + \"{name}\"", "\"Hello, \$player\"", "\"\"\"{name}\"\"\".trimIndent()")) {
            val failure = assertFailsWith<GradleException> { generate(source("Greeting($expression)")) }
            assertContains(failure.message!!, "Templates.kt:")
            assertContains(failure.message!!, "LocaleKt:")
        }
        assertFailsWith<GradleException> { generate(source("Greeting")) }
        assertFailsWith<GradleException> { generate(source("Greeting(\"Hi\") { override val template = \"Bye\" }")) }
    }

    @Test
    fun rejectsIneligibleDeclarationsAndFactoryCollisions() {
        val text = source("Greeting(\"Hi\")")
        assertFailsWith<GradleException> { generate(text.replace("enum class", "internal enum class")) }
        assertFailsWith<GradleException> { generate(text.replace("enum class", "class")) }
        assertFailsWith<GradleException> { generate(text.replace(": TextTemplate", ": OtherInterface")) }
        assertFailsWith<GradleException> { generate(text.replace("override val template", "val value")) }
        assertFailsWith<GradleException> { generate(text.replace("override val template", "override var template")) }
        assertFailsWith<GradleException> { generate(source("Greeting(\"Hi\"), greeting(\"Bye\")")) }
        assertFailsWith<GradleException> { generate(text + "\nobject AppTextRes") }
        assertFailsWith<GradleException> {
            generate(text.replace("@TextRes", "class Outer { @TextRes") + "\n}")
        }
    }

    @Test
    fun ignoresEnumsWithoutOptInAndHandlesMultiplePackagesDeterministically() {
        assertTrue(ResourceGenerator().generate(listOf(SourceInput("Text.kt", source("Back(\"Back\")").replace("@TextRes", "")))).isEmpty())
        val a = SourceInput("A.kt", source("Back(\"Back\")"))
        val b = SourceInput("B.kt", source("Back(\"Back\")").replace("package example", "package other"))
        val result = ResourceGenerator().generate(listOf(a, b))
        assertEquals(setOf("example/AppTextRes.kt", "other/AppTextRes.kt"), result.keys)
        assertEquals(result, ResourceGenerator().generate(listOf(a, b)))
    }
}
