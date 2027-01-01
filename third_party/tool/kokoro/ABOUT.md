<!--* freshness: { reviewed: '2027-01-01' } *-->
# kokoro

## Overview
Kokoro CI automation scripts for environment setup, building plugin artifacts, and deployment to the JetBrains Marketplace dev channel.

## Interface
- `build.sh`: Sources `setup.sh`, runs `setup`, then builds the plugin distribution zip via `run_gradle_with_retry buildPlugin` in `third_party/`.
- `deploy.sh`: Sources `setup.sh`, runs `setup`, computes the dev version with `printVersion -Pdev`, builds with `buildPlugin -Pdev --info`, then uploads `build/distributions/Dart.zip` with `curl` to `https://plugins.jetbrains.com/plugin/uploadPlugin` (`pluginId=6351`, `channel=dev`). The upload token comes from `JB_MARKETPLACE_TOKEN` or, if unset, the Kokoro keystore file `${KOKORO_KEYSTORE_DIR}/74840_jetbrains-plugin-upload-auth-token`.
- `setup.sh`: Defines `setup()` (enables `set -e`/`pipefail`, prints `java --version`, exports IPv6-preferring `JAVA_OPTS`, prints which tools the stall diagnostics will use, runs `./gradlew --version`) and these helpers:
  - `run_gradle_with_retry [--max-retries N] [--timeout-secs N] [--delay-secs N] <gradle args>` (defaults: 2 retries, 1800 s per attempt, 15 s delay), used for every Gradle call. An attempt that exceeds the timeout is killed and counts as a failure (exit code 124), so it is retried. Before it is killed, `report_gradle_stall` logs what it was doing. Any other exit code >= 128 means the command or the script was interrupted and is not retried.
  - `run_with_timeout [--on-timeout <function>] <secs> <command...>` is a portable `timeout`, since macOS lacks coreutils. It kills the command's process tree and returns 124 on timeout. If the script receives SIGINT or SIGTERM meanwhile, it kills the command and returns 130 or 143. The `--on-timeout` function runs once the time is up and before the command is killed, with its output sent to stderr. It gets at most `RUN_WITH_TIMEOUT_HOOK_MAX_SECS` seconds (default 120) and its failures are ignored.
  - `report_gradle_stall` writes diagnostics for a stalled Gradle run to the build log: the files under `${GRADLE_USER_HOME:-$HOME/.gradle}/.tmp` that Gradle is downloading, with their sizes, at the start and at the end; a `jstack` thread dump of each Gradle daemon; and a timed `curl` of the first MiB of `https://download.jetbrains.com/idea/idea-<ideaVersion>.dmg` over IPv4 and over IPv6. A step whose tool is missing is skipped with a message.
  - `run_bounded <secs> <command...>` runs a command for at most that long and ignores its result. `find_jdk_tool <name>` prints the path of a JDK tool, looking in the JDK of the `java` on PATH, then `JAVA_HOME`, then PATH. `gradle_daemon_pids` and `list_gradle_downloads` back `report_gradle_stall`.
  - `kill_tree <signal> <pid>` signals a process and all of its descendants. `child_pids <pid>` finds them with `pgrep`, or from `ps -ef` where `pgrep` is missing (Git for Windows' bash).

## Invariants
- Executes in Kokoro CI environment with Gradle wrapper (`./gradlew`).
- `build.sh` and `deploy.sh` must start in the repository root: they `source ./third_party/tool/kokoro/setup.sh` and then `cd third_party`.
- `deploy.sh` exits `1` if neither a token source nor `build/distributions/Dart.zip` is available.
- The Gradle timeout relies on the Gradle daemon cancelling its build and exiting once its client is killed. That frees the daemon's locks, so the retry can start a fresh daemon in the same checkout.
- `run_with_timeout` replaces the caller's `INT` and `TERM` traps while the command runs and resets them to the default afterwards.
- The stall diagnostics must not delay or prevent the kill: every step is bounded (30 s per thread dump, 20 s per probe, 120 s overall), and they write only to stderr, because `deploy.sh` captures the stdout of `run_gradle_with_retry`.

## Side Effects
- Downloads dependencies, invokes `./gradlew buildPlugin`, mutates the build output directory.
- When a Gradle attempt times out, fetches up to 2 MiB from `download.jetbrains.com` for the download probe.
- `deploy.sh` publishes the built zip to the JetBrains Marketplace `dev` channel over HTTPS.

## Verification
- Build / Analysis: `bash -n build.sh deploy.sh setup.sh`
- Manual (from repository root): `JB_MARKETPLACE_TOKEN=<token> ./third_party/tool/kokoro/deploy.sh`
