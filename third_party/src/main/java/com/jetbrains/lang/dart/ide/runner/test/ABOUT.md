<!--* freshness: { reviewed: '2026-10-25' } *-->

# test

## Overview

Run configurations for `package:test`, with results shown in the IntelliJ
SM test runner.

## Interface

- `DartTestRunConfiguration` / `...Type` / `...Producer`: create test
  configurations for a file, directory, group, or single test.
- `DartTestRunnerParameters`: extends `DartCommandLineRunnerParameters` with
  the test scope and name.
- `DartTestRunningState`: extends `DartCommandLineRunningState` and runs
  the test runner in JSON reporter mode.
- `DartTestEventsConverter`: converts JSON reporter events into SM test
  events.
- `DartTestRerunner` / `DartTestRerunnerAction`: rerun failed tests. A rerun
  that is launched reports a session event with `id=tests_rerun`, from
  `DartTestRerunner.execute` (see [analytics](../../../analytics/ABOUT.md)):
  its run profile doesn't go through `DartTestRunConfiguration.getState`,
  which reports a normal test run as `id=tests`.
- `ui/DartTestConfigurationEditorForm`: the settings editor.

## Invariants

- The converter assumes the JSON reporter protocol.
- A rerun from a test tab that was started with Debug doesn't run:
  `DartRunner` has no case for the rerun's profile
  (flutter/dart-intellij-third-party#962). So it reports no session
  either.

## Side Effects

- Spawns Dart test processes.

## Verification

- `com.jetbrains.lang.dart.ide.runner.test.DartTestRerunnerActionAnalyticsTest`
  (the session events only; nothing else here has a dedicated unit test).
