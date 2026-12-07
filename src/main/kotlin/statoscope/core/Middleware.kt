package statoscope.core

/**
 * Intercepts every event sent to a [ScopeStore] before its own `update()` runs. Call [forward]
 * to continue processing that event (or a substituted one); an exception [forward] throws can
 * be caught here instead of propagating to the original caller of `send`; omitting the call to
 * [forward] blocks the event entirely.
 *
 * It only sees the events of the store it is installed on, and there is only one per store. To intercept the events of a whole
 * subtree (an app-wide log or error boundary on the root) use [HierarchicalMiddleware]; to react to a descendant's event after it was
 * processed, [SubScope.onChildAction] or [OnDescendantAction].
 */
typealias Middleware<State, When> =
    (store: ScopeStore<State, When>, action: When, forward: (When) -> Unit) -> Unit
