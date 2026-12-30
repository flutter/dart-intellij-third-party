<!--* freshness: { reviewed: '2026-10-25' } *-->
# errorTreeView

## Overview
The Dart Analysis tool window (problems table with filters and settings) and actions that control the Analysis Server.

## Interface
- `DartAnalysisToolWindowFactory` - `ToolWindowFactory` creating the Dart Analysis tool window. Its `DartToolWindowManagerListener` remembers whether the tool window was visible, and reports an action event (`dart.problems.view.show`, `place=DartAnalysisToolWindow`) each time the tool window goes from hidden to visible, whatever showed it (see [analytics](../../analytics/ABOUT.md)).
- `DartProblemsView` - project `PersistentStateComponent<DartProblemsViewSettings>` owning the problems panel and its state. It also shows the notification about analysis errors when a launch finds some (`showErrorNotification`). Clicks on that notification's "Open Dart Analysis", "Don't show for this session" and "Never show again" actions report action events with `place=DartAnalysisNotification` (see [analytics](../../analytics/ABOUT.md)).
- `DartProblemsViewPanel` - tool window panel (table, toolbar, copy support). Its own (unregistered) actions report action analytics with the explicit `*_ACTION_ID` ids (`dart.problems.view.*`): filter, group by severity, server settings, jump to source, open documentation, and apply fix. The autoscroll-to-source toggle is the platform's own action; a click is reported from the panel's `AutoScrollToSourceHandler.setAutoScrollMode` override, as `AUTOSCROLL_TO_SOURCE_ACTION_ID` with the toolbar's place and the state it was switched to (`enabled`). Right-click quick fixes delegate to `DartProblemsViewLspQuickFixes` (LSP `textDocument/codeAction`) when `DartConfigurable.isLspCodeActionsEnabled` is true, and fall back to legacy `DartAnalysisServerService.askForFixesAndWaitABitIfReceivedQuickly` otherwise.
- `DartProblemsViewLspQuickFixes` - background `ActionGroup` helper that queries `textDocument/codeAction` (`CodeActionKind.QuickFix`) from the running `DartLspServerSupportProvider` server for a selected `DartProblem`, filters to matching diagnostics, resolves/applies fixes via `LspIntentionAction` inside a command, and reports `APPLY_FIX_ACTION_ID`.
- `DartProblemsTableModel` / `DartProblem` / `DartProblemsPresentationHelper` - table rows and filtering/presentation logic.
- `DartProblemsFilterForm` / `DartAnalysisServerSettingsForm` (`.java`/`.form`) - filter and server-settings popups.
- `DartProblemsViewSettings` - persisted filter/scope settings bean.
- `ReanalyzeDartSourcesAction` - in Full LSP mode, clears `DartProblemsView` and sends `dart/reanalyze` via `DartLspService.reanalyze`, or calls `DartLspService.restartServer` when stopped; in legacy/bridge mode, falls back to legacy `analysis_reanalyze` when legacy DAS is active and LSP fails or SDK `< 3.14.0-252.0.dev`, or restarts both LSP and legacy servers when neither is active; reports action analytics.
- `RestartDartAnalysisServerAction` - in Full LSP mode, calls `DartLspService.restartServer`; in legacy/bridge mode, restarts LSP via `LspServerManager.stopAndRestartIfNeeded` and legacy DAS via `restartServer()`.
- `AnalysisServerDiagnosticsAction` - gets the port via `DartLspService.getDiagnosticServerPort` (`dart/diagnosticServer`) with fallback to `diagnostic_getServerPort` for older SDKs in legacy/bridge mode, and opens `http://localhost:<port>/status`.

## Invariants
- Problems are populated from Analysis Server error notifications (DAS mode) or LSP `textDocument/publishDiagnostics` notifications.
- Active-file filtering ("Current file" / "Current package") is kept in sync by `DartEditorListener` whenever `DartProblemsView` exists and the "Dart Analysis" tool window is already available, and initialized from the currently selected local editor when `DartAnalysisToolWindowFactory.createToolWindowContent` runs.

## Side Effects
- Shows a tool window; persists filter settings.
- Restarts or reanalyzes the Analysis Server; opens a browser for diagnostics.

## Verification
- Automated tests in `com.jetbrains.lang.dart.lsp.DartLsp4jClientTest`; manually verify via the Dart Analysis tool window and its toolbar actions.
- `AnalysisServerDiagnosticsActionTest.kt` verifies the basic update logic of `AnalysisServerDiagnosticsAction`.
- `DartProblemsViewNotificationAnalyticsTest.kt` verifies the analytics events of the notification's three actions.
- `DartProblemsViewPanelAnalyticsTest.java` verifies the analytics events of the toolbar's two toggles; `DartAnalysisToolWindowFactoryTest.kt` verifies the event for the tool window being shown, by calling the listener (the test tool window manager doesn't publish it).
- `DartProblemsViewLspQuickFixesTest.kt` verifies LSP quick-fix range conversion, filtering, closed-file edits, `codeAction/resolve`, command execution, stale-version guards, server lookup, and panel gating.
