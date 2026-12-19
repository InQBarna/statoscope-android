# Changelog

## Unreleased

Breaking (behavior)
- A parent that writes a grandchild through its child (`state.copy(mid = mid.copy(leaf = ...))`) no longer recreates the child: the
  child store is kept, with what it injected, its running effects and its state, its `defaultTrigger` doesn't fire again, and only
  the grandchild is created or replaced (its own `defaultTrigger` fires as before), at any depth. It used to recreate the child
  silently. It counts as a write-through when the child's new state equals the current one except in its `SubScope` fields, and the
  changed ones hold a child, not `null` (a data class is needed for that comparison). Anything else is still a reassignment that
  recreates the child: a fresh value, a field taken to `null`, or a write that also changes the child's own fields. Swift Statoscope
  does the same, except that it can't compare the child's own fields (its states needn't be `Equatable`): there, a write-through that
  also changes them keeps the child. Code that relied on the child being recreated must now assign it a fresh value.

## 4.0.0

Breaking
- `UpdateErrorHandlerKey` is gone. An app-wide error boundary is now a hierarchical middleware on the root that wraps
  `event.forward()` in a `try/catch` (see below), like Swift's `HierarchialScopeMiddleWare`:
  `root.addHierarchicalMiddleware { event -> try { event.forward() } catch (e: Throwable) { report(e) } }`.

New API
- `ScopeStore.addHierarchicalMiddleware`: a middleware that wraps every event of the store and of every store below it, root
  outermost, before their `update()` runs (Swift's `HierarchialScopeMiddleWare`). It sees the real sender (`SubscopeEvent.store`) and
  can block the event, forward a different one, or catch what it throws: an app-wide log or error boundary on the root.
- Testing: `RootStoreTestPlan.withHierarchicalMiddleware` installs one on the plan's store before the first step (kept by `FORK`).

Fixes
- A descendant already present in the state of a child created by `update()` (a grandchild pre-populated in the same update) is now
  finished (middleware, live-ancestor push, `defaultTrigger`) after the ancestors publish their new state, parent first. Its
  `defaultTrigger` used to run while the ancestors still held the previous state, so a `SuperstateKey` read saw stale data
  (Swift's `@SuperState` sees the new one).

## 3.1.0

New API
- `Dependencies.inject`: `update()` can inject into its own scope.
- Codegen: a reducer's `defaultTrigger` becomes `ScopeConfig.defaultTrigger`.
- Codegen: `@SubState(provideSuperstate = true)` exposes the owner's live state to its whole subtree.
- Codegen: `@ParentState` can name any ancestor, not only the direct parent.
- `UpdateErrorHandlerKey`: a handler injected on the root hears every exception `send()` swallows, in any store of the tree (an app-wide
  error boundary; a root middleware that controls the events is planned).
- The artifacts are published as `com.inqbarna.statoscope:statoscope-*` (before: `statoscope:statoscope-kotlin`, `statoscope:android`,
  `statoscope:codegen`, `statoscope:codegen-processor`, `statoscope:testing`).

Fixes
- A child's state is mirrored up to the root, not only to its direct parent; a deactivated store no longer mirrors its state into its parent.
- `@ParentState` leaves out the branch that goes down to the reading child (it used to grow without limit).
- Generated `SubScope` vals are lazy: the order in which files are initialized no longer leaves half-built configs.
- Cancelling the running effects of a deactivated child no longer throws (a `ConcurrentModificationException` that `send()` swallowed
  silently). `send()` now logs what it swallows after the update.
- State dumps: `describeObject` guards against cycles, depth and unreadable values, uses Java reflection instead of `kotlin-reflect`, and a
  failing log message no longer breaks the store; `diffLines` falls back to linear memory on big dumps.

## 3.0.0

First release of the Kotlin port.
