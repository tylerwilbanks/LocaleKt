package com.minutesock.localekt

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/**
 * One language observer refreshes binding-owned render blocks using their latest state.
 * Call start/bind/cancel on one serialized execution context, using scopes dispatched to that
 * same context. The caller chooses its dispatcher and lifetimes; no platform context is assumed.
 * Subclasses can customize synchronous rendering and observe language changes through protected
 * hooks. Lifecycle operations remain final so ownership and cleanup cannot be bypassed.
 */
open class LocalizedTextBindings(protected val strings: StringResources) {
    private enum class Lifecycle { New, Running, Closed }

    private var lifecycle = Lifecycle.New
    private var observerJob: Job? = null
    private val jobs = mutableSetOf<Job>()
    private val renderers = linkedMapOf<Job, () -> Unit>()

    fun start(ownerScope: CoroutineScope): Job {
        check(lifecycle == Lifecycle.New) { "Localized text bindings can only be started once" }
        require(ownerScope.isActive) { "Owner scope must be active" }
        lifecycle = Lifecycle.Running
        val job = ownerScope.launch(start = CoroutineStart.LAZY) {
            try {
                strings.language.collect { language ->
                    onLanguageChanged(language)
                    // A render callback may dispose a binding; never invoke a removed or cancelled one.
                    renderers.toList().forEach { (owner, render) ->
                        if (isRunning() && owner.isActive && owner in renderers) render()
                    }
                }
            } finally {
                close()
            }
        }
        observerJob = job
        // Also handles cancellation before the coroutine body ever starts.
        job.invokeOnCompletion { close() }
        job.start()
        return job
    }

    /** Render the entire state on changes, and refresh it when the language changes. */
    fun <S> bind(bindingScope: CoroutineScope, state: StateFlow<S>, render: (S) -> Unit): Job =
        bind(bindingScope, state, select = { it }, render = render)

    /**
     * Render only when the selected value changes according to [areEquivalent] (value equality by
     * default). Language changes always refresh the latest selection. Selectors must be pure and
     * return immutable values. Use a smaller selection to narrow the affected render region.
     */
    fun <S, T> bind(
        bindingScope: CoroutineScope,
        state: StateFlow<S>,
        select: (S) -> T,
        areEquivalent: (T, T) -> Boolean = { old, new -> old == new },
        render: (T) -> Unit,
    ): Job {
        check(isRunning()) { "Start localized text bindings before binding; disposed bindings cannot be reused" }
        val job = bindingScope.launch(start = CoroutineStart.LAZY) {
            if (!isRunning()) return@launch
            val owner = currentCoroutineContext().job
            // A wrapper distinguishes an initial selection from a legitimately selected null.
            var previous: Selection<T>? = null
            fun renderSelection(value: T, force: Boolean) {
                val last = previous
                if (force || last == null || !areEquivalent(last.value, value)) {
                    previous = Selection(value)
                    renderState(value, render)
                }
            }
            renderers[owner] = { renderSelection(select(state.value), force = true) }
            try {
                state.collect { value ->
                    if (isRunning()) renderSelection(select(value), force = false)
                }
            } finally {
                renderers.remove(owner)
            }
        }
        // Register ownership before the first render, including with an immediate dispatcher.
        jobs += job
        job.invokeOnCompletion {
            jobs.remove(job)
            renderers.remove(job)
        }
        job.start()
        return job
    }

    private class Selection<T>(val value: T)

    /** Called for the initial observed language and each subsequent observed change, before refresh. */
    protected open fun onLanguageChanged(language: LocaleLanguage) = Unit

    /**
     * Called for both state-driven and language-driven renders. Invoke super to run the callback.
     * Keep rendering synchronous on the supplied context; scheduling it elsewhere bypasses disposal.
     */
    protected open fun <S> renderState(state: S, render: (S) -> Unit) {
        render(state)
    }

    private fun isRunning(): Boolean = lifecycle == Lifecycle.Running && observerJob?.isActive == true

    private fun close() {
        lifecycle = Lifecycle.Closed
        renderers.clear()
        val remaining = jobs.toList()
        jobs.clear()
        remaining.forEach { it.cancel() }
    }
}
