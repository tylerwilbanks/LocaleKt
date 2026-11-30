# LocaleKt

Kotlin Multiplatform localization with consumer-owned enum templates, typed
languages, self-contained catalogs, generated named arguments, plurals, and an
observable selected language. JVM is the initial target; portable runtime code
and tests live in common source sets. No Godot dependencies.

## Publish and install

Build with JDK 17, Kotlin 2.4.21, and Gradle 9.1.0:

```sh
./gradlew check publishToMavenLocal
```

The root checks the runtime and Gradle plugin before publishing these artifacts,
including sources, to Maven Local:

- `com.minutesock:localekt:4` — KMP metadata; Gradle selects the JVM variant.
- `com.minutesock:localekt-jvm:4` — explicit JVM artifact for Maven-only consumers.
- `com.minutesock:localekt-gradle-plugin:4` and its plugin marker.

In the consumer's **settings.gradle.kts**, put plugin resolution before any
`plugins` block:

```kotlin
pluginManagement {
    repositories {
        mavenLocal {
            content {
                includeModule("com.minutesock", "localekt-gradle-plugin")
                includeModule("com.minutesock.localekt", "com.minutesock.localekt.gradle.plugin")
            }
        }
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenLocal {
            content {
                includeModule("com.minutesock", "localekt")
                includeModule("com.minutesock", "localekt-jvm")
            }
        }
        mavenCentral()
    }
}
```

Apply the plugin to the module declaring your templates and catalogs:

```kotlin
plugins {
    kotlin("jvm") version "2.4.21"
    id("com.minutesock.localekt") version "4"
}

dependencies { implementation("com.minutesock:localekt:4") }
```

For a KMP consumer, use `kotlin("multiplatform")`, configure `jvm()`, and put the
runtime dependency in `commonMain.dependencies`. Place templates and catalogs in
`src/commonMain/kotlin`. Only JVM consumers are supported until more targets are
configured. Use `api` instead of `implementation` when exporting runtime types
from your own library. Publish locally on each development machine; a consumer
build does not publish or substitute library sources.

## Versioning and migration

Releases use consecutive positive integers: `1`, `2`, `3`, etc. Increment this
library's version by exactly one for its next published release, regardless of
change size. No major/minor/patch components or suffixes. LocaleKt and NavKt advance
independently. The runtime, JVM artifact, Gradle plugin, and marker share the root
version. Update the consumer's version catalog and CI source ref after publication.

Version **4** adds typed selector bindings. Pass `select = { ... }` and optionally
`areEquivalent` to render only when a selected value changes. Language changes
still force the latest selection to render. Whole-state bindings remain supported.

Version **3** adds `com.minutesock.localekt.LocalizedTextBindings` to the portable
runtime. Consumers migrating from GodotJvmTemplate's local helper should switch to
this import. Its scope names are now `ownerScope` for `start` and `bindingScope`
for `bind`. The class is open, with protected rendering/language hooks for extension;
the default lifecycle behavior is preserved. Keep runtime and plugin versions aligned.

Version **2** makes catalogs self-contained and requires complete accounting:

- Pass a `LocaleLanguage`, template entries, and optionally a plural rule to
  `languageCatalog`. The returned catalog carries this information.
- Replace `object SpanishCatalog { val value = ... }` with a top-level
  `val spanishCatalog = languageCatalog(...) { ... }`.
- Translate every declared key or explicitly call `Key.useFallback()`.
- Pass `catalogs = listOf(spanishCatalog)` to `StringResources`. Remove the old
  `supportedLanguages`, `templates`, `pluralTemplates`, and `pluralRules` resolver
  arguments; these are inferred from catalogs.
- Keep `fallbackLanguage` explicit. At least one catalog is required, and all
  catalogs in one resolver must declare matching text/plural template sets.

## Generated named arguments (optional)

Declare a public top-level enum. Its default strings belong to the fallback
language you will configure:

```kotlin
package example

import com.minutesock.localekt.*

@TextRes
enum class AppText(override val template: String) : TextTemplate {
    Back("Back"),
    Greeting("Hello, {name}"),
}

val spanishCatalog = languageCatalog(
    Language.Spanish,
    templates = AppText.entries,
) {
    AppText.Back("Volver")
    AppText.Greeting("Hola, {name}")
}

val strings = StringResources(
    fallbackLanguage = Language.English,
    catalogs = listOf(spanishCatalog),
)
```

`AppTextRes` is generated in the enum's package. Factories return unresolved
`StringRes` values, so the same resource follows subsequent language changes:

```kotlin
val greeting = AppTextRes.greeting(name = "Tyler")
strings.resolve(greeting) // Hello, Tyler
strings.resolve(AppTextRes.back()) // Back

strings.setLanguage(Language.Spanish)
strings.resolve(greeting) // Hola, Tyler
strings.resolve(AppTextRes.back()) // Volver
strings.resolve(greeting, language = Language.English) // Hello, Tyler

// These calls fail compilation:
// AppTextRes.greeting(nmae = "Tyler")
// AppTextRes.greeting()
```

Generated factories apply only to entries in the enum annotated with `@TextRes`.
Their parameter names come from that entry's default `template`; catalog strings
do not generate additional methods or arguments. Keep placeholder names identical
between defaults and translations (order can differ). For example:

```kotlin
// Default entry in an @TextRes enum:
Greeting("Hello, {name}"),
// Catalog entry:
AppText.Greeting("Hola, {name}")
```

If only the catalog contains `{name}`, the generated factory still has no `name`
parameter, and resolving that translation without an argument throws
`IllegalStateException: Missing string argument: name`. Build-time catalog coverage
checks do not currently check placeholder-name parity. Change the default enum
entry and rebuild to update the generated method signature.

Each unique placeholder becomes a required `String` parameter in first-appearance
order. A repeated `{name}` needs one argument. The factory name lowercases the
entry's first character. Kotlin keywords are escaped; for example, pass a
placeholder named `when` using `` `when` = "today" ``.

A second overload takes `StringArg` for every parameter. Wrap every argument when
mixing literal text, plain integers, and nested resources:

```kotlin
strings.resolve(AppTextRes.greeting(name = StringArg.Number(3))) // Hola, 3
val nested = AppTextRes.greeting(name = StringArg.Resource(AppTextRes.back()))
strings.resolve(nested) // Hola, Volver
```

Nested resources use the same effective language, including when the outer
translation uses fallback. This is plain integer formatting, not locale-sensitive
number formatting. Keep placeholder names identical across translated templates;
translation placeholder errors retain runtime validation.

Run `./gradlew generateLocaleKtResources` or build once before expecting IDE
completion for new factories. Generated code lives in `build/generated/localekt/kotlin`
and is automatically included in JVM `main` or KMP `commonMain`. Do not edit or commit
it. Generation supports up-to-date, build-cache, and configuration-cache reuse and
removes stale factories.

Annotated enums must directly implement `TextTemplate` with `override val template`
in the primary constructor. Explicit escaped and raw multiline literals are
supported; computed/default expressions, constant references, interpolation, and
entry bodies are rejected. Unannotated enums can still use the manual resource API.
Generation uses a pinned Kotlin 2.4.21 PSI parser in an isolated Gradle worker;
parser dependencies stay out of the runtime library.

## Catalog DSL and complete coverage

Every declared text or plural entry must be translated or explicitly use fallback:

```kotlin
val frenchCatalog = languageCatalog(Language.French, templates = AppText.entries) {
    AppText.Back("Retour")
    AppText.Greeting.useFallback()
}
```

Supported languages come from the catalogs plus the fallback language. No
fallback-language catalog is required: enum defaults supply its copy and the default
plural rule. To override fallback copy or rules, provide a catalog for that language:

```kotlin
val englishCatalog = languageCatalog(Language.English, templates = AppText.entries) {
    AppText.Back("Go back")
    AppText.Greeting.useFallback() // Uses the enum's "Hello, {name}" default.
}

val multilingual = StringResources(
    fallbackLanguage = Language.English,
    catalogs = listOf(englishCatalog, spanishCatalog, frenchCatalog),
)
multilingual.setLanguage(Language.French)
multilingual.resolve(AppTextRes.greeting(name = "Tyler")) // Hello, Tyler
```

Explicit fallback first uses fallback-language overrides, then enum defaults.
Calling `useFallback()` inside the fallback-language catalog uses enum defaults
directly. There is no implicit English language. An unsupported initial or selected
language becomes the configured fallback; per-call language overrides do not change
selection. Codes are matched case-insensitively, and duplicate catalog codes fail.

The Gradle plugin checks direct `languageCatalog` declarations **during the build**.
Omitting a key or adding a new enum entry fails the next build until every affected
catalog translates it or adds `useFallback()`. Diagnostics identify the catalog,
file/line, and missing entry. Text and plural coverage are checked separately.

Statically checked catalogs must be top-level properties initialized directly by
`languageCatalog`. Declare groups using `templates = AppText.entries` and
`pluralTemplates = AppPlural.entries`; concatenate `.entries` collections with `+`
for multiple groups. The referenced enums must be declared in the scanned source
set and directly implement `TextTemplate` or `PluralTemplate`. Empty groups may be
omitted. Only direct key translations, plural blocks, and per-key fallback calls
are accepted inside checked catalog blocks. Translation values and plural-rule
expressions may be computed normally. Loops, conditionals, helper-driven entry
registration, and dynamically supplied template lists fail with an actionable
message rather than silently skipping validation.

Without the plugin, the runtime DSL can accept dynamically assembled declarations,
but still rejects missing coverage when the catalog is built. Cross-catalog schema
matching is checked at resolver construction. Duplicate entries, translation/fallback
conflicts, undeclared entries, and missing `other` plural forms also fail. Blank
translations are allowed. Catalogs snapshot input collections. The direct
`LanguageCatalog` constructor remains available with language, declared templates,
translation maps, and `fallbackText` / `fallbackPlurals` sets; it validates the same
coverage rules. No blanket fallback operation automatically accepts future keys.

## Plurals and catalog-owned rules

Define default forms using a consumer-owned enum:

```kotlin
enum class AppPlural(override val forms: Map<PluralCategory, String>) : PluralTemplate {
    Items(mapOf(PluralCategory.One to "{count} item", PluralCategory.Other to "{count} items")),
}

val spanishWithPlurals = languageCatalog(
    Language.Spanish,
    templates = AppText.entries,
    pluralTemplates = AppPlural.entries,
) {
    AppText.Back("Volver")
    AppText.Greeting("Hola, {name}")
    AppPlural.Items {
        one("{count} elemento")
        other("{count} elementos")
    }
}

val counts = StringResources(Language.English, listOf(spanishWithPlurals))
counts.plural(AppPlural.Items, 1, language = Language.Spanish) // 1 elemento
counts.plural(AppPlural.Items, 2, language = Language.Spanish) // 2 elementos
```

Every catalog defaults to `{ count -> if (count == 1) PluralCategory.One else
PluralCategory.Other }`, also available as `defaultPluralRule(count)`. It is a
convenience rule, not a complete language-data engine. Supply `pluralRule` on the
catalog when your language needs different behavior. Custom rules can select any
of `Zero`, `One`, `Two`, `Few`, `Many`, and `Other`; matching DSL functions are
`zero`, `one`, `two`, `few`, `many`, and `other`.

For example, using a custom language enum:

```kotlin
enum class ExtraLanguage(override val code: String) : LocaleLanguage { Pirate("pirate") }

val pirateCatalog = languageCatalog(
    ExtraLanguage.Pirate,
    templates = AppText.entries,
    pluralTemplates = AppPlural.entries,
    pluralRule = { count ->
        if (count == 0) PluralCategory.Zero else defaultPluralRule(count)
    },
) {
    AppText.Back.useFallback()
    AppText.Greeting.useFallback()
    AppPlural.Items {
        zero("No loot")
        one("{count} treasure")
        other("{count} treasures")
    }
}
```

Use `AppPlural.Items.useFallback()` to fall back the entire plural resource.
Translated plural resources require `other`; absent categories within that resource
use its `other`. A fallback resource uses the fallback-language catalog's forms and
rule, or enum forms and the default rule when that catalog is absent. Even enum
forms use a fallback catalog's custom rule when present. `{count}` is supplied by
the resolver and overrides a user argument with that name. Plural factories are
not generated; keep using `strings.plural(...)`.

## Presentation state and language changes

Store unresolved resources and resolve them at the UI boundary:

```kotlin
data class GreetingState(val title: StringRes)
val state = GreetingState(AppTextRes.greeting(name = "Tyler"))
```

Collect `strings.language`, a read-only `StateFlow<LocaleLanguage>`, in a scope
owned by the UI lifecycle, alongside changing presentation state. For example:

```kotlin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

fun observeGreeting(scope: CoroutineScope, strings: StringResources, state: GreetingState,
    render: (String) -> Unit,
) = scope.launch {
    strings.language.collect { render(strings.resolve(state.title)) }
}
```

The caller cancels the scope when the UI is disposed. Resource argument maps are
read-only; do not pass mutable backing maps or mutable template/language objects.
Manual construction remains supported:
`StringRes(AppText.Greeting, mapOf("name" to StringArg.Literal("Tyler")))`.

## Reactive render bindings

`LocalizedTextBindings` shares one language subscription across any number of
state-driven render callbacks. The consumer provides scopes, the dispatcher, and
the actual rendering operation; this API has no platform, UI, or engine dependency.
For example, using the `GreetingState` and `strings` defined above:

```kotlin
import kotlinx.coroutines.flow.MutableStateFlow

val bindings = LocalizedTextBindings(strings)
val observer = bindings.start(ownerScope)
val state = MutableStateFlow(GreetingState(AppTextRes.greeting(name = "Tyler")))
val subscription = bindings.bind(bindingScope = componentScope, state = state) { current ->
    renderText(strings.resolve(current.title)) // renderText belongs to the consumer.
}

state.value = GreetingState(AppTextRes.greeting(name = "Ada")) // Renders the new state.
strings.setLanguage(Language.Spanish) // Renders the latest state in the new language.
subscription.cancel() // Stops this binding; other bindings remain active.
```

`ownerScope`, `componentScope`, and `renderText` in the example are supplied by
your application. Use the same serialized execution context for lifecycle calls,
rendering, cancellation, and both scopes. UI clients use their UI dispatcher;
other clients can supply their own serialized context. LocaleKt does not install
or choose a dispatcher. Initialize render dependencies before binding because the
initial render may happen inside `bind` with an immediate dispatcher.

A binding renders initially and on state changes. The shared language observer
refreshes every active binding using its current `StateFlow.value`. Cancelling a
binding scope or its returned Job unregisters it and releases its callback.
Cancelling the owner scope or the observer Job disposes the coordinator and
cancels all remaining bindings, including ones that have not rendered yet. Start
once before binding; construct a new coordinator for a new owner lifetime.

### One state, multiple selected regions

Bind several regions to one immutable state without creating additional state flows:

```kotlin
bindings.bind(componentScope, controller.state, select = { it.inventory }) { inventory ->
    renderInventoryText(inventory)
}
bindings.bind(componentScope, controller.state, select = { it.experience }) { experience ->
    renderExperienceText(experience)
}
```

`controller`, scopes, and rendering functions belong to the consumer. Each selector
is evaluated on root-state changes. Its callback runs only initially or when the
selected value differs using Kotlin value equality (`==`). This gives the state
path the filtering semantics of `state.map(select).distinctUntilChanged()`.
Fresh equal data classes are suppressed too; nullable selections are supported.
No derived `StateFlow` or `stateIn` is required per region.

Language changes always refresh the latest selected value, even when equal. The
coordinator updates its comparison baseline after a forced refresh so a pending
matching state emission need not rerender it again. `renderState` receives the
selected value for selector bindings. Existing whole-state calls select the whole
state and retain their lifecycle behavior.

Use immutable state and pure, cheap selectors. Replace lists/nested data-class
branches rather than mutating prior snapshots. Select smaller values for finer
render granularity. `select = { Unit }` is useful for captions that depend only on
language. The optional `areEquivalent = { old, new -> ... }` comparator customizes
value equivalence; a language refresh still bypasses it. Bind cancellation removes
the selected-value cache along with the render callback.

### Consumer extension

Subclass the coordinator to add application-specific behavior:

```kotlin
class CountingTextBindings(strings: StringResources) : LocalizedTextBindings(strings) {
    var renderCount = 0
        private set

    override fun <S> renderState(state: S, render: (S) -> Unit) {
        renderCount++
        super.renderState(state, render)
    }

    override fun onLanguageChanged(language: LocaleLanguage) {
        println("Observed language: ${language.code}")
    }
}

val customBindings = CountingTextBindings(strings)
```

`renderState` runs for both state-driven and language-driven renders. Invoke its
base implementation to execute the supplied callback, and keep rendering
synchronous on the supplied context so cancellation still protects its lifetime.
`onLanguageChanged` runs for the initial observed language and subsequent observed
changes, before refreshing active bindings. Both hooks have access to the protected
`strings` property. Public `start` and `bind` keep their lifecycle implementation;
extension hooks customize behavior without replacing registration or disposal.
Hook exceptions propagate through the owning coroutine, whose normal cleanup
still runs.

## Built-in languages

`Language` includes the 183 two-letter codes in the
[Library of Congress inventory](https://www.loc.gov/standards/iso639-2/php/code_list.php)
retrieved 2026-11-28. The normalized inventory lives in `language-codes.tsv` and is
checked against the enum by tests. These identifiers do not provide translations
or automatically select language-specific plural rules. No runtime download occurs.
Custom enums implementing `LocaleLanguage` can add regional variants or invented
languages; use stable, nonblank, unique codes such as `pt-BR` or `pirate`.

Dates, currencies, platform-language detection, persistence, and locale-sensitive
number formatting are outside this version.

## Validation and hosting

`./gradlew check` runs runtime, inventory, parser/coverage, and Gradle TestKit JVM/KMP
consumer tests. Publication depends on checks. The consumer template separately
checks its catalogs, architecture, navigation, and app build. Hosted repositories
and source refs must be configured separately for cross-repository CI.
