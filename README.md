# Antigravity Mobile

Unofficial Android client for Google Antigravity with two engines:

- **Official CLI engine (ACP):** connects to the real `agy acp` server, the same
  Agent Client Protocol endpoint the official IDE extensions use. This runs the
  shared Antigravity agent harness with its own tools, permissions, models,
  modes, plans, and artifacts. Authentication is handled by `agy` (Google
  sign-in or `GEMINI_API_KEY`).
- **Cloud engine:** the managed Antigravity agent on the Gemini Interactions API
  (`antigravity-preview-09-2026`), running tasks in a remote Linux sandbox.

## Official CLI engine (ACP)

The official app/CLI/SDK all run the same agent harness. Editors drive it over
ACP: `agy acp` speaks newline-delimited JSON-RPC on stdin/stdout. Android apps
cannot share a process with Termux, so the app can either connect to a localhost
TCP relay (shown below) or run `agy` inside the app's **Debian sandbox**.

**Local Debian mode (recommended):** tick **Run agent in Debian sandbox** on the
ACP screen. The app installs the official Linux arm64 `agy` release into the
Debian rootfs (verified against the signed manifest SHA-512) and drives it over
stdin/stdout through proot. Shell commands then use Debian's real `/bin/bash`,
so Termux's `fork/exec ... permission denied` failure does not apply. No socat
relay is needed. Enter a Gemini API key in the ACP screen (a key saved on the
main screen is reused), or tap **Sign in with Google** in the Debian sandbox for
an in-app `agy acp --login` flow. Termux sign-in is separate: the Debian sandbox
has its own HOME and cannot see Termux's `~/.gemini`, so use Termux relay mode if
you signed in there. If the engine is missing, tapping **Connect** installs it
automatically (one time).

### Termux relay mode

In **Termux** on the same device:

```bash
pkg install socat
curl -fsSL https://antigravity.google/cli/install.sh | bash
export PATH="$HOME/.local/bin:$PREFIX/bin:$PATH"
export SHELL="$PREFIX/bin/bash"
[ -f "$PREFIX/lib/libtermux-exec.so" ] && export LD_PRELOAD="$PREFIX/lib/libtermux-exec.so"
mkdir -p ~/.gemini/antigravity-cli
[ -f ~/.gemini/antigravity-cli/settings.json ] && cp ~/.gemini/antigravity-cli/settings.json ~/.gemini/antigravity-cli/settings.json.bak
cat > ~/.gemini/antigravity-cli/settings.json <<'EOF'
{"enableTerminalSandbox": false, "agentMode": "accept-edits"}
EOF
"$SHELL" -lc 'echo shell-ok'   # must print shell-ok
agy acp --login                 # Google sign-in (once)
AGY="$(command -v agy)"
socat TCP-LISTEN:8765,bind=127.0.0.1,reuseaddr,fork EXEC:"$AGY acp"
```

The `settings.json` line is required on Android: the CLI terminal sandbox needs
OS user namespaces that Termux does not provide, so every `run_command` fails
with `permission denied` (typically for
`/data/data/com.termux/files/usr/bin/bash`). Keep `enableTerminalSandbox`
`false`; do not pass `--sandbox`, and avoid `auto` mode. The `LD_PRELOAD` line
uses Termux's exec shim so the CLI can spawn Termux binaries under Android's
app-data exec restrictions. If the settings file already has custom keys, merge
these two keys instead of overwriting it.

> **App default (1.5.1+):** the app now opens workspaces in the built-in Debian
> sandbox (`cwd=/root/project`) and writes
> `enableTerminalSandbox=false` plus `SHELL=/bin/bash` itself, so shell commands
> and uploaded files work without any Termux setup. The Termux relay is still
> selectable; if a relay command hits the Android exec restriction, the app
> switches the workspace to the sandbox and reconnects automatically.

If shell commands still fail, check in Termux:

```bash
cat ~/.gemini/antigravity-cli/settings.json
echo "SHELL=$SHELL LD_PRELOAD=$LD_PRELOAD"
ls -l "$PREFIX/bin/bash"
"$PREFIX/bin/bash" -lc 'echo shell-ok'
grep -h populatePermissionConfig ~/.gemini/antigravity-cli/log/acp-server-*.log | tail -1
```

The log line should say `enableTerminalSandbox=false`.

Then in the app tap **Official CLI engine (ACP)** and **Connect** to
`127.0.0.1:8765`. The workspace path is resolved on the CLI side (default
`/data/data/com.termux/files/home`). You can also enter a Gemini API key in the
app: it is passed to `agy` through ACP `authenticate` (`_meta.apiKey`).

The client implements `initialize`, `authenticate`, `session/new`,
`session/prompt`, `session/cancel`, `session/set_config_option`, streaming
`session/update` variants (agent text, thoughts, tool calls, plans, usage,
notices), and `session/request_permission` dialogs. Each option returned by
`agy` (Allow once / Always allow / Reject) is shown as its own button; **Stop**
cancels any pending permission request. If a command was denied, start a new
session before retrying it — `agy` will refuse to re-run a denied command in the
same conversation.

## Cloud engine

Runs tasks in a remote Linux sandbox, streams reasoning/tool output over SSE,
continues conversations, and downloads the resulting environment snapshot.

## GitHub Actions (PAT)

Tap **GitHub Actions (PAT)** on the main screen to authenticate with a GitHub
personal access token and dispatch `workflow_dispatch` workflows on any repo
where your account has write access. Enter a token, optionally **Verify** it,
set **Owner**, **Repo**, **Workflow** (a file such as `android-release.yml` or
a numeric workflow id), and **Ref** (branch/tag), then tap **Trigger workflow**.
Optional **inputs JSON** is sent as the dispatch inputs. **List workflows** and
**View runs** help discover what can be triggered.

A fine-grained PAT needs repository access and `Actions: Read and write`
(plus `Contents: Read` for the ref). A classic PAT needs `repo` scope, or
`workflow` if only workflow files are touched. The token is stored only in this
app's private SharedPreferences and is sent only to `api.github.com`.

## Debian sandbox (proot)

Tap **Debian sandbox (proot)** to install a real Debian 12 (bookworm) arm64
userland inside the app, using the same proot-distro pattern as the secure
OpenCode Android build:

- Bundled proot + loader + `libtalloc` + `libandroid-shmem` are packaged as
  native libs (`libproot.so`, `libloader.so`, `libandroid-shmem.so`,
  `libtalloc.so`) and run from `nativeLibraryDir`. Android blocks exec from
  app-private files for `targetSdk 29+`, so this is the Play-compatible path.
  The app checks them with a host preflight (`proot … echo probe-ok`).
- The official `debian:bookworm` arm64 rootfs layer is resolved from the Docker
  registry and extracted with a pure-Java tar.gz extractor (symlink policy
  included). Expect ~48 MB download and ~150 MB extracted.
- `apt` sources, a DNS decoy, git safe-directory settings and the guest
  `PATH`/`HOME`/TMPDIR are configured automatically.
- A local in-app HTTP/HTTPS proxy (OS-resolver DNS + CONNECT tunnel) gives the
  guest working `apt`, `git`, `curl` and `pip` networking. `GH_TOKEN` is passed
  through from the GitHub PAT screen when present.
- Install finishes with `apt-get update`, debconf/perl recovery, and
  `apt-get install git ca-certificates`; the screen reports `proot`/apt status,
  can run a guest shell test, and has a command box for running arbitrary
  Debian commands locally (`apt update`, `ls`, `git --version`, …).

The rootfs lives at `files/debian/rootfs`; the proot toolkit is extracted by the
package manager into `nativeLibraryDir` (see `app/src/main/jniLibs/arm64-v8a`).
Preflight and probe reports are kept for diagnostics.

## Local projects and agent workspace

The home screen supports cloning HTTPS Git repositories directly into the app's
private on-device workspace. Repositories are stored under the app's
`files/projects` directory and exposed to the Debian agent as
`/root/project/<repository>`. The app installs/verifies the Debian Git
environment when needed, uses the saved GitHub PAT for authenticated HTTPS
clones when available, and opens the cloned project in the official ACP engine.

The ACP chat screen separates **Chat**, **Thinking**, and **Activity** streams:
- **Chatbox Bubble UI:** User commands appear on the **right in a yellow box** with timestamps, while AI responses stream live on the **left in a blue box** with Markdown formatting and 1-tap copy.
- **GitHub & Git Workspace Bar:** Automatically detects Git repositories, current branch, and clean/modified status.
- **Git & GitHub Tools Dialog:** View live git status, diff viewer with AI review, recent commit logs, branches, GitHub Actions runs, and an interactive Git terminal.
- **Quick Action Chips:** 1-tap shortcuts right above the chat input for `git status`, `git diff`, `git log`, `Review Diff`, `Commit & Push`, `Create PR`, `git pull`, `GitHub Actions`, and `Repo Tour`.
Connection details are collapsible so the connected experience stays focused
on the conversation; model and mode controls remain available above the
transcript. Projects created or cloned in the app use the local Debian engine,
so they do not depend on the Termux localhost relay.

## Features

- Start a task in a fresh remote sandbox and stream events live
  (`interaction.created`, `interaction.status_update`, `step.start`,
  `step.delta`, `step.stop`, `interaction.completed`).
- Project deck home screen: named Termux workspaces, each opening the ACP chat
  with its own `cwd`, plus cards for the cloud engine, GitHub Actions and the
  Debian sandbox.
- Multi-turn: pass `previous_interaction_id` to keep working in the same
  environment.
- Cancel a running interaction.
- Download the environment artifact tarball
  (`/v1beta/files/environment-{id}:download?alt=media`) and extract it safely
  (path-traversal guarded).
- Auth: Google Sign-In (account identity) or a Gemini API key.
- GitHub Actions: PAT auth, list workflows/runs, dispatch workflows on repos the
  account can write to.
- Debian sandbox: proot-installed Debian 12 with apt/git and a local network
  bridge.

> **Auth note:** Google Sign-In through `play-services-auth` returns an account
> identity, not a Gemini API access token. The cloud engine still needs a Gemini
> API key. The official CLI engine uses `agy`'s own Google sign-in instead.

### Enabling Google Sign-In

Status code **10 (`DEVELOPER_ERROR`)** means Google has no Android OAuth client
matching this package and signing certificate. Create one:

1. Google Cloud Console → **APIs & Services → Credentials**.
2. Configure the OAuth consent screen if prompted.
3. **Create credentials → OAuth client ID → Android**.
4. Package name: `com.antigravity.app`
5. SHA-1 (upload/release key): `48:D4:0D:87:FA:D3:0A:AB:EC:5B:D0:D3:5A:C5:91:3F:7F:0B:4A:FE`

If the app is distributed through Play App Signing, also add the **App signing
key certificate** SHA-1 from Play Console → App integrity; the installed build
is signed with the upload key above.

## Project layout

```
app/src/main/java/com/antigravity/app/
  HomeActivity.kt              project deck / launcher
  MainActivity.kt              cloud engine UI
  data/ProjectsStore.kt        named workspace paths for the ACP chat
  acp/AcpActivity.kt           official CLI (ACP) UI
  acp/AcpClient.kt             JSON-RPC over newline-delimited transport
  acp/AcpEngine.kt             ACP session/prompt/update mapping
  acp/AcpTransport.kt          localhost socket transport
  acp/ProcessTransport.kt      local Debian agy stdin/stdout transport
  github/GithubActivity.kt     GitHub PAT / workflow dispatch UI
  github/GitRepoHelper.kt      Git workspace inspector, diff/log/status, GitHub helper
  data/GithubApi.kt            GitHub REST client (verify, workflows, runs, dispatch)
  sandbox/DebianActivity.kt    Debian install/probe/test UI
  sandbox/Debian.kt            proot install, rootfs download, apt bootstrap
  sandbox/TarGz.kt             pure-Java tar.gz extractor
  sandbox/ProxyServer.kt       local HTTP/HTTPS proxy for guest networking
  data/ApiClient.kt            Interactions API + SSE client (org.json, OkHttp)
  data/AuthRepository.kt       SharedPreferences auth (API key / Google account)
  data/ConversationStore.kt    in-memory conversation store
  data/ArtifactManager.kt      tar download + extraction (commons-compress)
  util/Markdown.kt             lightweight markdown -> HTML
app/src/main/res/layout/activity_main.xml
app/src/main/res/layout/activity_home.xml
app/src/main/res/layout/activity_acp.xml
app/src/main/res/layout/activity_github.xml
app/src/main/res/layout/activity_debian.xml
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
3. The app requests `INTERNET` plus the background-run permissions below;
   `POST_NOTIFICATIONS` and the battery-optimization exemption are prompted
   only when the user turns on background running.

## Background running

Tap **Background running** on the home screen to keep the agent alive when the
screen is off or another app is in front. The app then:

- runs a foreground service with a low-importance **Antigravity** notification
  (Stop action included) so Android does not freeze or kill the process;
- holds a partial wake lock for the duration of the run;
- asks for `POST_NOTIFICATIONS` (Android 13+) and offers the one-tap
  **Allow background** battery-optimization exemption;
- restarts the service after a reboot when the option is still enabled.

The ACP screen also re-arms the service on connect, on resume, and whenever a
prompt starts, so an enabled background run continues without interruption.
Turning the option off (or tapping **Stop** in the notification) releases the
wake lock and ends the service.

## Limitations

- The official CLI engine needs Termux + `agy` running a localhost relay; the
  binary is not bundled in the APK.
- Cloud engine Google Sign-In does not yet yield a Gemini API bearer token; API
  key fallback.
- Cloud conversations are in-memory (no Room/persistence yet).
- No local device file access, terminal emulation, or desktop control.
