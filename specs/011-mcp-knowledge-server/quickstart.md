# Quickstart — MCP Knowledge Server (feature 011)

Capability 9 exposes cap-8's semantic retrieval as an **MCP tool** at `POST /mcp` (JSON-RPC 2.0,
stateless Streamable HTTP). Server-side only — everything runs offline (in-process ONNX embeddings,
no API key, no model).

## Run

```shell
mvn compile exec:java     # serves /mcp alongside the cap-1..8 HTTP endpoints, on :9000
```

## Discover the tool

```shell
curl -s -X POST http://localhost:9000/mcp \
  -H "Content-Type: application/json" \
  -H "Accept: application/json, text/event-stream" \
  -d '{"jsonrpc":"2.0","id":1,"method":"tools/list"}'
# → advertises tool "retrieve" with an input schema: a single required "question"
#   (no "maxResults" — the tool returns a fixed top-3; see the note below).
```

## Call the tool

```shell
curl -s -X POST http://localhost:9000/mcp \
  -H "Content-Type: application/json" \
  -H "Accept: application/json, text/event-stream" \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/call",
       "params":{"name":"retrieve",
                 "arguments":{"question":"how does the assistant remember a conversation across turns?"}}}'
# → result.content[0].text is a JSON array of the top-3 passages, score-descending:
#   [{"source":"cap-4-session-memory","score":0.79,"text":"..."}, ...]
```

Try a paraphrase (no shared keywords) — the durability passage still ranks **first** of the three,
proving semantic (not keyword) retrieval:

```shell
curl -s -X POST http://localhost:9000/mcp -H "Content-Type: application/json" \
  -H "Accept: application/json, text/event-stream" \
  -d '{"jsonrpc":"2.0","id":3,"method":"tools/call",
       "params":{"name":"retrieve","arguments":{"question":"what keeps state alive after a crash without persistence code?"}}}'
# → top-3 passages, score-descending; "durability-tasks" ranks first.
```

> **No `maxResults` on SDK 3.6.0.** The tool accepts only `question` and always returns a fixed top-3.
> A tunable `maxResults` was designed (spec SC-006) but can't be expressed cleanly on this SDK (the
> `Optional[T]` bare-param binding bug — see `KnowledgeMcpEndpoint` scaladoc and research R2), so the
> parameter is **not implemented**. Passing `"maxResults":1` in `arguments` is silently **ignored** by
> the SDK's argument binding (unknown JSON keys are dropped) — which is why you still receive 3 results,
> not a service bug. Re-adding it is a tracked TODO for the next SDK upgrade.

Blank question is rejected before any retrieval (validation-first, reuses cap-8's message):

```shell
curl -s -X POST http://localhost:9000/mcp -H "Content-Type: application/json" \
  -H "Accept: application/json, text/event-stream" \
  -d '{"jsonrpc":"2.0","id":4,"method":"tools/call",
       "params":{"name":"retrieve","arguments":{"question":"   "}}}'
# → tool error "question must not be blank"; no retrieval runs.
```

## (P2) List the corpus as a resource

```shell
curl -s -X POST http://localhost:9000/mcp -H "Content-Type: application/json" \
  -H "Accept: application/json, text/event-stream" \
  -d '{"jsonrpc":"2.0","id":5,"method":"resources/list"}'
curl -s -X POST http://localhost:9000/mcp -H "Content-Type: application/json" \
  -H "Accept: application/json, text/event-stream" \
  -d '{"jsonrpc":"2.0","id":6,"method":"resources/read","params":{"uri":"knowledge://corpus/sources"}}'
# → the source labels of every corpus passage.
```

## (optional) List prompts — the third MCP primitive

The MCP spec defines three server primitives — **tools**, **resources**, and **prompts**. This server
exposes tools and resources but **no prompts**, yet the SDK still answers `prompts/list` (a client may
probe all three during discovery). It returns an empty list rather than a "method not found" error:

```shell
curl -s -X POST http://localhost:9000/mcp -H "Content-Type: application/json" \
  -H "Accept: application/json, text/event-stream" \
  -d '{"jsonrpc":"2.0","id":7,"method":"prompts/list"}'
# → {"jsonrpc":"2.0","id":7,"result":{"prompts":[]}}
```

(Akka exposes prompts via `@McpPrompt` methods — see `akka-context/sdk/mcp-endpoints.html.md`; this
capability declares none.)

## Test (offline, no model)

```shell
mvn verify
```

`KnowledgeMcpEndpointIntegrationTest` drives `/mcp` with hand-crafted JSON-RPC via the testkit
`httpClient` and asserts discovery + tool call + validation deterministically. Retrieval correctness
is additionally covered by cap-8's reused `KnowledgeStoreTest`. (There is no MCP-specific testkit; the
JSON-RPC-over-httpClient approach is the SDK's prescribed method.)

## Optional live smoke (MCP Inspector / Claude Desktop)

Point any MCP client that speaks Streamable HTTP at `http://localhost:9000/mcp`, discover `retrieve`,
and call it — a nice-to-have end-to-end confirmation, not a gate. The client-side `.mcpTools()` path
(an Akka agent *consuming* a remote MCP server) is a separate, future, live-only capability.

## How `KnowledgeStore` is injected (ServiceSetup)

`KnowledgeStore` is **not an Akka component** — it's a plain utility that owns an in-process ONNX
embedding model and an in-memory vector store, both expensive to build. It reaches the endpoint by
constructor injection:

```scala
class KnowledgeMcpEndpoint(knowledgeStore: KnowledgeStore):   // asked for by type
```

The SDK supplies any *non-SDK* constructor type from a `DependencyProvider`, which the service's
`@Setup` class (`Bootstrap`) overrides:

```scala
override def createDependencyProvider(): DependencyProvider =
  val knowledgeStore = KnowledgeStore.fromCorpus()           // built ONCE, eagerly, at startup
  new DependencyProvider:
    override def getDependency[T](cls: Class[T]): T =
      if cls == classOf[KnowledgeStore] then knowledgeStore.asInstanceOf[T]
      else null.asInstanceOf[T]
```

What this gives you:

- **Loaded at application start.** `createDependencyProvider()` runs at service (and TestKit) startup.
  The `val knowledgeStore = KnowledgeStore.fromCorpus()` evaluates there, so the ONNX model load and
  vector-store seeding happen **before the first request** — not on the first `/mcp` call.
- **One instance, shared.** The SDK uses *a single provider for the entire service instance*. Our
  provider closes over that one `knowledgeStore` val, so every component asking for a `KnowledgeStore`
  — `KnowledgeMcpEndpoint`, `DocsEndpoint`, `CitedDocsEndpoint`, `GroundedCitedPrep` — receives the
  **same** object. The model is loaded and the corpus embedded exactly once, no matter how many
  endpoints or requests use it. (This is the mechanism behind the "one retrieval, two surfaces" note
  below.)
- **Why sharing is safe here.** Endpoint instances are short-lived (a fresh one may handle each
  request), but the injected dependency outlives them. The SDK's rule is that a shared dependency
  *"must … be thread safe since they will be shared by any component instance … running in parallel."*
  `KnowledgeStore` qualifies: it is seeded once at construction and only **read** afterward
  (effectively immutable), so concurrent `retrieve` calls are safe without locks.

Interop note: `DependencyProvider` is keyed on `Class`, not a Java method reference, so — unlike the
Workflow/entity component clients (§4, §6) — it is cleanly implementable from Scala with no
method-reference wall (research R1, R5; README §11). See
`akka-context/sdk/setup-and-dependency-injection.html.md` for the general pattern.

## Notes

- **Interop verdict:** `@McpEndpoint` is Scala-clean (no method-ref wall — it's an endpoint invoked
  reflectively from JSON-RPC). The one Scala tax is the hand-maintained descriptor entry under the new
  `mcp-endpoint` key. See README §11 (to be written) and `research.md` R1.
- **One retrieval, two surfaces:** the same `KnowledgeStore` backs both `POST /ask` (cap-8, HTTP) and
  `POST /mcp` `retrieve` (cap-9, MCP) — same passages, same order (SC-004).
