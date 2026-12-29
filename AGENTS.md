# Mandatory instructions for work on Zapret TV

**At the start of every new ChatGPT/AI coding session in this repository, read `docs/PROJECT_HANDOFF.md` before inspecting or changing code.** It contains the current branch/PR/CI state, Stable-vs-Developer rules, known regressions, and the next required work.

Then:
1. Check the live GitHub branch head, PR state, latest relevant Actions run, and uploaded artifacts/releases. The handoff is a snapshot and can become stale.
2. Read the relevant source files on the active branch; do not rely on remembered code from a previous session or another branch.
3. Work on the designated feature branch. Keep `master` unchanged unless the user explicitly authorizes a Stable change.
4. Never merge a PR, publish a Stable release/tag, or replace either channel's signing identity without explicit user approval.
5. Treat Stable (`com.zapret.tv`) and Developer (`com.zapret.tv.debug`) as separate distribution channels. A CI artifact alone does not create an in-app update.
6. Preserve the signing certificate for each installed channel. A replacement APK must have the same package ID, same signing identity, and a higher installed versionCode.
7. Verify the actual workflow result and asset/release before telling the user an APK or update is available.
8. Communicate in concise Russian. Prefer doing repository/CI work directly over asking the user to run ADB/logcat or manually manipulate build archives.
9. Never disclose credentials, tokens, keystore bytes, or signing passwords.

When finishing a meaningful task, update `docs/PROJECT_HANDOFF.md` with the actual new branch head, PR/CI/artifact state, what changed, and the next concrete action. Do not write an optimistic status that has not been verified.
