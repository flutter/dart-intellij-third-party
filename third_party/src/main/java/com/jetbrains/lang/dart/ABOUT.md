<!--* freshness: { reviewed: '2026-10-25' } *-->
# dart

## Overview
Root package of the Dart language plugin. It holds the core language definition
(language, file type, parser definition, token sets, the Grammar-Kit grammar), the
project-open startup activity, and the VFS/WorkspaceModel listeners that keep the
"Dart Packages" library current. Feature areas live in the subpackages listed below.

## Interface
- `DartLanguage`: the `Language` singleton for Dart.
- `DartFileType`: the `.dart` `LanguageFileType`.
- `DartParserDefinition`: wires the lexer, the generated parser, and `DartFile`.
- `Dart.bnf`: Grammar-Kit grammar. The generated parser and PSI live in
  [../../../../../../../gen/com/jetbrains/lang/dart/ABOUT.md](../../../../../../../gen/com/jetbrains/lang/dart/ABOUT.md).
- `DartGeneratedParserUtilBase`: hand-written `GeneratedParserUtilBase` helpers that the
  generated parser imports statically.
- `DartTokenTypesSets`: token sets plus the lazy-parseable doc-comment and block element types.
- `DartElementType`, `DartComponentType`: PSI element type base and the component kind enum.
- `DartBundle`, `DartDeprecatedMessageBundle`: message bundles (`messages.DartBundle`,
  `messages.DartDeprecatedMessageBundle`).
- `DartPluginCapabilities`: queryable list of Dart plugin capabilities.
- `DartSearchableOptionContributor`: contributes Dart settings to Settings search.
- `DartStartupActivity`: `ProjectActivity` run on project open (see Side Effects).
- `DartSettingsAnalyticsService`: `@Service(PROJECT)` that reports the settings analytics event
  once per project session, the first time Dart support is usable (`reportIfNeeded()`).
  `reportWhenUsable(data)` reports any other event at that moment too (or at once, if Dart
  support is already usable): the project wizard uses it, because a project it has just
  created can't deliver events yet. Neither reports before the project is open
  (`Project.isInitialized`). If analytics are off, or the analytics configuration is still
  resolving after the bounded wait, both are dropped. `reportClickWhenUsable(project, id,
  place)` reports a click on a notification's link that way, as an action event, and never
  fails the click: the notifications about the Dart SDK and Dart support use it.
- `DartFileListener`: `AsyncFileListener` that schedules "Dart Packages" library updates.
- `DartWorkspaceModelChangeListener`: `WorkspaceModelChangeListener` that shares
  "Dart Packages" library upkeep with `DartFileListener`.
- `DartEditorListener`: project-level `FileEditorManagerListener` registered in `plugin.xml`
  that triggers `DartSdkUpdateChecker.mayBeCheckForSdkUpdate` on `.dart` / `pubspec.yaml` open
  and keeps `DartProblemsView`'s active file in sync when the "Dart Analysis" tool window is
  available (without activating it in non-Dart projects).

## Subdirectories & Boundaries
- [./analytics/ABOUT.md](./analytics/ABOUT.md): Dart unified analytics reporting.
- [./analyzer/ABOUT.md](./analyzer/ABOUT.md): Dart Analysis Server integration.
- [./assists/ABOUT.md](./assists/ABOUT.md): Analysis Server quick assists.
- [./contextInfo/ABOUT.md](./contextInfo/ABOUT.md): declaration range handler.
- [./dtd/ABOUT.md](./dtd/ABOUT.md): short-lived DTD process used by analytics.
- [./fixes/ABOUT.md](./fixes/ABOUT.md): Analysis Server quick fixes.
- [./flutter/ABOUT.md](./flutter/ABOUT.md): Flutter detection helpers.
- [./folding/ABOUT.md](./folding/ABOUT.md): code folding.
- [./highlight/ABOUT.md](./highlight/ABOUT.md): syntax highlighting.
- [./hints/ABOUT.md](./hints/ABOUT.md): declarative inlay hint providers.
- [./ide/ABOUT.md](./ide/ABOUT.md): editor, run, refactoring, and tooling features.
- [./injection/ABOUT.md](./injection/ABOUT.md): language injection.
- [./lexer/ABOUT.md](./lexer/ABOUT.md): lexers and JFlex grammars.
- [./logging/ABOUT.md](./logging/ABOUT.md): plugin file logging.
- [./lsp/ABOUT.md](./lsp/ABOUT.md): in-process LSP bridge to the Analysis Server.
- [./projectView/ABOUT.md](./projectView/ABOUT.md): Project View decorations.
- [./projectWizard/ABOUT.md](./projectWizard/ABOUT.md): new-project wizard.
- [./psi/ABOUT.md](./psi/ABOUT.md): hand-written PSI.
- [./pubServer/ABOUT.md](./pubServer/ABOUT.md): pub serve integration.
- [./resolve/ABOUT.md](./resolve/ABOUT.md): PSI resolve.
- [./sdk/ABOUT.md](./sdk/ABOUT.md): Dart SDK model, libraries, and settings page.
- [./test/ABOUT.md](./test/ABOUT.md): test framework support.
- [./ui/ABOUT.md](./ui/ABOUT.md): shared Swing components.
- [./util/ABOUT.md](./util/ABOUT.md): PSI, resolve, and pub/package utilities.
- [./websocket/ABOUT.md](./websocket/ABOUT.md): canonical JDK WebSocket wrapper.
- [./xml/ABOUT.md](./xml/ABOUT.md): XML typed-handler support in Dart files.

## Invariants
- Main entry point for Dart language support in IntelliJ; extensions are registered in
  `third_party/src/main/resources/META-INF/plugin.xml`.
- The parser is generated from `Dart.bnf`; do not hand-edit generated sources.
- "Dart Packages" library state is configured by `DartStartupActivity` and then kept
  current by `DartFileListener` and `DartWorkspaceModelChangeListener`.

## Side Effects
- `DartStartupActivity` launches two jobs on the `DartAnalysisServerService` scope, and requests
  the settings event:
  - Excludes `.dart_tool`, `.pub`, and `build` folders through one WorkspaceModel update,
    then schedules a "Dart Packages" roots update.
  - When a Dart SDK is configured and enabled, starts the Dart Tooling Daemon
    (`DartToolingDaemonService.startServiceIfNeeded`), then the Analysis Server
    (`serverReadyForRequest`) unless a new project is waiting for its first `pub get`. The DTD
    doesn't wait for `pub get`.
  - `DartSettingsAnalyticsService.reportIfNeeded()` reports settings analytics
    (`Analytics.report(SettingsData)`) unless analytics are suppressed, once per session,
    and any event waiting from `reportWhenUsable`. The settings event carries the plugin's own
    settings too, as fixed values read by `DartSettingsAnalytics.values` (see
    [analytics](analytics/ABOUT.md)).
- `DartFileListener` and `DartWorkspaceModelChangeListener` update the "Dart Packages" library.
  `DartWorkspaceModelChangeListener` also starts the DTD, and requests the settings event, when
  Dart support is enabled, or the Dart SDK library changes, after open. `DartPubActionBase` does
  both when a `pub get` finishes.

## Verification
- Tests live under `third_party/src/test/java/com/jetbrains/lang/dart` and
  `third_party/src/test/java/com/jetbrains/dart/analysisServer`.
