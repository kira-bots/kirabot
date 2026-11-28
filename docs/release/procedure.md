# Kira Bot R1 — Release Procedure (T-R1-CI-04)

1. Verify `compile-check.yml`, `pr.yml`, `integration.yml`, and `ui.yml` are all green on the release candidate commit.
2. Confirm `docs/dev/provider-policy.md` is dated within 30 days and `docs/qualification/r1-device-matrix.md` has all required Tier A physical hardware sign-offs.
3. Dispatch `.github/workflows/release.yml` with `version=<semver>` and `dry_run=true` first; inspect uploaded `checksums.sha256` and `manifest-meta.txt`.
4. After owner approval, sign and notarize platform artifacts using official CLIs (`xcodebuild`, `notarytool`, Play App Signing / Play Developer API) in the protected release environment, sign `release-manifest.json` with the offline Ed25519 release key, and verify with `ReleaseManifestVerifier`.
5. Never publish publicly to App Store / Google Play / GitHub Releases without explicit owner go-ahead.
