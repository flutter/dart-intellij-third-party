## Unreleased

### Added

### Changed
- Updating Dart imports when renaming or moving files and directories via LSP (`workspace/willRenameFiles`) is now enabled for all users, including directory moves and multi-file moves (#865)
- Migrating server lifecycle actions (`Restart Dart Analysis Server`, `Reanalyze Dart Sources`, and cache invalidation) to LSP (`dart/reanalyze` requires Dart SDK 3.14.0-252.0.dev or newer) (#830)
- Go to Implementation uses JetBrains' upstream LSP navigation when experimental LSP features are enabled; disabling the flag preserves legacy implementation navigation. Gutter navigation and Method Hierarchy are unchanged (#907)
- Routing Dart Analysis tool window right-click quick fixes through LSP code actions when experimental LSP features are enabled (requires Dart SDK 3.14.0-137.0.dev or newer) (#950)

### Removed
- Dead `DartCopyPasteProcessor` (`analysis.getImportedElements` / `edit.importElements`), the non-functional "Update imports on paste" Auto Import setting (disabled in the Dart SDK since 2017), and legacy `completion.existingImports` handling (#923)

### Fixed
- Starting the Dart Tooling Daemon and DevTools without the Dart SDK directory as their working directory (they now inherit the IDE's, like the analysis server), so that on Windows the SDK can be replaced while the IDE is open (`flutter upgrade` failed with `Rename-Item ... being used by another process`, flutter/flutter-intellij#7668) (#922)
- Strip dead `<a href='open.dart.analysis'>` markup from pre-run analysis error notifications (#883)
- Preserving closing delimiters (`)`, `]`, `}`, quotes) when accepting LSP code completion with `Tab` (#874)
- Avoid `NoClassDefFoundError` for `XLineBreakpointTypeBase` on IntelliJ IDEA 2026.3+ by declaring required `platform`, `lang`, and `xdebugger` module dependencies in `plugin.xml` (fixes #885) (#890)
- Avoid `ClassNotFoundException` in `DartSdkUpdateChecker` on IntelliJ IDEA 2026.3+ by using a plugin-owned `Dart SDK Update` notification group instead of internal `UpdateChecker` (fixes #902) (#891)
- Experimental LSP formatting uses the Dart IDE line length when `analysis_options.yaml` does not set `formatter.page_width` (#918)
- Call Hierarchy, Type Hierarchy, and the experimental LSP versions of Go to Implementation and Find Usages no longer come up empty after a long wait when the Dart Analysis Server rebuilds its analysis contexts during the search, for example while a project opens or after `pub get` (#955)
- Avoid an IDE internal error (`GET_FIXES_INVALID_FILE`) when quick fixes are requested while the Dart Analysis Server rebuilds its analysis contexts (#955)

## 512.0.0

### Added
- Parameter info (signature help) implemented with JetBrains LSP (experimental feature) (#819)
- Whole-document and selection formatting via JetBrains LSP (experimental feature) (#689)
- Syntax highlighting implemented with JetBrains LSP semantic tokens (experimental feature; requires Dart SDK 3.15.0-67.0.dev or newer) (#640)
- Optimizing imports via LSP, also on save, before commit and in Reformat Code (experimental feature; requires Dart SDK 3.14.0-137.0.dev or newer) (#719)
- Renaming Dart symbols in place via JetBrains LSP, without a preview (experimental feature; requires Dart SDK 3.14.0-252.0.dev or newer) (#765)

### Changed
- Resolving Dart directive file references locally instead of calling legacy `analysis.getNavigation` (#868)
- Routing "Reformat Code with 'dart format'" (`Dart.DartStyle`) through LSP formatting via `ReformatCodeProcessor` when experimental LSP features are enabled (#850)
- Call Hierarchy navigation via LSP is now enabled for all users (#846)
- Decoupling Analyzer Diagnostics action from legacy DartAnalysisServerService (#805)
- Routing `dart/textDocument/publishClosingLabels` notifications through custom `Lsp4jClient` (#804)
- Go to Super uses JetBrains LSP when experimental LSP features are enabled, navigating to the server's single effective target. Go to Implementation, gutter navigation and Method Hierarchy are unchanged (#821)

### Removed
- Legacy Dart Analysis Server execution context and URI mapping during debugging (#766)
- Legacy `execution.getSuggestions` runtime completion call in debugger expression fragments, which has returned empty results from the Dart Analysis Server since 2018 (#818)
- Per-request `dart.legacy_assist` and `dart.legacy_fix` analytics latency events, which fired on every legacy quick assist and quick fix availability check (caret moves, edits, selection changes) rather than when one was applied. Applied assists and fixes are still reported (#793)

### Fixed
- Avoid `SocketException: Socket closed` IDE internal error when stopping the LSP bridge or toggling experimental LSP features (fixes #839, #840) (#851)
- Avoid IDE internal errors on startup when opening projects with Dart SDKs older than 3.4 or when the Dart Tooling Daemon fails to start (#841)
- Avoid a session without the Dart Tooling Daemon (and so without DevTools, Widget Preview and IDE analytics) for projects just created with the new-project wizard, or whose Dart SDK is configured after they open (#870)
- Avoid empty code completion for a whole session when the analysis server connected before the IDE started listening (fixes #857) (#859)
- Avoid showing whole-file LSP source actions (Sort Members, Organize Imports, Fix All) in the Alt+Enter intention menu (#838)
- Prevent obsolete validation responses from overriding the latest result in legacy Dart refactorings (#871)
- Avoid `IllegalStateException` in `DartNamedElementImpl.getId()` on `new` constructor declarations (#815)
- Prevent DartProblemsView from dropping diagnostics when the tool window has not been opened yet, and decouple problem tracking from DartAnalysisServerService (#785)
- Avoid empty code completion lists when a third-party `DartCompletionExtension` throws an error (#814)
- Support icon for typedef and type alias in Structure View and code completion (#787)
- Avoid read-access error when invoking Type Hierarchy, Method Hierarchy, Go to Super Method, or Go to Implementation(s) in IntelliJ 2026.1+ (#780)
- Avoid a trailing newline in the Dart SDK version, which leaked into analytics (`sdkVersion`), Settings, editor notifications, crash reports, and logs (#790)
- Avoid sticky lines error on incomplete declarations when experimental LSP is enabled (#783)
- Preserving the `///` prefix on every line when pasting multi-line text into a Dart doc comment (#762)
- Avoid IDE internal errors from read-access threading assertions in Dart console links and when starting the Dart web server (#771)
- Auto-selecting the current editor element in the Structure view when navigating across files (#800)
- Avoid IDE internal errors from analytics delivery when the Dart Tooling Daemon connection closes or a project is closing, and bound the requests queued for a Dart Tooling Daemon that never connects (#848)

## 511.0.0

### Added
- File Structure view implemented with JetBrains LSP (experimental feature) (#673)
- Code completion with JetBrains LSP (experimental feature) (#399)
- Support for the Dart "parts with imports" language feature in IDE-side resolution used by Override/Implement Methods, Generate actions, and parameter info: imports in part files and nested parts ([dart-lang/sdk#56209](https://github.com/dart-lang/sdk/issues/56209)) (#721)
- Error and UI freeze reporting to JetBrains Marketplace (#740)
- Highlighting examples for tear-offs, type aliases, extension types, and `dynamic` in the Dart color scheme preview (#760)

### Changed
- Extract Method, Extract Local Variable, and Inline refactorings now route to LSP code actions when experimental LSP features are enabled, applying refactorings directly without the legacy options dialogs (such as custom naming or choosing between single and all occurrences) (#684)
- Type Hierarchy navigation via LSP is now enabled for all users (#779)

### Fixed
- Avoid UI freeze in Highlight Usages in File when waiting for LSP document highlights (#720)
- Restore semantic syntax highlighting after external file modification (#656)
- Avoid UI freeze during project startup by updating excluded folders directly via `WorkspaceModel` (#728)
- Support Go to Declaration or Usages and Find Usages on declaration sites when experimental LSP is enabled (#699)

## 510.0.0

### Added
- Inlay hints for types and parameter names, configurable in Settings | Editor | Inlay Hints (JetBrains LSP; requires Dart SDK 3.14.0-139.0.dev or newer) (#617)
- Per-category options for the Dart inlay hints in Settings | Editor | Inlay Hints (JetBrains LSP; requires Dart SDK 3.14.0-258.0.dev or newer) (#679)
- Updating Dart imports when renaming or moving files and directories via LSP `workspace/willRenameFiles` (experimental feature) (#638)
- Closing labels populated using Language Server Protocol (LSP) publishClosingLabels notifications (experimental feature; requires Dart SDK 3.14.0-219.0.dev or newer) (#400)
- Quick fixes, assists, source actions, and refactorings via LSP code actions (experimental feature; requires Dart SDK 3.14.0-137.0.dev or newer) (#526)

### Changed
- Highlighting read vs write variable occurrences via LSP is now enabled for all users (#693)

### Fixed
- Support lsp4j 1.0.0 in IntelliJ 2026.3 (#671)
- Avoid ambiguous "Find Usages Of" popup when invoking Find Usages with LSP references enabled (#643)
- Class and method grouping for LSP Find Usages (#650)

## 509.0.0

### Added
- Populating Dart Analysis tool window errors and warnings using Language Server Protocol (LSP) publishDiagnostics notifications (#520)
- Go to Type Declaration implemented with JetBrains LSP (#615)
- Type and Call Hierarchy navigation implemented with JetBrains LSP (#403)
- Find Usages / references with JetBrains LSP (experimental feature) (#396)

### Changed
- Diagnostics server port retrieval via LSP has passed the experimental phase and is now enabled for all users with an appropriate SDK (#625)
- Hover via LSP is now enabled for all users (#626)

### Fixed
- Quick Documentation from code completion popup window (#632)

## 508.1.0

### Added
- Highlighting read vs write variable occurrences (JetBrains LSP, experimental feature) (#552)

### Fixed
- Code completion and parameter info tooltips for constructor shorthand '.new' argument lists (#573)
- Avoid passing unsupported '--ping-interval' flag to DTD on Dart SDKs older than 3.8.0-16.0.dev (#599)

## 508.0.0

### Added
- Retrieving diagnostics server with JetBrains LSP (#493)
- Documenting the process for installing dev builds (#544)

### Changed
- Go to Definition implemented with JetBrains LSP (#539)

### Removed
- untilBuild restriction (#553)

### Fixed
- Duplicate analysis errors on Windows due to drive letter casing in LSP file URIs (#537)
- DTD connection timeouts by enabling a 15-second ping interval (#525)

## 507.0.0

### Added
- Support for IDEA platform 2026.2 (#499)

### Changed
- Hover implemented with JetBrains LSP as an experimental feature (#443)

### Removed
- Support for platform versions 251 and 252 (#473)

### Fixed
- Prevent memory leak by closing DTD WebSocket connections and clearing listeners when disposing projects (#449)
- Split screen `RunContentDescriptor` error during app run/debug (#506)

## 506.1.0

### Added

### Changed

### Removed

### Fixed
- Support Go to Declaration and symbol resolution for 'new' constructor syntax (#457)

## 506.0.0

### Added
- Hover implemented with lsp4ij and experimental features setting (#357)
- Retrieving diagnostics server with lsp4ij (#391)

### Changed

### Removed

### Fixed
- Avoid UI thread freezes during 'Invalidate Caches' by performing dartServer cache deletion asynchronously (#106)
- Avoid UI thread freezes by moving DTD process creation to a pooled thread (#437)
- Avoid UI thread freezes during project startup by batch-updating module root directory exclusions for `pubspec.yaml` files (#149)
- Avoid AssertionErrors / UI crashes when navigating subclasses, superclasses, or overriding methods by migrating from deprecated `PsiElementListNavigator` to modern `PsiTargetNavigator`.
- Avoid potential NullPointerExceptions in the indexer when recovering from malformed class declarations (#375)
- Prevent duplicate application of `workspace/applyEdit` messages not from lsp4ij  (#409)
- Forward cancelRequest for LSP-over-legacy requests (#410)

## 505.0.0

### Added
- Support for the Dart primary constructors language feature (#330)
- Dependency on lsp4ij with basic initialization (#348)

### Changed

### Removed

### Fixed
- Avoid potential exceptions by wrapping project creation in a WriteAction (#332)

## 504.0.0

### Added

### Changed
- Log to same file as Flutter plugin (#276)

### Removed

### Fixed
- Avoid potential UI freezes by terminating DTD and DevTools processes asynchronously (#287)

## 503.0.0

### Added
- Analytics instrumentation (#230, #225)
- Logging with `PluginLogger` (#245, #222)
- Support for IDEA platform 2026.1 (#272)

### Changed
- Migrate from deprecated `ProcessAdapter` to `ProcessListener` (#265)
- Build system: migrate from `community` to `intellijIdea` dependency (#209)

### Removed
- Stale `helpTopic` and `helpId` references (#232, #227)

### Fixed
- Improved cancellation handling for refactoring operations to prevent potential UI freezes (#264)
- Keep New Project dialog details in sync with the selected Dart SDK (#215)
- Downgrade Kotlin to be compatible with a 2.1.0 compiler (#254)

## 502.0.0

### Added

### Changed

- Update stagehand mentions to dart create (#171)

### Removed

- Dropped support for Dart SDK versions older than 2.12.
- Unsupported Dart in HTML logic (#173)
- Outdated web template (#172)

### Fixed

- Fixed resolution for Dart dot shorthands (e.g. `.new`, `.named`). (#89)
- UI freeze during refactoring operations (e.g. Move File) when Analysis Server is slow (#122)

## 500.0.0

### Added

- Support in the "Invalidate Caches..." dialog to remove ~/.dartServer cache

### Removed

- "Scope analysis to the current package" feature from the Dart problem view
- Code Coverage support, all references to com.intellij.coverage.*
- Dart embedded and syntax highlighting in HTML support

### Changed

- Vendor change from "JetBrains" to "Google"
- Build system change from Bazel to Gradle

## 251.27812.12

### Added

 - New Dart language feature: Dot Shorthands (https://youtrack.jetbrains.com/issue/IDEA-370100)
 - Support new 'Null-Aware Elements’ syntax (https://youtrack.jetbrains.com/issue/IDEA-374053)

### Removed

### Changed

 - Fix: IDE freezes after inserting a piece of Dart code (https://youtrack.jetbrains.com/issue/IDEA-231468)
 - Fix: DartParser performance issue: sluggish typing in the editor (https://youtrack.jetbrains.com/issue/IDEA-365957)
 - Fix: Format of very long line gives uncompilable code (https://youtrack.jetbrains.com/issue/IDEA-328345)
 - Fix: Cannot save Dart line length in Settings (https://youtrack.jetbrains.com/issue/IDEA-322573)
 - Closing labels should look like inlay hints, not like real comments (https://youtrack.jetbrains.com/issue/IDEA-289260)
