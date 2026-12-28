# Svigrúm

A local proxy that compresses what GitHub Copilot CLI sends to its model provider. It is a Java port of [Headroom](https://github.com/headroomlabs-ai/headroom), built as a single native executable, with no telemetry.

**Status: in development.** See `MILESTONES.md` for what works today.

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
| HTML passes through unchanged | Headroom's reference image does not include its HTML extractor either |
| No telemetry, update check or usage polling | Only the provider, GitHub sign-in and model downloads are contacted |

## Licence

Apache 2.0, as Headroom. See `LICENSE` and `NOTICE`. A ported file starts with:

```java
// Ported from Headroom 0.46.0: <path of the original file>
// Copyright 2025 Headroom Contributors. Licensed under the Apache License, Version 2.0.
```
