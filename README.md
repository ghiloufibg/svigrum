# Svigrúm

A local proxy that compresses what GitHub Copilot CLI sends to its model provider. It is a Java port of [Headroom](https://github.com/headroomlabs-ai/headroom), built as a single native executable, with no telemetry.

**Status: in development.** Today Svigrúm is a transparent proxy: it forwards requests unchanged and does **not** compress anything yet. `MILESTONES.md` tracks the rest.

## Use

```bash
export ANTHROPIC_API_KEY=...
svigrum wrap copilot -- --model claude-sonnet-4-5

export OPENAI_API_KEY=...
svigrum wrap copilot --provider-type openai -- --model gpt-4o

svigrum doctor --network   # checks the installation, keys, certificates and connections
```

`svigrum proxy` runs the proxy on its own. It listens on `127.0.0.1:8787`.

| Setting | Purpose |
|---|---|
| `SVIGRUM_PORT`, `SVIGRUM_HOST` | Listening address |
| `OPENAI_TARGET_API_URL`, `ANTHROPIC_TARGET_API_URL` | Upstreams |
| `HTTPS_PROXY`, `HTTP_PROXY`, `NO_PROXY` | Corporate proxy (`http://` proxies only) |
| `SVIGRUM_CA_BUNDLE` | PEM file with extra trusted certificates |
| `SVIGRUM_TLS_STRICT=0` | Turns certificate checks off; for diagnosis only |
| `SVIGRUM_DEBUG=1` | Logs request sizes and routing, never contents |

Each `SVIGRUM_` variable also works with Headroom's `HEADROOM_` prefix, and can be set without a prefix in `~/.svigrum/config.properties`.

## Build

```bash
mvn verify                      # Java 25
mvn -Pnative package            # GraalVM for JDK 25; writes svigrum-cli/target/svigrum
mvn verify -Dsvigrum.agent.folder=<folder containing copilot>   # adds tests with the real CLI
git config core.hooksPath .githooks
```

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
| `wrap copilot` never switches to a GitHub login by itself | Subscription use must be explicit |
| WebSocket connections are refused; Copilot CLI uses plain HTTP by default | Not needed so far |
| Requests from web pages are refused | A page could otherwise use the local proxy |
| HTML passes through unchanged | Headroom's reference image does not include its HTML extractor either |
| No telemetry, update check or usage polling | Only the provider, GitHub sign-in and model downloads are contacted |

## Licence

Apache 2.0, as Headroom. See `LICENSE` and `NOTICE`. A ported file starts with:

```java
// Ported from Headroom 0.46.0: <path of the original file>
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
```
