# MCP Server Architecture

Architecture decision record for the MCP server embedded in the Cytoscape Desktop OSGi app.

## Why MCP is hosted on CyREST's existing HTTP server

- Avoids a second port — users and agents only need to know CyREST's port (default 1234)
- Leverages CyREST's Pax Web / Jetty infrastructure (already running, already configured)
- Simpler discovery: MCP endpoint at `http://localhost:{rest.port}/mcp`

## Transport: MCP 2025-03-26 Streamable HTTP only

The `/mcp` endpoint implements the **MCP 2025-03-26 Streamable HTTP transport** exclusively. The deprecated HTTP+SSE transport (which used separate `GET /sse` and `POST /messages` endpoints) is **not** supported.

Streamable HTTP uses a single `/mcp` endpoint:
- **Initialize** — returns `Content-Type: application/json` with the server's capabilities
- **Tool calls / notifications** — returns `Content-Type: text/event-stream`; each JSON-RPC message is written as an event line. This `text/event-stream` wire format within a single HTTP response is mandated by the MCP 2025-03-26 spec and is distinct from the deprecated SSE transport mechanism.
- **Server notifications** — `GET /mcp` with an `mcp-session-id` header and `Accept: text/event-stream` opens a stream that stays open; notifications for the session arrive on it as `message` events
- **Session termination** — `DELETE /mcp` with `mcp-session-id` header
- **Health check** — `GET /mcp/health`; stateless, no session required (see below)

Clients must include `Accept: application/json, text/event-stream` on every `POST`.

## Health endpoint

`GET /mcp/health` is a stateless endpoint that requires no `mcp-session-id` and creates no session state. It returns:

- `200 {"status":"ok","transport":"mcp-streamable-http"}` — server is running
- `503` — server is in the process of shutting down

This is the endpoint used by `McpLivenessProbe` to drive the green/red toolbar button in the Cytoscape status bar. Using a dedicated health endpoint avoids the session churn that would result from polling via a real `initialize` / `tools/list` / `DELETE` cycle every 5 seconds.

`GET /mcp/manifest` returns a complete Markdown catalog of every tool, prompt, resource, and resource template registered on the server, including full JSON schema definitions for each artifact's input and output. The file is generated at build time by `MCPManifest.main()` (a `generateManifest` Gradle task that runs before `jar`) and bundled into the application JAR as the classpath resource `/MCPManifest.md`. After running `make build` the generated file is also readable locally at `build/generated/manifest/MCPManifest.md`.

## The MCP servlet

`/mcp` is served by the MCP SDK's own `HttpServletStreamableServerTransportProvider`, a `jakarta.servlet` servlet. Its constructor is private, so `McpServletTransport` builds one with the SDK's builder.

`McpServletPublisher` publishes it through the OSGi HTTP Whiteboard, by registering it as a `jakarta.servlet.Servlet` service with the path `/mcp` and async support. CyREST 4 publishes its Jersey servlet the same way at `/*`. The exact path wins, so `/mcp` reaches the MCP servlet and everything else, `/mcp/health` included, reaches CyREST.

`McpServletFilter` sits in front of the servlet and adapts it in five ways:

| What the filter does | Why |
|---|---|
| Delivers pending desktop events before each request | The desktop delivers some model events in batches on a timer. CyREST delivers them in a Jersey filter, which `/mcp` bypasses. Without this, a call can miss the result of the one before it |
| Adds CyREST's cross-origin headers | CyREST adds them in a Jersey filter, which `/mcp` bypasses |
| Hides `Last-Event-ID` | The SDK keeps no event history. Given this header it answers with a stream that never receives anything, so a client that reconnects would miss every notification |
| Sends the headers when a stream opens | The SDK sends them with the first event, which leaves a client waiting on a quiet stream |
| Drops event ids that hold the session id | The SDK uses the session id where a message has no event id, and event ids have to be unique |

`McpServletTransport` also gives the servlet a JSON mapper that writes an error as `{"code", "message"}`. By default the SDK serializes the Java exception, stack trace included.

Check the last three rows and the JSON mapper when upgrading the SDK. They hold for SDK 1.1.0, and the tests in `McpServletTransportTest` and `McpGetStreamIT` cover them.

## JAX-RS endpoints through CyREST

`McpEndpoint` is a Jakarta REST resource annotated with `@Path("/mcp")`. It is registered as an OSGi service in `CyActivator`, and CyREST adds it to its Jersey application. It serves `/mcp/health` and `/mcp/manifest`.

## sync vs async server choice

`McpServer.sync()` is used. Internally, `McpSyncServer` wraps `McpAsyncServer` — the `sync()` builder converts all sync tool/resource/prompt handlers into async ones by wrapping them in `Mono.fromCallable(...).subscribeOn(Schedulers.boundedElastic())`. The actual server core is always async.

This is correct because:
- Tool handlers call Cytoscape APIs (Swing EDT, synchronous services like `CyNetworkManager`, `TaskManager`) which are blocking
- The `boundedElastic` offloading prevents any single blocking tool from starving the Jetty worker thread handling the HTTP request
- Using `async()` would require every tool handler to return `Mono<CallToolResult>` and manually manage scheduling — exactly what `sync()` does automatically

`async()` would only be justified if tool handlers were themselves non-blocking (e.g., calling async HTTP APIs returning `Mono`).

## SDK version pinning

`io.modelcontextprotocol.sdk:mcp-bom:1.1.0` is used, with the two required split modules:

```
io.modelcontextprotocol.sdk:mcp-core
io.modelcontextprotocol.sdk:mcp-json-jackson2
```

`mcp-json-jackson3` is not used (Cytoscape ships Jackson 2.x).

The SDK version supports last 3 mcp protocol releases with 2025-11-25 being the top most.

## Request flow

```
HTTP POST /mcp
  -> McpServletFilter
    -> HttpServletStreamableServerTransportProvider    [MCP SDK servlet]
      -> parses JSON-RPC, manages sessions
        -> McpSyncServer -> McpAsyncServer
          -> tool handler (e.g. LoadNetworkViewTool)
            -> runs on Schedulers.boundedElastic()
          -> result written back as an event
```

## Container tests

`make integration-test` starts a real Karaf with Pax Exam, installs the built app JAR and tests it over HTTP. A stand-in bundle (`src/desktopStandIn`) supplies inert desktop services and a Jersey servlet at `/*`. The Karaf log of each run is kept in `build/karaf/<id>/data/log/karaf.log`.

## Tools package

All MCP tools live in:

```
src/main/java/edu/ucsd/idekerlab/cytoscapemcp/tools/
```

Each class in this package implements one MCP tool. Tools are registered individually in `CyActivator` via `mcpServer.addTool(tool.toSpec())`. Adding a new tool means adding a single class to this package and one `addTool` call in `CyActivator` — no other wiring is required.

## Product specs

Feature behaviour for tools are specified in:

```
docs/harness/product-specs/
```

## MCP Meta Descriptions 
First-class concern for every MCP tool is to remember that the tool must be self-describing and should leverage the MCP protocol mechanism of meta descriptions of the tool itself, input/output parameters and error/success response models to their fullest. 

Take it as opportunity to provide as much salient and semantic description of the tool and its behavior as possible so that llm's can reason proprely to compose the tool into dynamic sequences of interacting with cytoscape desktop mcp tools as a whole of building blocks to complete larger unstructured flows that a user asks.  

### Tool description, two sections are encouraged:  
* First section - 3-7 sentences describing functionality the tool provides, if more than is ok, but that is generally a good size. Include one additional sentence to mention error response handling and how the tool may emit error responses instead of successful responses and highlight that the error response should proivde clear indicator of reason and highlight any specific error message or types of errors if they are prominently known in the tool's implementation.
* Second section - Examples. Separated by two line breaks after description. Provide at least 3 to 4 agent prompt examples that shold trigger activation by an LLM of this tool. Each example shows the prompt snippet and the example input params if applicable that LLM woud have populated as well when requesting invocation. Refer to other tools in project for examples.

### Tool input parameter descriptions
In addition to desribing each input parameter meaning and intent, must highlight whether the parameter is optional or required. State if presence of other parameters on the tool determine the optional/required aspect, thereby capturing the parameter's semantic relationship in the tool. Often, tools will have groups of parameters with some optional and some required, so clearly stating this aspect helps the LLM know how invoke the tool. Include 2-3 examlple values as additional last sentence in the parameter description, separated by two line breaks.

### Output schema descriptions
Tools should define a structured content model for tool output, not just string. The structured content should be Json as it works over the mcp protocol. Use Java record with jackson annoations which provide abitity to add schema level descriptions to all nodes in the content model. Take full advantage of this json schema and add a description for every element, attribute, sub-elelment of the response model and then set the tool output schema to that of the json schema definition. Include 2-3 examlple values as additional last sentence in the shcema description when the element has scalar value types, separated by two line breaks.

### Meta descriptions summary
The design goal for each tool is to be encapsulated unto itself and it does not depend on or reference any other tool by name in any of the meta descriptions or code. Rather it's encouraged to reference other general functionality in descriptions for context as that creates a semenatic web across tools but not by tool name, that allows the LLM to reason and activate tools when they are functionally needed.

Research Summary: Consensus on Tool Meta Best Practices

Sources: https://modelcontextprotocol.io/docs/concepts/tools, https://arxiv.org/html/2602.14878v1, https://github.com/modelcontextprotocol/modelcontextprotocol/issues/1382, https://modelcontextprotocol.info/docs/tutorials/writing-effective-tools/, https://www.arsturn.com/blog/maximizing-your-mcp-experience-tips-for-effective-tool-descriptions

### Guidelines

| # | Guideline | Applies to | Source |
|---|-----------|------------|--------|
| G1 | Lead with an imperative verb — one concise sentence for what the tool does | Tool description | MCP Spec, SEP-1382 |
| G2 | High-level purpose only in tool description — avoid parameter names, return-schema fields, implementation internals | Tool description | SEP-1382 |
| G3 | Include activation criteria — "when to use" hint for tool selection | Tool description | arxiv, Arsturn |
| G4 | State key side-effects — read-only vs. mutating, what gets created/changed | Tool description | arxiv |
| G5 | 2–3 sentences for tool description | Tool description | arxiv, SEP-1382 |
| G6 | Consistent voice — imperative-declarative across all tools | Tool description | Arsturn |
| G7 | No parameter names in tool description — those belong in schema descriptions | Tool description | SEP-1382 |
| P1 | Every output field needs a `@JsonPropertyDescription` — LLMs use these to interpret results and reason about next steps | Output params | SEP-1382, Writing Effective Tools |
| P2 | Conditional dependencies must be explicit — "Required when X. Ignored when Y." pattern helps LLMs reason about which params to populate | Input params | Writing Effective Tools |
| P3 | Consistent Required/Optional prefix — start each param description with "Required." or "Optional." for quick LLM scanning | Input params | Arsturn |
| P4 | Avoid prompt-engineering in schema descriptions — descriptions like "this is the most important parameter" are subjective directives, not documentation | Input params | SEP-1382 |
| P5 | Fix typos — LLMs may misinterpret misspelled terms | All | General |
| P6 | Conditionally-required params use "Optional." prefix — JSON Schema `required` only supports unconditional requirements. Params required only under certain conditions must NOT be in `.required()`. Instead, use description prefix "Optional." followed by the conditional: "Required when source='tabular-file'." The `.required()` list and descriptions must agree. | Input params | JSON Schema spec + MCP convention |
| P7 | Description prefix must match `.required()` list — if a param is in `.required()`, its description must start with "Required." If not in `.required()`, it must start with "Optional." even if conditionally required. | Input params | Consistency audit |


