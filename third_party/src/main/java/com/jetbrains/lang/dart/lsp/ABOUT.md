<!--* freshness: { reviewed: '2026-12-23' } *-->
# lsp

## Overview
In-process LSP bridge between the IntelliJ Platform LSP client and the Dart Analysis Server
(DAS) running in legacy mode. No separate `dart language-server` process is launched.
The platform connects over a loopback socket to `DartBridgeLspServer`, which translates
requests into DAS `lsp.handle` requests (or into legacy DAS requests for LSP-only methods)
on the existing [analyzer](../analyzer/ABOUT.md) connection.

## Interface
- `DartBridgeLspServer`: the bridge `DartLanguageServer`. Its KDoc describes the request flow.
- `DartBridgeLspServerManager`: project service that opens the loopback `ServerSocket` and runs the bridge.
- `DartLspServerDescriptor`: `ProjectWideLspServerDescriptor` ("Dart (Bridge)") that returns
  `LspCommunicationChannel.Socket(port, startProcess = false)`, populates `processId` and `rootUri`/`rootPath`
  in `createInitializeParams()`, advertises Dart's `codeActionKind.valueSet`,
  `experimental.supportsWindowShowMessageRequest`, and `initializationOptions.allowOpenUri`, provides
  pre-switchover `createFullLspCommandLine` and `computeRoots` helpers, and defines `DartLspDiagnosticsSupport`,
  `DartLspCodeActionsSupport` (excludes `source` / `source.*` code actions from `Alt+Enter` intentions),
  `DartLspCompletionSupport`, `DartLspSemanticTokensSupport`, and `DartLsp4jClient` (which handles
  `publishDiagnostics`, `publishClosingLabels`, modal-safe `window/showMessageRequest`, and `dart/openUri`).
- `DartLspServerSupportProvider`: provider registered in plugin.xml.
- `DartLanguageServer`: custom protocol extensions (`dart/diagnosticServer`, `dart/connectToDtd`),
  `DartLanguageClient` (`dart/textDocument/publishClosingLabels`, `dart/openUri`), `DartOpenUriParams`,
  `DiagnosticServerResult`, `ConnectToDtdParams`, and the `DartLspService` object.
- `DartLspDiagnosticConverter`: converts LSP diagnostics into legacy `AnalysisError`s for the
  Dart Analysis tool window and Project View.
- `DartLspClosingLabelsService` (with `DartPublishClosingLabelsParams`, `DartLspClosingLabel`):
  project service that holds closing labels published over LSP.
- `DartLspConfigurationSync` (with internal `DartLspConfigurationPushState`): tracks the last
  `dart` section sent to the server and requests another pull when the settings change.
- `DartLspWorkspaceConfiguration`: builds the `dart` section with `inlayHints` and the IDE's Dart
  `lineLength`. It omits a negative margin so Dart can use its own default. A valid
  `formatter.page_width` in `analysis_options.yaml` still takes precedence. Also provides the
  `excludedFolders` helper (sorted system-dependent paths) for `dart.analysisExcludedFolders`.
- `DartLspInlayHintsConfiguration`: maps Dart inlay-hint checkboxes to the `inlayHints` object.
- `DartLspCodeStyleListener.kt`: defines the application and project listeners that check each open
  project's effective Dart margin when code style changes. A project-bus event may not reach the
  application listener even when other projects share the edited scheme.
- `DartLspInlayHintSupport`: `LspInlayHintSupport` that filters server hints by kind.
- `LspMethod`: enum of supported LSP methods and their experimental flags.

## Invariants
- Standard document sync notifications (`didOpen`, `didChange`, `didClose`) are ignored. File
  content stays synced through DAS `analysis.updateContent`.
- Some methods are not registered in legacy DAS and are translated manually (for example
  definition through `analysis.getNavigation`).
- `DartLspServerSupportProvider` ignores automatic startup (`fileOpened`) and hides the LSP
  status-bar widget. The bridge lifecycle is driven by `DartAnalysisServerService`.

## Side Effects
- Opens a loopback `ServerSocket` on a dynamic port and serves JSON-RPC in-process.
- Sends `workspace/didChangeConfiguration` when the Dart line length or inlay hints differ from
  the last reply. Code style listeners check on Apply; hint settings are checked before each hint
  request because those settings publish no change event. The bridge sends this notification only
  on Dart SDK `3.14.0-258.0.dev` and later.
- The descriptor records the section it builds for a pull on either transport. There is no startup
  retry if an Apply is missed while the initial pull or bridge connection is in progress. Only a
  change to `inlayHints` refreshes the hint cache.
