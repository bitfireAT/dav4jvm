# dav4jvm – Project Structure

dav4jvm is a WebDAV/CalDAV/CardDAV client library for the JVM, originally written for DAVx⁵. It handles HTTP communication, XML parsing, and the full set of WebDAV/CalDAV/CardDAV operations and properties.

The library uses **Ktor** as its HTTP client: the Ktor-based implementation lives in `ktor/` and is designed to eventually support Kotlin Multiplatform.

> **Maintenance note for agents:** Keep this file up to date. When making structural changes — adding/removing packages,
> introducing new major dependencies, changing the HTTP backend — update the relevant sections here as part of the same
> change. Only reflect genuinely significant structural changes and the most important design decisions; don't add details
> (e.g. which test style or helper to use) and don't update for routine additions like new property classes. Keep sections
> short.

## Module layout

dav4jvm is a **single Gradle module** (no sub-projects). All sources live under `src/`.

## Package map

All packages are under `at.bitfire.dav4jvm`.

```
property/
  webdav/     Standard WebDAV properties (RFC 4918): ResourceType, GetETag, SyncToken, …
  caldav/     CalDAV properties (RFC 4791): CalendarData, CalendarHomeSet, …
  carddav/    CardDAV properties (RFC 6352): AddressData, AddressbookHomeSet, …
  common/     Shared base types (HrefListProperty)
  push/       WebDAV-Push properties (draft): PushRegister, Subscription, …

ktor/         Ktor backend (Multiplatform-ready): DavResource/Collection/Calendar/AddressBook,
              multistatus+response+propstat parsers, response/propstat types, URL+Ktor helpers, callbacks
  exception/  HTTP and DAV exception hierarchy (HttpException, DavException, …)
```

Root level: DAV error parsing, HTTP header helpers, `Property` interface and `Name` type, `PropertyRegistry` (QName → factory), quoted-string utilities, streaming XML helper (`XmlReader`), static XML utilities.

## Key dependencies

| Dependency | Purpose |
|---|---|
| Ktor Client Core | HTTP client for the `ktor/` backend |
| Ktor Client Encoding | Content-encoding support for Ktor |
| XPP3 | XML Pull Parser (provided by Android; explicit dep on plain JVM) |

Test-only: Kotest (framework + assertions), Ktor Client Mock, Kotlin power-assert; JUnit 4 (via JUnit Vintage) for tests
not yet migrated to Kotest.

## Code conventions

Don't mention specific implementations (servers, clients, products) in code, comments or tests. Describe the behavior
instead (e.g. "RFC 5322 date with numeric offset").

## Testing

Tests live in `src/test/kotlin/at/bitfire/dav4jvm/` and mirror the main source layout:

- `ktor/` — Ktor backend tests (use Ktor MockEngine)
- Root-level — shared utilities (HttpUtils, XmlReader, Property parsing)

Tests are Kotest specs (JUnit 4 classes still run and are migrated when rewritten). Keep them Kotlin
Multiplatform-compatible. Test shared behavior once where it's implemented, or as a table over the methods that share
it – not again for every method.

Use Kotest assertions (power-assert is enabled for `shouldBe`) and prefer explicit values (e.g. `207`) over derived
constants (e.g. `HttpStatusCode.MultiStatus.value`). Keep Arrange, Act and Assert visually separated, for instance by
an empty line between the blocks:

```kotlin
class AccountTest : FunSpec({
    context("withdraw()") {
        test("reduces balance by the requested amount") {
            val account = Account(balance = 100)

            val result = account.withdraw(30)

            result.balance shouldBe 70
        }
    }
})
```

Run all tests with `./gradlew test`.

## Build and publishing

- **Build system:** Gradle (single `build.gradle.kts` at root)
- **Publishing:** Maven via JitPack (`com.github.bitfireAT:dav4jvm:<tag>`)
- **Docs:** Dokka KDoc, published to GitHub Pages via CI
- **Changelog:** `CHANGELOG.md` must be updated before a release. Isolated changes that lead to a release can update the CHANGELOG directly; otherwise the CHANGELOG is updated during the release.
