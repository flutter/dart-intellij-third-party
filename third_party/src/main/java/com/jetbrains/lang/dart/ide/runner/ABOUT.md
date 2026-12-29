<!--* freshness: { reviewed: '2026-10-25' } *-->

# runner

## Overview

Run and debug support for Dart: run configurations, the debug program
runner, breakpoints, and console hyperlinking. The VM Service debugger, the
command-line, remote, and webdev configurations, and the `package:test`
integration live in subpackages.

## Interface

- `DartRunner`: the debug-only `GenericProgramRunner` for command-line,
  test, remote-debug, and webdev configurations. For local configurations it
  creates a DAS execution context, then starts a `DartVmServiceDebugProcess`.
- `DartLineBreakpointType`, `DartExceptionBreakpointType` +
  `DartExceptionBreakpointProperties`: the XDebugger breakpoint types.
- `DartConsoleFilterProvider`, `DartConsoleFilter`,
  `DartRelativePathsConsoleFilter`, `DartPositionInfo`: turn stack-trace
  locations in the console into links.
- `DartConsoleLinks` (package-private): the file link that both filters
  add, which reports an analytics event when it is followed.
- `DartExecutionHelper`: shows and clears analysis-issue notifications at
  launch time and computes the scope of files that can affect execution.
- `actions/DartPopFrameAction`: the debugger's "Drop Frame (Dart)" button. A
  click that asked the debugger to drop a Dart frame reports an action event
  with the explicit id `Dart.debugger.dropFrame` (`DartPopFrameAction.ID`):
  debug sessions create their own instances, which aren't registered with
  the `ActionManager`. Never the frame. The event counts requests, not
  successful drops, and its `place` is the debugger toolbar's
  (`DebuggerToolbar`; read from the 2026.1 platform, not tried).
- `base/`: `DartRunConfiguration` (interface), `DartRunConfigurationBase`
  (shared base for command-line and test configurations), and
  `DartDebuggerEditorsProvider`.
- `util/`: `DartTestLocationProvider` (an `SMTestLocator` for test tree
  navigation) and `TestUtil`.

## Subdirectories & Boundaries

- [./server/ABOUT.md](./server/ABOUT.md): command-line, remote-debug, and
  webdev configurations, plus the VM Service debugger.
- [./test/ABOUT.md](./test/ABOUT.md): `package:test` run configurations and
  the SM test-runner integration.

## Invariants

- `DartRunner.canRun` accepts only the Debug executor. Plain "Run" uses each
  configuration's own state.
- Configuration types and producers are registered in `META-INF/plugin.xml`.
- `DartConsoleFilterProvider` adds `DartConsoleFilter` to every console that
  uses the predefined filters: other plugins' consoles and the Flutter run
  console among them, and the Terminal (read from the 2026.1 platform, not
  run). The Dart run and test consoles turn the predefined filters off and
  add their own `DartConsoleFilter` and `DartRelativePathsConsoleFilter`;
  the pub console adds both on top of the provider's, and the Dart Webdev
  Server console adds both too; the webdev run console adds only
  `DartRelativePathsConsoleFilter`.
- Following a file link that either filter added reports an action event
  with `place=DartConsole` and `id=Dart.console.openFile` (see
  [analytics](../../analytics/ABOUT.md)): never the path or the line of
  output. The link is a subclass of the platform's `OpenFileHyperlinkInfo`,
  so the platform treats it as before. The VM service link reports nothing.

## Side Effects

- Launches Dart processes and opens VM Service WebSocket connections
  (through the subpackages).

## Verification

- `com.jetbrains.lang.dart.ide.runner.DartConsoleFilterTest`
- `com.jetbrains.lang.dart.ide.runner.DartConsoleLinkAnalyticsTest`
- `com.jetbrains.lang.dart.ide.runner.actions.DartPopFrameActionTest`
- See the subpackage ABOUT files for debugger and test-runner coverage.
