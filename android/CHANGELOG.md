# Changelog

Versions follow `contract/RELEASING.md`: the Dart, Swift and Kotlin packages release together, at the same version.

## 0.4.0 — 2026-12-07

- No changes of its own. Built on `localaze` 0.4.0, which adds `matchLocale` for choosing a locale (contract section 13).

## 0.3.0 — 2026-12-01

- `AndroidTransport`: the timeout covers the whole request, body included; bodies are capped at 5 MiB; a redirect to another origin fails instead of resending the key, while a same-origin one is followed.
- `AndroidStorage`: cache files are named by the namespaced key the runtime passes, and the file an older version wrote under the bare language is deleted on the next write.
- The example app allows plain HTTP only to `10.0.2.2`, `localhost` and `127.0.0.1`, through a network security config, in place of `usesCleartextTraffic="true"`.

## 0.2.1 — 2026-12-01

- The README is the package's page on GitHub: what it is for, a recording of Localaze at work, install and a first use. No code changes.

## 0.2.0 — 2026-12-01

First public release. The first version is 0.2.0 on every platform, because `localaze` on pub.dev already has an unrelated 0.1.0.

- `com.localaze:localaze-android`: `AndroidTransport` over `HttpURLConnection` and `AndroidStorage` over assets and `filesDir`, depending on `com.localaze:localaze`.
