# Svigrúm

A local proxy that compresses what GitHub Copilot CLI sends to its model provider. It is a Java port of [Headroom](https://github.com/headroomlabs-ai/headroom), built as a single native executable, with no telemetry.

**Status: pre-releases for testing.** It compresses tool outputs such as logs, search results, diffs, JSON, tables and config files, and optionally prose. What is left before 1.0 is in `MILESTONES.md`.

Where Svigrúm leaves something out, it keeps the original for 30 minutes and gives the model a tool to get it back. The proxy answers that tool itself, so the agent never sees it. Files that the agent reads and your own messages stay as they are.

## Install

Download the executable for your system from the [releases](https://github.com/ghiloufibg/svigrum/releases), check it against `SHA256SUMS` (or with `gh attestation verify <file> --repo ghiloufibg/svigrum`, which proves that this repository's release workflow built it), make it executable, and put it on your `PATH` as `svigrum`. [Copilot CLI](https://github.com/github/copilot-cli) must be installed.

| File | System |
|---|---|
| `svigrum-linux-x64` | glibc 2.34 or later: Ubuntu 22.04, Debian 12, RHEL 9 |
| `svigrum-macos-arm64` | macOS on Apple silicon |
| `svigrum-linux-arm64` | The same, on arm64 |
| `svigrum-windows-x64.exe` | Windows |
| `svigrum-jvm.jar` | Any system with a JDK 25: `java -jar svigrum-jvm.jar proxy`. Starts slower and uses more memory than the executables |

The executables are not signed, so macOS and Windows warn at the first start.

## Use

```bash
export ANTHROPIC_API_KEY=...
svigrum wrap copilot -- --model claude-sonnet-4-5

export OPENAI_API_KEY=...
svigrum wrap copilot --provider-type openai -- --model gpt-4o

svigrum copilot-auth login                                  # once
svigrum wrap copilot --subscription -- --model gpt-5.4      # GitHub's hosted models

svigrum doctor --network   # checks the installation, keys, certificates and connections
```

```bash
svigrum savings          # input tokens that were not sent, and the money; --json or --csv for a program or a spreadsheet
svigrum dashboard        # the same as a page for your browser; a running proxy also has it at /dashboard
svigrum perf             # how long compression took
svigrum output-savings   # whether steering made answers shorter
svigrum mcp install      # lets the agent call compress, retrieve and stats itself; undo with mcp uninstall
svigrum health           # exits with 0 if the proxy on this machine is healthy
source <(svigrum completion)   # completes commands and options in Bash and Zsh
```

![The dashboard: tokens left out, money saved, a chart per day, and tables by project and model](docs/dashboard.png)

The page serves nothing from outside, follows the light or dark setting of your system (the button in the corner overrides it), and shows the state of the proxy. `svigrum health` exits with 0 when the proxy on this machine is healthy: the images use it for their `HEALTHCHECK`, since they have no shell or curl.

To type just `copilot` from now on:

```bash
svigrum init copilot                                   # undo with: svigrum unwrap copilot
svigrum init copilot -- --provider-type openai         # with options for wrap
```

This adds a function to the profile of your shell (Bash, Zsh, Fish or PowerShell), which runs `svigrum wrap copilot`. Commands that do not talk to a model, such as `copilot login`, still run directly. If Svigrúm is no longer there, `copilot` works as before.

`svigrum proxy` runs the proxy on its own. It listens on `127.0.0.1:8787`; `svigrum unwrap copilot` stops it.

### In a container

```bash
docker run --detach --publish 127.0.0.1:8787:8787 \
  --env SVIGRUM_ALLOW_UNAUTHENTICATED_BIND=1 \
  --volume svigrum:/home/nonroot/.svigrum \
  ghcr.io/ghiloufibg/svigrum:<version>

export COPILOT_PROVIDER_BASE_URL=http://127.0.0.1:8787   # with /v1 at the end for OpenAI
```

Two images are published, each for `linux/amd64` and `linux/arm64`. `ghcr.io/ghiloufibg/svigrum:<version>` holds the native executable and starts fastest. `ghcr.io/ghiloufibg/svigrum:<version>-jvm` runs the Java application on a JRE 25 of the same distroless base, as the same user, for those who want a JVM: its heap follows the memory limit of the container (70%), and it ends when it runs out of memory. A release without a suffix, such as `1.2.3`, is also tagged `latest` and `1.2` (`latest-jvm` and `1.2-jvm` for the Java image); a pre-release such as `0.1.0-alpha.3` only has its own tag, so pin the version or the digest in production.

| Image | Memory when idle | Starts as |
|---|---|---|
| native (`<version>`) | about 29 MB | an executable |
| Java (`<version>-jvm`) | about 144 MB | a JVM, which takes longer to start |

Measured once on amd64 with Docker Desktop; yours will differ.

The image holds nothing but the executable, a few system libraries and certificates, and runs as user 65532. Inside, the proxy has to listen on all addresses, which it only does with a token or with this consent. Keep the `127.0.0.1` in `--publish`: it is what keeps other machines out. A company certificate is mounted and named with `SVIGRUM_CA_BUNDLE`.

Without `COPILOT_PROVIDER_API_KEY`, `wrap copilot` uses your GitHub login if it finds one, like Headroom. Add `--provider-type anthropic` to use `ANTHROPIC_API_KEY` instead.

**Subscription mode is untested against the real GitHub.** It passes with the real CLI against a fake GitHub. `wrap copilot --native`, which keeps the agent's own login and `/model` switching, has not run with the real CLI: it only starts after contacting GitHub.

| Setting | Purpose |
|---|---|
| `SVIGRUM_PORT`, `SVIGRUM_HOST` | Listening address |
| `SVIGRUM_MODE`, or `--mode` | `cache` (default) only compresses what is new. `token` also compresses a history that it has not seen before |
| `SVIGRUM_NO_OPTIMIZE=1`, or `--no-optimize` | Forwards everything unchanged |
| `SVIGRUM_NO_CCR=1` | No retrieval tool, and so only compression that leaves nothing out, apart from reads of files that were changed later |
| `SVIGRUM_LOSSLESS=1` | Like `SVIGRUM_NO_CCR`, and keeps those reads as well |
| `SVIGRUM_READ_MATURATION=1` | With `token` mode, also replaces what was read from files that the model has not used for five turns, once the provider's cache has expired. The model can get it back |
| `SVIGRUM_NO_CCR_PROACTIVE_EXPANSION=1` | With `token` mode and Anthropic models, originals that a new question seems to be about are sent along. This turns it off |
| `SVIGRUM_CCR_TTL_SECONDS` | How long originals are kept |
| `SVIGRUM_CCR_FILE` | Keeps originals in this file as well, for a proxy that is restarted. They are stored in plain text, readable only by you |
| `SVIGRUM_OUTPUT_SHAPER=1` | Asks the model for shorter answers. Off by default |
| `SVIGRUM_VERBOSITY_LEVEL` | How short, from 1 to 4 (default 3) |
| `SVIGRUM_OUTPUT_HOLDOUT` | Share of conversations that are left alone, such as `0.1`. `output-savings` needs it to compare |
| `SVIGRUM_DETECT_BACKEND` | `magika` recognizes content with a small model (default on Linux and macOS), `regex` with rules (default on Windows) |
| `SVIGRUM_ALLOW_PUBLIC_DOWNLOADS=1` | Lets the program download the models and libraries it needs from `files.pythonhosted.org` and `huggingface.co`, each file checked against a built-in checksum. Without it nothing is fetched from those hosts: a mirror named by `SVIGRUM_PACKAGES_URL` or `HF_ENDPOINT` is used, and without models the rules recognize content |
| `SVIGRUM_OFFLINE=1` or `HF_HUB_OFFLINE=1` | Downloads nothing, not even from a mirror. Models that are already in `~/.svigrum/models` are still used |
| `SVIGRUM_RETRY_MAX_ATTEMPTS`, `SVIGRUM_RETRY_BASE_DELAY_MS`, `SVIGRUM_RETRY_MAX_DELAY_MS` | How often a request to a model is tried when the provider is overloaded or unreachable (3), and the shortest and longest wait in between (1000 and 30000) |
| `SVIGRUM_RPM`, `SVIGRUM_TPM` | Requests (60) and tokens (unlimited) that each caller may send in a minute |
| `SVIGRUM_NO_RATE_LIMIT=1` | No such limits |
| `SVIGRUM_KOMPRESS=1` | Shortens prose with a language model, see "Models" |
| `HF_ENDPOINT` | A mirror of `https://huggingface.co`, where Kompress comes from |
| `ORT_DYLIB_PATH` | Your own copy of the ONNX Runtime library (1.17 or later) |
| `ORT_STRATEGY=system` | Uses the ONNX Runtime library installed on the system |
| `SVIGRUM_PACKAGES_URL` | A mirror of `https://files.pythonhosted.org`, where ONNX Runtime and Magika come from |
| `SVIGRUM_STATELESS=1` | Records no figures |
| `SVIGRUM_MEMORY=1` | The same as `--memory`, see "Memory" |
| `SVIGRUM_MEMORY_PROJECT_ROOT` | The folder whose memory is used, whatever folder the agent works in |
| `SVIGRUM_BUDGET` | Refuses requests once this many dollars are spent, at list prices. All proxies on this machine share it. Models without a known price do not count |
| `SVIGRUM_BUDGET_PERIOD` | `hourly`, `daily` (default) or `monthly` |
| `SVIGRUM_BUDGET_ESTIMATED_BASIS` | What to do when a provider does not report its token counts: `count` an estimate (default), `ignore` it, or `block` further requests |
| `OPENAI_TARGET_API_URL`, `ANTHROPIC_TARGET_API_URL` | Upstreams |
| `GITHUB_COPILOT_API_URL`, `GITHUB_COPILOT_ENTERPRISE_URL` | Model host for subscriptions, when GitHub's own answer is not the right one |
| `SVIGRUM_PROXY_TOKEN` | Other machines must send this token, as `Authorization: Bearer` or `X-Svigrum-Proxy-Token`. Needed for any address other than `127.0.0.1` |
| `SVIGRUM_ALLOW_UNAUTHENTICATED_BIND=1` | Listens on such an address without a token. Whoever reaches the port then uses your credentials |
| `SVIGRUM_REQUEST_TIMEOUT_SECONDS` | How long a provider may stay silent, before and during an answer (default 300) |
| `HTTPS_PROXY`, `HTTP_PROXY`, `NO_PROXY` | Corporate proxy (`http://` proxies only) |
| `SVIGRUM_CA_BUNDLE` | PEM file with extra trusted certificates |
| `SVIGRUM_DEBUG=1` | Logs request sizes and routing, never contents |

Each `SVIGRUM_` variable also works with Headroom's `HEADROOM_` prefix, and can be set without a prefix in `~/.svigrum/config.properties`.

The proxy records figures about each request in `~/.svigrum/requests`, for a year: time, model, token counts, compression time, the compressors used, the name of the folder that the agent works in, and a hash that identifies the conversation. It never records what was asked or answered, and sends nothing anywhere. `svigrum savings --reset` deletes them.

A program on the same machine can change the three output settings while the proxy runs, with a JSON object such as `{"SVIGRUM_OUTPUT_SHAPER": "1"}` sent to `POST /admin/runtime-env`. Conversations that have begun keep what they began with.

## Memory

With `svigrum wrap copilot --memory`, the model can save facts, decisions and preferences, and finds them again in later sessions in the same folder. What fits a new question is added to it; the model can also search. Without the option, nothing is saved or added.

```bash
svigrum memory list                  # what is known about this project, with IDs
svigrum memory delete 1a2b3c4d       # or --everything
svigrum memory export --all          # JSON, for all projects
```

Each project has its own file in `~/.svigrum/memory`, which only you can read. The text is not encrypted, and what fits a question goes to your model provider with it. The model is told not to save passwords or keys, but nothing checks that it obeys. A deleted memory is gone for good, but a conversation that already contains it keeps it.

Its tools take about 430 tokens per request, which providers cache.

## Models

These are downloaded into `~/.svigrum/models`, each when it is first needed:

| What | Used for | Size |
|---|---|---|
| [ONNX Runtime](https://github.com/microsoft/onnxruntime) 1.26.0 | Runs the models on the processor | about 25 MB |
| Google's [Magika](https://github.com/google/magika) | Recognizes the kind of content | 3 MB |
| [Kompress-v2-base](https://huggingface.co/chopratejas/kompress-v2-base) (Apache 2.0) with the tokenizer of [ModernBERT](https://huggingface.co/answerdotai/ModernBERT-base) | Shortens prose of 64 words or more, only with `SVIGRUM_KOMPRESS=1` | 276 MB |
| [all-MiniLM-L6-v2](https://huggingface.co/Qdrant/all-MiniLM-L6-v2-onnx) (Apache 2.0), only with `--memory` | Finds memories that fit a question | 91 MB |

Without the models, Svigrúm works the same way, only with rules instead of models: content is recognized by its shape, and the same compressors shorten it. That is how it runs in a network without access to the public hosts, and it logs one line at the start (`INFO`) to say so. `svigrum doctor` lists the files that the settings would use, where each can be had, its checksum, and the path where it has to be put. Nothing is downloaded from `files.pythonhosted.org` or `huggingface.co` unless `SVIGRUM_ALLOW_PUBLIC_DOWNLOADS=1` says so, so a network that allows only chosen addresses sees no other request than those to the providers. Copy the files to `~/.svigrum/models` or name an internal mirror (`SVIGRUM_PACKAGES_URL`, `HF_ENDPOINT`) to use the models in such a network. Every file must match a checksum that is built in, at each start. Requests never wait for a download: until a model is there, and if it cannot be had, rules recognize the content and prose is sent as it is. ONNX Runtime's own telemetry is switched off. Its C interface is called through Java's Foreign Function & Memory API, which works in the native executables on all three systems, so JNI is not used.

Kompress is off, because it needs seconds and about 830 MB of memory, and saves little on what tools usually write: see "Measurements". `SVIGRUM_KOMPRESS=1` turns it on, and without it the model is not downloaded. One request spends at most 15 seconds on it, and what is not finished by then is sent as it is. On a machine that needs more than 5 seconds for a short text, it is not used at all.

For a machine without access to the internet, copy `~/.svigrum/models` from another one with the same system.

## How it works

[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) follows one request through the program, and describes each module and how the modules depend on each other.

## Network access

Every host that Svigrúm can contact, for a firewall allowlist. Nothing else is contacted: there is no telemetry, no check for updates, and the dashboard loads nothing from outside.

| Host | When | Setting |
|---|---|---|
| `api.openai.com` and `api.anthropic.com` | Always: the providers that requests are forwarded to | `OPENAI_TARGET_API_URL`, `ANTHROPIC_TARGET_API_URL` name your own gateway instead |
| `api.githubcopilot.com` and `api.github.com`, or `copilot-api.<host>` and `api.<host>` on GitHub Enterprise Cloud | Only with a GitHub subscription login, which uses them to sign in and list models | Not used with a provider key |
| `files.pythonhosted.org` and `huggingface.co` | Only with `SVIGRUM_ALLOW_PUBLIC_DOWNLOADS=1`, to fetch the models | Off by default; `SVIGRUM_PACKAGES_URL` and `HF_ENDPOINT` name a mirror of your own, and `SVIGRUM_OFFLINE=1` blocks every download |

The proxy listens on `127.0.0.1` unless you tell it otherwise, and then it needs a token or your explicit consent. Requests from web pages are refused, and `/stats` and `/admin` need the token from other machines.

## Build

```bash
mvn verify                      # Java 25
mvn -Pnative package            # GraalVM for JDK 25; writes svigrum-cli/target/svigrum
mvn -Pjvm package -DskipTests   # a plain JDK 25 instead: writes svigrum-cli/target/svigrum-cli-<version>-all.jar
java -jar svigrum-cli/target/svigrum-cli-<version>-all.jar proxy   # any command works the same way
mkdir -p linux/amd64 && cp svigrum-cli/target/svigrum linux/amd64/svigrum   # linux/arm64 on an arm machine
docker build -t svigrum .
mvn verify -Dsvigrum.agent.folder=<folder containing copilot>   # adds tests with the real CLI
git config core.hooksPath .githooks
```

The parity tests compare the output with recorded answers of Headroom, in `svigrum-parity/corpus`. `svigrum-parity/generate.py` records them, or more of them: `python generate.py --cases 5000 --seed 7 --out <folder>`, then `mvn verify -Dsvigrum.corpus=<folder>`.

## Reference version

| | |
|---|---|
| Headroom | 0.46.0 |
| Commit | `af9f752c802aa9f249aa5be89e10f3f6bccb5623` |
| PyPI | `headroom-ai[proxy,bedrock,redis]==0.46.0` |
| Image | `ghcr.io/headroomlabs-ai/headroom:0.46.0-slim-nonroot` |
| Image digest | `sha256:249327be1ff4253b8081918aab8ecd1945ddded0f65421d208f0edb56ada487b` |

`svigrum-parity/inventory.tsv` lists every Headroom source file that Copilot CLI traffic reaches, with its milestone and status. `svigrum-parity/settings.tsv` lists the settings those files read. Python files come from a coverage trace of the pinned proxy, driven with the three wire formats in both modes and with both content detectors.

## Intended differences

| Difference | Reason |
|---|---|
| Native executables on macOS do not read the Keychain's certificates: name them with `SVIGRUM_CA_BUNDLE` | GraalVM does not include that code |
| With `--subscription`, the agent gets a placeholder key and only the proxy holds the token | Programs started by the agent inherit its environment |
| Tokens in operating system secret stores, and the version of an installed VS Code extension, are not read | `copilot-auth login` and the variables cover the need |
| `init copilot` adds a function to the shell profile | Headroom also installs hooks, a plugin and a background service. A proxy that ends with the agent needs none of them |
| After a session, `wrap` warns if nothing went through the proxy | Headroom searches the CLI's files for `COPILOT_API_URL`, which is no longer possible |
| WebSocket connections are refused; Copilot CLI uses plain HTTP by default | Not needed so far |
| Requests are never answered from a cache | Headroom only does so for answers that are not streamed, and the CLI streams |
| When the limit per minute is reached, the answer names the time to wait in `Retry-After` | Headroom only writes it in the message |
| `HEADROOM_TLS_STRICT` has no effect. Certificates are always checked | It relaxes a check of OpenSSL that Java does not make, so company certificates work without it |
| Requests from web pages are refused | A page could otherwise use the local proxy |
| HTML passes through unchanged | Headroom's reference image does not include its HTML extractor either |
| Numbers in JSON objects that follow each other without commas keep their digits | Headroom rewrites `1.10` as `1.1` |
| JSON from search and file tools is minified without rewriting its numbers | Headroom writes `7.50` as `7.5` |
| In the Responses API too, no tool output is shortened in a way the model cannot undo | Headroom checks this only for local shell calls there |
| The `powershell` tool is treated like `bash` | It is the CLI's shell on Windows |
| Tool calls wrapped by Hermes, Codex or OpenCode are not looked into | Svigrúm serves one agent |
| What was sent before is sent the same way again, byte for byte. Token mode only rewrites it after an hour without requests | Headroom estimates when breaking the cache pays off |
| All tool results of a new turn are compressed | In cache mode, Headroom only compresses the last one |
| The retrieval tool is added to every request that has tools | Adding it later would invalidate the cache |
| If the model calls the retrieval tool together with other tools, it gets the original with the output of the first of them | Headroom drops the other calls and asks again |
| The original is returned as it is, not inside JSON | It takes fewer tokens |
| Originals live for 30 minutes after their last use, not after their creation | Their markers are still in the conversation |
| Anthropic cache markers are never added | Headroom adds one if there is none, but the CLI always sets its own |
| In the Responses API, messages that the model wrote are not shortened | They are in the provider's cache as they are |
| Requests with `previous_response_id` are not compressed | They do not show which tools the outputs come from |
| Usage numbers only cover the last request when the proxy answered a retrieval in between | As in Headroom |
| `output-savings` only compares with held-out conversations | Headroom can also compare with a baseline from its `learn` command, which is out of scope |
| Changing the output settings only affects new conversations | It would invalidate the provider's cache for the others |
| The tokens of a model's reasoning do not count as output that steering can shorten | The instruction is about the text |
| Memories are kept in a text file for each project, without a graph of relationships | Headroom uses two databases per project. Entities can still be searched for |
| Memories are searched for with the question alone, once per question | Headroom adds recent tool output, with which our test questions no longer found the right memory, and searches again for each request, which changes what the provider has cached |
| Kompress is off unless switched on | In our measurements it cost seconds and saved little |
| MCP: tools named `compress`, `retrieve` and `stats`, over standard input and output only, without Headroom's file reader | `PROJECT.md` |
| No telemetry, update check or usage polling | Only the provider, GitHub sign-in and model downloads are contacted |

## Not included

Svigrúm is independent of the Headroom project and contacts nobody but your model provider, GitHub for sign-in, and the hosts its models are downloaded from. It has no usage data, feedback, update checks or export of metrics.

Not planned: other agents and IDEs, model providers behind translation, and what Headroom's reference image lacks as well, which is compression of images and source code, and HTML extraction. `svigrum-parity/inventory.tsv` gives the reason for each file.

## Licence

Apache 2.0, as Headroom. See `LICENSE` and `NOTICE`. A ported file starts with:

```java
// Ported from Headroom 0.46.0: <path of the original file>
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
```

## Measurements

Native Linux x64 executable, on a shared 4-core cloud machine with a local upstream. The sessions are synthetic: 20 with 30 requests each, whose tool outputs of 80 to 20,000 characters are logs, search results, diffs and JSON. Real traffic was not measured. The first 60 requests count as warm-up. The first table shows the default, in which rules recognize content, and the same with the Magika model.

| Measure | Target | By default | With Magika |
|---|---|---|---|
| Start until the port answers | 100 ms | 12 to 16 ms (medians of 11) | |
| Added latency, 113 kB per request on average | 5 ms at the median, 50 ms at the 99th percentile | 4.4 to 4.9 ms, and 28 to 32 ms, in four runs | 5.4 ms and 43 ms |
| The same with only large outputs, 226 kB per request | | 10 ms and 34 ms | 13 ms and 111 ms |
| Delay of each streamed piece of an answer | 1 ms | 0.6 to 0.7 ms at the median, 0.9 to 1.7 ms at the 99th percentile | |
| Memory, at its highest during these sessions | 150 MB | 76 to 78 MB, or 100 MB with only large outputs | 149 MB, or 175 MB |
| Executable size | | 50 MB | plus 28 MB of downloads |

Kompress was measured on another machine of the same kind, with Magika and with 5 sessions, as they take so long:

| Sessions | Added latency, median / 95th percentile | Bytes forwarded | Highest memory |
|---|---|---|---|
| Logs, search results, diffs and JSON, without Kompress | 4.5 ms / 29 ms | 92.7% | 129 MB |
| The same with Kompress | 4.6 ms / 9.8 s | 93.8% | 822 MB |
| Only prose, without Kompress | 11 ms / 30 ms | 87.3% | 133 MB |
| The same with Kompress | 647 ms / 5.1 s | 84.2% | 830 MB |

So for what tools usually write, Kompress costs seconds and here even sent slightly more. For prose it sent 3% less.

These figures say how fast it is, not how much it saves: savings depend on what the agent does.
