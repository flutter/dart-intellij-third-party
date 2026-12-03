<!--* freshness: { reviewed: '2026-10-25' } *-->
# errorTreeView

## Overview
The Dart Analysis tool window (problems table with filters and settings) and actions that control the Analysis Server.

## Interface
- `DartAnalysisToolWindowFactory` - `ToolWindowFactory` creating the Dart Analysis tool window.
- `DartProblemsView` - project `PersistentStateComponent<DartProblemsViewSettings>` owning the problems panel and its state.
- `DartProblemsViewPanel` - tool window panel (table, toolbar, copy support). Its own (unregistered) actions report action analytics with the explicit `*_ACTION_ID` ids (`dart.problems.view.*`): filter, group by severity, server settings, jump to source, open documentation, and apply fix. The autoscroll-to-source toggle doesn't report.
- `DartProblemsTableModel` / `DartProblem` / `DartProblemsPresentationHelper` - table rows and filtering/presentation logic.
- `DartProblemsFilterForm` / `DartAnalysisServerSettingsForm` (`.java`/`.form`) - filter and server-settings popups.
- `DartProblemsViewSettings` - persisted filter/scope settings bean.
- `ReanalyzeDartSourcesAction` - `analysis_reanalyze`, or `restartServer()` when the server process isn't active; reports action analytics.
- `RestartDartAnalysisServerAction` - `restartServer()`.
- `AnalysisServerDiagnosticsAction` - gets the port via `DartLspService.getDiagnosticServerPort` (`dart/diagnosticServer`) with fallback to `diagnostic_getServerPort` for older SDKs in legacy/bridge mode, and opens `http://localhost:<port>/status`.

## Invariants
- Problems are populated from Analysis Server error notifications (DAS mode) or LSP `textDocument/publishDiagnostics` notifications.

## Side Effects
- Shows a tool window; persists filter settings.
- Restarts or reanalyzes the Analysis Server; opens a browser for diagnostics.

## Verification
- Automated tests in `com.jetbrains.lang.dart.lsp.DartLsp4jClientTest`; manually verify via the Dart Analysis tool window and its toolbar actions.
- `AnalysisServerDiagnosticsActionTest.kt` verifies the basic update logic of `AnalysisServerDiagnosticsAction`.
