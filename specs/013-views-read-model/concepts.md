# Concepts: how the runtime drives a View (capability 11)

This document answers the "but how does it actually work?" questions that `quickstart.md` (build/run/exercise)
and `research.md` (the Scala-interop findings R1–R6) deliberately do not: who calls the updater, what keys a
row, what a projection actually receives, and why the `@Query` method bodies never execute. None of it is
Scala-specific — it is the View programming model — but it is the part that trips up a first reading of
`TodoSummaryView.scala`, so it is written against this module's real code.

It is grounded in `TodoSummaryView` / `TodoSummaryEntry` / `TodoSummaryEntries` (`application/`) and
`TodoSummary` (`domain/`), the CQRS **read side** over capability 6's per-username `TodoEntity`. Everything
below was verified against the shipped akka-javasdk 3.6.3 bytecode and sources, not inferred.

---

## The mental model: you declare, the runtime executes

A View is **not** a class whose methods you call. It is a declaration the runtime reads at startup and then
drives. Two halves:

1. A **`TableUpdater`** (here `TodoSummaryView.Updater`, in the companion `object`) — tells the runtime how
   each change to the source produces a row.
2. One or more **`@Query` methods** — tell the runtime which SQL to run and what result shape to return.

At startup the SDK reflects over the `@Component` View class, finds the updater via
`Class.getDeclaredClasses()`, instantiates it with its zero-arg constructor, and wires it to the source
declared by `@Consume.FromKeyValueEntity(classOf[TodoEntity])`. (This reflection is *why* the updater must
live in the companion object — see `research.md` R2 for the bytecode-shape reason.) From then on, the runtime
calls the updater on every source change and answers queries by running the annotated SQL. Your method bodies
are, for the most part, never executed at all.

## 1. Handlers are dispatched by parameter type, not by `@Override`

`TableUpdater` declares **no** abstract `onUpdate`/`onEvent` method — those names are a convention, not an
override point (confirmed in the 3.6.3 `TableUpdater` bytecode: it exposes only `updateContext()`,
`rowState()`, `effects()`, `emptyRow()`). The runtime routes each source change to the updater method whose
**single parameter type matches the source payload**. Here that is:

```scala
def onUpdate(list: TodoList): TableUpdater.Effect[TodoSummaryEntry]
```

`TodoList` is `TodoEntity`'s state type, so this method is selected. Rename it and it still binds; change its
parameter type and it stops binding.

An updater may hold **several methods, but only in defined roles**:

- exactly one state/event handler (matched by parameter type), and optionally
- a `@DeleteHandler` method — react to the source entity's deletion (e.g. logical-delete the row instead of
  dropping it), and
- for an Event Sourced source, a `@SnapshotHandler` method — start from a snapshot instead of replaying the
  whole event history.

It is **not** a free-for-all of arbitrary business methods. And an Event Sourced source uses a *single*
`onEvent(SealedEvent)` with an inner `match` on the event subtype — not one method per subtype.

## 2. No primary key or schema is declared — the row is keyed by the source subject

You never declare a primary key, and you never declare a table schema. Two separate mechanisms do the work:

- **Which row is written/replaced**: the runtime keys each row by the `ce-subject` — for an entity source,
  that is the source **entity id**. It maintains the subject→row mapping itself, so `effects().updateRow(...)`
  always replaces *this subject's* row. Here `TodoEntity`'s id is the username, so
  `updateContext().eventSubject().get` is the username, and that is the row identity.
- **What is queryable/indexed**: derived from the fields named in the `@Query` `WHERE` clauses (`username`,
  `openCount`). The row record's field *types* define how those fields are stored and compared.

Two consequences worth internalizing:

- **The row record need not even contain the key.** The SDK's own documented example row,
  `CustomerEntry(email, name, address)`, stores no id field at all and is keyed by the customer entity id.
- **The key is not "the first field."** `TodoSummaryEntry` happens to list `username` first, but that is a
  choice (it equals the subject and we want to query by it), not a requirement. Field *position* means
  nothing; what makes a field queryable is appearing in a `@Query` `WHERE` clause.

## 3. KVE projects whole state; ESE projects each event

This is the distinction behind `onUpdate` vs `onEvent`:

- A **`KeyValueEntity`** source calls `onUpdate(state)` with the entity's *entire current state* on every
  change. The row is therefore **replaced wholesale** — a pure function of the latest state. Because nothing
  accumulates, redelivery cannot double-count. (That is what capability 11 does: `TodoSummary.from(username,
  list)` rebuilds the whole row every time.)
- An **`EventSourcedEntity`** source calls `onEvent(event)` for **each persisted event**, and you fold each
  event into the row **incrementally** — typically `rowState().with…`. The row is the running result of the
  event stream.

AGENTS.md flags using the wrong one (`onUpdate` for an ESE source, or vice versa) as a critical gotcha, and
this is why: they receive fundamentally different things.

## 4. The `@Query` methods are not overrides, and their bodies never execute

This is the single most confusing part of reading a View, so it is worth stating exactly.

`View.queryResult()` is `final` and its body is literally `return null` — verified in the 3.6.3 bytecode as
`aconst_null; areturn`. Your query methods do **not** override it:

```scala
@Query("SELECT * FROM todo_summaries WHERE username = :username")
def getByUsername(username: String): View.QueryEffect[Optional[TodoSummaryEntry]] =
  queryResult()        // a CALL, not an override
```

`getByUsername` / `withOpenWork` are **new** `@Query`-annotated methods that *call* the inherited `final`
`queryResult()`. Calling a `final` method is fine — there is no override happening. And `return queryResult()`
is a **compile-time formality**: it exists only to (a) satisfy the method's return type and (b) declare the
result shape through the generic parameter (`Optional[TodoSummaryEntry]` for the keyed lookup,
`TodoSummaryEntries` for the collection).

At **runtime** the method body is never run. The `ComponentClient` proxy intercepts the call and the runtime
executes the SQL in the `@Query` string instead — exactly as `View.java` states: *"The query is executed by
the runtime when a request is made to the View."* So the `null` that `queryResult()` returns is **never
observed** — true of both query methods, and independent of `queryResult()` being the last line and its value
"returned." The result type is read from the signature; the behavior comes from the annotation.

## The one sentence

A View is a declaration, not a callee: the runtime picks the updater handler by parameter type, keys each row
by the source subject (not a declared PK or the record's first field), feeds it whole state (KVE) or each
event (ESE), and answers queries by running the `@Query` SQL — so your query method bodies, `queryResult()`
and all, never actually run.
