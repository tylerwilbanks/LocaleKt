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


    private data class InventorySlice(val ids: List<Int> = emptyList())
    private data class ScreenState(
        val count: Int = 0,
        val inventory: InventorySlice = InventorySlice(),
        val experience: Int = 0,
        val optional: String? = null,
    )

    @Test
    fun oneScreenStateRendersOnlyRegionsWhoseSelectedValuesChanged() = runTest {
        val fixture = Fixture(this)
        val state = MutableStateFlow(ScreenState())
        var countRenders = 0
        var inventoryRenders = 0
        var experienceRenders = 0
        fixture.bindings.start(fixture.ownerScope)
        fixture.bindings.bind(fixture.bindingScope, state, select = { it.count }) { countRenders++ }
        fixture.bindings.bind(fixture.bindingScope, state, select = { it.inventory }) { inventoryRenders++ }
        fixture.bindings.bind(fixture.bindingScope, state, select = { it.experience }) { experienceRenders++ }
        runCurrent()
        assertEquals(listOf(1, 1, 1), listOf(countRenders, inventoryRenders, experienceRenders))
        state.value = state.value.copy(count = 1)
        runCurrent()
        assertEquals(listOf(2, 1, 1), listOf(countRenders, inventoryRenders, experienceRenders))
        // A fresh but equal data class does not cause a render for this region.
        state.value = state.value.copy(count = 2, inventory = state.value.inventory.copy())
        runCurrent()
        assertEquals(listOf(3, 1, 1), listOf(countRenders, inventoryRenders, experienceRenders))
        state.value = state.value.copy(inventory = InventorySlice(listOf(1)))
        runCurrent()
        assertEquals(listOf(3, 2, 1), listOf(countRenders, inventoryRenders, experienceRenders))
        state.value = state.value.copy(experience = 10)
        runCurrent()
        assertEquals(listOf(3, 2, 2), listOf(countRenders, inventoryRenders, experienceRenders))
    }

    @Test
    fun languageRefreshForcesLatestSelectionAndUpdatesTheEqualityBaseline() = runTest {
        val fixture = Fixture(this)
        val state = MutableStateFlow(ScreenState())
        val counts = mutableListOf<String>()
        var unchangedInventoryRenders = 0
        fixture.bindings.start(fixture.ownerScope)
        fixture.bindings.bind(fixture.bindingScope, state, select = { it.count }) { counts += fixture.text(it) }
        fixture.bindings.bind(fixture.bindingScope, state, select = { it.inventory }) { unchangedInventoryRenders++ }
        runCurrent()
        // Queue the language observer first, then update state before either collector resumes.
        fixture.strings.setLanguage(Language.Spanish)
        state.value = state.value.copy(count = 9)
        runCurrent()
        assertEquals(listOf("Count 0", "Cantidad 9"), counts)
        assertEquals(2, unchangedInventoryRenders)
        state.value = state.value.copy(experience = 10)
        runCurrent()
        assertEquals(2, counts.size)
        assertEquals(2, unchangedInventoryRenders)
    }

    @Test
    fun optionalComparatorCanSuppressEquivalentValuesButLanguageRefreshStillRenders() = runTest {
        val fixture = Fixture(this)
        val state = MutableStateFlow(ScreenState())
        val rendered = mutableListOf<Int>()
        fixture.bindings.start(fixture.ownerScope)
        fixture.bindings.bind(fixture.bindingScope, state,
            select = { it.count }, areEquivalent = { old, new -> old / 10 == new / 10 },
        ) { rendered += it }
        runCurrent()
        state.value = state.value.copy(count = 5)
        runCurrent()
        state.value = state.value.copy(count = 10)
        runCurrent()
        state.value = state.value.copy(count = 11)
        runCurrent()
        assertEquals(listOf(0, 10), rendered)
        fixture.strings.setLanguage(Language.Spanish)
        runCurrent()
        assertEquals(listOf(0, 10, 11), rendered)
    }

    @Test
    fun nullableSelectionsAndDisposalRetainCorrectEqualitySemantics() = runTest {
        val fixture = Fixture(this)
        val state = MutableStateFlow(ScreenState())
        val rendered = mutableListOf<String?>()
        fixture.bindings.start(fixture.ownerScope)
        val binding = fixture.bindings.bind(fixture.bindingScope, state, select = { it.optional }) { rendered += it }
        runCurrent()
        state.value = state.value.copy(count = 1)
        runCurrent()
        assertEquals(listOf<String?>(null), rendered)
        state.value = state.value.copy(optional = "present")
        runCurrent()
        state.value = state.value.copy(optional = null)
        runCurrent()
        assertEquals(listOf(null, "present", null), rendered)
        binding.cancel()
        state.value = state.value.copy(optional = "disposed")
        fixture.strings.setLanguage(Language.Spanish)
        runCurrent()
        assertEquals(3, rendered.size)
    }

}
