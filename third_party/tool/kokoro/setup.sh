#!/bin/bash

# Print the PIDs of a process's direct children. Git for Windows' bash has no
# `pgrep`, so fall back to the PID and PPID columns of `ps -ef`.
# Usage: child_pids <pid>
child_pids() {
  local parent="$1"
  if command -v pgrep >/dev/null 2>&1; then
    pgrep -P "$parent" 2>/dev/null
  else
    ps -ef 2>/dev/null | awk -v parent="$parent" '
      NR == 1 {
        for (i = 1; i <= NF; i++) {
          if ($i == "PID") pid_col = i
          if ($i == "PPID") ppid_col = i
        }
        next
      }
      pid_col && ppid_col && $ppid_col == parent { print $pid_col }
    '
  fi
}

# Send a signal to a process and all of its descendants.
# Usage: kill_tree <signal> <pid>
kill_tree() {
  local sig="$1"
  local pid="$2"
  local child
  for child in $(child_pids "$pid"); do
    kill_tree "$sig" "$child"
  done
  kill "-$sig" "$pid" 2>/dev/null || true
}

# Run a command for at most the given number of seconds, then kill it and its
# subprocesses. Unlike run_with_timeout it sets no traps and its result is
# ignored, so run_with_timeout's watchdog can use it for diagnostics.
# Usage: run_bounded <seconds> <command...>
run_bounded() {
  local secs="$1"
  shift

  "$@" &
  local pid=$!

  local waited=0
  while kill -0 "$pid" 2>/dev/null; do
    if [[ $waited -ge $secs ]]; then
      echo "Gave up after ${secs}s: $*" >&2
      kill_tree KILL "$pid"
      break
    fi
    sleep 1
    waited=$((waited + 1))
  done
  wait "$pid" 2>/dev/null || true
}

# Run a command, killing it (and any subprocesses) if it runs longer than the
# given number of seconds. macOS doesn't ship coreutils `timeout`, so this is a
# portable bash version. Returns the command's exit code, or 124 on timeout.
# If this script is interrupted or terminated meanwhile, the command is killed
# too and the signal's exit code (130 or 143) is returned.
# With --on-timeout, the named function runs once the time is up and before the
# command is killed, to report what the command is doing. Its output goes to
# stderr. It gets at most RUN_WITH_TIMEOUT_HOOK_MAX_SECS seconds (default 120)
# and its failures are ignored, so it can't keep the command from being killed.
# Usage: run_with_timeout [--on-timeout <function>] <seconds> <command...>
run_with_timeout() {
  local on_timeout=""
  if [[ "$1" == "--on-timeout" ]]; then
    on_timeout="$2"
    shift 2
  fi
  local secs="$1"
  shift
  local hook_max_secs="${RUN_WITH_TIMEOUT_HOOK_MAX_SECS:-120}"

  "$@" &
  local pid=$!

  local marker
  marker=$(mktemp)
  rm -f "$marker"
  (
    sleep "$secs"
    if kill -0 "$pid" 2>/dev/null; then
      # From here on nothing may stop the command from being killed, so don't
      # let a failing step end this subshell.
      set +e
      echo "Timed out after ${secs}s: $*" >&2
      if [[ -n "$on_timeout" ]]; then
        run_bounded "$hook_max_secs" "$on_timeout" >&2
      fi
      # The command may have finished while the hook ran.
      if kill -0 "$pid" 2>/dev/null; then
        touch "$marker"
        kill_tree TERM "$pid"
        sleep 10
        kill_tree KILL "$pid"
      fi
    fi
  ) &
  local watchdog=$!

  # The command runs in the background, where Ctrl-C doesn't reach it, so note
  # the signal here and stop the command ourselves.
  local interrupted=0
  trap 'interrupted=1' INT TERM

  local exit_code=0
  wait "$pid" || exit_code=$?

  trap - INT TERM
  if [[ $interrupted -eq 1 ]]; then
    kill_tree TERM "$pid"
  fi

  # Stop the watchdog before its `sleep`. If the sleep dies first, the watchdog
  # reports it ("Terminated: 15 sleep ...") in the build log.
  local watchdog_children
  watchdog_children=$(child_pids "$watchdog") || true
  kill -TERM "$watchdog" 2>/dev/null || true
  local child
  for child in $watchdog_children; do
    kill_tree TERM "$child"
  done
  wait "$watchdog" 2>/dev/null || true

  if [[ $interrupted -eq 1 ]]; then
    rm -f "$marker"
    return $exit_code
  fi
  if [[ -f "$marker" ]]; then
    rm -f "$marker"
    return 124
  fi
  return $exit_code
}

# Print the path of a JDK tool such as `jstack`. Prefer the JDK of the `java`
# on PATH, which is the one the Gradle daemon runs on, then JAVA_HOME, then
# PATH. Prints nothing and returns 1 if the tool isn't found.
# Usage: find_jdk_tool <name>
find_jdk_tool() {
  local name="$1"
  local java_home
  java_home=$(java -XshowSettings:properties -version 2>&1 \
    | sed -n 's/^ *java\.home = //p' | head -n 1 | tr -d '\r') || true
  local home
  for home in "$java_home" "$JAVA_HOME"; do
    if [[ -n "$home" && -x "$home/bin/$name" ]]; then
      echo "$home/bin/$name"
      return 0
    fi
  done
  command -v "$name" 2>/dev/null
}

# Print the PIDs of the running Gradle daemons.
# Usage: gradle_daemon_pids
gradle_daemon_pids() {
  local jps
  local pids=""
  if jps=$(find_jdk_tool jps); then
    pids=$("$jps" -l 2>/dev/null | awk '/GradleDaemon/ { print $1 }') || true
  fi
  if [[ -z "$pids" ]] && command -v pgrep >/dev/null 2>&1; then
    pids=$(pgrep -f GradleDaemon 2>/dev/null) || true
  fi
  echo "$pids"
}

# List the files Gradle is downloading right now, with their sizes.
# Usage: list_gradle_downloads
list_gradle_downloads() {
  local dir="${GRADLE_USER_HOME:-$HOME/.gradle}/.tmp"
  echo "Downloads in progress in $dir at $(date -u '+%H:%M:%SZ'):"
  ls -l "$dir"/gradle_download* 2>/dev/null || echo "  (none)"
}

# Report what a stalled Gradle run is doing, for the build log:
# - the partly downloaded files and their sizes, at the start and at the end,
#   which shows whether a download is stuck, slow or already complete;
# - a thread dump of each Gradle daemon, which shows what it is waiting for;
# - how fast this machine can fetch the first megabyte of the IDE archive that
#   the mac VMs download, over IPv4 and over IPv6.
# Every step is bounded: 30 seconds per thread dump and 20 per probe.
# Usage: report_gradle_stall
report_gradle_stall() {
  echo "--- Gradle stall diagnostics, $(date -u '+%Y-%m-%dT%H:%M:%SZ') ---"
  list_gradle_downloads

  local jstack
  local daemon_pid
  local daemon_pids
  daemon_pids=$(gradle_daemon_pids)
  if ! jstack=$(find_jdk_tool jstack); then
    echo "No thread dump: jstack not found."
  elif [[ -z "$daemon_pids" ]]; then
    echo "No thread dump: no Gradle daemon found."
  else
    for daemon_pid in $daemon_pids; do
      echo "Thread dump of Gradle daemon $daemon_pid:"
      run_bounded 30 "$jstack" "$daemon_pid"
    done
  fi

  local properties="./gradle.properties"
  if [[ ! -f "$properties" ]]; then
    properties="./third_party/gradle.properties"
  fi
  local idea_version=""
  if [[ -f "$properties" ]]; then
    idea_version=$(awk -F= '/^[[:space:]]*ideaVersion[[:space:]]*=/ {
      gsub(/[[:space:]]/, "", $2); print $2; exit }' "$properties")
  fi
  if ! command -v curl >/dev/null 2>&1; then
    echo "No download probe: curl not found."
  elif [[ -z "$idea_version" ]]; then
    echo "No download probe: ideaVersion not found in $properties."
  else
    local url="https://download.jetbrains.com/idea/idea-$idea_version.dmg"
    local ip_flag
    for ip_flag in -4 -6; do
      echo "Download probe: first MiB of $url, curl $ip_flag:"
      curl "$ip_flag" -sS -L -o /dev/null --max-time 20 -r 0-1048575 \
        -w '  http=%{http_code} ip=%{remote_ip} redirects=%{num_redirects} dns=%{time_namelookup}s connect=%{time_connect}s tls=%{time_appconnect}s first_byte=%{time_starttransfer}s total=%{time_total}s bytes=%{size_download}\n' \
        "$url"
    done
  fi

  list_gradle_downloads
  echo "--- End of Gradle stall diagnostics ---"
}

# Run a gradle command, bounding each attempt with a timeout and retrying on
# failure to handle transient errors.
# See:
# - https://github.com/flutter/flutter-intellij/issues/9009
# - https://github.com/flutter/flutter-intellij/issues/9021
# Gradle has no overall timeout of its own, so a stalled IDE download on the
# mac VMs previously hung the first attempt until the 3h Kokoro VM timeout and
# the retries never ran. Killing the Gradle client makes the daemon cancel the
# build and exit, so the next attempt starts with a fresh daemon. Before a
# timed-out attempt is killed, report_gradle_stall logs what it was doing.
# Usage: run_gradle_with_retry [--max-retries N] [--timeout-secs N]
#                              [--delay-secs N] <gradle_args...>
run_gradle_with_retry() {
  local max_retries=2
  # Per attempt. Passing Kokoro builds normally finish in under 15 minutes; the
  # slowest on record took 27. Three attempts still fit the 3h VM timeout.
  local timeout_secs=1800
  local delay_secs=15

  while [[ $# -gt 0 ]]; do
    case "$1" in
      --max-retries|--timeout-secs|--delay-secs)
        if [[ $# -lt 2 ]]; then
          echo "Error: $1 requires an argument." >&2
          return 1
        fi
        if [[ ! "$2" =~ ^[0-9]+$ ]]; then
          echo "Error: $1 requires a non-negative integer." >&2
          return 1
        fi
        case "$1" in
          --max-retries) max_retries="$2" ;;
          --timeout-secs) timeout_secs="$2" ;;
          --delay-secs) delay_secs="$2" ;;
        esac
        shift 2
        ;;
      *)
        break
        ;;
    esac
  done

  local gradle_args=("$@")
  local total_attempts=$((1 + ${max_retries:-0}))
  local ATTEMPT=1
  local exit_code=0

  local gradlew_cmd="./gradlew"
  if [[ ! -x "$gradlew_cmd" ]]; then
    gradlew_cmd="./third_party/gradlew"
  fi

  echo "Gradle retry config: max_retries=$max_retries, total_attempts=$total_attempts, timeout_secs=$timeout_secs, delay_secs=$delay_secs" >&2

  while [[ $ATTEMPT -le $total_attempts ]]; do
    echo "Running $gradlew_cmd ${gradle_args[*]} (Attempt $ATTEMPT of $total_attempts)..." >&2

    exit_code=0
    run_with_timeout --on-timeout report_gradle_stall "$timeout_secs" \
      "$gradlew_cmd" "${gradle_args[@]}" || exit_code=$?
    if [[ $exit_code -eq 0 ]]; then
      echo "Gradle command completed successfully." >&2
      return 0
    fi
    # 124 is our own timeout; any other code >=128 means the command or this
    # script was interrupted.
    if [[ $exit_code -ge 128 ]]; then
      echo "Gradle command interrupted. Exiting." >&2
      return $exit_code
    fi

    echo "Gradle command failed on attempt $ATTEMPT (exit code $exit_code)." >&2

    if [[ $ATTEMPT -eq $total_attempts ]]; then
      echo "All $total_attempts attempts failed." >&2
      return $exit_code
    fi

    echo "Waiting $delay_secs seconds before retrying..." >&2
    sleep $delay_secs
    ATTEMPT=$((ATTEMPT + 1))
  done
}

setup() {
  # Fail on any error.
  set -e
  # Prevent pipeline failures from being masked (e.g. printVersion | tail).
  set -o pipefail

  java --version

  # Enable verbose output for Gradle
  export JAVA_OPTS=" -Djava.net.preferIPv4Stack=false -Djava.net.preferIPv6Addresses=true"

  # Name the tools report_gradle_stall will use, so that a missing one shows in
  # every build log and not only after a stall.
  echo "Stall diagnostics tools: jstack=$(find_jdk_tool jstack || echo missing), jps=$(find_jdk_tool jps || echo missing), curl=$(command -v curl || echo missing)"

  run_gradle_with_retry --version
}
