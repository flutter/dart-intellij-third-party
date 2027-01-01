<!--* freshness: { reviewed: '2026-12-28' } *-->
# lsp

## Overview
LSP integration between the IntelliJ Platform LSP client and the Dart Analysis Server.
In production (Full LSP mode), the plugin launches `dart language-server --protocol=lsp`
directly over stdio for all Dart SDK versions. Legacy Bridge mode (an in-process loopback
socket translating requests into DAS `lsp.handle` calls on the [analyzer](../analyzer/ABOUT.md)
connection) remains on disk and is the default in unit tests until legacy code is removed (#933).

## Interface
- `DartFullLspMode`: reports whether Full LSP mode is active (always `true` in production;
  defaults to `false` in unit test mode unless `enabledInTests` is set).
- `DartBridgeLspServer`: the legacy bridge `DartLanguageServer`. Its KDoc describes the request flow.
- `DartBridgeLspServerManager`: project service that opens the loopback `ServerSocket` and runs the bridge.
- `DartLspServerDescriptor`: `LspServerDescriptor` that runs as `"Dart Analysis Server"` over
  `LspCommunicationChannel.StdIO` with `computeRoots(project)` and `createCommandLine()` (wired to
  `createFullLspCommandLine`) in Full LSP mode, or `"Dart (Bridge)"` over
  `LspCommunicationChannel.Socket(port, startProcess = false)` in Bridge mode. Its `lspServerListener`
  connects to DTD and, in Full LSP mode, clears notifications and syncs `DartProblemsView.setCurrentFile`
  on initialization, and resets `DartLspConfigurationSync`, clears `DartProblemsView`, and shows a terse
  termination notification on unexpected shutdown (skipping when a replacement server is already running).
  Also populates `processId` and `rootUri`/`rootPath` in `createInitializeParams()`, advertises Dart's
  `codeActionKind.valueSet`, `experimental.supportsWindowShowMessageRequest`, and
  `initializationOptions.allowOpenUri`, and defines `DartLspCodeActionsSupport` (excludes `source` /
  `source.*` code actions from `Alt+Enter` intentions), `DartLspCompletionSupport`,
  `DartLspSemanticTokensSupport`, and `DartLsp4jClient` (which handles `publishDiagnostics`,
  `publishClosingLabels`, modal-safe `window/showMessageRequest`, and `dart/openUri`).
- `DartLspServerSupportProvider`: provider registered in plugin.xml; starts `DartLspServerDescriptor`
  on `fileOpened` and exposes `LspServerWidgetItem` in the Language Services status bar widget in Full
  LSP mode (no-op and hidden in Bridge mode).
- `DartLanguageServer`: custom protocol extensions (`dart/textDocument/super`, `dart/diagnosticServer`,
  `dart/connectToDtd`, `dart/reanalyze`), `DartLanguageClient` (`dart/textDocument/publishClosingLabels`,
  `dart/openUri`), `DartOpenUriParams`, `DiagnosticServerResult`, `ConnectToDtdParams`, and the
  `DartLspService` lifecycle (`canStartServer`, `ensureServerStarted`, `stopServer`, `restartServer`,
  off-EDT `onWorkspaceOrSdkChanged`) and request helper object.
- `DartLspDiagnosticConverter`: converts LSP diagnostics into legacy `AnalysisError`s for the
  Dart Analysis tool window and Project View.
- `DartLspClosingLabelsService` (with `DartPublishClosingLabelsParams`, `DartLspClosingLabel`):
  project service that holds closing labels published over LSP.
- `DartLspConfigurationSync` (with internal `DartLspConfigurationPushState`): tracks the last
  `dart` section sent to the server and requests another pull when the settings change.
- `DartLspWorkspaceConfiguration`: builds the `dart` section with `inlayHints`, the IDE's Dart
  `lineLength` (omitting negative margins so Dart can use its own default; a valid
  `formatter.page_width` in `analysis_options.yaml` still takes precedence), and (in Full LSP mode)
  `analysisExcludedFolders` via `excludedFolders` (sorted system-dependent paths).
- `DartLspInlayHintsConfiguration`: maps Dart inlay-hint checkboxes to the `inlayHints` object.
- `DartLspCodeStyleListener.kt`: defines the application and project listeners that check each open
  project's effective Dart margin when code style changes. A project-bus event may not reach the
  application listener even when other projects share the edited scheme.
- `DartLspInlayHintSupport`: `LspInlayHintSupport` that filters server hints by kind.
- `LspMethod`: enum of supported LSP methods and their experimental flags.

## Invariants
- In Full LSP mode, `DartAnalysisServerService.serverReadyForRequest()` returns `false` so legacy
  DAS is never launched, and all `isLsp*Enabled`, `isLspHighlightingActive`, and
  `isExperimentalLspFeaturesEnabled` gates return `true` regardless of the persisted experimental
  checkbox or LSP-over-legacy SDK thresholds.
- In Bridge mode, standard document sync notifications (`didOpen`, `didChange`, `didClose`) are
  ignored (file content stays synced through DAS `analysis.updateContent`), `fileOpened` is a
  no-op, and the LSP status-bar widget is hidden.
- `DartFullLspMode.isEnabled()` defaults to `false` in unit test mode unless `enabledInTests` is
  set, preserving existing legacy and bridge unit tests until #933.

## Side Effects
- In Full LSP mode, spawns `dart language-server --protocol=lsp` per project over stdio (inheriting
  the IDE's working directory) and reconciles server lifecycle and configuration on SDK or workspace
  root changes via `DartLspService`.
- In Bridge mode, opens a loopback `ServerSocket` on a dynamic port and serves JSON-RPC in-process.
- Sends `workspace/didChangeConfiguration` when the Dart line length, inlay hints, or (in Full LSP
  mode) `analysisExcludedFolders` differ from the last reply. Code style listeners check on Apply;
  hint settings are checked before each hint request because those settings publish no change event.
  The bridge sends this notification only on Dart SDK `3.14.0-258.0.dev` and later.
- The descriptor records the section it builds for a pull on either transport. There is no startup
  retry if an Apply is missed while the initial pull or bridge connection is in progress. Only a
  change to `inlayHints` refreshes the hint cache.
