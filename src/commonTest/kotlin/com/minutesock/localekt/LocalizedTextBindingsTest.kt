package com.minutesock.localekt

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

private enum class BindingText(override val template: String) : TextTemplate {
    Count("Count {count}"),
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class LocalizedTextBindingsTest {
    private class Fixture(test: TestScope, factory: (StringResources) -> LocalizedTextBindings = ::LocalizedTextBindings) {
        val strings = StringResources(Language.English, listOf(languageCatalog(Language.Spanish, templates = BindingText.entries) {
            BindingText.Count("Cantidad {count}")
        }))
        val bindings = factory(strings)
        val ownerScope = CoroutineScope(test.backgroundScope.coroutineContext + SupervisorJob(test.backgroundScope.coroutineContext[Job]))
        // Deliberately independent of ownerScope: service shutdown must also cancel these bindings.
        val bindingScope = CoroutineScope(test.backgroundScope.coroutineContext + SupervisorJob(test.backgroundScope.coroutineContext[Job]))
        fun text(count: Int) = strings.resolve(StringRes(BindingText.Count, mapOf("count" to StringArg.Number(count))))
    }

    @Test
    fun initialRenderStateUpdatesAndLanguageUpdatesUseLatestState() = runTest {
        val fixture = Fixture(this)
        val state = MutableStateFlow(5)
        val rendered = mutableListOf<String>()
        fixture.bindings.start(fixture.ownerScope)
        fixture.bindings.bind(fixture.bindingScope, state) { rendered += fixture.text(it) }
        runCurrent()
        assertEquals(listOf("Count 5"), rendered)
        state.value = 7
        runCurrent()
        assertEquals("Count 7", rendered.last())
        fixture.strings.setLanguage(Language.Spanish)
        runCurrent()
        assertEquals(listOf("Count 5", "Count 7", "Cantidad 7"), rendered)
        // A state value need not have reached its collector before the language change is requested.
        state.value = 9
        fixture.strings.setLanguage(Language.English)
        runCurrent()
        assertEquals("Count 9", rendered.last())
    }

    @Test
    fun oneLanguageObserverRefreshesAllActiveBindingsWithoutDuplicatingStartup() = runTest {
        val fixture = Fixture(this)
        val first = mutableListOf<String>()
        val second = mutableListOf<String>()
        fixture.bindings.start(fixture.ownerScope)
        fixture.bindings.bind(fixture.bindingScope, MutableStateFlow(1)) { first += fixture.text(it) }
        fixture.bindings.bind(fixture.bindingScope, MutableStateFlow(2)) { second += fixture.text(it) }
        runCurrent()
        fixture.strings.setLanguage(Language.Spanish)
        runCurrent()
        assertEquals(listOf("Count 1", "Cantidad 1"), first)
        assertEquals(listOf("Count 2", "Cantidad 2"), second)
        assertFailsWith<IllegalStateException> { fixture.bindings.start(fixture.ownerScope) }
    }

    @Test
    fun cancellingBindingScopeStopsStateAndLanguageRenders() = runTest {
        val fixture = Fixture(this)
        val state = MutableStateFlow(5)
        val rendered = mutableListOf<String>()
        fixture.bindings.start(fixture.ownerScope)
        val binding = fixture.bindings.bind(fixture.bindingScope, state) { rendered += fixture.text(it) }
        runCurrent()
        fixture.bindingScope.cancel()
        state.value = 8
        fixture.strings.setLanguage(Language.Spanish)
        runCurrent()
        assertTrue(binding.isCancelled)
        assertEquals(listOf("Count 5"), rendered)
        val next = mutableListOf<String>()
        fixture.bindings.bind(backgroundScope, state) { next += fixture.text(it) }
        runCurrent()
        assertEquals(listOf("Cantidad 8"), next)
    }

    @Test
    fun cancellingIndividualBindingKeepsOtherBindingsActive() = runTest {
        val fixture = Fixture(this)
        var disposedRenders = 0
        var activeRenders = 0
        fixture.bindings.start(fixture.ownerScope)
        val disposed = fixture.bindings.bind(fixture.bindingScope, MutableStateFlow(0)) { disposedRenders++ }
        fixture.bindings.bind(fixture.bindingScope, MutableStateFlow(0)) { activeRenders++ }
        runCurrent()
        disposed.cancel()
        fixture.strings.setLanguage(Language.Spanish)
        runCurrent()
        assertEquals(1, disposedRenders)
        assertEquals(2, activeRenders)
    }

    @Test
    fun ownerCancellationDisposesBindingsAndRejectsFurtherRegistration() = runTest {
        val fixture = Fixture(this)
        var renders = 0
        val state = MutableStateFlow(0)
        fixture.bindings.start(fixture.ownerScope)
        val binding = fixture.bindings.bind(fixture.bindingScope, state) { renders++ }
        runCurrent()
        fixture.ownerScope.cancel()
        assertFailsWith<IllegalStateException> { fixture.bindings.bind(fixture.bindingScope, state) {} }
        state.value = 1
        fixture.strings.setLanguage(Language.Spanish)
        runCurrent()
        assertFalse(binding.isActive)
        assertEquals(1, renders)
        assertFailsWith<IllegalStateException> { fixture.bindings.start(backgroundScope) }
    }

    @Test
    fun cancellationBeforeCollectorsStartNeverRendersOrRetainsPendingBindings() = runTest {
        val fixture = Fixture(this)
        var renders = 0
        fixture.bindings.start(fixture.ownerScope)
        val binding = fixture.bindings.bind(fixture.bindingScope, MutableStateFlow(0)) { renders++ }
        fixture.ownerScope.cancel()
        runCurrent()
        assertEquals(0, renders)
        assertFalse(binding.isActive)
        fixture.strings.setLanguage(Language.Spanish)
        runCurrent()
        assertEquals(0, renders)
    }

    @Test
    fun bindingCancelledScopeAndDisposingOtherBindingDuringRefreshAreSafe() = runTest {
        val fixture = Fixture(this)
        var staleRenders = 0
        fixture.bindings.start(fixture.ownerScope)
        fixture.bindingScope.cancel()
        fixture.bindings.bind(fixture.bindingScope, MutableStateFlow(0)) { staleRenders++ }
        val firstState = MutableStateFlow(false)
        var second: Job? = null
        fixture.bindings.bind(backgroundScope, firstState) {
            if (fixture.strings.language.value == Language.Spanish) second?.cancel()
        }
        second = fixture.bindings.bind(backgroundScope, MutableStateFlow(0)) { staleRenders++ }
        runCurrent()
        assertEquals(1, staleRenders)
        fixture.strings.setLanguage(Language.Spanish)
        runCurrent()
        assertEquals(1, staleRenders)
    }

    @Test
    fun bindingBeforeStartAndStartingWithCancelledScopeFailFast() = runTest {
        val fixture = Fixture(this)
        assertFailsWith<IllegalStateException> { fixture.bindings.bind(fixture.bindingScope, MutableStateFlow(0)) {} }
        fixture.ownerScope.cancel()
        assertFailsWith<IllegalArgumentException> { fixture.bindings.start(fixture.ownerScope) }
    }

    @Test
    fun subclassesCanObserveLanguagesAndCustomizeBothRenderPathsWithoutReplacingLifecycle() = runTest {
        val seenStates = mutableListOf<Any?>()
        val seenLanguages = mutableListOf<LocaleLanguage>()
        val fixture = Fixture(this) { resources ->
            object : LocalizedTextBindings(resources) {
                override fun onLanguageChanged(language: LocaleLanguage) {
                    seenLanguages += language
                    assertSame(resources, strings)
                }

                override fun <S> renderState(state: S, render: (S) -> Unit) {
                    seenStates += state
                    super.renderState(state, render)
                }
            }
        }
        val state = MutableStateFlow(5)
        val output = mutableListOf<String>()
        fixture.bindings.start(fixture.ownerScope)
        fixture.bindings.bind(fixture.bindingScope, state) { output += fixture.text(it) }
        runCurrent()
        state.value = 7
        runCurrent()
        fixture.strings.setLanguage(Language.Spanish)
        runCurrent()
        assertEquals(listOf<Any?>(5, 7, 7), seenStates)
        assertEquals(listOf<LocaleLanguage>(Language.English, Language.Spanish), seenLanguages)
        assertEquals(listOf("Count 5", "Count 7", "Cantidad 7"), output)
        fixture.ownerScope.cancel()
        runCurrent()
        fixture.strings.setLanguage(Language.English)
        state.value = 9
        runCurrent()
        assertEquals(3, output.size)
        assertEquals(3, seenStates.size)
        assertEquals(2, seenLanguages.size)
        assertFailsWith<IllegalStateException> { fixture.bindings.bind(fixture.bindingScope, state) {} }
    }

}
