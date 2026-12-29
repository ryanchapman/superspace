# Superspace on Android

**Summary:** `apps/android` is an app for Android 14 or later on arm64, made for GrapheneOS: it needs no Google Play services. It runs the Superspace host with Claude Code and Codex **on the phone itself**, or it shows the page of a Mac paired over Tailscale. The first screen asks which; hold the app's icon and choose **Phone or Mac** to change it.

## How it runs on the phone

| Part | What it does |
| --- | --- |
| `build-runtime.ts` | Collects what the phone needs, pinned by hash: Node, git, Bash, ssh and small tools from Alpine Linux, the published `claude` and `codex`, and this repository's host and web build. |
| `android-calls.c` | Keeps Node, Bash and the small tools clear of system calls that Android's filter ends an app for. |
| `Runtime.kt` | Unpacks that into the app's own files and starts programs with the right environment. |
| `HostService.kt` | Keeps the host running in a foreground service, restarts it if it fails, and keeps the phone awake only while an agent works. |
| `NetworkProxy.kt` | Gives programs their network. They look for name servers in `/etc/resolv.conf`, which Android lacks. |
| `AccountsActivity.kt` | Signs in through `claude auth login` and `codex login --device-auth`. The app never reads the logins. |
| `AlertService.kt` | Watches the host's `/api/alerts/stream`, which holds counters only, and shows a notification when an agent needs you. |
| `PageBridge.kt`, `web/src/android.ts` | Lets the page ask for the screen lock before a risky approval, for alerts, and for sign-in. |

Claude Code is started through the musl loader, because Android has no `/lib/ld-musl-aarch64.so.1`; the program itself is unchanged. Projects live in `home/projects` inside the app's files: ask an agent to clone a repository there, and it appears in the folder list. Uninstalling the app deletes them.

## Build and install

Needs Node 23.6+, JDK 17, Gradle 9.5+, the Android SDK (platform 36), `patchelf`, `zip`, `clang` and `lld`.

```bash
npm ci
node apps/android/build-runtime.ts
cd apps/android && gradle :app:testDebugUnitTest :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The APK is about 400 MB and takes about 1 GB once installed. If Android refuses the app's older target version, add `--bypass-low-target-sdk-block` to `adb install`.

On GrapheneOS, leave the app's **Network** permission on, and leave **Dynamic code loading** via memory and storage allowed for it.

## What doesn't work on the phone

- **Git worktrees, undo to a checkpoint, and committing from the page.** The host does these only inside the Mac's sandbox. Agents can still use `git` themselves.
- **The terminal pane, live previews, computer use, SwiftUI and voice models.** They need Mac programs.
- **Scripts that start with `#!/usr/bin/env`,** including tools installed by npm. Android has no such file. Run them through their interpreter, for example `node node_modules/.bin/tsc`.
- **Plain `http://` addresses and ssh by name,** because the proxy carries only connections that ask for it. Clone over `https://`.
- **Antigravity.** It has no build for this.
- **More than one account for each agent.**

## Not yet known

On a moto g play 2026 with GrapheneOS (Android 17), a first build installed, unpacked, and ran every program's `--version`, but its host ended at start, most likely because Node set up io_uring. `android-calls.c` is the answer to that, checked under emulation on Linux only. Still open on a phone:

- whether the host, Claude Code and Codex now run whole sessions under Android's system call filter;
- how Codex runs commands. Its Linux sandbox needs bubblewrap, which isn't included and needs kernel features Android keeps from apps. So sandboxed commands fail, and Codex has to ask to run them without it; Superspace never turns the sandbox off by itself;
- how it behaves in a phone's memory, and whether Android's limit of 32 child processes for each app gets in the way.
