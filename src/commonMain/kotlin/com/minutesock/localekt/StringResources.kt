package com.minutesock.localekt

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Implement with a consumer-owned enum. Defaults are written in the fallback language. */
interface TextTemplate {
    val template: String
}

interface PluralTemplate {
    val forms: Map<PluralCategory, String>
}

enum class PluralCategory { Zero, One, Two, Few, Many, Other }

/** Resource values contain data only; resolve them at the presentation boundary. */
data class StringRes(val key: TextTemplate, val arguments: Map<String, StringArg> = emptyMap())

sealed interface StringArg {
    data class Resource(val value: StringRes) : StringArg
    data class Number(val value: Int) : StringArg
    data class Literal(val value: String) : StringArg
}

/** Default integer-count rule; supply a catalog rule when a language needs different categories. */
fun defaultPluralRule(count: Int): PluralCategory =
    if (count == 1) PluralCategory.One else PluralCategory.Other

/** A self-contained catalog. Every declared resource must be translated or explicitly use fallback. */
class LanguageCatalog(
    val language: LocaleLanguage,
    templates: Iterable<TextTemplate> = emptyList(),
    pluralTemplates: Iterable<PluralTemplate> = emptyList(),
    val pluralRule: (Int) -> PluralCategory = ::defaultPluralRule,
    text: Map<TextTemplate, String> = emptyMap(),
    plurals: Map<PluralTemplate, Map<PluralCategory, String>> = emptyMap(),
    fallbackText: Set<TextTemplate> = emptySet(),
    fallbackPlurals: Set<PluralTemplate> = emptySet(),
) {
    private val declaredText = templates.toList()
    private val declaredPlurals = pluralTemplates.toList()
    val templates: Set<TextTemplate> = declaredText.toSet()
    val pluralTemplates: Set<PluralTemplate> = declaredPlurals.toSet()
    val text: Map<TextTemplate, String> = text.toMap()
    val plurals: Map<PluralTemplate, Map<PluralCategory, String>> = plurals.mapValues { it.value.toMap() }
    val fallbackText: Set<TextTemplate> = fallbackText.toSet()
    val fallbackPlurals: Set<PluralTemplate> = fallbackPlurals.toSet()

    init {
        require(language.code.isNotBlank()) { "Language code must not be blank" }
        require(declaredText.size == this.templates.size) { "Duplicate declared text templates" }
        require(declaredPlurals.size == this.pluralTemplates.size) { "Duplicate declared plural templates" }
        validateCoverage(this.templates, this.text.keys, this.fallbackText, "text")
        validateCoverage(this.pluralTemplates, this.plurals.keys, this.fallbackPlurals, "plural")
        this.pluralTemplates.forEach { validateForms(it, it.forms) }
        this.plurals.forEach { (key, forms) -> validateForms(key, forms) }
    }

    private fun <T> validateCoverage(declared: Set<T>, translated: Set<T>, fallback: Set<T>, kind: String) {
        require(translated.intersect(fallback).isEmpty()) { "${language.code}: conflicting $kind translation and fallback entries" }
        val accounted = translated + fallback
        require((accounted - declared).isEmpty()) { "${language.code}: undeclared $kind entries: ${accounted - declared}" }
        require((declared - accounted).isEmpty()) { "${language.code}: missing $kind entries: ${declared - accounted}; translate them or useFallback()" }
    }
}

private fun validateForms(key: PluralTemplate, forms: Map<PluralCategory, String>) {
    require(PluralCategory.Other in forms) { "Plural template $key requires an Other form" }
}

/** Catalogs define the shared template registry and supported languages; fallback need not have a catalog. */
class StringResources(
    fallbackLanguage: LocaleLanguage,
    catalogs: List<LanguageCatalog>,
    initialLanguage: LocaleLanguage = fallbackLanguage,
) {
    private val catalogsByCode: Map<String, LanguageCatalog>
    private val languagesByCode: Map<String, LocaleLanguage>
    val supportedLanguages: Set<LocaleLanguage>
    val fallbackLanguage: LocaleLanguage
    private val defaultText: Map<TextTemplate, String>
    private val defaultPlurals: Map<PluralTemplate, Map<PluralCategory, String>>
    private val mutableLanguage: MutableStateFlow<LocaleLanguage>
    val language get() = mutableLanguage.asStateFlow()

    init {
        val entries = catalogs.toList()
        require(entries.isNotEmpty()) { "At least one catalog is required to declare the template registry" }
        require(fallbackLanguage.code.isNotBlank()) { "Fallback language code must not be blank" }
        catalogsByCode = entries.associateBy { it.language.code.lowercase() }
        require(catalogsByCode.size == entries.size) { "Duplicate catalog language codes" }
        val first = entries.first()
        entries.forEach { catalog ->
            require(catalog.templates == first.templates && catalog.pluralTemplates == first.pluralTemplates) {
                "${catalog.language.code}: catalogs must declare matching template sets"
            }
        }
        this.fallbackLanguage = catalogsByCode[fallbackLanguage.code.lowercase()]?.language ?: fallbackLanguage
        languagesByCode = catalogsByCode.mapValues { it.value.language } +
            (this.fallbackLanguage.code.lowercase() to this.fallbackLanguage)
        supportedLanguages = languagesByCode.values.toSet()
        defaultText = first.templates.associateWith { it.template }
        defaultPlurals = first.pluralTemplates.associateWith { it.forms.toMap() }
        mutableLanguage = MutableStateFlow(effectiveLanguage(initialLanguage))
    }

    fun setLanguage(language: LocaleLanguage) {
        mutableLanguage.value = effectiveLanguage(language)
    }

    fun text(
        key: TextTemplate,
        arguments: Map<String, StringArg> = emptyMap(),
        language: LocaleLanguage = this.language.value,
    ): String {
        val default = requireNotNull(defaultText[key]) { "Unregistered text template: $key" }
        val selected = effectiveLanguage(language)
        val template = catalog(selected)?.text?.get(key) ?: catalog(fallbackLanguage)?.text?.get(key) ?: default
        return format(template, arguments, selected)
    }

    fun resolve(resource: StringRes, language: LocaleLanguage = this.language.value): String =
        text(resource.key, resource.arguments, language)

    fun plural(
        key: PluralTemplate,
        count: Int,
        arguments: Map<String, StringArg> = emptyMap(),
        language: LocaleLanguage = this.language.value,
    ): String {
        val defaults = requireNotNull(defaultPlurals[key]) { "Unregistered plural template: $key" }
        val selected = effectiveLanguage(language)
        val translatedForms = catalog(selected)?.plurals?.get(key)
        val resourceLanguage = if (translatedForms == null) fallbackLanguage else selected
        val forms = translatedForms ?: catalog(fallbackLanguage)?.plurals?.get(key) ?: defaults
        val category = (catalog(resourceLanguage)?.pluralRule ?: ::defaultPluralRule)(count)
        val template = forms[category] ?: forms.getValue(PluralCategory.Other)
        return format(template, arguments + ("count" to StringArg.Number(count)), selected)
    }

    private fun effectiveLanguage(language: LocaleLanguage): LocaleLanguage =
        languagesByCode[language.code.lowercase()] ?: fallbackLanguage

    private fun catalog(language: LocaleLanguage): LanguageCatalog? = catalogsByCode[language.code.lowercase()]

    private fun format(template: String, arguments: Map<String, StringArg>, language: LocaleLanguage): String =
        PLACEHOLDER.replace(template) { match ->
            when (val argument = arguments[match.groupValues[1]]) {
                is StringArg.Resource -> resolve(argument.value, language)
                is StringArg.Number -> argument.value.toString()
                is StringArg.Literal -> argument.value
                null -> error("Missing string argument: ${match.groupValues[1]}")
            }
        }

    companion object {
        private val PLACEHOLDER = Regex("\\{([A-Za-z][A-Za-z0-9_]*)}")
    }
}
