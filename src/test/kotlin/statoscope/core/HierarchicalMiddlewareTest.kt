//
// HierarchicalMiddlewareTest.kt
// statoscope-kotlin
//
// A middleware installed on a store wraps every event of that store and of every store below it, root outermost, like Swift's
// HierarchialScopeMiddleWare: it sees the real sender, and can block, rewrite or catch the event.
//
package statoscope.core

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

private data class MLeafState(val count: Int = 0)
private sealed interface MLeafWhen {
    data object Increment : MLeafWhen
    data object AddTen : MLeafWhen
    data object Throw : MLeafWhen
    data object Delegate : MLeafWhen
    data object Load : MLeafWhen
    data class Loaded(val value: Int) : MLeafWhen
}

private class MLoadEffect : Effect<Int> {
    override suspend fun run(): Int = 42
}

private val mLeafConfig = ScopeConfig<MLeafState, MLeafWhen>(
    initial = MLeafState(),
    update = { state, action, effects, _ ->
        when (action) {
            MLeafWhen.Increment -> state.copy(count = state.count + 1)
            MLeafWhen.AddTen -> state.copy(count = state.count + 10)
            MLeafWhen.Throw -> throw IllegalStateException("leaf boom")
            MLeafWhen.Delegate -> state
            MLeafWhen.Load -> state.also { effects.enqueue(MLoadEffect().map { MLeafWhen.Loaded(it) }) }
            is MLeafWhen.Loaded -> state.copy(count = action.value)
        }
    }
)

private data class MMiddleState(val leaf: MLeafState? = MLeafState(), val delegated: Int = 0)
private sealed interface MMiddleWhen {
    data object LeafDelegated : MMiddleWhen
}

private val mMiddleLeafSubScope = SubScope<MMiddleState, MMiddleWhen, MLeafState, MLeafWhen>(
    config = mLeafConfig,
    get = { it.leaf },
    set = { state, leaf -> state.copy(leaf = leaf) },
    onChildAction = { action, _, _ -> if (action == MLeafWhen.Delegate) MMiddleWhen.LeafDelegated else null }
)

private val mMiddleConfig = ScopeConfig<MMiddleState, MMiddleWhen>(
    initial = MMiddleState(),
    update = { state, action, _, _ ->
        when (action) {
            MMiddleWhen.LeafDelegated -> state.copy(delegated = state.delegated + 1)
        }
    },
    subScopes = listOf(mMiddleLeafSubScope)
)

private data class MRootState(val middle: MMiddleState? = MMiddleState(), val rootCount: Int = 0)
private sealed interface MRootWhen {
    data object Increment : MRootWhen
}

private val mRootMiddleSubScope = SubScope<MRootState, MRootWhen, MMiddleState, MMiddleWhen>(
    config = mMiddleConfig,
    get = { it.middle },
    set = { state, middle -> state.copy(middle = middle) }
)

private val mRootConfig = ScopeConfig<MRootState, MRootWhen>(
    initial = MRootState(),
    update = { state, action, _, _ ->
        when (action) {
            MRootWhen.Increment -> state.copy(rootCount = state.rootCount + 1)
        }
    },
    subScopes = listOf(mRootMiddleSubScope)
)

private fun ScopeStore<MRootState, MRootWhen>.middle() = childStore(mRootMiddleSubScope)!!
private fun ScopeStore<MRootState, MRootWhen>.leaf() = middle().childStore(mMiddleLeafSubScope)!!

class HierarchicalMiddlewareTest {

    @BeforeTest
    fun silence() {
        StatoscopeLogger.logReplacement = { _, _ -> }
    }

    @AfterTest
    fun restore() {
        StatoscopeLogger.logReplacement = null
    }

    @Test
    fun theRootSeesItsOwnEventsAndThoseOfEveryDescendantWithTheRealSender() {
        val root = createScope(mRootConfig)
        val seen = mutableListOf<Pair<ScopeStore<*, *>, Any?>>()
        root.addHierarchicalMiddleware { event ->
            seen += event.store to event.action
            event.forward()
        }

        root.send(MRootWhen.Increment)
        root.leaf().send(MLeafWhen.Increment)

        assertEquals(2, seen.size)
        assertSame(root, seen[0].first)
        assertEquals(MRootWhen.Increment, seen[0].second)
        assertSame(root.leaf(), seen[1].first)
        assertEquals(MLeafWhen.Increment, seen[1].second)
        assertEquals(1, root.state.rootCount)
        assertEquals(1, root.leaf().state.count)
        assertEquals(1, root.state.middle?.leaf?.count, "the change still mirrors up to the root")
    }

    @Test
    fun theRootIsOutermostThenEachLevelDownThenTheStoresOwnMiddlewareThenUpdate() {
        val root = createScope(mRootConfig)
        val order = mutableListOf<String>()
        root.addHierarchicalMiddleware { event ->
            order += "root before"
            event.forward()
            order += "root after"
        }
        root.middle().addHierarchicalMiddleware { event ->
            order += "middle before"
            event.forward()
            order += "middle after"
        }
        root.leaf().addHierarchicalMiddleware { event ->
            order += "leaf before"
            event.forward()
            order += "leaf after"
        }

        root.leaf().send(MLeafWhen.Increment)

        assertEquals(
            listOf("root before", "middle before", "leaf before", "leaf after", "middle after", "root after"),
            order
        )
    }

    @Test
    fun withinOneStoreTheFirstAddedIsOutermost() {
        val root = createScope(mRootConfig)
        val order = mutableListOf<String>()
        root.addHierarchicalMiddleware { event -> order += "first"; event.forward() }
        root.addHierarchicalMiddleware { event -> order += "second"; event.forward() }

        root.send(MRootWhen.Increment)

        assertEquals(listOf("first", "second"), order)
    }

    @Test
    fun notForwardingBlocksTheEventAndEverythingAfterIt() {
        val root = createScope(mRootConfig)
        root.addHierarchicalMiddleware { event ->
            if (event.action != MLeafWhen.Delegate) event.forward()
        }

        root.leaf().send(MLeafWhen.Delegate)
        root.leaf().send(MLeafWhen.Increment)

        assertEquals(0, root.middle().state.delegated, "onChildAction never ran for the blocked event")
        assertEquals(1, root.leaf().state.count)
    }

    @Test
    fun forwardingATransformedEventDeliversThatOneInstead() {
        val root = createScope(mRootConfig)
        val seenFurtherIn = mutableListOf<Any?>()
        root.addHierarchicalMiddleware { event ->
            if (event.action == MLeafWhen.Increment) event.forward(MLeafWhen.AddTen) else event.forward()
        }
        root.leaf().addHierarchicalMiddleware { event ->
            seenFurtherIn += event.action
            event.forward()
        }

        root.leaf().send(MLeafWhen.Increment)

        assertEquals(listOf<Any?>(MLeafWhen.AddTen), seenFurtherIn)
        assertEquals(10, root.leaf().state.count)
    }

    // The app's error boundary: what UpdateErrorHandlerKey (removed in 4.0.0) used to be for
    private fun ScopeStore<MRootState, MRootWhen>.withErrorBoundary(caught: MutableList<Throwable>) = addHierarchicalMiddleware { event ->
        try {
            event.forward()
        } catch (error: Throwable) {
            caught += error
        }
    }

    @Test
    fun anErrorBoundaryOnTheRootCatchesADescendantsErrorOnce() {
        val caught = mutableListOf<Throwable>()
        val root = createScope(mRootConfig)
        root.withErrorBoundary(caught)

        root.leaf().send(MLeafWhen.Throw)

        assertEquals(listOf("leaf boom"), caught.map { it.message })
    }

    @Test
    fun anErrorBoundaryOnTheRootCatchesTheRootsOwnError() {
        val caught = mutableListOf<Throwable>()
        val root = createScope(
            mRootConfig.copy(update = { _, _, _, _ -> throw IllegalArgumentException("root boom") })
        )
        root.withErrorBoundary(caught)

        root.send(MRootWhen.Increment)

        assertEquals(listOf("root boom"), caught.map { it.message })
        assertTrue(caught.single() is IllegalArgumentException, "the error itself, not a wrapper")
    }

    @Test
    fun anErrorInAnEventDelegatedUpIsCaughtOnceInTheParentsOwnSend() {
        val caught = mutableListOf<Throwable>()
        // Same middle (its leaf delegates Delegate up as LeafDelegated), whose own update throws
        val throwingMiddleSubScope = SubScope<MRootState, MRootWhen, MMiddleState, MMiddleWhen>(
            config = mMiddleConfig.copy(update = { _, _, _, _ -> throw IllegalStateException("middle boom") }),
            get = { it.middle },
            set = { state, middle -> state.copy(middle = middle) }
        )
        val root = createScope(mRootConfig.copy(subScopes = listOf(throwingMiddleSubScope)))
        root.withErrorBoundary(caught)
        val leaf = root.childStore(throwingMiddleSubScope)!!.childStore(mMiddleLeafSubScope)!!

        leaf.send(MLeafWhen.Delegate)

        assertEquals(listOf("middle boom"), caught.map { it.message }, "caught in the middle's send, not again in the leaf's")
    }

    @Test
    fun anErrorNotCaughtByAnyMiddlewareIsStillSwallowedBySend() {
        val root = createScope(mRootConfig)
        root.addHierarchicalMiddleware { event -> event.forward() }

        root.leaf().send(MLeafWhen.Throw) // no exception out
        root.leaf().send(MLeafWhen.Increment)

        assertEquals(1, root.leaf().state.count, "the store keeps working after the swallowed error")
    }

    @Test
    fun anEventDelegatedUpByOnChildActionGoesThroughTheChainAsTheParentsOwn() {
        val root = createScope(mRootConfig)
        val seen = mutableListOf<Pair<ScopeStore<*, *>, Any?>>()
        root.addHierarchicalMiddleware { event ->
            seen += event.store to event.action
            event.forward()
        }

        root.leaf().send(MLeafWhen.Delegate)

        assertEquals(listOf<Any?>(MLeafWhen.Delegate, MMiddleWhen.LeafDelegated), seen.map { it.second })
        assertSame(root.middle(), seen[1].first)
        assertEquals(1, root.middle().state.delegated)
    }

    @OptIn(StatoscopeInternalApi::class)
    @Test
    fun anEffectsCompletionGoesThroughTheChain() {
        val root = createScope(mRootConfig)
        val seen = mutableListOf<Any?>()
        root.addHierarchicalMiddleware { event ->
            seen += event.action
            event.forward()
        }

        root.leaf().send(MLeafWhen.Load)
        root.leaf().completeEffect(MLoadEffect::class, 42)

        assertEquals(listOf<Any?>(MLeafWhen.Load, MLeafWhen.Loaded(42)), seen)
        assertEquals(42, root.leaf().state.count)
    }

    @Test
    fun aChildCreatedLaterIsCoveredByAMiddlewareInstalledBefore() {
        val root = createScope(
            mRootConfig.copy(
                initial = MRootState(middle = null),
                update = { state, _, _, _ -> state.copy(middle = MMiddleState()) }
            )
        )
        val seen = mutableListOf<Any?>()
        root.addHierarchicalMiddleware { event ->
            seen += event.action
            event.forward()
        }

        root.send(MRootWhen.Increment) // creates middle, and its pre-populated leaf
        root.leaf().send(MLeafWhen.Increment)

        assertEquals(listOf<Any?>(MRootWhen.Increment, MLeafWhen.Increment), seen)
        assertEquals(1, root.leaf().state.count)
    }

    @Test
    fun aMiddlewareThatThrowsIsCaughtByAnOuterOneAndBlocksTheEvent() {
        val caught = mutableListOf<Throwable>()
        val root = createScope(mRootConfig)
        root.withErrorBoundary(caught)
        root.leaf().addHierarchicalMiddleware { throw IllegalStateException("middleware boom") }

        root.leaf().send(MLeafWhen.Increment)

        assertEquals(listOf("middleware boom"), caught.map { it.message })
        assertEquals(0, root.leaf().state.count)
    }

    @Test
    fun aMiddlewareThatThrowsWithNothingOutsideIsSwallowedBySend() {
        val root = createScope(mRootConfig)
        root.addHierarchicalMiddleware { throw IllegalStateException("middleware boom") }

        root.leaf().send(MLeafWhen.Increment) // no exception out

        assertEquals(0, root.leaf().state.count)
    }

    @Test
    fun theStoresOwnMiddlewareStillRunsInsideTheChain() {
        val root = createScope(mRootConfig)
        val order = mutableListOf<String>()
        root.addHierarchicalMiddleware { event ->
            order += "hierarchical"
            event.forward()
        }
        root.addMiddleware { _, action, forward ->
            order += "own"
            forward(action)
        }

        root.send(MRootWhen.Increment)

        assertEquals(listOf("hierarchical", "own"), order)
        assertEquals(1, root.state.rootCount)
    }
}
