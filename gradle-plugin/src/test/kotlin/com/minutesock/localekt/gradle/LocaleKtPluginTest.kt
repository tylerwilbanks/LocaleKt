package com.minutesock.localekt.gradle

import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.*

class LocaleKtPluginTest {
    @get:Rule
    val temporary = TemporaryFolder()

    private fun fixture(multiplatform: Boolean = false): File {
        val root = temporary.newFolder()
        root.resolve("settings.gradle.kts").writeText("rootProject.name = \"consumer\"\nbuildCache { local { directory = file(\"test-build-cache\") } }\n")
        root.resolve("gradle.properties").writeText("org.gradle.jvmargs=-Xmx512m\norg.gradle.workers.max=2\nkotlin.compiler.execution.strategy=in-process\n")
        val kotlinPlugin = if (multiplatform) "multiplatform" else "jvm"
        val runtime = File(System.getProperty("localekt.runtimeJar")).invariantSeparatorsPath
        val kotlinVersion = System.getProperty("localekt.kotlinVersion")
        val configuration = if (multiplatform) """
            kotlin {
                jvmToolchain(17)
                jvm()
                sourceSets.commonMain.dependencies {
                    implementation(files("$runtime"))
                    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
                }
            }
            tasks.register<JavaExec>("verifyResources") {
                dependsOn("jvmJar")
                classpath = files(tasks.named<Jar>("jvmJar").flatMap { it.archiveFile }, configurations["jvmRuntimeClasspath"])
                mainClass.set("example.MainKt")
            }
        """ else """
            kotlin { jvmToolchain(17) }
            dependencies {
                implementation(files("$runtime"))
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            }
            tasks.register<JavaExec>("verifyResources") {
                classpath = sourceSets["main"].runtimeClasspath
                mainClass.set("example.MainKt")
            }
        """
        root.resolve("build.gradle.kts").writeText("""
            plugins {
                kotlin("$kotlinPlugin") version "$kotlinVersion"
                id("com.minutesock.localekt")
            }
            repositories { mavenCentral() }
            $configuration
        """.trimIndent())
        val sourceSet = if (multiplatform) "commonMain" else "main"
        write(root, "src/$sourceSet/kotlin/example/AppText.kt", """
            package example
            import com.minutesock.localekt.*

            @TextRes
            enum class AppText(override val template: String) : TextTemplate {
                Back("Back"),
                Greeting("Hello, {name}"),
                Pair("{first} / {second} / {first}"),
                Keywords("{when} {com} {kotlin} {AppText}"),
            }

            enum class AppPlural(override val forms: Map<PluralCategory, String>) : PluralTemplate {
                Items(mapOf(PluralCategory.One to "{count} item", PluralCategory.Other to "{count} items")),
            }

            val spanishCatalog = languageCatalog(
                Language.Spanish,
                templates = AppText.entries,
                pluralTemplates = AppPlural.entries,
            ) {
                AppText.Back("Volver")
                AppText.Greeting("Hola, {name}")
                AppText.Pair.useFallback()
                AppText.Keywords.useFallback()
                AppPlural.Items {
                    one("{count} elemento")
                    other("{count} elementos")
                }
            }

            fun verifyFactories() {
                val strings = StringResources(Language.English, listOf(spanishCatalog))
                val greeting = AppTextRes.greeting(name = "Tyler")
                check(strings.resolve(greeting) == "Hello, Tyler")
                strings.setLanguage(Language.Spanish)
                check(strings.resolve(greeting) == "Hola, Tyler")
                check(strings.resolve(AppTextRes.back()) == "Volver")
                check(strings.plural(AppPlural.Items, 1) == "1 elemento")
                check(strings.plural(AppPlural.Items, 2) == "2 elementos")
                check(strings.resolve(AppTextRes.greeting(name = StringArg.Resource(AppTextRes.back()))) == "Hola, Volver")
                check(strings.resolve(AppTextRes.greeting(name = StringArg.Number(3))) == "Hola, 3")
                check(strings.resolve(AppTextRes.pair(first = "A", second = "B")) == "A / B / A")
                check(strings.resolve(AppTextRes.keywords(`when` = "1", com = "2", kotlin = "3", AppText = "4")) == "1 2 3 4")
                println("GENERATED_RESOURCES_PASS")
            }
        """.trimIndent())
        write(root, "src/${if (multiplatform) "jvmMain" else "main"}/kotlin/example/Main.kt", """
            package example
            fun main() { verifyFactories() }
        """.trimIndent())
        return root
    }

    private fun write(root: File, path: String, text: String) {
        root.resolve(path).apply { parentFile.mkdirs(); writeText(text) }
    }

    private fun runner(root: File, vararg arguments: String): GradleRunner = GradleRunner.create()
        .withProjectDir(root)
        .withPluginClasspath()
        .withArguments(*arguments, "--stacktrace", "--max-workers=2")

    @Test
    fun jvmConsumerBuildsAndResolvesGeneratedFactories() {
        val root = fixture()
        val build = runner(root, "verifyResources").build()
        assertContains(build.output, "GENERATED_RESOURCES_PASS")
        assertEquals(TaskOutcome.SUCCESS, build.task(":generateLocaleKtResources")?.outcome)
        assertEquals(TaskOutcome.UP_TO_DATE, runner(root, "verifyResources").build().task(":generateLocaleKtResources")?.outcome)
    }

    @Test
    fun kmpConsumerBuildsPortableCommonFactories() {
        val build = runner(fixture(multiplatform = true), "verifyResources").build()
        assertContains(build.output, "GENERATED_RESOURCES_PASS")
        assertEquals(TaskOutcome.SUCCESS, build.task(":generateLocaleKtResources")?.outcome)
    }

    @Test
    fun compilerRejectsWrongAndMissingArgumentNames() {
        val root = fixture()
        val source = root.resolve("src/main/kotlin/example/AppText.kt")
        val valid = source.readText()
        source.writeText(valid.replace("greeting(name = \"Tyler\")", "greeting(nam = \"Tyler\")"))
        val wrong = runner(root, "compileKotlin").buildAndFail()
        assertEquals(TaskOutcome.FAILED, wrong.task(":compileKotlin")?.outcome)
        assertContains(wrong.output, "nam")
        source.writeText(valid.replace("greeting(name = \"Tyler\")", "greeting()"))
        val missing = runner(root, "compileKotlin").buildAndFail()
        assertEquals(TaskOutcome.FAILED, missing.task(":compileKotlin")?.outcome)
    }

    @Test
    fun generatorReusesConfigurationCacheRegeneratesAndRemovesStaleFiles() {
        val root = fixture()
        runner(root, "generateLocaleKtResources", "--configuration-cache", "--build-cache").build()
        val second = runner(root, "generateLocaleKtResources", "--configuration-cache", "--build-cache").build()
        assertEquals(TaskOutcome.UP_TO_DATE, second.task(":generateLocaleKtResources")?.outcome)
        assertContains(second.output, "Reusing configuration cache")
        root.resolve("build/generated/localekt").deleteRecursively()
        val restored = runner(root, "generateLocaleKtResources", "--configuration-cache", "--build-cache").build()
        assertEquals(TaskOutcome.FROM_CACHE, restored.task(":generateLocaleKtResources")?.outcome)
        val source = root.resolve("src/main/kotlin/example/AppText.kt")
        source.writeText(source.readText().replace("Hello, {name}", "Hello, {player}"))
        val changed = runner(root, "generateLocaleKtResources", "--configuration-cache").build()
        assertEquals(TaskOutcome.SUCCESS, changed.task(":generateLocaleKtResources")?.outcome)
        val output = root.resolve("build/generated/localekt/kotlin/example/AppTextRes.kt")
        assertContains(output.readText(), "`player`")
        source.writeText(source.readText().replace("@TextRes", ""))
        runner(root, "generateLocaleKtResources", "--configuration-cache").build()
        assertFalse(output.exists())
        source.delete()
        runner(root, "generateLocaleKtResources", "--configuration-cache").build()
        assertFalse(output.exists())
    }

    @Test
    fun unsupportedExpressionsFailGenerationWithLocation() {
        val root = fixture()
        val source = root.resolve("src/main/kotlin/example/AppText.kt")
        source.writeText(source.readText().replace("\"Hello, {name}\"", "\"Hello, \" + \"{name}\""))
        val result = runner(root, "generateLocaleKtResources").buildAndFail()
        assertContains(result.output, "AppText.kt:")
        assertContains(result.output, "Template must be an explicit string literal")
    }

    @Test
    fun catalogDslPreventsImplicitOuterEntriesInsidePluralBlocks() {
        val root = fixture()
        write(root, "src/test/kotlin/example/InvalidCatalog.kt", """
            package example
            import com.minutesock.localekt.*
            fun invalidCatalog() = languageCatalog(Language.Spanish,
                templates = AppText.entries, pluralTemplates = AppPlural.entries,
            ) {
                AppPlural.Items {
                    AppText.Back("wrong scope")
                    other("items")
                }
            }
        """.trimIndent())
        val result = runner(root, "compileTestKotlin").buildAndFail()
        assertEquals(TaskOutcome.FAILED, result.task(":compileTestKotlin")?.outcome)
        assertContains(result.output, "implicit receiver")
    }

    @Test
    fun missingCoverageAndNewEnumEntriesFailBeforeCompilation() {
        val root = fixture()
        val source = root.resolve("src/main/kotlin/example/AppText.kt")
        val original = source.readText()
        source.writeText(original.replace("AppText.Pair.useFallback()", ""))
        val missing = runner(root, "compileKotlin").buildAndFail()
        assertEquals(TaskOutcome.FAILED, missing.task(":generateLocaleKtResources")?.outcome)
        assertContains(missing.output, "Catalog spanishCatalog: missing entries")
        assertContains(missing.output, "example.AppText.Pair")
        source.writeText(original)
        runner(root, "generateLocaleKtResources").build()
        source.writeText(original.replace("Back(\"Back\"),", "Back(\"Back\"), NewKey(\"New\"),"))
        val added = runner(root, "compileKotlin").buildAndFail()
        assertEquals(TaskOutcome.FAILED, added.task(":generateLocaleKtResources")?.outcome)
        assertContains(added.output, "example.AppText.NewKey")
        source.writeText(source.readText().replace("AppText.Pair.useFallback()", "AppText.Pair.useFallback(); AppText.NewKey.useFallback()"))
        assertContains(runner(root, "verifyResources").build().output, "GENERATED_RESOURCES_PASS")
    }

    @Test
    fun dynamicCatalogEntriesFailWithAnActionableDiagnostic() {
        val root = fixture(multiplatform = true)
        val source = root.resolve("src/commonMain/kotlin/example/AppText.kt")
        source.writeText(source.readText().replace("AppText.Pair.useFallback()", "if (true) AppText.Pair.useFallback()"))
        val result = runner(root, "verifyResources").buildAndFail()
        assertEquals(TaskOutcome.FAILED, result.task(":generateLocaleKtResources")?.outcome)
        assertContains(result.output, "no loops or conditional entries")
    }
}
