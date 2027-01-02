<!--* freshness: { reviewed: '2026-11-18' } *-->
# actions

## Overview
Dart IDE actions (Pub commands, Reformat with Dart Style, Sort Members, Create Dart File), plus related non-action extensions: the server-backed Go to Super handler, the inheritors searcher, and the Pub/SDK editor notification banner.

## Interface
- `AbstractDartFileProcessingAction` - abstract `AnAction` (DumbAware) that runs over the current editor or over selected files/dirs once the Analysis Server is ready.
- `DartStyleAction` - Reformat with Dart Style; when experimental LSP features are enabled, formats the host Dart file (or selection) and filtered `.dart` file/directory selections directly via `ReformatCodeProcessor` (routing through LSP formatting); formats via `DartAnalysisServerService.edit_format` in legacy mode.
- `DartSortMembersAction` - Sort Members; applies `DartAnalysisServerService.edit_sortMembers` edits. Temporarily unregistered in `plugin.xml` ahead of #930 until migrated to LSP (#716).
- `DartFixAction` - experimental stub (empty bodies), not registered in `plugin.xml`.
- `DartPubActionBase` (Kotlin) - abstract `AnAction, DumbAware` base that runs a `pub` command for a `pubspec.yaml` in the console; uses private `DartPubActionsService` coroutine scope. Pub actions report action analytics: on the click, or, for an action that asks first (`asksBeforeRunning()`: `DartPubBuildAction`, `DartPubCacheRepairAction`), once the command is about to run, so a cancelled dialog isn't counted (see [analytics](../../analytics/ABOUT.md)). The public `performPubAction` reports nothing (the project wizard's `pub get`). The pub console's "Rerun Pub Command" button reports with the explicit id `RERUN_ACTION_ID` (`Dart.pub.rerun`).
- `DartPubGetAction`, `DartPubUpgradeAction`, `DartPubOutdatedAction`, `DartPubCacheRepairAction` - `pub get` / `upgrade` / `outdated` / `cache repair` (repair asks for confirmation).
- `DartPubBuildAction` + `DartPubBuildDialog` (`.java`/`.form`) - runs `pub global run webdev build --output=<in>:<out>` after a folder dialog.
- `CreateDartFileAction` - extends `CreateFileFromTemplateAction` for new Dart files; reports its action analytics event (`Dart.NewDartFile`) once the file is created, not when the dialog opens.
- `DartServerGotoSuperHandler` - `LanguageCodeInsightActionHandler` using `search_getTypeHierarchy`.
- `DartInheritorsSearcher` - `QueryExecutorBase` for `DefinitionsScopedSearch` backed by the Analysis Server (not an action).
- `DartEditorNotificationsProvider` - `EditorNotificationProvider` for pubspec/SDK banners (not an action). The Pub actions banner's (`PubActionsPanel`) links run the registered `Dart.pub.get`, `Dart.pub.upgrade`, `Dart.pub.outdated` and `Dart.build` actions with the action place `DartPubspecNotification`, so their analytics events are attributed to the banner. The links of its other banners (no Dart SDK, Dart SDK too old, Dart support not enabled) and of the "Dart support enabled" notification aren't registered actions: a click reports an action event with the banner's place (`DartNoSdkNotification`, `DartOldSdkNotification`, `DartSupportNotification`, `DartSupportEnabledNotification`) once Dart support is usable (see [analytics](../../analytics/ABOUT.md)). `createSdkPanel`, `createEnableDartSupportPanel` and `createSupportEnabledNotification` build them and take the links' actions as parameters, so tests open no web page or settings dialog.

## Invariants
- Server-backed actions require `DartAnalysisServerService.serverReadyForRequest()`.
- File processing actions extend `AbstractDartFileProcessingAction`; Pub actions extend `DartPubActionBase`; `CreateDartFileAction` extends `CreateFileFromTemplateAction`.
- With experimental LSP enabled, `DartInheritorsSearcher` yields only inside the Go to Implementation UI action (using the copied platform action predicate). The UI remains LSP-only even without capability or on empty/error responses; direct `DefinitionsScopedSearch` queries on Dart declarations retain the legacy hierarchy path with either flag value.

## Side Effects
- Runs `pub get`, `upgrade`, `outdated`, `cache repair`, and `global run webdev build` processes.
- Rewrites documents with Analysis Server format and sort-members edits.
- Creates new Dart files from templates.
- Shows editor notification banners.

## Verification
- Unit tests under `third_party/src/test/java/com/jetbrains/lang/dart/ide/actions/` (`ActionUpdateThreadTest`, `DartHiddenLegacyActionsTest`, `DartStyleActionTest`, `DartPubspecBannerAnalyticsTest`, `DartPubActionAnalyticsTest`, `CreateDartFileActionTest`); verify manually via the Pub banner/actions on a `pubspec.yaml` and Code > Reformat Code with 'dart format' (Sort Members is hidden until #716).
