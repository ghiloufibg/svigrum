# Security

## Reporting a problem

Open a [private security advisory](https://github.com/ghiloufibg/svigrum/security/advisories/new) on this repository. Please do not open a public issue for a vulnerability.

## What the program does not do

- It sends no usage data, feedback, update checks or metrics. The hosts it can contact are listed in the README, under "Network access".
- It never forwards its own token to a provider, never logs headers or request bodies, and refuses requests that come from web pages.
- It listens on `127.0.0.1` only. Listening on other addresses needs `SVIGRUM_PROXY_TOKEN` or `SVIGRUM_ALLOW_UNAUTHENTICATED_BIND=1`.
- It downloads nothing from public hosts unless `SVIGRUM_ALLOW_PUBLIC_DOWNLOADS=1` is set. Every downloaded file must match a checksum that is built in.

## Checking a download

Each release lists the checksums of its files in `SHA256SUMS`. The executables, the jar and the macOS executable also carry a signed statement of where they were built:

```bash
gh attestation verify svigrum-linux-x64 --repo ghiloufibg/svigrum
```

The container images carry an SBOM and provenance, and are pinned by the digests in the release notes.

## Supported versions

Only the latest release receives fixes.
