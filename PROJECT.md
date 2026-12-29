# Svigrúm

A lightweight Java port of [Headroom](https://github.com/chopratejas/headroom), the open-source context compression layer for AI agents, restricted to a single agent: **GitHub Copilot CLI**. It runs as a local proxy between Copilot CLI and the model provider, compresses tool outputs, logs, search results and other bulky context before they reach the model, and ships as a single native executable (`svigrum.exe` on Windows) built with GraalVM Native Image.

## Goal

Reproduce Headroom's behaviour for Copilot CLI as faithfully as possible — same features, same algorithms, same defaults — in a small, fast, self-contained Java binary:

- **Faithful**: every ported feature behaves like Headroom's, verified by parity tests against a pinned Headroom version (see Parity strategy).
- **Complete for Copilot CLI**: every Headroom feature that Copilot CLI traffic can reach in Headroom's default Docker image is ported (see Scope).
- **Lightweight**: one executable, no Python runtime, a handful of reviewed dependencies. Like Headroom's Docker image, the ML runtime and model are not bundled: they are downloaded on first use and cached, or provided locally.
- **Fast**: near-instant startup and minimal latency added to each request. A compression proxy that slows the agent down defeats its purpose.
- **Corporate-friendly**: works behind corporate HTTP proxies and TLS-inspecting networks, sends no telemetry, never phones home.

## Scope: what is ported, adapted or left out

**Svigrúm has the features of Headroom that help compression or are useful in the tool itself, sends nothing to other systems, and is independent of the Headroom project.** This rule of the project owner replaces the "Stretch goal" and "Left out" entries below where they disagree; `MILESTONES.md` has the resulting plan.

Headroom supports about twenty agents, several deployment modes and ML-based compressors. Svigrúm's reference is **Headroom's `slim-nonroot` Docker image** (`ghcr.io/headroomlabs-ai/headroom:slim-nonroot`). It has exactly the same features as the default `latest` image — the proxy, MCP tools, SmartCrusher, the text and log compressors, and the local ONNX path for Kompress — on a minimal distroless base (no shell, no package manager), running as a non-root user. It does not include code compression (only in the `code` image tags), image compression, PyTorch, or memory backends. This is the recommended Headroom setup for Copilot CLI in a corporate environment, and Svigrúm reproduces both its features and its security posture. Svigrúm ports everything in that image that Copilot CLI traffic can reach, and drops what only serves other agents.

| Headroom feature | Svigrúm |
|---|---|
| `wrap copilot`, BYOK and `--subscription` modes | **Ported** |
| `copilot-auth login`, token exchange, GitHub Enterprise settings | **Ported** |
| `unwrap copilot` (durable wrapping) | **Ported** |
| `proxy` with `--mode cache` and `--mode token` | **Ported** |
| OpenAI `/v1/chat/completions` and `/v1/responses`, Anthropic `/v1/messages` | **Ported** (the three wire formats Copilot CLI can use) |
| Gemini endpoints | Left out: Copilot CLI does not use them |
| Auth-mode classification (PAYG, OAuth, Subscription) and compression policy | **Ported** |
| CacheAligner, ContentRouter, live-zone-only compression, prefix tracking | **Ported** |
| SmartCrusher (JSON), LogCompressor, SearchCompressor, DiffCompressor, TextCrusher, HTMLExtractor | **Ported** |
| Read lifecycle management (stale and superseded file reads), read-command protection | **Ported** |
| CCR reversible compression, `headroom_retrieve` tool, retrieval endpoints | **Ported** (tool exposed as `headroom_retrieve` for prompt compatibility, see below) |
| MCP server (`compress`, `retrieve`, `stats` tools) | **Ported**, installed into Copilot CLI's MCP configuration |
| Output token reduction (verbosity steering, holdout measurement) | **Ported** |
| `savings`, `output-savings`, `perf`, `doctor` | **Ported** |
| Corporate network settings (CA bundle, TLS strictness, certificate store) | **Ported** |
| Kompress (ML text compression, local ONNX path) | **Ported**: ONNX Runtime and the model are downloaded on first use and cached, as in Headroom's Docker image (see Kompress) |
| CodeCompressor (tree-sitter, AST-aware) | **Stretch goal**: not in Headroom's default image either (only in its `code` tags) |
| Image compression (ML router, OCR) | **Left out**: not in Headroom's default image |
| Kompress PyTorch backend | **Left out**: the ONNX path replaces it, as in Headroom's default image |
| `learn` (mining failed sessions into `AGENTS.md`) | **Stretch goal** |
| `dashboard`, persistent service install (`deploy`, `install apply`) | **Stretch goal** |
| TOIN (Tool Intelligence Network) learning | **Stretch goal**: Headroom runs it read-only for subscription traffic, so leaving it out does not change compression for that mode |
| Cross-agent memory, SharedContext, RTK, `--code-memory`, Claude-specific flags | **Left out**: not applicable to a single Copilot CLI agent |
| Anonymous telemetry beacon, update checks | **Left out on purpose**: no network traffic except to the configured model provider, GitHub authentication endpoints, and the one-time ONNX Runtime and model downloads |

**This table is a starting point, not the final scope.** It was built from Headroom's documentation. Phase 0 replaces it with a complete feature inventory taken from Headroom's source at the pinned version: every code path that Copilot CLI traffic can reach — the Copilot provider and authentication, `wrap` and `unwrap` for Copilot, the proxy, the transforms, CCR, the MCP server and the CLI commands. Rules:

- Every inventory item is ported, unless the project owner explicitly approves its exclusion. Approved exclusions are listed in the README with their reason.
- The port is complete only when every inventory item is either ported and covered by a parity test, or on the approved exclusion list.
- When the pinned Headroom version is upgraded, the inventory is refreshed and new Copilot-relevant features join the backlog.

## Licensing and compliance

- **Headroom is licensed under Apache 2.0.** Svigrúm translates its code and algorithms, which makes it a derivative work. Svigrúm is therefore published under Apache 2.0 as well, keeps Headroom's copyright and license notices, includes a `NOTICE` file crediting Headroom, and marks ported files with a header naming the original source file and the Headroom version they were ported from.
- **The Kompress model** has its own license, published on its Hugging Face model card. Svigrúm downloads it rather than redistributing it, and the README links to that license.
- **Copilot subscription mode relies on GitHub's internal Copilot token-exchange endpoint**, which is not a documented public API. Copilot CLI's BYOK mode (`COPILOT_PROVIDER_BASE_URL` and related variables) is documented and supported by GitHub. Before using subscription mode in a company, check GitHub's terms and the company's policy on routing Copilot traffic through a local proxy. Svigrúm defaults to BYOK and only uses subscription mode when explicitly asked.

## How it works with Copilot CLI

Copilot CLI supports custom model providers through environment variables: `COPILOT_PROVIDER_BASE_URL`, `COPILOT_PROVIDER_TYPE` (`openai`, `azure` or `anthropic`), `COPILOT_PROVIDER_API_KEY`, `COPILOT_PROVIDER_BEARER_TOKEN`, `COPILOT_PROVIDER_WIRE_API`, `COPILOT_MODEL` and others. Svigrúm uses this mechanism, exactly as Headroom does:

1. `svigrum wrap copilot [--subscription] -- <copilot args>` starts a session-scoped proxy on `127.0.0.1:8787` (configurable) and waits until its health check passes.
2. It launches `copilot` as a child process with `COPILOT_PROVIDER_BASE_URL` pointing at the proxy and `COPILOT_PROVIDER_TYPE` set for the chosen upstream, forwarding the remaining arguments (for example `--model`).
3. Copilot CLI sends each request to the proxy. The proxy classifies the request's auth mode, applies the compression policy for that mode, compresses the live zone of the conversation, and forwards the request upstream.
4. Responses stream back to Copilot CLI unchanged, except when the model calls the CCR retrieval tool, which the proxy answers itself (see CCR).
5. When Copilot CLI exits, the proxy shuts down.

**Two upstream modes:**

- **BYOK (default)**: the upstream is the user's own provider (OpenAI, Azure OpenAI, Anthropic or an OpenAI-compatible gateway), set with `--openai-api-url` or the equivalent environment variable. The provider's credentials pass through unchanged.
- **Subscription** (`--subscription`): the upstream is GitHub Copilot's hosted API. The user logs in once with `svigrum copilot-auth login` (OAuth device flow). On each request, the proxy exchanges the stored token for a short-lived Copilot API token, caches it until shortly before expiry, and sets the authorization headers Copilot's API requires. At launch, Svigrúm prints the upstream as `COPILOT_PROVIDER_API_URL=...`, as Headroom does. GitHub Enterprise Server and custom-domain deployments are supported through the same settings as Headroom (`GITHUB_COPILOT_ENTERPRISE_DOMAIN`, `GITHUB_COPILOT_ENTERPRISE_URL`, `GITHUB_COPILOT_API_URL`; the URL wins when both are set). Explicit tokens for CI (`GITHUB_COPILOT_TOKEN`, `GITHUB_COPILOT_GITHUB_TOKEN`) and the token-exchange switch (`GITHUB_COPILOT_USE_TOKEN_EXCHANGE`) are honoured too.

The exact OAuth client, scopes, endpoints, headers and token fields are ported from Headroom's `copilot_auth.py` and Copilot provider at the pinned version, not reinvented.

## Compression pipeline

Ported from Headroom's transform pipeline, in the same order and with the same defaults.

### Auth modes and compression policy
- Each request is classified as **PAYG**, **OAuth** or **Subscription**, with Headroom's precedence: User-Agent prefixes first (including `github-copilot/`), then token prefixes (`sk-` and similar as PAYG), then JWT-shaped bearer tokens and non-bearer schemes as OAuth.
- Each mode maps to a `CompressionPolicy`: how much lossy compression is allowed (`max_lossy_ratio`), live-zone-only mutation, and related switches. Subscription traffic is conservative and prioritises provider cache stability. Headroom's documentation describes OAuth and Subscription as lossless-only, while its source defines numeric lossy ratios per mode; the policy constants are ported exactly from `compression_policy.py` at the pinned version, and the parity tests decide.
- **Stealth behaviour for subscription traffic**: the proxy preserves `accept-encoding` and injects no extra headers. Compressed upstream responses are passed through as bytes and only decoded when the proxy must inspect them (CCR tool calls).

### Live zone and prefix stability
- Only the **live zone** — the newest, not yet cached part of the conversation — is compressed. The frozen prefix, which the provider has already cached, is never modified, so prompt caching keeps working.
- A prefix tracker determines how much of the conversation is already cached, and compression runs only when the token savings outweigh the cost of breaking the cache.
- **Read protection**: outputs of read commands (`cat`, `head`, `tail` and similar) are protected from lossy compression, because the agent needs exact bytes to edit files. Lockfiles stay compressible.
- **Read lifecycle**: an earlier read of a file that was later edited (stale) or read again (superseded) is replaced by a compact CCR marker. The latest read of an unedited file is kept.
- **Circuit breaker**: after repeated compression failures, the pipeline passes requests through untouched for a cool-down period. A failure in compression never fails the request.

### CacheAligner
Detector-only, as in Headroom: it flags volatile content (timestamps, IDs) in the system prompt that would break provider prefix caching, and reports it. It never rewrites the prompt.

### ContentRouter
Detects the type of each live-zone content block and dispatches it to a compressor. Routing markers follow Headroom's `router:<role>:<type>` format, so every decision can be audited.

| Detected type | Compressor | Behaviour |
|---|---|---|
| JSON arrays and objects | **SmartCrusher** | Lossless first: tabular arrays become compact `csv-schema` or `markdown-kv` text when that saves at least `lossless_min_savings_ratio` (default 0.15). Otherwise, if policy allows, lossy sampling with the strategy matching the data: TopN (score fields), TimeSeries (change points), ClusterSample (redundant items), SmartSample (fallback: first and last items plus outliers). Items with error keywords and structural outliers (beyond 2σ, rare categories) are always kept. Field roles (identifiers, scores, errors) are inferred from value statistics, not field names. Dropped items go to CCR, replaced by a marker. Nested documents are walked by a DocumentCompactor that keeps their shape. |
| Build and test logs | **LogCompressor** | Keeps errors, failures, exceptions, warnings, full stack traces, summaries and section headers. Drops repetitive success lines and repeated patterns, replaced by `[N lines omitted]` markers with a per-level breakdown. |
| grep and ripgrep output | **SearchCompressor** | Keeps exact query matches, the most relevant matches by BM25, file diversity, and the first and last matches, within per-file and total limits. |
| Unified diffs | **DiffCompressor** | Keeps changed hunks with enough context; drops unchanged content. |
| HTML | **HTMLExtractor** | Strips markup and keeps readable content. |
| Plain text | **Kompress**, with **TextCrusher** as fallback | Kompress for ordinary prose when policy allows and the model is available; blocks under its `min_input_words` floor pass through unchanged. TextCrusher (extractive: keeps the most relevant sentences verbatim, plus headers and structure, `target_ratio` default 0.5) handles text too large for Kompress's size gate, and all prose when Kompress is unavailable — the same routing as Headroom. |
| Source code | Passed through | AST-aware compression is a stretch goal (see Scope). |

SmartCrusher's core is written in Rust in Headroom (`crates/headroom-core`); it is ported from that Rust source, not from the Python wrapper.

### Kompress

Kompress is Headroom's ML text compressor: a Hugging Face model (Kompress-v2-base) trained on agentic traces, which decides which tokens of a text can be dropped. Headroom's default Docker image runs it through ONNX Runtime, fetching the runtime and the model on first use. Svigrúm does the same:

- **ONNX Runtime** is loaded at run time as a shared library (`.dll`, `.dylib` or `.so`), not linked into the executable. It is called through the FFM API, which GraalVM Native Image supports for downcalls; the official ONNX Runtime Java binding (JNI) is the fallback if FFM proves impractical in the native image. Phase 0 includes a spike to decide.
- **The model** is downloaded from Hugging Face on first use and cached under the user's Svigrúm directory, with its checksum verified.
- **The tokenizer**: the model's tokenizer (`tokenizer.json`) is implemented in Java, with tests comparing its token IDs with the reference tokenizer on a text corpus.
- **Inference** runs on the CPU, with the same thresholds and gates as Headroom (`min_input_words` floor, size gate with TextCrusher fallback).
- **Policy**: Kompress is lossy, so it only runs when the request's compression policy allows lossy compression. Headroom's documentation describes subscription traffic as lossless-only, which would mean Kompress does not run for Copilot subscription sessions; the ported policy constants decide, and the parity tests confirm.
- **Offline and corporate settings**, mirroring Headroom's: pre-provisioned runtime library path (`ORT_DYLIB_PATH`) or system library (`ORT_STRATEGY=system`), offline mode for the model (`HF_HUB_OFFLINE`), and a custom download host (`HF_ENDPOINT`) for an internal mirror. If neither the runtime nor the model can be obtained, Svigrúm logs it once, routes prose to TextCrusher, and keeps working.
- **No download at all unless needed**: Kompress is off by default (`SVIGRUM_KOMPRESS=1` turns it on), and nothing is fetched until the first request that would use it.

### CCR: reversible compression
- Every lossy compression stores the original content in a local store, keyed by a short SHA-256-based hash, with a default time-to-live of 30 minutes.
- The compressed content carries a marker with the hash, in Headroom's exact format, so the model knows more data is available.
- The proxy injects a retrieval tool into the request's `tools` (OpenAI function or Anthropic tool format). It keeps Headroom's tool name and schema, since the marker text and tool description were tuned for models to use them.
- When the model calls the tool, the proxy executes the retrieval itself, sends a follow-up request upstream with the tool result, and streams the final answer back. By default, the intermediate retrieval call is stripped from what Copilot CLI sees. This works for streaming responses too: the proxy parses the server-sent event stream on the fly, and only holds back output once a retrieval tool call starts.
- Retrieval endpoints for debugging: `POST /v1/retrieve`, `GET /v1/retrieve/{hash}`, `GET /v1/retrieve/stats`. A miss returns Headroom's recovery message, including age and TTL for expired entries.
- **Storage**: in memory by default, since a wrapped proxy lives for one Copilot CLI session and entries expire after 30 minutes. Optional persistence to a local file for a long-running proxy. Headroom's proxy uses SQLite; Svigrúm avoids a native SQLite driver to keep the native image simple.

### Output token reduction
- **Verbosity steering** (off by default, enabled with an environment variable mirroring `HEADROOM_OUTPUT_SHAPER=1`): appends a short terseness note at the end of the system prompt, after the cached prefix, so caching still works. The verbosity level can be pinned.
- **Holdout measurement** (mirroring `HEADROOM_OUTPUT_HOLDOUT`): a fraction of conversations is left unshaped as a control group, so `output-savings` reports measured savings with a confidence interval rather than a guess.

### Token counting
OpenAI-family models use the tiktoken encodings (`o200k_base`, `cl100k_base`) through JTokkit, a pure-Java implementation. Anthropic models use the same estimation approach as Headroom.

## CLI

All commands mirror Headroom's names and options where they apply to Copilot CLI.

| Command | Purpose |
|---|---|
| `svigrum wrap copilot [--subscription] [--port] [--mode cache\|token] [--openai-api-url URL] -- <copilot args>` | Start a session proxy and launch Copilot CLI through it |
| `svigrum unwrap copilot` | Remove durable wrapping (shell profile or user environment block, marker-delimited, as in Headroom) |
| `svigrum proxy [--port] [--mode cache\|token]` | Run the proxy on its own, for manual Copilot CLI configuration |
| `svigrum copilot-auth login \| status \| logout` | Manage the Copilot subscription login |
| `svigrum mcp serve` / `svigrum mcp install` | Run the MCP server over stdio / register it in Copilot CLI's MCP configuration |
| `svigrum savings` / `svigrum output-savings` | Input and output token savings, per session and overall |
| `svigrum perf` | Latency added by compression, per compressor (p50, p95, p99) |
| `svigrum doctor [--network]` | Check configuration, Copilot CLI installation, login, certificates and connectivity to the upstream |

The proxy also exposes `GET /health`, `GET /stats` and `POST /admin/runtime-env`, which `wrap` uses to push settings into an already running proxy, as Headroom does.

## Configuration

- Environment variables use the `SVIGRUM_` prefix. For easy migration, each one also accepts its Headroom name (for example `HEADROOM_CA_BUNDLE`) as a fallback. A mapping table lives in the README.
- Copilot CLI and GitHub variables (`COPILOT_*`, `GITHUB_COPILOT_*`) keep their exact names.
- An optional config file in the user's home directory holds defaults; environment variables override it, and command-line options override both.
- **Corporate networks**:
  - Standard proxy variables (`HTTPS_PROXY`, `HTTP_PROXY`, `NO_PROXY`) are honoured for all upstream traffic.
  - A custom CA bundle in PEM format (mirroring `HEADROOM_CA_BUNDLE`) is added to the trusted certificates, for TLS-inspecting corporate proxies.
  - The operating system's certificate store can be used where the native image supports it, with the PEM bundle as the reliable fallback.
  - Certificates are always checked. `HEADROOM_TLS_STRICT=0` needs no equivalent (see `MILESTONES.md`).
  - The ONNX Runtime and model downloads go through the same proxy and certificate settings, and both can be pre-provisioned for networks that block them (see Kompress).

### Security defaults

The same posture as the recommended Headroom setup, built in rather than left to configuration:

- **Loopback only**: the proxy listens on `127.0.0.1` by default, so it is reachable only from the user's machine — it carries source code and credentials. Listening on another address requires an explicit `--host` option and logs a warning at every start.
- **No elevated rights**: Svigrúm never needs administrator or root rights, for running, wrapping, logging in or installing its MCP server. It writes only to the user's own Svigrúm directory and to the Copilot CLI configuration files it manages.
- **No telemetry**: nothing equivalent to Headroom's beacon exists, so there is no setting to forget (with Headroom, `HEADROOM_TELEMETRY=off` is required to disable it).
- **Strict TLS by default**, with corporate certificates added through the CA bundle setting rather than by disabling verification.
- **Secrets stay local**: the Copilot login token file is readable only by its owner; tokens, API keys and request bodies are never logged.
- **Pinned and verifiable releases**: each release publishes checksums for the executables and the container image digest, so a company can pin an exact build.

## Host language and native build

**Java 25** (LTS), compiled to a native executable with **GraalVM Native Image** (GraalVM for JDK 25).

- **`com.sun.net.httpserver.HttpServer`** with a virtual-thread executor for the proxy, and **`java.net.http.HttpClient`** for upstream calls with streaming bodies. Both are part of the JDK and work in native images.
- **Records and sealed interfaces**: messages, content blocks, detected content types, policies, compression results.
- **Pattern matching for switch**: routing, wire-format conversion, auth-mode classification.
- **Scoped values**: per-request context (auth mode, policy, session) through the pipeline.
- **No reflection in Svigrúm's own code**, so the native image needs little configuration. JSON is processed with Jackson's streaming core, not data binding.

**Native build:**
- GraalVM Native Build Tools Maven plugin, in a `native` profile: `mvn -Pnative package` produces `svigrum.exe` on Windows, and `svigrum` on macOS and Linux.
- **Windows requirements**: GraalVM for JDK 25, plus Visual Studio Build Tools 2022 (17.6 or later) with "Desktop development with C++" and the Windows 11 SDK. Native Image detects the Visual Studio installation automatically in PowerShell and Command Prompt.
- Native Image cannot cross-compile: each platform's binary is built on that platform. CI builds all three on Windows, macOS and Linux runners from the first week, so native-image problems are caught immediately rather than at the end.
- Reachability metadata is generated by running the test suite under the GraalVM tracing agent, then reviewed and committed.
- Every release runs the full end-to-end suite against the native binaries, not only the JVM build.

**Container image (optional)**, mirroring Headroom's `slim-nonroot`:
- The Linux native executable on a distroless base image: no shell, no package manager, a non-root user.
- Corporate certificates are supplied as a mounted PEM file through the CA bundle setting, since nothing can be installed inside the image.
- Published with a fixed version tag and digest; examples always pin one of them.
- Run the same way as the Headroom reference setup below, with the published port bound to `127.0.0.1` on the host.

### Reference setup: Headroom in Docker

The Headroom configuration that Svigrúm replaces, and the one used to capture request-level parity data:

```bash
docker run -d --name headroom \
  -p 127.0.0.1:8787:8787 \
  -e HEADROOM_HOST=0.0.0.0 \
  -e HEADROOM_TELEMETRY=off \
  -e HEADROOM_CA_BUNDLE=/certs/corporate-ca.pem \
  -v ~/certs:/certs:ro \
  ghcr.io/headroomlabs-ai/headroom:slim-nonroot \
  --host 0.0.0.0 --port 8787
```

- `-p 127.0.0.1:8787:8787`: the proxy is reachable only from the local machine. Inside the container it must listen on all interfaces (`HEADROOM_HOST=0.0.0.0` and `--host 0.0.0.0`) for Docker's port mapping to reach it.
- `HEADROOM_TELEMETRY=off`: disables Headroom's anonymous beacon, which is on by default.
- `HEADROOM_CA_BUNDLE` with a read-only mounted certificate file: trusts the company's TLS-inspecting proxy, since certificates cannot be installed inside a distroless image.
- For real use, replace the `slim-nonroot` tag with a pinned version or image digest.
- If debugging inside the container is needed, the `nonroot` tag has the same features on a Debian base with a shell.

**Performance targets** (measured and published in the README):
- Startup to proxy-ready: under 100 ms for the native executable.
- Latency added per request, excluding the upstream: p50 under 5 ms on typical Copilot CLI traffic, p99 under 50 ms (Headroom's own stated p99 budget).
- Memory: under 150 MB resident during a normal session.
- Streaming: first byte forwarded to Copilot CLI within 1 ms of arriving from upstream; responses are never buffered whole.

## Architecture

- `svigrum-core`: shared domain types, configuration loading, exceptions, logging setup.
- `svigrum-messages`: the conversation model, and readers and writers for the three wire formats (OpenAI chat completions, OpenAI responses, Anthropic messages), streaming-capable.
- `svigrum-tokens`: token counting.
- `svigrum-policy`: auth-mode classification and compression policies.
- `svigrum-transforms`: pipeline, prefix tracking, live zone, read lifecycle, CacheAligner, ContentRouter and its detectors, circuit breaker.
- `svigrum-compressors`: SmartCrusher, LogCompressor, SearchCompressor, DiffCompressor, TextCrusher, HTMLExtractor.
- `svigrum-kompress`: ONNX Runtime loading over FFM, model download and cache, tokenizer, inference, gates.
- `svigrum-ccr`: store, markers, tool injection, response handling, retrieval endpoints.
- `svigrum-proxy`: HTTP server, routes, upstream client, server-sent event streaming, stealth header handling, corporate network settings, admin endpoints.
- `svigrum-copilot`: `wrap` and `unwrap`, child process launch and environment, `copilot-auth` device flow, token storage, token exchange and refresh, enterprise settings.
- `svigrum-mcp`: MCP server over stdio and its installation into Copilot CLI's configuration.
- `svigrum-metrics`: savings, output savings with holdout, latency statistics.
- `svigrum-cli`: picocli commands.
- `svigrum-parity`: parity test corpus and harness (test-only module).
- `svigrum-testkit`: fake model provider, fake agent and fake GitHub, plus fixture tool outputs (test-only module).
- `svigrum-e2e`: end-to-end scenarios, runnable against the JVM build or a native executable (test-only module).

Dependency direction: `cli` and `copilot` → `proxy` → `ccr` and `transforms` → `compressors` → `messages`, `tokens`, `policy` → `core`. Compressors are pure functions over text and JSON, with no I/O, so they can be tested in isolation and compared directly with Headroom's.

## Parity strategy

"Behaves like Headroom" is verified, not assumed:

- **Pinned upstream version**: Svigrúm ports one specific Headroom release. The README records its version, source commit, and the digest of the matching `slim-nonroot` image. The golden corpus is generated with the same version installed from PyPI, and request-level captures go through that exact image. Upgrading means re-running parity and porting the differences.
- **Feature inventory**: the complete list of Copilot-relevant features from the source (see Scope) is kept in the repository, each item linked to its Headroom source file, its Svigrúm module and its parity tests. It is the checklist for "done".
- **Compressor golden corpus**: a script (run outside the Maven build, with Headroom installed in a Python virtual environment) feeds a corpus of real tool outputs — JSON API responses, build and test logs, grep results, diffs, HTML, prose — through Headroom's compressors and stores the outputs. Svigrúm's compressors must produce byte-identical output for deterministic transforms. Any intended difference is listed explicitly with its reason.
- **Request-level corpus**: Copilot CLI requests are captured by running Copilot CLI in BYOK mode through Headroom's proxy against the fake model provider described below — no Copilot subscription needed. Each request is stored with Headroom's forwarded version, and Svigrúm must forward the same body for the same input and auth mode.
- **Policy and classification tables**: every auth-mode rule and policy constant is tested against the values in Headroom's source.
- **End to end**: see the next section.

## End-to-end testing without a Copilot subscription

No paid Copilot subscription is needed to test Svigrúm end to end. Every external party — the agent, the model provider and GitHub — is replaced by a fake that Svigrúm cannot tell apart from the real one, and the real Copilot CLI can still be used in its free BYOK mode.

### The test kit (`svigrum-testkit`)

Three fakes, each a small HTTP server or client built on the JDK, started in-process by the tests on random free ports.

**1. Fake model provider** — plays the LLM.
- Speaks the three wire formats Svigrúm supports: OpenAI chat completions, OpenAI responses and Anthropic messages, both streaming (server-sent events) and non-streaming.
- **Records every request it receives**, exactly as forwarded by Svigrúm, so tests can assert on what reached the model: compressed content, CCR markers, injected retrieval tool, untouched frozen prefix, headers.
- **Answers from a script**: each test declares the turns the "model" plays, for example:
  - reply with text;
  - call a tool (`read_file`, `shell`, `grep`) with given arguments;
  - when the request contains a CCR marker, call the retrieval tool with that marker's hash, then answer once the full content comes back;
  - return an error (429 rate limit, 500, malformed JSON), stream slowly, stop mid-stream, or send a gzip-encoded response.
- **Rule-based mode** for longer sessions: instead of a fixed script, rules such as "if the last message is a tool result, call the next tool from the scenario; otherwise answer". This lets one scenario drive dozens of turns.

**2. Fake agent** — plays Copilot CLI.
- An agent loop in Java that sends requests shaped like Copilot CLI's: the same headers (including a `github-copilot/` User-Agent, so auth-mode classification sees subscription traffic), a system prompt, a tool list, and streaming enabled.
- When the model calls a tool, the fake agent "executes" it by returning **canned tool outputs from fixture files**: large JSON API responses, build and test logs with failures buried in thousands of passing lines, long grep results, diffs, HTML pages, and file reads.
- It appends each assistant message and tool result to the conversation and sends the next request, exactly as a real agent does. Multi-turn sessions therefore exercise everything that only appears over time: the growing frozen prefix, live-zone compression, stale and superseded file reads, CCR retrieval, and token savings across the session.
- Request shapes come from captured Copilot CLI traffic (see below), so the fake agent stays realistic. When Copilot CLI changes its request format, the captures are refreshed and the fake agent updated.

**3. Fake GitHub** — plays GitHub's authentication endpoints for subscription mode.
- The OAuth device flow: device code, user code, polling with `authorization_pending`, `slow_down`, success, expiry and denial.
- The Copilot token exchange: returns short-lived tokens with an expiry time and an API endpoint pointing at the fake model provider, so a full subscription-mode session runs without any real account.
- Scriptable failures: revoked token, exchange refused, expired token during a session, enterprise host.
- Svigrúm's GitHub and Copilot endpoints are configurable (the same enterprise settings used for GitHub Enterprise Server), which is how tests point it at the fake.

### Scenarios

Each scenario is a fake-agent session against the fake model provider, with assertions on the recorded requests and on Svigrúm's statistics:

| Scenario | What it proves |
|---|---|
| Debug a failing build: the agent reads a 5,000-line test log, then a source file, then edits it | LogCompressor keeps every failure and stack trace; the file read is protected from lossy compression |
| Explore an API: the agent calls a tool returning a 2,000-item JSON array | SmartCrusher compresses it; error items and outliers survive; a CCR marker appears |
| The model needs the dropped data | The fake model calls the retrieval tool; Svigrúm answers it, re-sends upstream, and the fake agent never sees the retrieval call |
| Read, edit, read again | The first read becomes stale and is replaced by a CCR marker; the latest read is kept intact |
| A 30-turn session | Each request's frozen prefix is byte-identical to the previous request's; compression only touches the new turns |
| Subscription mode from login to answer | Device flow, token exchange, token refresh mid-session, stealth headers preserved |
| Upstream failures | Errors and broken streams reach the agent unchanged; Svigrúm never crashes or hangs |
| Compressor crash (injected) | The original request is forwarded unchanged; the circuit breaker opens after repeated failures |
| Wire formats | The same scenario passes in chat completions, responses and Anthropic messages formats, streaming and not |

Each scenario runs twice: once against the JVM build in `mvn verify`, and once against the native executable in CI on Windows, macOS and Linux.

### The real Copilot CLI, without a subscription

Copilot CLI can run in BYOK mode with only environment variables — according to GitHub's and provider documentation, this mode needs no GitHub sign-in — and `COPILOT_OFFLINE=true` stops it from contacting GitHub's servers. That gives two more test levels, both free:

- **Smoke tests with the real CLI**: a script installs Copilot CLI, then runs `svigrum wrap copilot -- -p "<task>"` in non-interactive mode, with Svigrúm's upstream set to the fake model provider. The fake model returns scripted answers and tool calls, and the real CLI executes the tools in a temporary directory. This checks that the real client accepts everything Svigrúm sends back, which the fake agent alone cannot prove. These tests need Node.js and network access to install the CLI, so they run in a separate CI job, not in `mvn verify`.
- **Capturing realistic traffic**: the same setup, with Svigrúm in pure passthrough mode and recording enabled, captures the real CLI's request shapes — headers, system prompt, tool definitions, streaming options. These captures feed the fake agent and the request-level parity corpus. Because they contain GitHub's own system prompt and tool descriptions, they are kept in a local, gitignored folder; the repository contains only synthetic fixtures derived from them.
- **Manual testing with a real model**: for exploratory use, the upstream can be a local model served by Ollama, which Copilot CLI supports in BYOK mode. Fully local, free, and the closest thing to real usage without a subscription. The model must support tool calling.

Subscription mode itself can only be tested against the fake GitHub. Its first run against the real service is a manual check for whoever has a subscription, and the README says so.

## Phases

### Phase 0: Parity baseline (week 1)
- Pin the Headroom version and map every Python and Rust source file to a Svigrúm module.
- Build the complete feature inventory from the source and get every proposed exclusion approved.
- Spike: load ONNX Runtime through FFM inside a native executable on Windows, and run one Kompress inference.
- Build the compressor golden corpus.
- Build the fake model provider and a first version of the fake agent; capture real Copilot CLI request shapes in BYOK mode against the fake model provider, and the request-level corpus through Headroom.
- Set up the Maven build, CI on Windows, macOS and Linux, and a "hello world" native executable on all three.

### Phase 1: Transparent proxy (weeks 2–3)
- The three wire formats, streaming passthrough, health and stats endpoints.
- Auth-mode classification, stealth header handling, corporate network settings.
- `wrap copilot` in BYOK mode, `proxy`, `doctor`.
- Milestone: the fake agent's scenarios and a real Copilot CLI smoke test (BYOK mode, fake model provider) pass through the native `svigrum.exe` with no compression, and no added latency is noticeable.

### Phase 2: Copilot subscription (week 4)
- The fake GitHub: device flow and token exchange.
- `copilot-auth login`, `status`, `logout`, secure token file storage.
- Token exchange, caching and refresh; enterprise settings; `wrap copilot --subscription`.
- Durable wrapping and `unwrap copilot`.

### Phase 3: Pipeline and lossless compression (weeks 5–6)
- Message model, token counting, compression policies.
- Prefix tracking, live zone, CacheAligner, ContentRouter detection and routing markers, circuit breaker.
- SmartCrusher's lossless path, read protection.
- Parity tests green for everything in this phase.

### Phase 4: Lossy compression and CCR (weeks 7–9)
- SmartCrusher's lossy strategies, constraints and DocumentCompactor.
- LogCompressor, SearchCompressor, DiffCompressor, TextCrusher, HTMLExtractor.
- CCR store, markers, tool injection, retrieval handling for streaming and non-streaming responses, retrieval endpoints.
- Read lifecycle management.

### Phase 5: Kompress (weeks 10–11)
- ONNX Runtime loading, model download and cache, offline and pre-provisioned modes.
- Tokenizer, with token-ID parity against the reference tokenizer.
- Inference and routing gates; parity of Kompress output with Headroom's on the golden corpus.
- Latency of Kompress measured on CPU and published.

### Phase 6: Tools and measurement (week 12)
- MCP server and `mcp install` for Copilot CLI.
- Output token reduction with holdout measurement.
- `savings`, `output-savings`, `perf`, admin runtime-env endpoint.
- Performance targets measured on native binaries and published.

### Phase 7: Stretch goals
- CodeCompressor with tree-sitter (through the official Java bindings over FFM, if they work in native images).
- `learn` for Copilot CLI sessions, writing to `AGENTS.md`.
- `dashboard` and a persistent background service.
- Storing the Copilot login in the macOS Keychain and Windows Credential Manager instead of a file.
- A local, read-only TOIN.

## Testing

- **Parity tests** as described in Parity strategy: the main correctness check. For Kompress, outputs are compared with Headroom's on the same inputs, model version and runtime version.
- **Kompress availability tests**: runtime or model missing, download blocked, corrupted cache, offline mode — prose must fall back to TextCrusher and requests must never fail.
- **End-to-end scenarios** with the fake agent, fake model provider and fake GitHub, as described in End-to-end testing without a Copilot subscription.
- **Streaming tests**: server-sent event streams split at random byte boundaries, interleaved tool-call deltas, gzip-encoded upstream responses, a client disconnecting mid-stream, an upstream failing mid-stream.
- **CCR tests**: a retrieval round trip in each wire format, streaming and not; expired and missing hashes; several retrievals in one turn; the stripped response containing no trace of the retrieval call.
- **Safety tests**: compression never changes the frozen prefix; protected read outputs are never lossy-compressed; a compressor exception results in the original request being forwarded unchanged.
- **Auth tests**: login flow against a fake GitHub endpoint, token refresh before expiry, expired and revoked tokens, enterprise URL precedence.
- **Native tests**: the end-to-end suite runs against the native executable on each platform in CI.
- **Error paths**: malformed request JSON, unknown wire format, upstream timeouts and 4xx/5xx errors (passed through unchanged to Copilot CLI), port already in use, Copilot CLI not installed, missing login, invalid CA bundle.

## Working with Claude Code

- **Point Claude at the Headroom source for every module.** The goal is a faithful translation: give it the exact Python or Rust file being ported, and require each port to pass its parity tests before moving on.
- **Write the parity corpus generator and harness yourself.** It is the one piece that decides whether the port is correct, so it should not be generated by the same tool that writes the port.
- **Write the end-to-end scenarios yourself**, at least their assertions: what must reach the model, and what the agent must see. Claude can build the fakes; the scenarios are your specification of correct behaviour.
- **Port one compressor per session**, with Headroom's file open alongside Svigrúm's, and review every constant and threshold.
- **Keep a list of intended differences** (left-out features, storage choice, environment variable prefix) in the README, each with its reason.

## Tooling & conventions

- **Build tool**: Maven, with a `native` profile for GraalVM Native Image.
- **Code formatting**: Google Java Format, enforced (e.g. `fmt-maven-plugin`), run in CI and as a pre-commit hook.
- **Git hooks**:
  - `commit-msg` hook rejecting any commit message that mentions an AI assistant (Claude, Copilot, ChatGPT, etc.).
  - Commit messages follow Conventional Commits style: prefix (`feat`, `fix`, `chore`, `refactor`, `docs`, `test`, ...), short subject, max 3 lines total.
  - `pre-commit` hook running `mvn verify` (build + tests) and blocking the commit on failure.
- **Code style**: clean, self-documenting code (clear names, small methods) preferred over Javadoc/comments. Add a comment only where logic is genuinely complex or non-obvious (e.g. statistical thresholds, streaming state machines, cache-prefix rules), and always reference the Headroom source a ported rule comes from. Applies to test code as well as production code.
- **Naming convention**: standard Java `camelCase` for all regular methods. Only test methods annotated `@Test` use `snake_case`, for readable test names. Enforced via a Checkstyle `MethodName` rule scoped to `@Test`-annotated methods, not Google Java Format.
- **Test coverage**: tests must cover both normal/happy paths and exception/error paths (see Testing), not just the success case.
- **Error types**: Svigrúm-specific failures use dedicated unchecked exception types in `svigrum-core` (e.g. `SvigrumConfigException`, `SvigrumAuthException`, `SvigrumUpstreamException`, `SvigrumCompressionException`, `SvigrumWireFormatException`), all extending `RuntimeException`. No checked exceptions anywhere in the project. Compression errors are always caught by the pipeline and never reach Copilot CLI.
- **Immutability**: immutable data structures (records, `List.of`/unmodifiable collections) preferred wherever feasible: messages, policies, configuration, compression results. Each transform returns a new conversation instead of mutating the input. Deliberate exceptions: the CCR store and metrics counters, each owned by one component and thread-safe.
- **References**: use `final` for variables, fields, and parameters wherever possible.
- **Dependencies**: as few as possible, each reviewed before adoption, enforced by `maven-enforcer-plugin` with an explicit allow list:
  - `picocli` (with its annotation processor, which generates native-image configuration),
  - `jackson-core` (streaming JSON only, no data binding),
  - `jtokkit` (token counting).
  
  Everything else uses the JDK. ONNX Runtime is not a Maven dependency: its shared library is loaded at run time (see Kompress). If the JNI fallback is chosen instead, its Java binding joins the allow list. No Lombok. Test scope only: JUnit 5 and AssertJ.
- **Logging**: the JDK's `System.Logger`, configured once in `svigrum-core`, so the native image needs no logging framework. Request bodies, tokens and API keys are never logged at any level; a debug mode logs request sizes, routing decisions and savings only.
- **Project structure**: multi-module Maven project, as listed in Architecture.
- **Repo hygiene**: commit only essential source code, config files, scripts and native-image metadata. No captured sessions containing real code or secrets, no generated reports or ad-hoc markdown files, except `CLAUDE.md`, `README.md` and `NOTICE`. A `claudedocs/` folder is gitignored.

## Naming

Norse/Viking naming line, consistent with the other projects. *Svigrúm* is the Icelandic word for "leeway" or "room to manoeuvre" — literally, headroom. It names exactly what the tool gives Copilot CLI: more room in its context window.
