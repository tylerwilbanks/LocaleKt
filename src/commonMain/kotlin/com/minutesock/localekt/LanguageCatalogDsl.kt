package com.minutesock.localekt

@DslMarker
@Target(AnnotationTarget.CLASS, AnnotationTarget.TYPE)
@Retention(AnnotationRetention.BINARY)
annotation class CatalogDsl

/** Build a complete translated catalog using consumer-owned text and plural enums. */
fun languageCatalog(
    language: LocaleLanguage,
    templates: Iterable<TextTemplate> = emptyList(),
    pluralTemplates: Iterable<PluralTemplate> = emptyList(),
    pluralRule: (Int) -> PluralCategory = ::defaultPluralRule,
    block: LanguageCatalogBuilder.() -> Unit,
): LanguageCatalog = LanguageCatalogBuilder(language, templates, pluralTemplates, pluralRule).apply(block).build()

@CatalogDsl
class LanguageCatalogBuilder internal constructor(
    val language: LocaleLanguage,
    templates: Iterable<TextTemplate>,
    pluralTemplates: Iterable<PluralTemplate>,
    private val pluralRule: (Int) -> PluralCategory,
) {
    private val templates = templates.toList()
    private val pluralTemplates = pluralTemplates.toList()
    private val text = mutableMapOf<TextTemplate, String>()
    private val plurals = mutableMapOf<PluralTemplate, Map<PluralCategory, String>>()
    private val fallbackText = mutableSetOf<TextTemplate>()
    private val fallbackPlurals = mutableSetOf<PluralTemplate>()

    operator fun TextTemplate.invoke(translation: String) {
        registerText(this)
        text[this] = translation
    }

    operator fun PluralTemplate.invoke(block: PluralFormsBuilder.() -> Unit) {
        registerPlural(this)
        plurals[this] = PluralFormsBuilder().apply(block).build(this)
    }

    fun TextTemplate.useFallback() {
        registerText(this)
        fallbackText += this
    }

    fun PluralTemplate.useFallback() {
        registerPlural(this)
        fallbackPlurals += this
    }

    private fun registerText(key: TextTemplate) {
        require(key in templates) { "${language.code}: undeclared text entry: $key" }
        require(key !in text && key !in fallbackText) { "${language.code}: duplicate text entry or translation/fallback conflict: $key" }
    }

    private fun registerPlural(key: PluralTemplate) {
        require(key in pluralTemplates) { "${language.code}: undeclared plural entry: $key" }
        require(key !in plurals && key !in fallbackPlurals) { "${language.code}: duplicate plural entry or translation/fallback conflict: $key" }
    }

    internal fun build(): LanguageCatalog = LanguageCatalog(
        language = language,
        templates = templates,
        pluralTemplates = pluralTemplates,
        pluralRule = pluralRule,
        text = text,
        plurals = plurals,
        fallbackText = fallbackText,
        fallbackPlurals = fallbackPlurals,
    )
}

@CatalogDsl
class PluralFormsBuilder internal constructor() {
    private val forms = mutableMapOf<PluralCategory, String>()

    fun zero(template: String) = add(PluralCategory.Zero, template)
    fun one(template: String) = add(PluralCategory.One, template)
    fun two(template: String) = add(PluralCategory.Two, template)
    fun few(template: String) = add(PluralCategory.Few, template)
    fun many(template: String) = add(PluralCategory.Many, template)
    fun other(template: String) = add(PluralCategory.Other, template)

    private fun add(category: PluralCategory, template: String) {
        require(category !in forms) { "Duplicate plural category: $category" }
        forms[category] = template
    }

    internal fun build(key: PluralTemplate): Map<PluralCategory, String> {
        require(PluralCategory.Other in forms) { "Plural translation $key requires an Other form" }
        return forms.toMap()
    }
}
