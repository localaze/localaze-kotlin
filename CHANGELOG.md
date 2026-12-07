# Changelog

Versions follow `contract/RELEASING.md`: the Dart, Swift and Kotlin packages release together, at the same version.

## 0.4.0 — 2026-12-07

- `com.localaze:localaze`: `matchLocale` follows the contract's rule for choosing a locale (section 13). Each preferred tag, most preferred first, is matched exactly, then by its language alone (`ru-RU` takes `ru`), then by another region of that language (`pt` takes `pt-BR`), with case, surrounding whitespace and `_` for `-` ignored; with no match, the result is the fallback. It is spelled as the release spells it, and no input throws.
- `com.localaze:localaze`: aliases map an app's own codes to languages, such as `mapOf("AZE" to "az")` for a value stored in a database: `matchLocale(tags, supported, fallback, aliases = …)`, or `createLocaleMatcher(supported, fallback, aliases, onDiagnostic)` to check them once and match many times. An alias whose language the release does not carry is ignored and reported through `onDiagnostic`.
- The conformance suite tests the contract's `locale` cases, and fails when `contract/conformance.json` gains a case this suite has not been reconciled with.

## 0.3.0 — 2026-12-01

Security fixes from the scan of 2026-12-01. Nothing changes for an app that uses `https://localaze.com` and a key, except that each update request now names the version it fetches.

- `com.localaze:localaze`: a plain `http` base URL is a configuration error, reported through `onDiagnostic` when the runtime is constructed; no request is sent, and every update returns `FAILED` naming the URL. `http` is accepted only for `localhost`, `127.0.0.1`, `::1` and `10.0.2.2`.
- `com.localaze:localaze`: an update fetches the catalog pinned to the version the update policy accepted (`&version=`), and refuses a catalog whose `version` differs or is missing, naming both versions.
- `com.localaze:localaze`: cached catalogs are keyed by the first 16 hex characters of SHA-256(baseUrl + "\n" + apiKey), with a trailing `/` removed from the base URL, and the language, so a staging catalog is never read by a production build. `LocalazeStorage.readCache` and `writeCache` take that key in place of the language; a custom storage should use it as an opaque name. Catalogs cached by 0.2.1 are not read again, and are fetched afresh.
- `com.localaze:localaze`: a cached catalog older than the bundled one, after an app upgrade, is dropped and reported, and so is one whose version does not parse.
- `com.localaze:localaze`: the JSON reader refuses nesting deeper than 64 and catches every `Throwable`, so no payload can crash the app with a `StackOverflowError`.
- `com.localaze:localaze`: `LocalazeConfig.toString()` masks the API key.
- `com.localaze:localaze-generator`: language codes must match the platform's pattern, `^[a-z]{2}(-[A-Za-z0-9]{2,8})*$`, which the error names, and every catalog path must resolve inside `--assets`; generation fails otherwise. It also fails when `sourceLanguage` is not among `languages`, and when `--base-url` is plain `http` other than the hosts above.
- `com.localaze:localaze-generator`: the key is read from `LOCALAZE_KEY`; `--key` wins when both are set.
- `com.localaze:localaze-generator`: generated string literals escape the bidi and invisible characters U+202A–U+202E, U+2066–U+2069 and U+200B–U+200F, comments drop them, and KDoc previews can no longer open or close a comment block with a slash and a star.
- `com.localaze:localaze-generator`: requests time out as a whole after 30 seconds, bodies are capped at 5 MiB, and a redirect to another origin fails instead of resending the key.
- The conformance suite covers the contract's new cases, each in a test named after its id; the two that need a real connection run against the default transport's HTTP, compiled into the test sources.
- CI verifies the Kotlin compiler download and the Gradle distribution by SHA-256, and pins every GitHub action by commit.

## 0.2.1 — 2026-12-01

- The README is the package's page on GitHub: what it is for, a recording of Localaze at work, install and a first use. No code changes.

## 0.2.0 — 2026-12-01

First public release. The first version is 0.2.0 on every platform, because `localaze` on pub.dev already has an unrelated 0.1.0.

- `com.localaze:localaze`: the runtime. Fetches, caches and applies catalogs under an update policy and a names-and-types signature check, renders messages, and never throws.
- `com.localaze:localaze-generator`: a self-contained jar that generates typed accessors and catalogs from a published release, per `contract/generator-contract.md`.
