# Antigravity Mobile

Unofficial Android client for **Google Antigravity** — run an agent from your phone.

[![Android build](https://github.com/andromyth/Antigravity/actions/workflows/android-build.yml/badge.svg)](https://github.com/andromyth/Antigravity/actions/workflows/android-build.yml)
[![Latest release](https://img.shields.io/github/v/release/andromyth/Antigravity)](https://github.com/andromyth/Antigravity/releases/latest)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

> **Unofficial.** Not affiliated with, sponsored by, or endorsed by Google.
> "Google", "Gemini", and "Antigravity" are trademarks of Google LLC.

## Engines

| Engine | Run | Auth |
| --- | --- | --- |
| **Antigravity CLI (ACP)** | Official `agy acp` in the Debian 12 sandbox, or over a Termux relay | Gemini API key or Google sign-in |
| **OpenCode** | `opencode acp` in the Debian sandbox | OpenRouter API key |
| **Cloud** | Managed agent on the Gemini Interactions API | Gemini API key |

## Requirements

- Android 8.0 (API 26) or newer, arm64.
- To build: JDK 17, Android SDK 35, Gradle 9.6+.

## Install

Download `app-release.apk` from the [latest release](https://github.com/andromyth/Antigravity/releases/latest) and sideload it.

## Quick start

1. Open the app.
2. Choose **Agent chat (ACP)**, select an engine, and tap **Connect**.
3. Chat. The **⌘** button opens commands, models, modes, and workspace tools.

The first connect downloads the selected engine into the Debian sandbox. Git tools, GitHub Actions dispatch, and background running are available from the home screen.

## Termux relay (optional)

Use this instead of the Debian sandbox:

```bash
pkg install socat
curl -fsSL https://antigravity.google/cli/install.sh | bash
export PATH="$HOME/.local/bin:$PREFIX/bin:$PATH"
export SHELL="$PREFIX/bin/bash"
[ -f "$PREFIX/lib/libtermux-exec.so" ] && export LD_PRELOAD="$PREFIX/lib/libtermux-exec.so"
mkdir -p ~/.gemini/antigravity-cli
cat > ~/.gemini/antigravity-cli/settings.json <<'EOF'
{"enableTerminalSandbox": false, "agentMode": "accept-edits"}
EOF
agy acp --login
AGY="$(command -v agy)"
socat TCP-LISTEN:8765,bind=127.0.0.1,reuseaddr,fork EXEC:"$AGY acp"
```

In the app, untick **Run agent in Debian sandbox**, set host `127.0.0.1` and port `8765`, then tap **Connect**.

## Build

```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
export JAVA_HOME=/path/to/jdk-17
gradle assembleRelease   # signed APK
gradle bundleRelease     # Play Store AAB
```

Signing reads `ANDROID_KEYSTORE_PATH`, `ANDROID_KEYSTORE_PASSWORD`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD` from the environment.

Outputs:

- `app/build/outputs/apk/release/app-release.apk`
- `app/build/outputs/bundle/release/app-release.aab`

## License

[MIT](LICENSE). Bundled third-party binaries keep their upstream licenses; the `agy`, OpenCode, and Debian binaries are downloaded at runtime.
