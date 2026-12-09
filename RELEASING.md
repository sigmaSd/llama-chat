# Releasing

F-Droid builds each release from its tag and publishes it with the developer's signature when its build
matches the signed APK on GitHub (reproducible builds). So the signed APK is made from the very build F-Droid
will repeat:

1. Bump `versionCode` and `versionName` in `app/build.gradle.kts`, add
   `fastlane/metadata/android/en-US/changelogs/<versionCode>.txt` and a `CHANGELOG.md` entry, commit, push.
2. Build the unsigned APK of that commit with F-Droid's build server image
   (`registry.gitlab.com/fdroid/fdroidserver:buildserver-trixie`, `fdroid build` with the app's recipe from
   fdroiddata, pointed at the commit).
3. Sign it: `scripts/sign_apk.py UNSIGNED llama-chat-X.Y.Z.apk --sdk SDK`. The key lives outside the
   repository, in `~/.local/share/llama-chat/signing` (made once by `scripts/create_signing_key.py`, with an
   encrypted backup: keep the backup and its password in separate safe places; losing the key means users
   can't update).
4. Check a second clean build against it: `scripts/verify_reproducibility.py SIGNED UNSIGNED --apksigner ...`.
5. Tag `vX.Y.Z` on that commit, push the tag, and publish a GitHub release with `llama-chat-X.Y.Z.apk`.
   F-Droid's update checker picks up the tag (`UpdateCheckMode: Tags ^v[0-9.]+$`).

The signing certificate's SHA-256 (in the F-Droid recipe's `AllowedAPKSigningKeys`) must never change.
