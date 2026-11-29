package com.minutesock.localekt.gradle

import org.gradle.api.GradleException
import org.jetbrains.kotlin.psi.*

internal fun resolvesLocaleKt(reference: String, target: String, file: KtFile): Boolean {
    val name = reference.replace("`", "")
    val fullName = "com.minutesock.localekt.$target"
    if (name == fullName) return true
    val explicit = file.importDirectives.filter { !it.isAllUnder }.firstOrNull {
        (it.aliasName ?: it.importedFqName?.shortName()?.asString()) == name
    }
    if (explicit != null) return explicit.importedFqName?.asString() == fullName
    return name == target && (file.packageFqName.asString() == "com.minutesock.localekt" ||
        file.importDirectives.any { it.isAllUnder && it.importedFqName?.asString() == "com.minutesock.localekt" })
}

private data class CatalogEnum(val name: String, val plural: Boolean, val entries: Set<String>)

/** Completeness proofs deliberately cover a small, explicit subset of the catalog DSL. */
internal class CatalogCoverageChecker {
    fun validate(files: List<Pair<SourceInput, KtFile>>) {
        val enums = files.flatMap { (_, file) ->
            file.declarations.filterIsInstance<KtClass>().filter { it.isEnum() }.mapNotNull { enum ->
                val text = enum.superTypeListEntries.any { resolvesLocaleKt(it.typeReference?.text.orEmpty(), "TextTemplate", file) }
                val plural = enum.superTypeListEntries.any { resolvesLocaleKt(it.typeReference?.text.orEmpty(), "PluralTemplate", file) }
                if (!text && !plural) null else CatalogEnum(
                    enum.fqName!!.asString(), plural,
                    enum.declarations.filterIsInstance<KtEnumEntry>().map { it.name!! }.toSet(),
                )
            }
        }.associateBy { it.name }
        for ((source, file) in files) {
            file.accept(object : KtTreeVisitorVoid() {
                override fun visitCallExpression(expression: KtCallExpression) {
                    val parent = expression.parent as? KtDotQualifiedExpression
                    val callName = if (parent?.selectorExpression == expression) {
                        parent.receiverExpression.text + "." + expression.calleeExpression?.text
                    } else expression.calleeExpression?.text.orEmpty()
                    if (resolvesLocaleKt(callName, "languageCatalog", file)) {
                        checkCatalog(source, file, expression, enums)
                    }
                    super.visitCallExpression(expression)
                }
            })
        }
    }

    private fun checkCatalog(source: SourceInput, file: KtFile, call: KtCallExpression, enums: Map<String, CatalogEnum>) {
        val initializer = (call.parent as? KtDotQualifiedExpression)?.takeIf { it.selectorExpression == call } ?: call
        val property = initializer.parent as? KtProperty
        val label = property?.name ?: "<unnamed>"
        fun fail(at: KtElement, message: String): Nothing = error(source, at, "Catalog $label: $message")
        if (property?.parent != file || property.initializer != initializer) {
            fail(call, "declare languageCatalog directly as a top-level property so coverage can be checked")
        }
        fun argument(name: String, position: Int): KtExpression? =
            call.valueArguments.filterNot { it is KtLambdaArgument }.firstOrNull { it.getArgumentName()?.asName?.asString() == name }?.getArgumentExpression()
                ?: call.valueArguments.filter { it !is KtLambdaArgument && !it.isNamed() }.getOrNull(position)?.getArgumentExpression()

        fun schema(expression: KtExpression?, plural: Boolean): Set<String> {
            if (expression == null) return emptySet()
            if (expression is KtParenthesizedExpression) return schema(expression.expression, plural)
            if (expression is KtBinaryExpression && expression.operationReference.text == "+") {
                val left = schema(expression.left, plural)
                val right = schema(expression.right, plural)
                if (left.intersect(right).isNotEmpty()) fail(expression, "duplicate declared template entries")
                return left + right
            }
            if (expression is KtCallExpression && expression.calleeExpression?.text in setOf("emptyList", "listOf") &&
                expression.valueArguments.isEmpty() && expression.lambdaArguments.isEmpty()) return emptySet()
            if (expression !is KtDotQualifiedExpression || expression.selectorExpression?.text != "entries") {
                fail(expression, "template lists must use Enum.entries (or concatenated Enum.entries); dynamic lists cannot be checked")
            }
            val enumName = resolveEnum(expression.receiverExpression.text, file, enums)
                ?: fail(expression, "template enum must be declared in the scanned source set and directly implement TextTemplate or PluralTemplate")
            val enum = enums.getValue(enumName)
            if (enum.plural != plural) fail(expression, "template enum has the wrong resource type")
            return enum.entries.map { "$enumName.$it" }.toSet()
        }

        val expectedText = schema(argument("templates", 1), false)
        val expectedPlurals = schema(argument("pluralTemplates", 2), true)
        val block = call.lambdaArguments.singleOrNull()?.getLambdaExpression()
            ?: argument("block", 4) as? KtLambdaExpression
            ?: fail(call, "use a direct catalog block; helper-driven registration cannot be checked")
        val seen = mutableSetOf<String>()
        for (statement in block.bodyExpression?.statements.orEmpty()) {
            val entry = statement as? KtDotQualifiedExpression
                ?: fail(statement, "only direct translations, plural blocks, and per-key useFallback() are supported; no loops or conditional entries")
            val invocation = entry.selectorExpression as? KtCallExpression
                ?: fail(entry, "expected a translation or useFallback() call")
            val fallback = invocation.calleeExpression?.text == "useFallback"
            val reference = if (fallback) entry.receiverExpression.text
                else entry.receiverExpression.text + "." + invocation.calleeExpression?.text
            val enumReference = reference.substringBeforeLast('.', "")
            val keyName = reference.substringAfterLast('.').replace("`", "")
            val enumName = resolveEnum(enumReference, file, enums)
                ?: fail(entry, "entry must reference a known template enum directly: $reference")
            val enum = enums.getValue(enumName)
            val key = "$enumName.$keyName"
            if (keyName !in enum.entries || key !in if (enum.plural) expectedPlurals else expectedText) {
                fail(entry, "undeclared template entry: $reference")
            }
            if (!seen.add(key)) fail(entry, "duplicate entry or translation/fallback conflict: $reference")
            if (fallback) {
                if (invocation.valueArguments.isNotEmpty() || invocation.lambdaArguments.isNotEmpty()) {
                    fail(invocation, "useFallback() accepts no arguments")
                }
            } else if (enum.plural) {
                val forms = invocation.lambdaArguments.singleOrNull()?.getLambdaExpression()
                    ?: fail(invocation, "use a direct plural block or useFallback()")
                if (invocation.valueArguments.any { it !is KtLambdaArgument }) fail(invocation, "use a direct plural block")
                val categories = mutableSetOf<String>()
                for (form in forms.bodyExpression?.statements.orEmpty()) {
                    val category = form as? KtCallExpression
                        ?: fail(form, "plural blocks accept only direct zero/one/two/few/many/other calls")
                    val name = category.calleeExpression?.text.orEmpty()
                    if (name !in setOf("zero", "one", "two", "few", "many", "other") ||
                        category.valueArguments.size != 1 || category.lambdaArguments.isNotEmpty()) {
                        fail(category, "plural blocks accept only direct zero/one/two/few/many/other calls")
                    }
                    if (!categories.add(name)) fail(category, "duplicate plural category: $name")
                }
                if ("other" !in categories) fail(invocation, "plural block requires other()")
            } else if (invocation.valueArguments.size != 1 || invocation.lambdaArguments.isNotEmpty()) {
                fail(invocation, "text translations require one string expression")
            }
        }
        val missingText = expectedText - seen
        val missingPlurals = expectedPlurals - seen
        if (missingText.isNotEmpty() || missingPlurals.isNotEmpty()) {
            fail(call, "missing entries: ${(missingText + missingPlurals).sorted().joinToString()}; translate each entry or useFallback()")
        }
    }

    private fun resolveEnum(reference: String, file: KtFile, enums: Map<String, CatalogEnum>): String? {
        val name = reference.replace("`", "")
        val explicit = file.importDirectives.filter { !it.isAllUnder }.firstOrNull {
            (it.aliasName ?: it.importedFqName?.shortName()?.asString()) == name.substringBefore('.')
        }
        if (explicit != null) {
            val candidate = explicit.importedFqName!!.asString() + name.substringAfter('.', "").let { if (it.isEmpty()) "" else ".$it" }
            return candidate.takeIf { it in enums }
        }
        val local = (file.packageFqName.asString().takeIf { it.isNotEmpty() }?.plus(".") ?: "") + name
        if (local in enums) return local
        if (name in enums) return name
        return file.importDirectives.filter { it.isAllUnder }.map { it.importedFqName!!.asString() + ".$name" }
            .filter { it in enums }.singleOrNull()
    }

    private fun error(source: SourceInput, element: KtElement, message: String): Nothing {
        val line = source.text.take(element.textOffset).count { it == '\n' } + 1
        throw GradleException("${source.path}:$line: LocaleKt: $message")
    }
}
