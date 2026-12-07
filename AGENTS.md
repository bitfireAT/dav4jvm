# dav4jvm – Project Structure

dav4jvm is a WebDAV/CalDAV/CardDAV client library for the JVM, originally written for DAVx⁵. It handles HTTP communication, XML parsing, and the full set of WebDAV/CalDAV/CardDAV operations and properties.

The library uses **Ktor** as its HTTP client: the Ktor-based implementation lives in `ktor/` and is designed to eventually support Kotlin Multiplatform.

> **Maintenance note for agents:** Keep this file up to date. When making structural changes — adding/removing packages, introducing new major dependencies, changing the HTTP backend — update the relevant sections here as part of the same change. Only reflect genuinely significant structural changes; don't update for routine additions like new property classes.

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

Test-only: Kotest framework (JUnit Platform runner, `io.kotest` Gradle plugin), Kotest assertions (core + Ktor), Ktor
Client Mock, Ktor Client Auth, Kotlin power-assert compiler plugin; JUnit 4 + JUnit Vintage engine,
kotlinx-coroutines-test, kotlin-test-junit for tests not yet migrated to Kotest specs.

## Code conventions

Don't mention specific implementations (servers, clients, products) in code, comments or tests. Describe the behavior
instead (e.g. "RFC 5322 date with numeric offset").

## Testing

Tests live in `src/test/kotlin/at/bitfire/dav4jvm/` and mirror the main source layout:

- `ktor/` — Ktor backend tests (use Ktor MockEngine)
- Root-level — shared utilities (HttpUtils, XmlReader, Property parsing)

Tests run on the JUnit Platform. New tests are Kotest specs; existing JUnit 4 test classes still run (JUnit Vintage
engine) and are migrated to specs when rewritten. Keep specs Kotlin Multiplatform-compatible (no JVM-only Kotest
features such as annotation-based config), so they can later move to `commonTest`.

- Use `FunSpec`. Group tests with `context(…)`, one per tested method, in the order of the tested class.
- Test a behavior that several methods share once, as a table over those methods (`withTests` / `withContexts`), not per
  method. `DavResourceTest` is the reference: a table of request methods plus rule contexts like "follows redirects" or
  "207 Multi-Status throws HttpException". Table rows implement `WithDataTestName` (or use `nameFn`) so the report shows
  readable names.
- Spec bodies are `suspend`; don't wrap them in `runTest`.
- Keep test state inside the test (specs are single-instance; don't share mutable fields like a `MockEngine` between
  tests).
- Keep Arrange, Act and Assert visually separated, for instance by an empty line between the blocks.

Use Kotest assertions (`shouldBe`, collection/nullability matchers, Ktor response matchers like `shouldHaveStatus`
etc.), and convert existing JUnit/kotlin.test assertions when touching a test. Power-assert is enabled for `shouldBe`,
so failures show the values of all sub-expressions.

In assertions, prefer explicit values (e.g. `207`) over derived constants (e.g. `HttpStatusCode.MultiStatus.value`).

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
