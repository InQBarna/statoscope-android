//
// ThrowingUpdateTest.kt
//
// PARITY_AUDIT.md Issue 20: an update() that throws commits nothing — not the state, not the children it
// assigned, not the effects it enqueued or cancelled. What it injected stays. Mirrors Swift's ThrowingUpdateTests.
//
package statoscope.core

import kotlinx.coroutines.delay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val tuStampKey = InjectionKey("missing", "tuStamp")

private class TuNeverEndingEffect : Effect<TuParentWhen> {
    override suspend fun run(): TuParentWhen {
        delay(10_000)
        return TuParentWhen.Bump
    }
}

private data class TuChildState(val triggered: Int = 0)
private sealed interface TuChildWhen { data object Started : TuChildWhen }
private val tuChildConfig = ScopeConfig<TuChildState, TuChildWhen>(
    initial = TuChildState(),
    update = { state, _, _, _ -> state.copy(triggered = state.triggered + 1) },
    defaultTrigger = TuChildWhen.Started
)

private data class TuParentState(val value: Int = 0, val readStamp: String = "", val child: TuChildState? = null)
private sealed interface TuParentWhen {
    data object MutateThenThrow : TuParentWhen
    data object EnqueueThenThrow : TuParentWhen
    data object StartEffect : TuParentWhen
    data object CancelThenThrow : TuParentWhen
    data object InjectThenThrow : TuParentWhen
    data object Read : TuParentWhen
    data object Bump : TuParentWhen
}
private val tuChildSubScope = SubScope<TuParentState, TuParentWhen, TuChildState, TuChildWhen>(
    config = tuChildConfig,
    get = { it.child },
    set = { state, child -> state.copy(child = child) }
)
private val tuParentConfig = ScopeConfig<TuParentState, TuParentWhen>(
    initial = TuParentState(),
    update = { state, action, effects, dependencies ->
        when (action) {
            TuParentWhen.MutateThenThrow -> {
                state.copy(value = 42, child = TuChildState())
                throw IllegalStateException("mutate then throw")
            }
            TuParentWhen.EnqueueThenThrow -> {
                effects.enqueue(TuNeverEndingEffect())
                throw IllegalStateException("enqueue then throw")
            }
            TuParentWhen.StartEffect -> { effects.enqueue(TuNeverEndingEffect()); state }
            TuParentWhen.CancelThenThrow -> {
                effects.cancelAllEffects()
                throw IllegalStateException("cancel then throw")
            }
            TuParentWhen.InjectThenThrow -> {
                dependencies.inject(tuStampKey, "injected")
                throw IllegalStateException("inject then throw")
            }
            TuParentWhen.Read -> state.copy(readStamp = dependencies.resolve(tuStampKey))
            TuParentWhen.Bump -> state.copy(value = state.value + 1)
        }
    },
    subScopes = listOf(tuChildSubScope)
)

@OptIn(StatoscopeInternalApi::class)
class ThrowingUpdateTest {

    @Test
    fun testAThrowingUpdateCommitsNoStateNorChildren() {
        val store = createScope(tuParentConfig)

        store.send(TuParentWhen.MutateThenThrow)

        assertEquals(0, store.state.value, "the state it changed is discarded")
        assertNull(store.state.child)
        assertNull(store.childStore(tuChildSubScope), "the child it assigned is never created")
    }

    @Test
    fun testAThrowingUpdateLaunchesNoneOfTheEffectsItEnqueued() {
        val store = createScope(tuParentConfig)

        store.send(TuParentWhen.EnqueueThenThrow)
        assertTrue(store.pendingEffects().isEmpty(), "what it enqueued is discarded")

        store.send(TuParentWhen.Bump)
        assertEquals(1, store.state.value, "the next event is processed as usual")
        assertTrue(store.pendingEffects().isEmpty(), "and doesn't launch the discarded effect")
    }

    @Test
    fun testAThrowingUpdateDoesntCancelTheRunningEffects() {
        val store = createScope(tuParentConfig)
        store.send(TuParentWhen.StartEffect)
        assertEquals(1, store.pendingEffects().size)

        store.send(TuParentWhen.CancelThenThrow)

        assertEquals(1, store.pendingEffects().size, "the running effect is kept")
        store.send(TuParentWhen.Bump)
        assertEquals(1, store.pendingEffects().size)
        assertEquals(1, store.state.value)
    }

    @Test
    fun testWhatAThrowingUpdateInjectedStays() {
        val store = createScope(tuParentConfig)

        store.send(TuParentWhen.InjectThenThrow)
        store.send(TuParentWhen.Read)

        assertEquals("injected", store.state.readStamp, "an injection is not part of the state: it is not undone (same in Swift)")
    }
}
