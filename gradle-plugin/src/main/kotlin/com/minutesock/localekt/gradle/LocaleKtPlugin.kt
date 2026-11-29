package com.minutesock.localekt.gradle

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.api.DefaultTask
import org.jetbrains.kotlin.gradle.dsl.KotlinBaseExtension
import org.gradle.workers.WorkAction
import org.gradle.workers.WorkParameters
import org.gradle.workers.WorkerExecutor
import javax.inject.Inject

class LocaleKtPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val generation = project.tasks.register("generateLocaleKtResources", GenerateLocaleKtResources::class.java) {
            it.group = "code generation"
            it.description = "Generate resource factories for @TextRes text enums"
            it.outputDirectory.set(project.layout.buildDirectory.dir("generated/localekt/kotlin"))
            it.parserClasspath.from(project.configurations.detachedConfiguration(
                project.dependencies.create("org.jetbrains.kotlin:kotlin-compiler-embeddable:2.4.21"),
            ))
        }
        project.pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
            val kotlin = project.extensions.getByType(KotlinBaseExtension::class.java)
            val main = kotlin.sourceSets.getByName("main")
            // Keep custom source directories while excluding our generated root to avoid a cycle.
            val sourceRoots = project.provider { main.kotlin.srcDirs.filter { it != generation.get().outputDirectory.get().asFile } }
            generation.configure { task -> task.sources.from(sourceRoots.map { roots -> roots.map { project.fileTree(it) { tree -> tree.include("**/*.kt") } } }) }
            main.kotlin.srcDir(generation.flatMap { it.outputDirectory })
        }
        project.pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
            val kotlin = project.extensions.getByType(KotlinBaseExtension::class.java)
            val common = kotlin.sourceSets.getByName("commonMain")
            val sourceRoots = project.provider { common.kotlin.srcDirs.filter { it != generation.get().outputDirectory.get().asFile } }
            generation.configure { task -> task.sources.from(sourceRoots.map { roots -> roots.map { project.fileTree(it) { tree -> tree.include("**/*.kt") } } }) }
            common.kotlin.srcDir(generation.flatMap { it.outputDirectory })
        }
    }
}

@CacheableTask
abstract class GenerateLocaleKtResources : DefaultTask() {
    @get:Inject
    abstract val workerExecutor: WorkerExecutor

    @get:Classpath
    abstract val parserClasspath: ConfigurableFileCollection

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun generate() {
        workerExecutor.classLoaderIsolation { it.classpath.from(parserClasspath) }
            .submit(ResourceGenerationWork::class.java) {
                it.sources.from(sources)
                it.outputDirectory.set(outputDirectory)
            }
    }
}

interface ResourceGenerationParameters : WorkParameters {
    val sources: ConfigurableFileCollection
    val outputDirectory: DirectoryProperty
}

abstract class ResourceGenerationWork : WorkAction<ResourceGenerationParameters> {
    override fun execute() {
        val inputs = parameters.sources.files.sortedBy { it.absolutePath }.map { SourceInput(it.path, it.readText()) }
        val generated = ResourceGenerator().generate(inputs)
        val output = parameters.outputDirectory.get().asFile
        // This task exclusively owns this generated directory. Clear stale factories even for empty input.
        output.deleteRecursively()
        output.mkdirs()
        generated.forEach { (relativePath, text) ->
            output.resolve(relativePath).apply { parentFile.mkdirs(); writeText(text) }
        }
    }
}
