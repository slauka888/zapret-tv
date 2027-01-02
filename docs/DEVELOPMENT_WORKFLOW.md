# Development and release workflow

This document defines the repeatable workflow for humans and AI agents. The short mandatory rules are in the root `AGENTS.md`.

## 1. Start every session

- Read `AGENTS.md`, `docs/PROJECT_HANDOFF.md`, this file, and relevant entries in `docs/DECISIONS.md`.
- Query GitHub live. Record current branch SHA, PR base/head/status, newest Actions runs for that SHA, run event/conclusion, artifacts, and Releases.
- Confirm the working branch. Never assume the branch from a previous chat.
- Identify the user's actual goal and whether it affects Stable, Developer, installed data, signing, or distribution.

## 2. Classify the change

Before editing, classify the work:
- UI / Android TV interaction
- VPN / TUN / networking / native engine
- data migration / preferences
- diagnostics / privacy
- Developer update channel
- Stable release / signing / distribution
- documentation / build tooling

Read the relevant architecture and decision records. For high-risk changes, write down expected behavior, failure modes, rollback, and tests before implementation.

## 3. Implement safely

- Keep scope narrow and changes reversible.
- Preserve public behavior and user settings unless a change is intentional and documented.
- Add regression tests with the fix. Include failure, timeout, malformed input, lifecycle, and compatibility cases where relevant.
- Do not "fix" failing tests by deleting meaningful assertions or weakening coverage. Update tests only when the intended contract changed and document why.
- Do not introduce a new network service, telemetry endpoint, permission, dependency, or data collection without explicit product/privacy justification.
- Keep Stable and Developer packaging/signing/update paths isolated.

## 4. Verify locally and in CI

Minimum relevant checks:
```bash
./gradlew :app:testDebugUnitTest --console=plain
./gradlew :app:lintRelease --console=plain
```

Build the exact variant being distributed. CI environment currently uses JDK 21, Android platform 35, build-tools 35.0.0, NDK 27.2.12479018, and CMake 3.22.1. Robolectric downloads are configured to use Maven Central.

A workflow run validates only its exact head SHA. After each push:
- Check the newest push run for the exact branch SHA.
- Check the PR run separately; PR validation does not prove the push/publish job ran.
- Inspect all jobs and failed step logs.
- Confirm artifact names and download URLs, not just "build succeeded".
- Ignore old green runs if the branch has advanced.

## 5. Developer update acceptance gate

A Developer APK is not an in-app update merely because Actions uploaded an artifact.

Before reporting an update as available, verify all of the following:
1. Latest push workflow for the intended Developer branch head completed successfully.
2. Publish job completed successfully and created the expected GitHub prerelease.
3. Release is marked prerelease and is not a draft.
4. Expected APK asset exists, has nonzero size, and exposes a valid SHA-256 digest.
5. App update feed points to the Developer release source for the debug package.
6. Parser selects the intended newest Developer prerelease and maps the exact APK asset/digest.
7. VersionCode is greater than the installed Developer versionCode; versionName is sensible and monotonically identifiable.
8. Package ID is exactly `com.zapret.tv.debug`.
9. Signing identity matches the installed Developer channel. Never assume this; preserve the established key and verify fingerprints when safe access is available.
10. If any item is unverified, report the update as not yet confirmed.

The installed Developer app should check its Developer feed; a Stable release must never be used to update Developer or vice versa. A successful manual artifact download is not a substitute for testing the in-app update discovery path.

## 6. Stable release acceptance gate

Stable distribution is protected:
- Requires explicit user approval for the release/tag/publication step.
- Confirm intended source commit, versionName/versionCode, application ID `com.zapret.tv`, release signing certificate, ABI coverage, tests, lint, and release APK.
- Generate and validate update manifest and its APK SHA-256.
- Verify the published GitHub Release contains the intended APK and manifest.
- Never overwrite an existing Stable release or rotate Stable signing credentials without explicit approval.
- Do not merge the Draft PR unless explicitly authorized.

## 7. Android TV installation notes

- Before any update/install on the known test TV, ask the user to turn off Zapret VPN from the app's main power control. The app's active VPN previously interfered with installation.
- Prefer a verified GitHub artifact/release link. Do not ask for manual ADB/logcat unless unavoidable.
- After installation, physical TV verification is a separate milestone: app opens, package/version shown, update path, VPN start/stop, and real provider traffic behavior. Do not claim device validation based only on emulator or CI.

## 8. Documentation and handoff

After meaningful work:
- Update `docs/PROJECT_HANDOFF.md` with timestamp/date, exact branch head, PR state, newest relevant CI run, artifact/release evidence, verified/unverified state, risks, and next action.
- Add durable design rationale to `docs/DECISIONS.md`.
- Update this document and `AGENTS.md` when the process itself changes.
- Keep README user-facing; keep operational instructions in these docs.
- Prefer short factual updates over duplicated documentation.

## 9. Definition of done

A code task is complete only when:
- Change is committed to the correct branch.
- Regression tests and relevant checks pass on the exact commit.
- No unresolved CI failure is hidden.
- Handoff and decision records are updated.

A distribution task is complete only when its channel-specific acceptance gate passes. A user-facing update task is complete only when the app can discover the published update—not merely when an APK exists.


## Gmail diagnostics verification

- The Developer app uses smtp.gmail.com:465 with implicit TLS. CI may validate SMTP properties and MIME JSON attachment construction, but must not send a real email.
- Never place an App Password in repository files, Gradle properties, CI variables, screenshots, issue comments, logs, or chat. The credential is entered on the TV and encrypted with Android Keystore.
- A successful SMTP submission means Gmail accepted the message; inbox delivery and spam filtering are outside CI verification.
