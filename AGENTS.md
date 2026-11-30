# LocaleKt project rules

- LocaleKt is an engine-independent KMP library, initially targeting JVM only.
- Keep reusable implementation in `commonMain`, behavioral tests in `commonTest`,
  and filesystem/platform-specific checks in `jvmTest`. No JVM APIs in common code.
- Publish `com.minutesock:localekt` and platform variants with Maven Publish.
  Publication must depend on successful checks. Export public API dependencies.
- Consumer templates, translations, fallback language, and custom plural rules
  belong to consumers. Catalogs own their language and template sets. Infer the
  resolver registry and supported languages from catalogs plus the fallback language.
  The default rule is One for 1, Other otherwise; never assume English or a platform locale.
- Preserve custom language support through `LocaleLanguage`; no raw language strings
  in the selection or catalog API. Codes are metadata for language identity.
- Update `language-codes.tsv`, `Language`, and coverage tests together when refreshing
  the built-in inventory. Record the source and date in README.
- Keep resource arguments immutable and companion objects at the bottom of classes.
- Release versions are positive integer strings: `1`, `2`, `3`, etc. Increment this
  library's version by exactly one for the next published release, regardless of
  change size. Do not use semantic versions or suffixes. LocaleKt and NavKt release
  independently. Update consumer versions and document API migrations.

- The optional `gradle-plugin` subproject is JVM build tooling; keep Kotlin PSI and
  Gradle APIs out of the runtime. Run the parser in an isolated worker classloader.
- Generate only from opted-in source enums and literal templates. Preserve manual
  runtime APIs and test generation using both JVM and KMP consumer builds.
- Root checks/publication must include the plugin and its Maven plugin marker.

- Keep the runtime, JVM artifact, Gradle plugin, and plugin marker on the same
  integer version; the plugin inherits the root version.

- Catalogs must account for every declared key using a translation or per-key
  `useFallback()`. Validate at construction and during generation for direct
  top-level catalog DSL declarations. Never silently accept uncheckable coverage.
- Catalog DSL schemas use enum `.entries` from the scanned source set (or their
  concatenation). Keep source-parser restrictions explicit in diagnostics and docs.

- LocalizedTextBindings belongs in commonMain and remains platform independent.
  Use generic ownerScope/bindingScope terminology. Consumers supply one serialized
  execution context and own rendering and scope lifetimes. Keep start/bind lifecycle
  management final and expose customization via protected hooks on the open class.

- Selector bindings compare immutable selected values with == by default, support
  null and custom equivalence, and skip unchanged state-driven renders. Language
  refreshes always select the latest state and force rendering. Keep selector and
  whole-state overloads on the same lifecycle implementation.
