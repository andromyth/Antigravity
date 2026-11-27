# Antigravity Mobile

Unofficial Android client for the **cloud-managed Antigravity agent** on the Gemini
Interactions API (`antigravity-preview-09-2026`). Runs tasks in a remote Linux
sandbox, streams reasoning/tool output over SSE, continues conversations, and
downloads the resulting environment snapshot.

## Features

- Start a task in a fresh remote sandbox and stream events live
  (`interaction.created`, `interaction.status_update`, `step.start`,
  `step.delta`, `step.stop`, `interaction.completed`).
- Multi-turn: pass `previous_interaction_id` to keep working in the same
  environment.
- Cancel a running interaction.
- Download the environment artifact tarball
  (`/v1beta/files/environment-{id}:download?alt=media`) and extract it safely
  (path-traversal guarded).
- Auth: Google Sign-In (account identity) or a Gemini API key.

> **Auth note:** Google Sign-In through `play-services-auth` returns an account
> identity, not a Gemini API access token. Until an OAuth token exchange is
> added, a Gemini API key is required to call the API.

## Project layout

```
app/src/main/java/com/antigravity/app/
  MainActivity.kt              single-activity Views UI
  data/ApiClient.kt            Interactions API + SSE client (org.json, OkHttp)
  data/AuthRepository.kt       SharedPreferences auth (API key / Google account)
  data/ConversationStore.kt    in-memory conversation store
  data/ArtifactManager.kt      tar download + extraction (commons-compress)
  util/Markdown.kt             lightweight markdown -> HTML
app/src/main/res/layout/activity_main.xml
```

## Build

Requirements: JDK 17, Android SDK platform 35 + build-tools 35.0.0, Gradle 9.6+
(AGP 9.5.3 bundles Kotlin support; do **not** apply `org.jetbrains.kotlin.android`).

```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
export JAVA_HOME=/path/to/jdk-17
gradle assembleDebug          # debug APK
gradle assembleRelease        # signed release APK
gradle bundleRelease          # Play Store AAB
```

Outputs:

- `app/build/outputs/apk/release/app-release.apk`
- `app/build/outputs/bundle/release/app-release.aab`

### Release signing

`app/build.gradle` reads `keystore.properties` from the repo root (git-ignored):

```properties
storeFile=/absolute/path/to/release.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Generate a keystore with:

```bash
keytool -genkeypair -v -keystore release.jks -alias antigravity \
  -keyalg RSA -keysize 4096 -validity 10000
```

## Play Store

1. Upload `app-release.aab` to the Play Console.
2. Add the app-signing SHA-256 to the Google Sign-In configuration if you
   enable OAuth.
3. The app currently requests only `INTERNET`; no other runtime permissions.

## Limitations

- Google Sign-In does not yet yield a Gemini API bearer token; API key fallback.
- Conversations are in-memory (no Room/persistence yet).
- No local device file access, terminal emulation, or desktop control.
