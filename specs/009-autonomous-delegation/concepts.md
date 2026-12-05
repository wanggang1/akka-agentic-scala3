# Concepts: Delegation capability vs. hand-rolled forwarding (capability 7)

This document explains the design choice at the heart of capability 7: how one agent gets another to do
work. Cap-7 and cap-6 both do it, but by opposite routes — cap-7 **declares** delegation to the runtime,
cap-6 **hand-wires** it as a tool. `quickstart.md` shows how to build, run and exercise the capability;
`research.md` records the Scala-interop findings (D1–D10). This one answers "which delegation mechanism, and
why" that neither of those sets out directly.

It is grounded in this module's real code —
`ActivityCoordinator` / `ActivityTasks` / `ActivitySuggestion` / `WeatherSpecialist` / `ActivitySpecialist`
(`application/`) — and contrasts it with capability 6's `a2a` module: `PersonalAssistantAgent` and
`ForwardTool` (`application/`).

---

## The two mechanisms

### Hand-rolled forwarding (cap-6, `a2a`)

Capability 6 is a **request-based `Agent`** (`PersonalAssistantAgent extends Agent`) that reaches a peer
assistant through a tool it writes itself, `ForwardTool` — a plain `@FunctionTool` that makes the call:

```scala
// ForwardTool.askAssistant(...)
componentClient.forAgent().inSession(username)
  .dynamicCall[PersonalAssistantAgent.Request, String]("personal-assistant-agent")
  .invoke(PersonalAssistantAgent.Request(username, question, delegated = true)) // one-hop loop guard
```

Everything is yours to write and own:

- **Which agent to call** is baked into the tool (here, another `personal-assistant-agent`).
- **The session** is chosen explicitly (`inSession(username)` — the delegate runs as the *target* user, with
  their own history and to-dos).
- **The recursion guard** is a hand-written `delegated` flag: the agent offers `ForwardTool` only when
  `!delegated`, and every forwarded call sets `delegated = true`, so a delegate structurally cannot delegate
  onward — bounding any A→B→A chain to a single hop.
- **The result** is whatever the tool returns — here a `String`, which the model then relays.

It is one model round-trip per hop, **peer-to-peer** (the callee is a full assistant, not a subordinate),
and the SDK technically *discourages* this "agent chaining" (research R7). But it is explicit, synchronous,
and entirely under your control.

### Declared Delegation capability (cap-7, `activities`)

Capability 7 is an **`AutonomousAgent`** (`ActivityCoordinator`) that does not write any forwarding code. It
**declares** who it may delegate to, and the runtime does the rest:

```scala
// ActivityCoordinator.definition()
define()
  .instructions(ActivityCoordinator.Instructions)
  .capability(TaskAcceptance.of(ActivityTasks.SUGGEST).maxIterationsPerTask(5))
  .capability(Delegation.to(classOf[WeatherSpecialist], classOf[ActivitySpecialist]))
```

From that single declaration:

- The runtime **exposes delegation to the model as built-in tools**. The **model decides** which
  specialist(s) to consult for each request (dynamic-by-class), rather than your code hardcoding the call.
- Each delegation is a **subtask** the runtime creates, assigns, and tracks through its lifecycle.
- The coordinator runs its **own iteration loop** (bounded by `maxIterationsPerTask`) and **synthesizes** the
  specialists' input into a **typed** result, `ActivitySuggestion`.
- There is no forwarding plumbing, no loop guard, and no string-relay code to write — a declaration plus an
  example-guided synthesis instruction is the whole coordinator.

## Side by side

| | Cap-6 hand-rolled forward | Cap-7 Delegation capability |
|---|---|---|
| Base component | request-based `Agent` | `AutonomousAgent` |
| Who picks the target | your tool code (static) | the **model**, at runtime (from the declared classes) |
| Delegation plumbing | you write `ForwardTool` + `dynamicCall` | declare `Delegation.to(...)`; runtime provides the tools |
| Loop / recursion guard | hand-written (`delegated` flag) | runtime-managed |
| Result | whatever the tool returns (a `String`) | a **typed** task result, coordinator-synthesized |
| Execution | one model round-trip, relayed | coordinator **iterates** and synthesizes |
| Shape | peer-to-peer (A ⇄ B, full peers) | hierarchical (coordinator → specialists) |
| Parallelism | you'd orchestrate it yourself | `Delegation.to(...).maxParallelWorkers(n)` |
| SDK stance | discouraged "agent chaining" (R7) | the **recommended** dynamic-delegation primitive |

## When to use which

**Hand-roll a forward (cap-6)** when there is a fixed, simple "call this other agent and relay its answer"
relationship; when the caller is a request-based agent; or when you want genuine **peer** semantics where the
other agent is a full participant with its own session and tools. Minimal moving parts, maximum control — at
the cost of owning the loop guard and the wiring, on a path the SDK discourages.

**Declare a Delegation capability (cap-7)** when you want the **model** to choose which specialist(s) to
consult, a coordinator that **iterates and synthesizes** a typed result, optional parallel workers, and
runtime-managed subtask lifecycle and observability — without writing orchestration code. This is the blessed
coordinator/worker pattern, and the reason capability 7 exists as the counterpart to capability 6.

## The nuance both share

The *worker/target* can be a lightweight **request-based `Agent`** in both designs: cap-7's
`WeatherSpecialist` and `ActivitySpecialist` are request-based agents (research D1), and cap-6's callee is a
full `PersonalAssistantAgent`. The difference is **not** what the callee is — it is **how the caller reaches
it**: a tool you write and invoke (`dynamicCall`), versus a capability you declare and the runtime invokes.

## The one sentence

Cap-6 forwards because *you wrote a tool that calls another agent*; cap-7 delegates because *you declared
which agents the model may call* — hand-wired control versus runtime-managed, model-driven delegation.
