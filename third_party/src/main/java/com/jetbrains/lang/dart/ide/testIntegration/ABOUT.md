<!--* freshness: { reviewed: '2026-10-25' } *-->

# testIntegration

## Overview

Navigation between a Dart source file and its test.

## Interface

- `DartTestFinder`: registered as `testFinder`. It maps a file to its test
  and back using Dart naming conventions (`foo.dart` ↔ `foo_test.dart`).

## Invariants

- Uses file names and paths only. It never consults the analysis server.
- The finder reports no analytics itself. Uses of the platform's Go to Test
  action in an editor on a Dart file are reported by
  `DartNavigationActionListener`; see [analytics](../../analytics/ABOUT.md)
  for what an event means and its limits.
- `findSourceElement` returns the containing file of any element, Dart or
  not, so the platform enables Go to Test in every editor on a file in a
  project. Only Dart files are reported.

## Side Effects

- None.

## Verification

- `com.jetbrains.lang.dart.ide.testIntegration.DartTestFinderTest`
- `com.jetbrains.lang.dart.ide.testIntegration.DartGoToTestAnalyticsTest`
  performs the platform action and checks what it reports.
- `com.jetbrains.dart.analysisServer.DartServerGoToTestAnalyticsTest` does
  the same with the caret on a reference that the analysis server resolves
  to another file (it needs a Dart SDK).
