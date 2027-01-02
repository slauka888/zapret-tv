# Mandatory instructions for AI agents and contributors

This file is the repository's operating contract. Follow it before making changes.

## Mandatory session startup

1. Read `AGENTS.md` (this file) and `docs/PROJECT_HANDOFF.md` first, before code exploration.
2. Read `docs/DEVELOPMENT_WORKFLOW.md` for the required engineering, CI, release, and communication process.
3. Read `docs/DECISIONS.md` before changing architecture, packaging, update channels, networking, VPN/TUN, privacy, or signing.
4. Query live GitHub state: current branch head, open PRs and their base/head/status, newest relevant Actions runs, job failures/logs, artifacts, and Releases. Handoff notes are snapshots, never live truth.
5. Inspect the exact source files and tests on the active branch. Never assume previous-session memory or a different branch matches the checkout.

## Product and release invariants

- `master` is the Stable line. Do not push feature work directly to it.
- Stable package is `com.zapret.tv`; Developer package is `com.zapret.tv.debug`. Keep application IDs, update feeds, versioning, and signing identities separate.
- Android in-place updates require the same application ID, same signing certificate, and a higher versionCode. Verify all three; never infer compatibility from a successful APK build.
- Never regenerate, replace, expose, or casually rotate a signing key for an installed channel. Never print keystore bytes, passwords, tokens, or credentials in chat, logs, issues, or docs.
- A GitHub Actions artifact is a downloadable CI output, not an in-app update. A Developer update is available only after the intended prerelease is published with the expected APK asset and digest, and the app's actual feed/parser can discover it. A Stable update is available only after the approved Stable release and manifest are published.
- Do not say an APK/update is ready until the exact latest intended workflow run succeeded and the corresponding artifact/release asset is verified. For self-update, verify release metadata, asset name, digest, versionCode/versionName, package ID, and signing identity where possible.
- Stable release tags, Stable signing changes, PR merges, force pushes, destructive repository actions, and production distribution require explicit user approval. Do not interpret a general request to "fix", "finish", or "continue" as permission to merge or publish Stable.
- Keep PRs Draft until the user explicitly approves promotion, unless the user specifically asks otherwise.
- Never overwrite a newer Developer prerelease with an older or superseded workflow run. Publish only from the current intended branch head and use monotonic versioning.

## Engineering principles

- Prefer small, reviewable, reversible changes. Avoid broad refactors mixed with bug fixes.
- Preserve existing user data and settings. Migrations must be explicit, idempotent, backward-compatible where practical, and covered by tests.
- Add or update tests for every bug fix and behavior change. Test edge cases and failure paths, not only the happy path.
- Do not weaken tests merely to make CI green. If behavior intentionally changes, update assertions to the new documented contract and add coverage for the intended behavior.
- Treat network, VPN, TUN, DNS, QUIC, IPv4/IPv6, Android lifecycle, and update/install code as high-risk. Validate packet bounds, timeouts, resource limits, cancellation, and cleanup.
- Keep diagnostics local and privacy-safe. Do not add automatic telemetry/report uploads. Any user-initiated sharing must be explicit and disclose what is shared.
- Never log secrets, tokens, full device identifiers, private network identifiers, or unnecessary user traffic content. Minimize collected data and document any new diagnostic field.
- Avoid unnecessary dependencies. Pin or constrain versions where appropriate and explain new dependency/security implications.
- Preserve Android TV usability: Russian UI, D-pad/focus navigation, readable TV layouts, low-memory devices, supported Android versions and ABIs.
- Preserve license notices and attribution for vendored/native code. Do not silently replace upstream components or change license obligations.
- Do not claim technical compatibility, bypass effectiveness, device testing, or security properties without evidence.

## Git and CI discipline

- Work only on the designated feature branch; verify branch before every write.
- Never commit generated secrets, local.properties, signing properties, keystores, APKs, or private diagnostic exports unless the file is an explicitly approved protected CI secret mechanism. A deliberately stored encrypted/base64 CI signing asset is still sensitive: never print or copy its contents into messages.
- Use descriptive commit messages. Keep changes scoped and inspect the final diff.
- Run relevant tests and lint before declaring completion. CI is authoritative for the committed revision; a green run for an older SHA does not validate a newer SHA.
- When multiple runs overlap, identify the newest run for the exact head SHA and event. Do not mistake cancelled/superseded runs for a failure or success.
- Inspect job logs on failure, fix the root cause, and rerun. Never repeatedly rerun without understanding the failure.
- After pushing, verify the exact commit SHA and resulting workflow. Before reporting an artifact, verify its exact name, download availability, and associated run.
- Do not merge, tag, or publish Stable without explicit approval.

## Communication with the user

- Communicate in Russian, directly and concisely. State facts, not optimism.
- Distinguish clearly: code committed, CI running, CI passed, artifact uploaded, prerelease published, app detects update, user installed update. These are separate milestones.
- If a task is still running, say exactly which step is active and what remains. Do not say "done" while a required step is pending.
- If a prior claim was wrong, acknowledge it plainly, correct it, and explain the actual state without excuses.
- Do not ask the user to perform ADB/logcat/archive tasks if repository and CI tools can do the work.
- Before asking the user to update the TV, remind them to turn off Zapret VPN first; previous installs failed while the app's own VPN was active.
- Ask only for information or physical verification that genuinely cannot be obtained from the repository/CI.

## Required session close-out

After meaningful work:
1. Update `docs/PROJECT_HANDOFF.md` with current branch/head, PR state, latest exact-SHA CI run, artifacts/releases, verified facts, open risks, and one concrete next action.
2. Add durable architectural/product decisions to `docs/DECISIONS.md`; do not leave important rationale only in chat or commit messages.
3. Update workflow docs if the process changed.
4. Ensure docs do not contain secrets or stale claims. Date state snapshots and label unverified items.
5. In the final user message, summarize what changed, what is verified, what remains, and the next step.

If instructions conflict, preserve user data and Stable release safety first; ask before irreversible or externally visible Stable actions.
