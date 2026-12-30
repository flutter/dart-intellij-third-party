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

# Run a command, killing it (and any subprocesses) if it runs longer than the
# given number of seconds. macOS doesn't ship coreutils `timeout`, so this is a
# portable bash version. Returns the command's exit code, or 124 on timeout.
# If this script is interrupted or terminated meanwhile, the command is killed
# too and the signal's exit code (130 or 143) is returned.
# Usage: run_with_timeout <seconds> <command...>
run_with_timeout() {
  local secs="$1"
  shift

  "$@" &
  local pid=$!

  local marker
  marker=$(mktemp)
  rm -f "$marker"
  (
    sleep "$secs"
    if kill -0 "$pid" 2>/dev/null; then
      touch "$marker"
      echo "Timed out after ${secs}s: $*" >&2
      kill_tree TERM "$pid"
      sleep 10
      kill_tree KILL "$pid"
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

# Run a gradle command, bounding each attempt with a timeout and retrying on
# failure to handle transient errors.
# See:
# - https://github.com/flutter/flutter-intellij/issues/9009
# - https://github.com/flutter/flutter-intellij/issues/9021
# Gradle has no overall timeout of its own, so a stalled IDE download on the
# mac VMs previously hung the first attempt until the 3h Kokoro VM timeout and
# the retries never ran. Killing the Gradle client makes the daemon cancel the
# build and exit, so the next attempt starts with a fresh daemon.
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
    run_with_timeout "$timeout_secs" "$gradlew_cmd" "${gradle_args[@]}" || exit_code=$?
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

  run_gradle_with_retry --version
}
