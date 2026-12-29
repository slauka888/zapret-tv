# Architecture and product decision log

This is the durable record of decisions that must survive chat/session loss. Add dated entries when changing product behavior, architecture, privacy, packaging, signing, update feeds, or release process. Newer decisions supersede older ones explicitly; do not silently erase rationale.

## 2026-12-29 — Stable and Developer are isolated distribution channels

**Decision**
- Stable package: `com.zapret.tv`.
- Developer package: `com.zapret.tv.debug`.
- Each channel has its own signing identity, version progression, update feed, and release path.
- In-place Android update compatibility requires identical application ID and signing certificate and a higher versionCode.

**Reason**
A CI APK or a build with a similar version label is not enough to update an installed app. Channel separation protects the Stable installation from experimental builds.

**Consequences**
- Never replace either channel's signing key without explicit user approval and a migration plan.
- Never publish Stable from feature-branch CI.
- Developer builds may be published as GitHub prereleases only after the verified Developer workflow succeeds.
- PR artifacts are for CI/download testing; they do not by themselves imply an in-app update exists.

## 2026-12-29 — Explicit release approval is required

**Decision**
Do not merge Draft PRs, create Stable tags/releases, rotate Stable signing credentials, or publish Stable without explicit user approval.

**Reason**
These actions are externally visible and can affect installed users or make rollback difficult.

## 2026-12-29 — CI success and update availability are separate claims

**Decision**
Report build, artifact upload, prerelease publication, app update discovery, and physical device installation as separate milestones.

**Reason**
The app checks a release feed and validates release metadata; a generic Actions artifact is not discoverable through that mechanism.

## 2026-12-29 — Diagnostics remain local and user-controlled

**Decision**
Diagnostic reports are stored locally and shared only through an explicit user action. No automatic report upload or third-party telemetry endpoint.

**Reason**
Reports can include device and network operational context. Privacy minimization and user control take precedence over convenience.

## 2026-12-29 — Handoff is mandatory, live GitHub state is authoritative

**Decision**
Every meaningful session updates `docs/PROJECT_HANDOFF.md`. Every new agent session reads it, then verifies the current GitHub state.

**Reason**
Chat context can be lost and documentation snapshots can become stale. Handoff provides continuity; live repository/CI state prevents stale claims.

## Template for new decisions

### YYYY-MM-DD — Short decision title

**Context:** What problem or constraint prompted the decision?

**Decision:** What is the chosen behavior?

**Alternatives:** What reasonable options were considered?

**Consequences:** What must future contributors preserve, test, or migrate?

**Status:** Accepted / Superseded / Rejected.
