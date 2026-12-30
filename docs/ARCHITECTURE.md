# How Svigrúm works

Svigrúm is a proxy that sits between a coding agent and its model provider. The agent sends each request to Svigrúm instead of to the provider. Svigrúm shortens what it can, forwards the request, and streams the answer back unchanged.

```
agent ──request──▶ Svigrúm ──shorter request──▶ provider
      ◀──────────── answer, streamed as it comes ◀──────
```

Only the bulky parts of a request are shortened: the output of tools such as `cat`, `grep`, test runs and `git diff`. The user's own words and the model's replies are left alone. What was left out is kept for an hour, so the model can ask for it back.

## What happens to one request

1. **Admission** (`proxy`, `policy`). The request must come from this machine, or carry the token. Requests from web pages are refused. The login type (API key, OAuth, GitHub subscription) decides how cautiously it is treated.
2. **Reading** (`core`). The body is parsed as the provider's own format, in one of three wire formats (OpenAI chat, OpenAI responses, Anthropic messages).
3. **Compression** (`transforms`, `compressors`). Each tool result is recognized by its kind, JSON, a log, search results, a diff or plain text, and handed to the compressor for that kind. Nothing that is already in the provider's cache is changed, so the cache keeps working.
4. **Originals kept** (`ccr`). Whatever was cut is stored under a hash, and a small retrieval tool is added to the request. If the model needs the detail, it calls the tool, and the proxy answers it itself, without bothering the user.
5. **Forwarding** (`proxy`). The shortened request goes to the configured provider, with retries on overload. Redirects are never followed, and the destination is fixed by configuration, never by the request.
6. **Recording** (`metrics`). The sizes before and after are written to a file on this machine. `svigrum savings` and the dashboard read it.

If anything in steps 2 to 4 fails, the original request is forwarded as it was. A fault in compression can cost savings, but never a request.

## The modules

| Module | Role |
|---|---|
| `svigrum-core` | The base everything stands on: settings, the JSON reader and writer, the error types, private-file handling. No other module's code. |
| `svigrum-policy` | Classifies the login behind a request, and decides how far compression may go for it. |
| `svigrum-compressors` | The compressors themselves, one for each kind of content: tables and JSON (`SmartCrusher`), logs, search results, diffs, plain text. Each takes text and returns a shorter text. |
| `svigrum-transforms` | Decides what to compress. Walks a request, finds the tool results, recognizes their kind (with rules or models), picks a compressor, and rebuilds the request. `RequestCompressor` is the entry point. |
| `svigrum-ccr` | Keeps the originals and runs the retrieval loop: the store, the tool that gives them back, and the code that reads the model's streamed answer and handles a retrieval call in it. |
| `svigrum-kompress` | The optional models: Magika (recognizes content), Kompress (shortens prose, off by default) and a sentence model for memory. Loads ONNX Runtime, checks every file against a built-in checksum, and downloads nothing unless allowed. |
| `svigrum-memory` | Optional notes that outlive a session, per project, found again by meaning. Off unless `--memory`. |
| `svigrum-metrics` | The record of every request, prices, totals and the report behind `savings`, the dashboard and `perf`. |
| `svigrum-proxy` | The HTTP server. Admission, rate limits, the budget, forwarding, retries, the dashboard and the `/health`, `/stats` and `/v1/retrieve` endpoints. It ties the modules above together. |
| `svigrum-mcp` | An MCP server over standard input and output, so an agent can call `compress`, `retrieve` and `stats` itself. |
| `svigrum-copilot` | Everything that is specific to the GitHub Copilot CLI: finding and starting it, GitHub sign-in for a subscription, and the shell setup behind `init` and `wrap`. |
| `svigrum-cli` | The `svigrum` command: parses the arguments and calls the modules. The only module with a `main`. |
| `svigrum-testkit` | Test-only fakes: a model provider, a GitHub, and a scripted agent. Never part of a release. |
| `svigrum-e2e` | End-to-end tests against the finished executable. |
| `svigrum-parity` | Compares the output with recorded answers of Headroom, the program that Svigrúm is ported from. |

## How they are connected

Dependencies point downwards, and none points back up. Taken from the build files:

| Module | Uses |
|---|---|
| `core` | nothing |
| `policy`, `metrics`, `memory`, `compressors` | `core` |
| `transforms` | `core`, `compressors` |
| `ccr` | `core`, `transforms` |
| `kompress` | `core`, `memory`, `transforms` |
| `mcp` | `core`, `transforms`, `ccr`, `metrics` |
| `proxy` | `core`, `policy`, `transforms`, `ccr`, `metrics`, `kompress`, `memory` |
| `copilot` | `core`, `proxy` |
| `cli` | `core`, `proxy`, `copilot`, `mcp`, `kompress`, `memory`, `metrics` |

`testkit` is used only by tests. `e2e` and `parity` are test modules and contain no program code.

- **`core`** depends on nothing. **`compressors`** depends only on `core`, so each compressor can be tested with plain text.
- **`transforms`** is the brain, and uses `compressors`. It knows nothing about HTTP.
- **`proxy`** is the only module that runs the HTTP server, and it ties the others together. A few others make outgoing calls of their own: `kompress` for the optional downloads, and `copilot` for GitHub sign-in.
- **`copilot`** and **`mcp`** are front ends for one agent, or for the MCP protocol. They depend on the engine, and the engine does not depend on them.
- **`kompress`** is reached through small interfaces in `transforms` (`Models`) and `memory` (`Embedder`), so the engine runs without it. That is why Svigrúm works with rules when the models are missing.

## Three ways to run it

- **`svigrum proxy`** runs the proxy on its own, on `127.0.0.1:8787`. You point the agent at it.
- **`svigrum wrap copilot`** starts the proxy for one session, starts the Copilot CLI pointed at it, and ends both together.
- **`svigrum mcp serve`** lets an agent compress text by calling a tool, with no proxy.

It runs as a native executable (GraalVM), as a jar on a JDK 25, or in a container. The code is the same in all three.

## What stays on the machine

Everything: the figures (`~/.svigrum`), the originals, the memory and the models. The only outgoing connections are to the provider you configured and, for a GitHub subscription, to GitHub. The README lists every host under "Network access".
