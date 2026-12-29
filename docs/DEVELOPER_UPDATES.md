# Developer APK updates

The side-by-side package `com.zapret.tv.debug` uses a separate GitHub prerelease channel.
Stable builds continue to use `/releases/latest`; Developer builds use
`/releases?per_page=20` and select the newest non-draft prerelease whose tag is
`dev-<versionCode>`.

After a successful push to `fix/master-reliability`, the CI workflow:
1. Runs unit tests and lint.
2. Builds the Developer APK with the persistent Developer-only signing key.
3. Assigns a monotonically increasing versionCode (`100000 + GITHUB_RUN_NUMBER`).
4. Publishes the APK as `zapret-tv-developer.apk` in a GitHub prerelease.
5. GitHub exposes the asset SHA-256 digest; the app verifies it before handing the APK to Android's installer.

The Developer package id remains `com.zapret.tv.debug`, separate from Stable
`com.zapret.tv`. The release signing keystore and Stable channel are not used by
this job.

## One-time install

The currently installed Developer APK was signed with an ephemeral CI debug key.
It must be removed once and replaced with the new APK signed by the persistent
Developer key. Stable `com.zapret.tv` is not removed. After this one-time switch,
subsequent Developer updates keep the same signing identity and use the in-app
**Check and update** flow.

## Signing-key scope

`signing/developer-debug.keystore.base64` is a public, test-only signing key for
the non-production `.debug` package. It must never be used to sign a Stable APK.
It is deliberately independent from the private Stable release keystore. Since
the key is public, this channel is intended only for Developer/test installations;
do not treat it as a production trust boundary.
