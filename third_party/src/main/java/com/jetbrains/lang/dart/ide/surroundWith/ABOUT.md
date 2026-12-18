<!--* freshness: { reviewed: '2026-10-25' } *-->

# surroundWith

## Overview

"Surround With" (Ctrl+Alt+T) for Dart expressions and statements. It works
from PSI.

## Interface

- `DartExpressionSurroundDescriptor` / `DartStatementsSurroundDescriptor`:
  registered as `lang.surroundDescriptor`. They find the selected
  expression or statements and list the surrounders that apply.
- `expression/`: `DartWithParenthesisExpressionSurrounder`,
  `DartWithNotParenthesisExpressionSurrounder` (`!(expr)`), and
  `DartWithBracketsExpressionSurrounder`, all built on
  `DartWithExpressionSurrounder`.
- `statement/`: `if`, `if/else`, `while`, `do/while`, `for`, `try/catch`, and
  `try/catch/finally` surrounders, built on `DartStatementSurrounder` and the
  `Dart*StatementSurrounderBase` helpers.
- `DartSurroundWithAnalytics`: an enum of the surrounders and the names
  their uses are reported by; the two base surrounders report through it.

## Invariants

- A surrounder replaces only the selected range and returns the caret range
  for the inserted template.
- A surround that succeeded reports an action event with
  `place=DartSurroundWith` and `id=Dart.surroundWith.<name>` (see
  [analytics](../../analytics/ABOUT.md)): never the code. Only the
  surrounders listed in `DartSurroundWithAnalytics` report, matched by their
  exact class; a surrounder that is added must be added there too, and a
  test checks that every surrounder the two descriptors offer is listed.

## Side Effects

- Edits the document inside the platform write action.
- Sends an analytics event when code is surrounded.

## Verification

- `com.jetbrains.lang.dart.ide.DartSurroundWithTest`
- `com.jetbrains.lang.dart.ide.surroundWith.DartSurroundWithAnalyticsTest`
