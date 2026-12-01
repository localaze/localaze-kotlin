# Changelog

Versions follow `contract/RELEASING.md`: the Dart, Swift and Kotlin packages release together, at the same version.

## 0.2.1 — 2026-12-01

- The README is the package's page on GitHub: what it is for, a recording of Localaze at work, install and a first use. No code changes.

## 0.2.0 — 2026-12-01

First public release. The first version is 0.2.0 on every platform, because `localaze` on pub.dev already has an unrelated 0.1.0.

- `com.localaze:localaze`: the runtime. Fetches, caches and applies catalogs under an update policy and a names-and-types signature check, renders messages, and never throws.
- `com.localaze:localaze-generator`: a self-contained jar that generates typed accessors and catalogs from a published release, per `contract/generator-contract.md`.
