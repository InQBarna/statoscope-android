//
// ReplaceDescendantInjectionTest.kt
//
// PARITY_AUDIT.md Issue 21: a root that replaces a grandchild by writing through the middle level
// (`state.copy(mid = mid.copy(leaf = ...))`) keeps the middle store: its injections, running effects and
// state stay, its defaultTrigger doesn't fire again, and only the grandchild is replaced. Mirrors Swift's
// ReplaceDescendantInjectionTests (`state.mid?.leaf = ...`).
//
package statoscope.core

import kotlinx.coroutines.delay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame

private val stampKey = InjectionKey("missing", "stamp")

private data class RdiLeafState(val label: String = "", val triggered: Int = 0)
private sealed interface RdiLeafWhen { data object Started : RdiLeafWhen }
private val rdiLeafConfig = ScopeConfig<RdiLeafState, RdiLeafWhen>(
    initial = RdiLeafState(),
    update = { state, _, _, _ -> state.copy(triggered = state.triggered + 1) },
    defaultTrigger = RdiLeafWhen.Started
)

private class RdiNeverEndingEffect : Effect<RdiMidWhen> {
    override suspend fun run(): RdiMidWhen {
        delay(10_000)
        return RdiMidWhen.Bump
    }
}

private data class RdiMidState(val value: Int = 0, val triggered: Int = 0, val readStamp: String = "", val leaf: RdiLeafState? = null)
private sealed interface RdiMidWhen {
    data object Started : RdiMidWhen
    data class Inject(val stamp: String) : RdiMidWhen
    data object Read : RdiMidWhen
    data object Bump : RdiMidWhen
    data object StartEffect : RdiMidWhen
}
private val rdiMidLeafSubScope = SubScope<RdiMidState, RdiMidWhen, RdiLeafState, RdiLeafWhen>(
    config = rdiLeafConfig,
    get = { it.leaf },
    set = { state, leaf -> state.copy(leaf = leaf) }
)
private val rdiMidConfig = ScopeConfig<RdiMidState, RdiMidWhen>(
    initial = RdiMidState(),
    update = { state, action, effects, dependencies ->
        when (action) {
            RdiMidWhen.Started -> state.copy(triggered = state.triggered + 1)
            is RdiMidWhen.Inject -> { dependencies.inject(stampKey, action.stamp); state }
            RdiMidWhen.Read -> state.copy(readStamp = dependencies.resolve(stampKey))
            RdiMidWhen.Bump -> state.copy(value = state.value + 1)
            RdiMidWhen.StartEffect -> { effects.enqueue(RdiNeverEndingEffect()); state }
        }
    },
    subScopes = listOf(rdiMidLeafSubScope),
    defaultTrigger = RdiMidWhen.Started
)

private data class RdiRootState(val mid: RdiMidState? = null)
private sealed interface RdiRootWhen {
    data object Create : RdiRootWhen
    data object ReplaceLeafThroughMid : RdiRootWhen
    data object RemoveLeafThroughMid : RdiRootWhen
    data object ReplaceLeafAndChangeMid : RdiRootWhen
}
private val rdiRootMidSubScope = SubScope<RdiRootState, RdiRootWhen, RdiMidState, RdiMidWhen>(
    config = rdiMidConfig,
    get = { it.mid },
    set = { state, mid -> state.copy(mid = mid) }
)
private val rdiRootConfig = ScopeConfig<RdiRootState, RdiRootWhen>(
    initial = RdiRootState(),
    update = { state, action, _, _ ->
        when (action) {
            RdiRootWhen.Create -> state.copy(mid = RdiMidState(leaf = RdiLeafState("a")))
            RdiRootWhen.ReplaceLeafThroughMid -> state.copy(mid = state.mid!!.copy(leaf = RdiLeafState("b")))
            RdiRootWhen.RemoveLeafThroughMid -> state.copy(mid = state.mid!!.copy(leaf = null))
            RdiRootWhen.ReplaceLeafAndChangeMid -> state.copy(mid = state.mid!!.copy(value = 99, leaf = RdiLeafState("b")))
        }
    },
    subScopes = listOf(rdiRootMidSubScope)
)

class ReplaceDescendantInjectionTest {

    private fun rootWithInjectedMiddle(): Pair<ScopeStore<RdiRootState, RdiRootWhen>, ScopeStore<RdiMidState, RdiMidWhen>> {
        val root = createScope(rdiRootConfig)
        root.send(RdiRootWhen.Create)
        val mid = root.childStore(rdiRootMidSubScope)!!
        mid.send(RdiMidWhen.Bump)
        mid.send(RdiMidWhen.Inject("injected"))
        mid.send(RdiMidWhen.Read)
        assertEquals("injected", mid.state.readStamp, "sanity: the injection resolves before the replacement")
        return root to mid
    }

    @Test
    fun testReplacingALeafThroughTheMiddleKeepsTheMiddleAndItsInjection() {
        val (root, mid1) = rootWithInjectedMiddle()
        val leaf1 = mid1.childStore(rdiMidLeafSubScope)!!

        root.send(RdiRootWhen.ReplaceLeafThroughMid)
        val mid2 = root.childStore(rdiRootMidSubScope)!!
        mid2.send(RdiMidWhen.Read)

        assertSame(mid1, mid2, "the middle store is kept")
        assertEquals(1, mid2.state.value, "its own state is untouched")
        assertEquals(1, mid2.state.triggered, "its defaultTrigger doesn't fire again")
        assertEquals("injected", mid2.state.readStamp, "what it injected survives")
        val leaf2 = mid2.childStore(rdiMidLeafSubScope)!!
        assertFalse(leaf1 === leaf2, "the leaf written to is a new store")
        assertEquals(RdiLeafState("b", triggered = 1), leaf2.state, "with the new value, and its defaultTrigger fired")
        assertEquals(leaf2.state, root.state.mid?.leaf, "and the root sees it")
    }

    @OptIn(StatoscopeInternalApi::class)
    @Test
    fun testReplacingALeafThroughTheMiddleKeepsTheMiddlesRunningEffects() {
        val (root, mid) = rootWithInjectedMiddle()
        mid.send(RdiMidWhen.StartEffect)

        root.send(RdiRootWhen.ReplaceLeafThroughMid)

        assertEquals(1, mid.pendingEffects().size, "the middle's effect is not cancelled")
    }

    @Test
    fun testRemovingALeafThroughTheMiddleRecreatesTheMiddle() {
        val (root, mid1) = rootWithInjectedMiddle()

        root.send(RdiRootWhen.RemoveLeafThroughMid)
        val mid2 = root.childStore(rdiRootMidSubScope)!!

        assertFalse(mid1 === mid2, "a child field going to null is indistinguishable from a fresh value: the middle is reset, as before")
        assertNull(mid2.childStore(rdiMidLeafSubScope))
    }

    @Test
    fun testChangingTheMiddlesOwnStateWhileReplacingItsLeafRecreatesTheMiddle() {
        val (root, mid1) = rootWithInjectedMiddle()

        root.send(RdiRootWhen.ReplaceLeafAndChangeMid)
        val mid2 = root.childStore(rdiRootMidSubScope)!!
        mid2.send(RdiMidWhen.Read)

        assertFalse(mid1 === mid2, "the parent overwrote the middle's own state: a reassignment, not a write-through")
        assertEquals(99, mid2.state.value)
        assertEquals("missing", mid2.state.readStamp, "so what the old store injected is lost")
    }
}
