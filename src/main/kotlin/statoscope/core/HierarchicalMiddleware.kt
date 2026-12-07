//
// HierarchicalMiddleware.kt
// statoscope-kotlin
//
package statoscope.core

/**
 * One event on its way into [store]'s `update()`, as seen by a [HierarchicalMiddleware] installed on [store] itself or on any of its
 * ancestors. Ports Swift Statoscope's `SubscopeEvent`.
 *
 * [store] is always the store the event was sent to (the real descendant, never a proxy for the level in between), and [action] the
 * event as it reached this middleware: the original one, or whatever an outer middleware forwarded instead. Both are untyped because a
 * middleware sees every reducer of its subtree: match them with `is`, as in [OnDescendantAction].
 */
class SubscopeEvent internal constructor(
    val store: ScopeStore<*, *>,
    val action: Any?,
    private val forwardClosure: (Any?) -> Unit
) {
    /**
     * Passes [action] on, unchanged, to the next middleware down the tree and finally to [store]'s own `update()`. Not calling it blocks
     * the event: [store]'s state doesn't change and nothing after it runs (its `onChildAction`, its ancestors' `onDescendantAction`).
     * Anything thrown further in comes back out of this call, so a `try { event.forward() } catch` here sees it before `send()`
     * swallows it.
     */
    fun forward() = forwardClosure(action)

    /**
     * Passes [transformed] on instead of [action]: the middlewares further in and [store]'s `update()` see [transformed]. It has to be
     * an event of [store]'s own `When` type; anything else fails inside [store]'s `update()` and is handled like any error of it.
     */
    fun forward(transformed: Any?) = forwardClosure(transformed)
}

/**
 * Intercepts every event sent to the store it is installed on **and to every store below it**, at any depth, before that store's own
 * `update()` runs. Install it with [ScopeStore.addHierarchicalMiddleware], normally on the root: an app-wide log of events, an error
 * boundary that reports to Crashlytics, a guard that blocks or rewrites some events.
 *
 * Ports Swift Statoscope's `HierarchialScopeMiddleWare.updateSubscope`, with the same order: for an event sent to a store, the root's
 * middlewares run first (outermost), then each level's down to the store's own, then the store's own [Middleware] and finally its
 * `update()`. Within one store, the first middleware added is the outermost. Events a store sends itself (a `defaultTrigger`, an
 * effect's completion, an `onChildAction` delegated to a parent) go through the same chain as any other.
 *
 * ```kotlin
 * root.addHierarchicalMiddleware { event ->
 *     try {
 *         event.forward()
 *     } catch (error: Throwable) {
 *         crashlytics.recordException(error)
 *     }
 * }
 * ```
 *
 * Unlike [Middleware] (one per store, sees only that store's events) and [OnDescendantAction] (reacts after the descendant's
 * `update()`, can't block or catch), this one wraps the whole processing of the event. An exception it doesn't catch reaches
 * `send()`, which logs it and swallows it.
 *
 * An event a descendant's processing sends on (an `onChildAction` delegating to the parent) is a `send()` of its own, with its own
 * chain: an error in it is caught there, once, and doesn't come back out of the descendant's `forward()`.
 */
typealias HierarchicalMiddleware = (event: SubscopeEvent) -> Unit
