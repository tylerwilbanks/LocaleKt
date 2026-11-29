package com.minutesock.localekt.gradle

import org.gradle.api.GradleException
import org.jetbrains.kotlin.cli.jvm.compiler.EnvironmentConfigFiles
import org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment
import org.jetbrains.kotlin.cli.create
import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer
import org.jetbrains.kotlin.config.CompilerConfiguration
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.*

internal data class SourceInput(val path: String, val text: String)
private data class Factory(val entry: String, val name: String, val arguments: List<String>)

/** Parses syntax only: never compiles or executes a consumer's templates. */
internal class ResourceGenerator {
    @OptIn(CompilerConfiguration.Internals::class, org.jetbrains.kotlin.CoreEnvironmentDeprecation::class)
    fun generate(inputs: List<SourceInput>): Map<String, String> {
        val disposable = Disposer.newDisposable()
        try {
            val environment = KotlinCoreEnvironment.createForProduction(
                disposable, CompilerConfiguration.create(), EnvironmentConfigFiles.JVM_CONFIG_FILES,
            )
            val parser = KtPsiFactory(environment.project, false)
            val files = inputs.map { source -> source to parser.createFile(source.path.substringAfterLast('/'), source.text) }
            CatalogCoverageChecker().validate(files)
            val declarations = files.flatMap { (_, file) ->
                file.declarations.mapNotNull { declaration -> declaration.name?.let { file.packageFqName.asString() to it } }
            }.toSet()
            val output = linkedMapOf<String, String>()
            for ((source, file) in files) {
                // Visit nested classes too, so an annotated unsupported declaration gets a useful diagnostic.
                val annotated = mutableListOf<KtClassOrObject>()
                file.accept(object : KtTreeVisitorVoid() {
                    override fun visitClassOrObject(classOrObject: KtClassOrObject) {
                        if (classOrObject.annotationEntries.any { resolves(it.typeReference?.text.orEmpty(), "TextRes", file) }) {
                            annotated += classOrObject
                        }
                        super.visitClassOrObject(classOrObject)
                    }
                })
                for (declaration in annotated) {
                    val enum = declaration as? KtClass
                    requireAt(enum != null && enum.isEnum(), source, declaration, "@TextRes requires an enum class")
                    enum!!
                    requireAt(enum.parent == file, source, enum, "Generated resource enums must be top-level")
                    requireAt(!enum.hasModifier(KtTokens.PRIVATE_KEYWORD) && !enum.hasModifier(KtTokens.INTERNAL_KEYWORD) && !enum.hasModifier(KtTokens.PROTECTED_KEYWORD),
                        source, enum, "Generated resource enums must be public")
                    requireAt(enum.superTypeListEntries.any { resolves(it.typeReference?.text.orEmpty(), "TextTemplate", file) },
                        source, enum, "Generated resource enums must directly implement TextTemplate")
                    val parameters = enum.primaryConstructorParameters
                    val templateIndex = parameters.indexOfFirst { it.name == "template" }
                    requireAt(templateIndex >= 0 && parameters[templateIndex].valOrVarKeyword?.text == "val" && parameters[templateIndex].hasModifier(KtTokens.OVERRIDE_KEYWORD),
                        source, enum, "Declare override val template: String in the enum primary constructor")
                    val name = enum.name!!
                    val objectName = name + "Res"
                    requireAt((file.packageFqName.asString() to objectName) !in declarations,
                        source, enum, "Generated object $objectName conflicts with an existing declaration")
                    val factories = enum.declarations.filterIsInstance<KtEnumEntry>().map { entry ->
                        requireAt(entry.body == null, source, entry, "Entry-specific bodies and template overrides are not supported")
                        val arguments = entry.superTypeListEntries.filterIsInstance<KtSuperTypeCallEntry>().singleOrNull()?.valueArguments.orEmpty()
                        val argument = arguments.firstOrNull { it.getArgumentName()?.asName?.asString() == "template" }
                            ?: arguments.filter { !it.isNamed() }.getOrNull(templateIndex)
                        val expression = argument?.getArgumentExpression()
                        requireAt(expression is KtStringTemplateExpression, source, entry,
                            "Template must be an explicit string literal; constants, computed expressions, and defaults are not supported")
                        val literal = expression as KtStringTemplateExpression
                        val text = buildString {
                            literal.entries.forEach { part ->
                                when (part) {
                                    is KtLiteralStringTemplateEntry -> append(part.text)
                                    is KtEscapeStringTemplateEntry -> append(part.unescapedValue)
                                    else -> fail(source, part, "String interpolation is not supported in generated templates")
                                }
                            }
                        }
                        val entryName = entry.name!!
                        Factory(entryName, entryName.replaceFirstChar { it.lowercaseChar() },
                            PLACEHOLDER.findAll(text).map { it.groupValues[1] }.distinct().toList())
                    }
                    val collision = factories.groupBy { it.name }.entries.firstOrNull { it.value.size > 1 }
                    requireAt(collision == null, source, enum, "Enum entries produce the same factory name: ${collision?.key}")
                    val packageName = file.packageFqName.asString()
                    val path = (if (packageName.isEmpty()) "" else packageName.replace('.', '/') + "/") + "$objectName.kt"
                    requireAt(path !in output, source, enum, "Duplicate generated object: $objectName")
                    output[path] = render(packageName, name, objectName, factories)
                }
            }
            return output
        } finally {
            Disposer.dispose(disposable)
        }
    }

    private fun resolves(reference: String, target: String, file: KtFile): Boolean {
        val fullName = "com.minutesock.localekt.$target"
        if (reference == fullName) return true
        val explicit = file.importDirectives.filter { !it.isAllUnder }.firstOrNull {
            (it.aliasName ?: it.importedFqName?.shortName()?.asString()) == reference
        }
        if (explicit != null) return explicit.importedFqName?.asString() == fullName
        return reference == target && (file.packageFqName.asString() == "com.minutesock.localekt" ||
            file.importDirectives.any { it.isAllUnder && it.importedFqName?.asString() == "com.minutesock.localekt" })
    }

    private fun render(packageName: String, enumName: String, objectName: String, factories: List<Factory>): String = buildString {
        appendLine("// Generated by LocaleKt. Edit the annotated enum instead.")
        if (packageName.isNotEmpty()) appendLine("package " + packageName.split('.').joinToString(".") { escaped(it) })
        appendLine()
        val enumFqName = (if (packageName.isEmpty()) "" else packageName.split('.').joinToString(".") { escaped(it) } + ".") + escaped(enumName)
        // Placeholder names cannot start with '_', so these aliases cannot be shadowed by parameters.
        appendLine("import $enumFqName as _LocaleKtTemplateEnum")
        appendLine("import com.minutesock.localekt.StringRes as _LocaleKtStringRes")
        appendLine("import com.minutesock.localekt.StringArg as _LocaleKtStringArg")
        appendLine("import kotlin.collections.mapOf as _LocaleKtMapOf")
        appendLine("import kotlin.String as _LocaleKtString")
        appendLine()
        appendLine("public object ${escaped(objectName)} {")
        factories.forEach { factory ->
            val types = if (factory.arguments.isEmpty()) listOf("_LocaleKtString") else listOf("_LocaleKtString", "_LocaleKtStringArg")
            types.forEach { type ->
                val parameters = factory.arguments.joinToString(", ") { "${escaped(it)}: $type" }
                appendLine("    public fun ${escaped(factory.name)}($parameters): _LocaleKtStringRes =")
                append("        _LocaleKtStringRes(_LocaleKtTemplateEnum.${escaped(factory.entry)}")
                if (factory.arguments.isNotEmpty()) {
                    appendLine(", _LocaleKtMapOf(")
                    factory.arguments.forEach { argument ->
                        val value = if (type == "_LocaleKtString") "_LocaleKtStringArg.Literal(${escaped(argument)})" else escaped(argument)
                        appendLine("            \"$argument\" to $value,")
                    }
                    append("        )")
                }
                appendLine(")")
                appendLine()
            }
        }
        appendLine("}")
    }

    private fun escaped(name: String): String = "`$name`"

    private fun requireAt(condition: Boolean, source: SourceInput, element: KtElement, message: String) {
        if (!condition) fail(source, element, message)
    }

    private fun fail(source: SourceInput, element: KtElement, message: String): Nothing {
        val line = source.text.take(element.textOffset).count { it == '\n' } + 1
        throw GradleException("${source.path}:$line: LocaleKt: $message")
    }

    companion object {
        private val PLACEHOLDER = Regex("\\{([A-Za-z][A-Za-z0-9_]*)}")
    }
}
