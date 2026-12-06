# Contributing to Kira

## Ground rules

- Every change goes through a pull request with the required checks green. `main` is protected.
- No secrets in the repository: no API keys, signing keys, pairing credentials or personal data, including in tests, fixtures and logs. Install the gitleaks pre-commit hook (`pre-commit install`); CI runs the same scan.
- No mock functionality in release builds. Fakes and fixtures live in `core/testing` and `testing/*` and can only be used from test configurations; the build enforces this.
- Nothing is called "verified" until it has run on the named platform or device and the evidence is linked.

## Module rules

The build enforces the dependency rules from [architecture §2](docs/production-plan/phase-1-architecture.md#2-repository-structure-and-project-initialization-area-1). Each module's `checkModuleRules` task fails on a disallowed module edge, and `checkDomainBoundary` fails if a `domain/*` module's production code references a sibling `domain/*` module's concrete service class instead of an SPI interface.

| From | May depend on |
| --- | --- |
| `core/*` | `core/*` |
| `domain/*` | `core/*`, `domain/*` (interfaces only) |
| `providers/*`, `integrations/*`, `platform/*` | `core/*`, `domain/*` |
| `ui/designsystem` | `domain/*`, `core/model`, `core/common`, `core/logging` |
| `ui/feature-*` | `domain/*`, `ui/designsystem`, `core/model`, `core/common`, `core/logging` |
| `app/*` | anything except test-only modules (it is the composition root) |
| `testing/*` | anything except `app/*` |

Test-only modules (`core/testing`, `testing/*`) are allowed only in test configurations, such as `commonTestImplementation`.

**Single egress point.** Only `core/net` may depend on a Ktor engine or construct an `HttpClient`. Every other module asks the egress broker for a client. `checkEgressChokePoint` fails if `HttpClient(` or `HttpClient {` appears in another module's sources.

## Dependencies

- Versions live in `gradle/libs.versions.toml`. Change them only in a reviewed PR. Automated update bots (Dependabot, Renovate) are off, so they don't queue CI runs; updates are done by hand.
- After any dependency change, regenerate the checksums and commit them with the change:

```bash
./gradlew --write-verification-metadata sha256 build
```

## Code style

- Kotlin official style, 120-column lines (`.editorconfig`).
- Errors cross module boundaries as `Outcome<T>` with a `KiraError`. Exceptions are for bugs.
- Logs never contain message content, keys, tokens or email addresses.
