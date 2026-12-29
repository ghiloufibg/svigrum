# Milestones

Delivery plan for the project described in `PROJECT.md`. Each milestone ends with something that can be demonstrated, and is done only when every line of its exit gate is true. There are no dates: the spec's 12-week schedule predates the source review below, and M0's inventory is what makes an estimate possible.

**The rule for every decision, set by the project owner: Svigrúm covers everything Headroom covers for Copilot CLI.** What the reference image does for Copilot CLI is ported, with the same defaults, and only what it does not do for Copilot CLI is left out. The rule overrides the decisions below and `PROJECT.md` where they disagree.

Two things stay different unless the owner says otherwise: nothing is reported to Headroom's makers, and protections are never weaker than Headroom's.

Tasks marked **(owner)** are written or decided by the project owner, not by Claude.

| | Milestone | What you can do at the end | Needs |
|---|---|---|---|
| M0 | Baseline and scope | Know exactly what will be ported | - |
| M1 | Native skeleton | Run a native executable on three systems, with ONNX proven or ruled out | M0 pin |
| M2 | Test kit and parity corpus | Test everything without a subscription | M0, M1 |
| M3 | Transparent proxy | **Use Svigrúm daily in BYOK mode**, with no compression | M2 |
| M4 | Subscription mode | Use it with a Copilot seat | M3 |
| M5 | Pipeline and lossless compression | Save tokens with no information loss | M3 |
| M6 | CCR retrieval loop | Drop content safely, because the model can get it back | M5 |
| M7 | Lossy compressors | **Reach most of Headroom's savings** | M6 |
| M8 | ML detection and Kompress | Compress prose as Headroom does | M1 spike, M7 |
| M9 | MCP and measurement | See and prove the savings | M6 |
| M10 | Release preparation | Build, check and publish a pinned release | M0 to M9 |
| M11 | Same behaviour | Get Headroom's defaults and settings in the proxy | M10 |
| M12 | Costs and dashboard | See savings in money, budgets and quota | M11 |
| M13 | Durable setup | Use the plain `copilot` command, always through Svigrúm | M11 |
| M14 | Memory and learning | Keep knowledge between sessions | M11 |
| M15 | Other backends | Use the models of other providers and clouds | M11 |
| M16 | Release 1.0 | Hand a complete build to a company | all |

M4 can run in parallel with M5 to M7. M9 can run in parallel with M7 and M8.

## Corrections to the spec

Found by reading Headroom **v0.46.0** (commit `af9f752c802aa9f249aa5be89e10f3f6bccb5623`, 9 December 2026), the pinned version (D1). File paths are Headroom's.

| `PROJECT.md` says | The source says | Effect on the plan |
|---|---|---|
| ONNX Runtime is only needed for Kompress | Content detection also uses it: Google's Magika model is the first detector on Linux and macOS (`transforms/detection.rs`). On Windows the default is a pure-Python regex detector, which is also the fallback elsewhere (`content_router.py`, `_resolve_detect_backend`) | Port the regex detector in M5 and Magika in M8. Record the corpus with both `HEADROOM_DETECT_BACKEND` values |
| `max_lossy_ratio` may stop lossy compression for subscription traffic | The constants exist (0.45 PAYG and OAuth, 0.25 subscription), but no compressor reads them. The source comments call them "plumbed-but-unconsumed" | Port the constants without enforcing them. Do not assume subscription traffic is lossless-only |
| BYOK is the default; subscription only on request | Without a provider key but with a GitHub login, `wrap copilot` silently switches to a **native** mode that redirects the CLI with `COPILOT_API_URL` instead of the BYOK variables. `--native` forces it | Native mode is missing from the spec. See D2 |
| `unwrap copilot` removes a marker-delimited profile block | In v0.46.0 the command only stops the local proxy (`cli/wrap.py`). Durable setup belongs to the install commands | Port the small command. Durable setup comes after 1.0 (D3) |
| `mcp install` for Copilot CLI is ported | Headroom's `mcp_registry` has no Copilot entry | New feature with no parity reference: specify it ourselves (M9) |
| HTMLExtractor is ported | It wraps the Python library `trafilatura`, which is only in the `html` extra. The `slim-nonroot` image is built with `proxy,bedrock,redis`, so there HTML should pass through unchanged. Confirm in the image | Passed through (D4). Porting `trafilatura` would be a large project of its own |
| Copilot CLI sends a `github-copilot/` User-Agent, so its traffic counts as subscription | Copilot CLI 1.0.129 sends `copilot-agent-runtime/1.0.129` in own-key mode, which no Headroom rule matches. The token then decides: an `sk-` key is PAYG, so the aggressive policy applies | The fake agent and request corpus must use the real User-Agent as well as the documented one. `--subscription` sends the same User-Agent, so Headroom applies the aggressive policy there too |
| - | Headroom labels any unidentified caller of `/v1/responses` as Codex (`x-client: codex`), and the real User-Agent is unidentified | Do not send that header upstream. Look for Codex-only behaviour in the request-level corpus |
| Seven content types | The router also has tabular, structured config, mixed content and JSON minifier strategies, plus lossless folds that run first | Added to M5 and M7 |
| - | The model files are large: the preferred int8 Kompress model is 261 MB | Show download progress and never block a request on it (M8) |
| TextCrusher is the fallback of Kompress | It is behind `HEADROOM_TEXT_CRUSHER`, off by default, and leaves no way to retrieve the original. Without the model, prose passes through; above 50,000 tokens it is treated as a log | Ported and tested, but not used |
| `HEADROOM_TLS_STRICT=0` disables strict TLS | It only clears OpenSSL's `VERIFY_X509_STRICT`; chains, dates and names stay checked. Java never makes that extra check | No such switch. An earlier one that disabled all checks was removed in the security review |
| Listening elsewhere than on loopback is the user's choice | v0.46.0 refuses it without `HEADROOM_PROXY_TOKEN` or `HEADROOM_ALLOW_UNAUTHENTICATED_BIND=1` (`proxy/bind_policy.py`) | Ported in the security review |

Scale, from the same tag, tests included: SmartCrusher and TextCrusher together are about 16,000 lines of Rust, `content_router.py` is 9,400 lines, and the OpenAI, Anthropic and streaming handlers are 22,800 lines, much of which serves other agents. The router and the handlers, not the compressors, are the largest unknowns.

## M0: Baseline and scope

- [x] Pin the Headroom release, commit and `slim-nonroot` image digest in the README
- [x] Add `LICENSE` (Apache 2.0), `NOTICE` crediting Headroom, and the ported-file header template
- [x] Trace the code that Copilot CLI traffic reaches: provider, `wrap`, proxy handlers, router, transforms, CCR, MCP, CLI
- [x] Write the inventory as `svigrum-parity/inventory.tsv`: Headroom file, purpose, functions reached, Svigrúm module, milestone, status
- [x] List every Headroom setting reachable from those paths, with its default (`settings.tsv`; 135 of 377 defaults are computed in code and marked "see source")
- [x] **(owner)** Decide D1 to D5
- [x] **(owner)** Decide the exclusions: by the rule above, 68 of the 128 proposed ones are ported after all (M11 to M15) and 60 are left out

Decisions, all approved by the project owner:

| Decision | Outcome |
|---|---|
| D1. Pinned version | v0.46.0, with no upgrade before M10 |
| D2. Native mode (`COPILOT_API_URL`) | As in Headroom: chosen by itself when there is a GitHub login and no `COPILOT_PROVIDER_API_KEY` or `COPILOT_PROVIDER_BEARER_TOKEN`, or with `--native` |
| D3. Durable wrapping | Ported in M13, before 1.0 |
| D4. HTML | Passes through unchanged, matching the reference image. HTMLExtractor is an approved exclusion |
| D5. Detection on Windows | Regex detector by default, as in Headroom. Magika is opt-in there |
| D6. Kompress | On by default, as in Headroom. `SVIGRUM_DISABLE_KOMPRESS=1` turns it off, which saves time and memory: see the measurements in the README |

**Exit gate**
- Every inventory row has a milestone or an approved exclusion.
- M3 to M9 are re-checked against the inventory, and this file is updated.

## M1: Native skeleton

- [x] Maven multi-module build with only the modules M1 to M3 need; add the others when their milestone starts
- [x] Formatter, Checkstyle test-name rule, enforcer allow list, `pre-commit` hook running `mvn verify`
- [x] `svigrum-core`: configuration (`SVIGRUM_` with `HEADROOM_` fallback), exceptions, logging
- [x] `svigrum --version` as a native executable, built by CI on Windows, macOS and Linux
- [x] Spike: HTTP server, virtual threads and streaming HTTPS client in a native image
- [x] Spike: load ONNX Runtime through FFM in a native Windows executable and run one Kompress inference; if it fails, repeat with JNI. FFM works in native executables on Windows, macOS and Linux, proven in CI with Magika and Kompress, so JNI is not needed

**Exit gate**
- CI is green on all three systems, and the native executable starts in under 100 ms on each.
- The README records the FFM or JNI decision, with the measured inference time.

If both ONNX routes fail, M8 leaves 1.0, and prose uses TextCrusher. Everything else in the plan is unaffected.

## M2: Test kit and parity corpus

- [x] Fake model provider: three wire formats, streaming and not, request recording, scripted and rule-based answers, failure modes
- [x] Fake agent: the agent loop, fixture tool outputs, Copilot CLI request shapes
- [x] Capture real Copilot CLI traffic in BYOK mode into a gitignored folder, and derive synthetic fixtures from it
- [x] **(owner)** Corpus generator and parity harness. Headroom's own `tests/parity` recorders and fixtures are a useful starting point
- [x] Compressor corpus, recorded with both detector backends
- [x] Request-level corpus for PAYG, OAuth and subscription headers (`record_requests.py`). It is recorded through the proxy of the pinned version as published on PyPI, not through the image, and the three logins turn out to be treated alike
- [x] **(owner)** Assertions for the end-to-end scenarios: failing build, API exploration, read-edit-read. Written on the owner's request to complete all milestones; theirs to review

**Exit gate**
- The fake agent completes a 30-turn session against the fake provider directly, in all three formats.
- Generating the corpus twice gives identical files. Non-deterministic cases are listed.
- The harness fails on a deliberately wrong output.

## M3: Transparent proxy (first usable release)

- [x] Wire-format readers and writers that preserve unmodified bytes exactly
- [x] Routes for chat completions, responses, messages and model listing; health and stats
- [x] Streaming passthrough: backpressure, client disconnect, upstream failure, compressed bodies
- [x] Auth-mode classification and header handling
- [x] Corporate network: HTTP proxies, CA bundle, OS certificate store, strict TLS, loopback-only default
- [x] `proxy`, and `wrap copilot` in BYOK mode: child process, signals, exit code, port in use
- [x] `doctor`
- [x] Smoke test with the real Copilot CLI, in its own CI job

**Exit gate**
- Forwarded bodies are byte-identical to what the agent sent, and responses to what the provider sent.
- Error and broken-stream scenarios pass on the JVM and on all three native executables.
- The real CLI completes a task through `svigrum.exe`, and the first streamed byte is forwarded within 1 ms.

## M4: Subscription mode

- [x] Fake GitHub: device flow, token exchange, scriptable failures
- [x] `copilot-auth login`, `status`, `logout`, with an owner-only token file (ACLs on Windows)
- [x] Token resolution order, exchange, caching and refresh during a session
- [x] API host selection: advertised plan hosts, enterprise settings, explicit override
- [x] `wrap copilot --subscription`, including wire API choice per model and `--model auto`
- [x] `wrap copilot --native`, and the error for a GitHub login without a provider key (D2)
- [x] `unwrap copilot`: stop the proxy (D3)

**Exit gate**
- A session runs from login to answer against the fake GitHub, with a token refresh in the middle.
- Tokens never appear in logs, at any level, in any auth test.
- **(owner)** One manual run with a real subscription, or a README note that it is untested.

## M5: Pipeline and lossless compression

- [x] Token counting: JTokkit for OpenAI models and, as an approximation, for Anthropic models
- [x] Compression policies, live zone and prefix tracking. A cost check is not needed: what was sent is only changed once the provider's cache must have expired
- [x] `cache` and `token` modes
- [x] Pipeline with circuit breaker: any failure forwards the original request
- [x] CacheAligner (detection only)
- [x] Regex content detection, git status and diff detection, and the misroute guards
- [x] ContentRouter: strategy choice, routing markers, mixed content, read protection, HTML passed through (D4). Plan several sessions
- [x] Lossless folds, JSON minifier, and SmartCrusher's lossless path

**Exit gate**
- In the 30-turn session, the frozen prefix is byte-identical from one request to the next.
- An injected compressor crash never changes or fails a request.
- Parity is green for every M5 inventory row using the regex detector.

## M6: CCR retrieval loop

This comes before the lossy compressors, unlike in the spec: dropping content before the model can retrieve it would lose information. It is also the hardest streaming work, so it is better met early.

- [x] Store: hashing, 30-minute expiry, size limits, optional file persistence
- [x] Marker format, tool injection for each wire format, retrieval endpoints
- [x] Retrieval in non-streaming responses: run the call, follow up upstream, remove the trace
- [x] Retrieval in streaming responses: hold back output only once a retrieval call starts
- [x] Several retrievals in one turn, retrieval mixed with real tool calls, expired and unknown hashes
- [x] Read lifecycle: replace stale reads by markers (superseded ones are off by default in Headroom, and left alone)

**Exit gate**
- The retrieval round trip passes in all three formats, streaming and not, with streams split at random byte positions.
- The fake agent never sees any trace of a retrieval call.
- "Read, edit, read again" keeps the latest read intact.

## M7: Lossy compressors

One compressor per session, each merged only when its corpus is green. Order: highest expected gain first.

- [x] Shared parts: BM25 relevance, adaptive sizing, anchors, error detection, tag protection
- [x] LogCompressor
- [x] SmartCrusher: analysis and field roles
- [x] SmartCrusher: the lossy strategies and always-keep constraints
- [x] SmartCrusher: nested documents
- [x] SearchCompressor
- [x] DiffCompressor
- [x] TextCrusher
- [x] Tabular and structured-config compressors

**Exit gate**
- Output is byte-identical to Headroom's on the whole deterministic corpus, or the difference is listed in the README with its reason.
- The failing-build and API-exploration scenarios pass: every failure and error item survives.
- Added latency is p50 under 5 ms and p99 under 50 ms on the native executable.

## M8: ML detection and Kompress

- [x] ONNX Runtime loading: download, `ORT_DYLIB_PATH`, system library, and its own telemetry disabled
- [x] Model download and cache: pinned revisions, checksums, corporate proxy, mirror, offline mode
- [x] Tokenizer in Java, with token-ID parity
- [x] Kompress inference and gates, off by default (D6). No TextCrusher fallback, see "Corrections to the spec"
- [x] Magika detection: default on Linux and macOS, opt-in on Windows (D5), with the regex detector as fallback

**Exit gate**
- Token IDs match the reference tokenizer on the whole corpus.
- Kompress output matches Headroom's with the same model and runtime version.
- With the runtime or model missing, blocked or corrupted, requests still succeed and the cause is logged once.
- Nothing is downloaded until a request needs it, and that request does not wait for the download.
- M7's latency figures are measured again with ML enabled, and published.

## M9: MCP and measurement

- [x] MCP server over stdio: `compress`, `retrieve`, `stats`
- [x] `mcp install` for Copilot CLI: our own design, reversible, leaving other entries untouched
- [x] `savings` and `perf`
- [x] Output verbosity steering and holdout; `output-savings` with its confidence interval
- [x] `POST /admin/runtime-env`

**Exit gate**
- The real Copilot CLI lists and calls the MCP tools.
- Reported savings equal the difference between the requests recorded by the fake agent and by the fake provider.
- With steering off, which is the default, no request is changed by it.

## M10: Release preparation

- [x] All performance targets measured on native executables, including memory under 150 MB, and published. Latency and memory are at the edge of their targets, see the README
- [x] Security review: loopback, token storage, logs, TLS, downloads
- [x] Distroless non-root container image
- [x] README: setup, settings mapping, intended differences, exclusions, licences
- [x] Release workflow: three executables, checksums, image digest. It runs for the first time in M16

**Exit gate**
- The full end-to-end suite passes against the exact files being released.
- A new user goes from download to a compressed session using only the README.

## M11: Same behaviour

- [x] Kompress on by default
- [x] `wrap copilot` uses the GitHub login when there is no provider key
- [ ] Run the real CLI in native mode, with a fake or a real GitHub; so far it stops before its first request
- [ ] Go through "Intended differences" in the README and the `replaced` rows of the inventory: port what Headroom does, and keep only what the rule allows
- [ ] Kompress settings: per API, and without the fallback
- [ ] Repeat failed requests; request and token limits; answers from the cache, with Headroom's rules for when each applies
- [ ] Headroom's policies for beta headers, session affinity and trusted upstreams
- [ ] Settings that are off by default: read maturation, system compaction, lossless mode, model routing, staged activation
- [ ] Bring back originals that the next request will need (`context_tracker`), and learn cache lifetimes
- [ ] Every option of `headroom proxy` that affects Copilot CLI, and every endpoint of the proxy that answers for it
- [ ] Every row of `settings.tsv` is honoured, or does not concern Copilot CLI

**Exit gate**
- Request-level parity: for the same sessions, Headroom and Svigrúm send the same bytes to the provider, or the README names the difference and what in the rule allows it.
- Native mode answers a session of the real CLI.

## M12: Costs and dashboard

- [ ] Prices of the models, with cache reads and writes, and savings in money
- [ ] Budgets that warn or block
- [ ] Figures for each project, kept between runs
- [ ] `/metrics`, `/stats-lifetime`, `/stats-history`, `/quota`, `/transformations/feed`
- [ ] Quota of the GitHub subscription
- [ ] The dashboard
- [ ] Metrics and traces for a collector the user names, off by default

**Exit gate**
- For the same sessions, Headroom and Svigrúm report the same tokens and the same money.

## M13: Durable setup

- [ ] `init copilot`: hooks, provider variables and the plugin
- [ ] `install` and `deploy` as a service on Linux, macOS and Windows, with `status`, `restart` and `remove`
- [ ] `unwrap copilot` for a durable setup
- [ ] Tokens from the macOS Keychain, the Linux Secret Service and the Windows Credential Manager
- [ ] MCP over HTTP
- [ ] `update`, from Svigrúm's own releases

**Exit gate**
- After a restart of the machine, the plain `copilot` command goes through Svigrúm, and removing the setup leaves every file as it was before.

## M14: Memory and learning

- [ ] `wrap copilot --memory`: store, search by meaning, and add what is relevant to requests
- [ ] The memory tools, in requests and over MCP, and the `memory` command
- [ ] Learning from traffic
- [ ] TOIN and feedback from retrievals

**Exit gate**
- A fact from one session of the real CLI is used in the next.
- For the same store and question, Headroom and Svigrúm find the same memories.

## M15: Other backends

- [ ] `--backend`, `--anyllm-provider` and `--region`: decide with the owner which providers are ported first, as Headroom reaches them through two large Python libraries
- [ ] Redis for originals and sessions, and proxies that share them

**Exit gate**
- The real CLI completes a session with each ported backend.

## M16: Release 1.0

- [ ] Every inventory row is ported with a parity test, or excluded by the rule
- [ ] Performance, memory and security are measured and reviewed again
- [ ] **(owner)** One session with a real subscription
- [ ] **(owner)** Push the version tag

**Exit gate**
- The full end-to-end suite passes against the exact files being released.
- A new user goes from download to a compressed session using only the README.

## Main risks

| Risk | Handled by |
|---|---|
| ONNX Runtime does not work in a native Windows executable | Spike in M1; TextCrusher fallback |
| Headroom moves fast: 173 files under `headroom` and `crates` changed in the 17 days after v0.46.0 | Fixed pin until 1.0 |
| M12 to M15 are about 30,000 lines of Python, more than what is ported so far | One milestone at a time, each usable by itself |
| The router and proxy handlers hold many undocumented rules | Inventory in M0; request-level corpus in M2 |
| Python and Java differ on regexes, Unicode, float formatting and JSON number output | Test these first in each port; compare bytes, not parsed values |
| Copilot CLI changes its request format | Smoke test with the real CLI; refresh the captures |
| The real subscription service differs from the fake GitHub | Manual run in M4 |
