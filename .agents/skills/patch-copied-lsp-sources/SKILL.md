---
name: patch-copied-lsp-sources
description: Copy JetBrains LSP sources into the Dart plugin and patch them to prevent conflicts and ensure proper configuration.
---

# Patch Copied LSP Sources

Use this skill whenever JetBrains LSP source files are copied or refreshed from the `intellij-community` repository into the `dart-intellij-third-party` plugin. The skill automates the file copying, packaging them under the isolated `com.intellij.platform.dartlsp` package namespace directly, and applies all necessary adjustments to prevent conflicts with the built-in LSP client of IntelliJ IDEA.

## How to Refresh and Apply

To copy the sources from `intellij-community` and apply the adjustments automatically:
1. Run the Python patch script located in the `scripts` directory from the repository root, passing the path to the local `intellij-community` repository as a positional argument:
   ```bash
   python3 .agents/skills/patch-copied-lsp-sources/scripts/patch.py /path/to/intellij-community
   ```
2. Verify the changes using `git diff`.
3. Verify that the project compiles:
   ```bash
   ./gradlew clean compileKotlin --no-build-cache
   ```

> [!NOTE]
> If you only need to re-apply the patches to the existing files in the workspace (without copying fresh files from `intellij-community`), you can run the script without any arguments:
> ```bash
> python3 .agents/skills/patch-copied-lsp-sources/scripts/patch.py
> ```

## Guidelines for Adding New Patches & Filing YouTrack Issues

Because `third_party/thirdPartySrc/platform-lsp/` is a temporary copy of JetBrains' platform LSP client that will eventually be dropped in favor of the official platform module:
1. **Check Upstream `intellij-community` and YouTrack (`IJPL`) First**: Before inventing a custom patch or PSI workaround, check whether JetBrains has already fixed the issue in a newer `intellij-community` commit (which can be backported in [scripts/patch.py](scripts/patch.py), like `IJPL-156979` / `0634427a`) or whether an uncopied `platform/lsp-impl` module already exists (like `platform/lsp-impl/structureView`).
2. **Evaluate Whether to File a JetBrains YouTrack (`IJPL-...`) Issue**: Whenever you add a patch to [scripts/patch.py](scripts/patch.py) that:
   - Fixes a bug in JetBrains' LSP client code that is not specific to Dart (e.g., `IJPL-260061` in `LspFileBreadcrumbsCollector`), or
   - Opens/relaxes visibility on a platform API (`open`, `public`) that the Dart plugin will still need to customize once it switches to the built-in IntelliJ platform LSP module (e.g., making a method on `Lsp4jClient` `open`),
   ask whether a YouTrack ticket (`IJPL-...`) should be filed against JetBrains so the fix or extension point lands upstream before we retire `platform-lsp`.
3. **Record the `IJPL-...` Ticket & Removal Criteria**: Always reference the YouTrack issue ID (and upstream commit hash, if backported) in:
   - The inline code comment inserted by [scripts/patch.py](scripts/patch.py),
   - The step comment inside [scripts/patch.py](scripts/patch.py), and
   - The **Record of Adjustments Applied** section below, explicitly noting *when* the patch can be removed (e.g., once the `intellij-community` sync source or minimum supported IDE version includes the upstream fix).

## Record of Adjustments Applied

Here are the details of the changes made by the patch script:

1. **Direct Package Copy & Rename**:
   - Copies files directly from `platform/lsp/src/com/intellij/platform/lsp` into `third_party/thirdPartySrc/platform-lsp/src/com/intellij/platform/dartlsp`.
   - Rename package namespace references from `com.intellij.platform.lsp` to `com.intellij.platform.dartlsp` across all `.kt`, `.java`, and `.xml` source files to avoid split-package classloader collisions and wrong-namespace imports.

2. **Registry Key & Timeout Key**:
   - Rename key `lsp.server.connect.timeout` to `dart.lsp.server.connect.timeout` in `dart-lsp-impl.xml` and `Lsp4jServerConnector.kt` to avoid conflicting with IntelliJ IDEA's default LSP settings.

3. **Notification Groups**:
   - Prefix notification group IDs with `Dart: ` in `dart-lsp-impl.xml` and `LspServerNotificationsHandlerImpl.kt` to avoid conflicts with IntelliJ's platform groups.
     - `LSP window/showMessage` -> `Dart: LSP window/showMessage`
     - `LSP window/logMessage: errors, warnings` -> `Dart: LSP window/logMessage: errors, warnings`
     - `LSP window/logMessage: info, log; $/logTrace` -> `Dart: LSP window/logMessage: info, log; $/logTrace`

4. **Extension Element IDs**:
   - Remove optional `id="..."` attributes from all extension definitions in `dart-lsp-impl.xml` (except `<notificationGroup>`), as they are optional and avoid ID collision warnings/conflicts.

5. **Resource Bundle**:
   - Change bundle reference from `messages.LspBundle` to `messages.DartLspBundle` in `dart-lsp-impl.xml` and `LspBundle.kt`.
   - Provide local `DartLspBundle.properties` resource file under `third_party/src/main/resources/messages/` containing the required localization keys.

6. **Log Registry Defaults**:
   - Set `defaultValue="false"` for registry key `lsp.communication.standard.log.file` in `dart-lsp-impl.xml` to avoid spamming the main `idea.log` with LSP logs by default, storing them in session-specific files instead.

7. **Intention Directory Names**:
   - Rename the intention descriptions folder `LspIntention` to `DartLspIntention` and update `descriptionDirectoryName` to `DartLspIntention` in `dart-lsp-impl.xml` to prevent collision.

8. **Support External Library Files**:
   - Remove `if (!ProjectFileIndex.getInstance(project).isInContent(file)) return false` from `LspServerImpl.isSupportedFile(file)` so that the Dart LSP bridge can serve external library files (such as pub-cache packages and Dart SDK libraries like `dart:io`).

9. **Cross-Version lsp4j 0.x / 1.0.0 Compatibility**:
   - Add reflective compatibility helpers in `Lsp4jUtil.kt` (`Diagnostic.messageIfStringOrEmpty` and `getDocumentFilterPattern`) so bytecode does not directly invoke `Diagnostic.getMessage()` or `DocumentFilter.getPattern()`, whose return types changed from `String` in lsp4j 0.x (IntelliJ 253–262) to `Either` in lsp4j 1.0.0 (IntelliJ 263+).
   - Update `applyTextEdits` in `Lsp4jUtil.kt` to unwrap `Either<TextEdit, SnippetTextEdit>` elements when running on lsp4j 1.0.0.
   - Update `LspDiagnosticsCustomizer.kt`, `LspDiagnosticAndLazyQuickFixes.kt`, and `LspServerImpl.kt` to use these helpers.
10. **LSP Structure View Support (`patch.py` step `#12`)**:
   - Copy `platform/lsp-impl/structureView/src` into `third_party/thirdPartySrc/platform-lsp/src/com/intellij/platform/dartlsp`, register `LspStructureViewFactory` and `LspStructureViewProjectActivity` in `dart-lsp-impl.xml`, and make `LspStructureViewFactory` public (`class LspStructureViewFactory`) so `DartStructureViewFactory` can delegate to it.
   - **Lazy off-EDT symbol loading (`#655` / `IJPL-265852`)**: Change `LspStructureViewModel.initRoot()` to construct `LspStructureViewRoot(support, psiFile)` without eagerly calling `support.getDocumentSymbols()`, and lazily load and cache non-empty `LspDocumentSymbolTreeElement` children inside `LspStructureViewRoot.getChildren()` (returning `emptyArray()` when called on the EDT before background loading completes) so model construction and EDT callers do not trigger a synchronous LSP request or freeze an empty list. (This patch can be dropped once `IJPL-265852` is fixed in the `intellij-community` sync source.)
11. **LSP Go to Declaration or Usages Backport (`IJPL-156979` / `0634427a`)**:
   - Backport upstream commit `0634427a` (`IJPL-156979`) to `LspImplicitReferenceProvider.kt` and `LspSearchTargetsRule.kt` (adapted for `LspServer` / `LspServerImpl` naming) so that invoking *Go to Declaration or Usages* (`GotoDeclarationAction`) on a declaration falls back to *Show Usages* via `LspSearchTarget`. (This backport can be dropped once the `intellij-community` sync source includes `0634427a`.)
   - Keep `CurrentActionHolder` in `LspImplicitReferenceProvider.kt` `internal` (instead of `private`) so `DartTargetElementEvaluatorTest` can set `currentActionClass` in tests.
12. **Guard `StickyLineInfo` Range in `LspFileBreadcrumbsCollector` (`#734` / `IJPL-260061` / `786d5aa0`, `patch.py` step `#14`)**:
   - Add `// Dart patch: skip incomplete declarations (#734 / IJPL-260061)` and `if (textOffset >= endOffset) return@mapNotNull null` before constructing `StickyLineInfo(textOffset, endOffset, null)` in `LspFileBreadcrumbsCollector.computeStickyLineInfos` so incomplete declarations (where `selectionRange.start == range.end`) do not throw `IllegalArgumentException`. (Fixed upstream in `786d5aa0` on `271` / 2027.1; this patch can be dropped once the `intellij-community` sync source includes `786d5aa0`.)
13. **Make `Lsp4jClient.publishDiagnostics` Open (`IJPL-265850` / `flutter/flutter-intellij#9239`, `patch.py` step `#15`)**:
   - Remove `final` modifier from `publishDiagnostics(params: PublishDiagnosticsParams)` in `Lsp4jClient.kt` so subclasses (such as `DartLsp4jClient` in `DartLspServerDescriptor.kt`) can override it to forward diagnostics to `DartProblemsView` (tracked in https://youtrack.jetbrains.com/issue/IJPL-265850 and https://github.com/flutter/flutter-intellij/issues/9239).
   - Remove this patch once `IJPL-265850` is resolved (making `publishDiagnostics` open or providing a public diagnostics listener) in the `intellij-community` sync source / minimum supported IDE version.
14. **LSP Optimize Imports Command Support Backport (`IJPL-235332` / `47bd3c0a`, `patch.py` step `#16`)**:
   - Backport upstream commit `47bd3c0a` (`IJPL-235332`) to `LspServerImpl.kt`, `LspServerNotificationsHandlerImpl.kt`, `LspImportOptimizer.kt`, and `LspIntentionAction.kt` so `LspImportOptimizer` handles `source.organizeImports` code actions that carry a `command` (`dart.edit.organizeImports`) and send their `WorkspaceEdit` via `workspace/applyEdit`. (This backport can be dropped once the `intellij-community` sync source includes `47bd3c0a`.)
15. **LSP `workspace/willRenameFiles` Backport (`IJPL-249183` / `752ad55221cc`, `patch.py` steps `#8` and `#17`)**:
   - Backport upstream commit `752ad55221cc` (`IJPL-249183`) to `dart-lsp-impl.xml`, `DartLspBundle.properties`, `LspServerDescriptor.kt` (exposing `getFilePath` as `@ApiStatus.Internal open fun` and advertising `workspace.fileOperations` with `dynamicRegistration = true` and `willRename = true`), `Lsp4jServerConnector.kt`, `LspServerImpl.kt` (`clientCapabilities`), `LspDynamicCapabilities.kt` (`willRenameFiles`), `LspGlobMatcher.kt` (`pathMatchesFileOperationFilter`), `LspRefactoringEventListener.kt`, and `LspWillRenameFilesHandler.kt` (adapted to `LspServerImpl`, Kotlin < 2.3 destructuring, and 253+ `ControlFlowException` handling). (The core backport can be dropped once the `intellij-community` sync source includes `752ad55221cc` and `pluginSinceBuild` covers `rethrowControlFlowException`.)
   - Provide `253`–`262` compatibility for `RefactoringEventData.RENAMES_KEY` and `RefactoringEventData.TARGET_ELEMENT_KEY` (added in IntelliJ 2026.3): resolve both keys reflectively in `LspWillRenameFilesHandler.kt` when running on `263+` (with optional `renamesKey`/`targetElementKey` parameters on `renameOrMoveRefactoringStarted` so tests on `261` can also exercise the `263+` key path), and fall back to pre-refactoring capture via `LspRenameEventDataFallback` (`renamePsiElementProcessor` `order="last"`) and `LspMoveEventDataFallback` (`moveFileHandler` `order="last"`) registered in `dart-lsp-impl.xml`. (Drop this fallback bridge once `pluginSinceBuild >= 263`.)
   - Increase `WILL_RENAME_FILES_TIMEOUT` in `LspWillRenameFilesHandler.kt` from `1000.milliseconds` to `10_000.milliseconds` so cross-package Dart import updates do not time out prematurely (users can still click **Skip** in the modal progress dialog). (Keep until `platform-lsp` is retired or upstream makes the timeout configurable.)
   - Trim trailing slashes on directory globs (`rawGlobPattern.trimEnd('/')` when `isDirectory && rawGlobPattern.length > 1`) in `LspGlobMatcher.pathMatchesFileOperationFilter`, because IntelliJ's `getPathMatcher("**/")` compiles to `glob:{**/,}` while `Path.of(path)` strips trailing slashes, causing folder patterns like Dart's `"**/"` to match nothing. (Keep until fixed upstream in `intellij-community`.)

16. **Go to Implementation Backport (`IJPL-189562` / `67f5675eadc535e5a1e524db1a1715fe68db8b88`, `patch.py` step `#18`)**:
   - Includes file icons in the result popup (`IJPL-254284` / `587b0c3e0d47c96021695be403124dcf85fb2094`) and action-context lookup (`IJPL-15727` / `34a36be9bd6f95e660ce3f48f6a23b77729720e3`).
   - Embed the adapted upstream `LspGoToImplementationCustomizer.kt` and `LspGotoImplementation.kt` bodies, request/capability helpers, customization property, and `pom.declarationSearcher` / `definitionsScopedSearch` registrations. Reapply with the no-argument command; no download or full snapshot refresh is required. Guarded snippets fail if their expected anchor is missing rather than silently omitting feature wiring.
   - Step `#18` checks both complete Kotlin files before writing either. It stops if either contains unrecognized code; review the step before syncing again if the upstream snapshot already provides these files. The previous, unchanged customizer without a backport marker is accepted once so the script can add the marker.
   - Adapt upstream `LspClient` names to this snapshot's `LspServer` names and open-file manager, and resolve target URIs through `descriptor.findFileByUri` (including `temp:///` fixtures). Preserve the existing document mapping, response normalization and cancellable request helpers; do not backport unrelated navigation caches.
   - Dart enables this customizer dynamically with the experimental LSP flag, forwards DAS `List<Location>` as the left LSP response variant, and suppresses the legacy inheritors searcher only inside the Go to Implementation UI action when enabled. Direct `DefinitionsScopedSearch` queries on Dart declarations retain the legacy hierarchy path with either flag value; the UI never falls back to legacy on missing capability, empty results, or errors. Resolved Dart PSI references need a conditional adapter in `DartTargetElementEvaluator`: for Go to Implementation only, reuse the upstream POM lookup and its capability checks instead of creating a Dart searcher/cache. The other navigation actions and legacy flag-off cache remain unchanged. Downward gutter markers are a separate follow-up.
   - The rich-PSI adapter calls the copied target's `@JvmStatic isImplementationAction(): Boolean` predicate, shared with its POM declaration searcher and Dart's legacy inheritors action guard. This preserves the exact upstream action-only gate before any POM lookup while keeping internal `ActionUtil` / action-context types out of the Dart evaluator bytecode. This is a local adapter to IJPL-189562 / `67f5675e`, not a new upstream fix or suppression; step `#18` embeds it for reproducibility.
   - Follow upstream result handling: emit resolvable LSP targets without a local `SearchScope` filter. IntelliJ’s project and library roots can exclude valid Dart SDK destinations such as `CodeUnits`. This does not change the legacy Dart hierarchy search.
   - Remove this backport when the copied upstream snapshot includes IJPL-189562. Reassess the rich-PSI evaluator adapter (including its Boolean action predicate) when the platform handles resolved language references itself, or Dart no longer needs legacy PSI resolution.
17. **Keep the Caret and Selection in `LspRenameHandler`'s In-Place Rename (`IJPL-265033`, `patch.py` step `#19`)**:
   - In `startInlineRename`, remember the caret and the selection before the template starts and restore them afterwards (`restoreCaretAndSelection`), like IntelliJ's own in-place rename (`VariableInplaceRenamer.restoreSelection`). A partial selection stays selected. Without a selection, the whole name is selected with *Preselect old name* (`EditorSettings.isPreselectRename`, on by default); with the setting off, the caret stays where it was. Upstream always selects the whole name and puts the caret at its end. Also makes `startInlineRename` `internal` for `DartLspRenameHandlersTest`. (This patch can be dropped once `IJPL-265033` is fixed in the `intellij-community` sync source.)
18. **Input Dialog for Placeholders the In-Place Rename Can't Show (`IJPL-265035`, `patch.py` step `#20`)**:
   - In `LspRenameHandler.invoke`, if the `prepareRename` range is empty or its placeholder differs from the text at the range, `renameWithInputDialog` asks for the new name with `Messages.showInputDialog` (prefilled with the placeholder) instead of the in-place template, and renames inside a command, because applying the edit changes documents (the in-place rename gets its command from the template). `renameWithInputDialog` is `internal` for `DartLspRenameHandlersTest`. The Dart server answers this way when naming an unnamed constructor (range `Greeter`, placeholder `""`) and when adding an import prefix on the `import` keyword (empty range at the caret). Upstream replaces the range with the placeholder in place, so the class name disappears, or edits an empty range inside `import`. (This patch can be dropped once `IJPL-265035` is fixed in the `intellij-community` sync source.)
19. **Guard Project Service Lookups During/After Disposal (`#945` / `IJPL-265559`, `patch.py` step `#21`)**:
   - In `LspServerManagerImpl.kt`, guard `DaemonCodeAnalyzer.getInstance(project).restart(...)` in `handleServerStop` with `&& !project.isDisposed`, pass `project.disposed` as the expiry condition to `invokeLater` in `refreshInlayHints(project)`, and add `if (project.isDisposed) return@runInEdt` inside `runInEdt` in `refreshCodeLenses(project)` so disposing a project before `DaemonCodeAnalyzer` or `CodeVisionHost` is initialized does not instantiate them mid-dispose (or abort `ensureServerStopped` before `shutdownAndExit`).
   - In `LspServerImpl.ensureServerStopped`, wrap the `LspHighlightingApplier` refresh loop and `refreshInlayHints`/`refreshCodeLenses` calls in `if (!project.isDisposed)`, matching upstream `LspClientImpl.ensureServerStopped`.
   - Drop the `handleServerStop` and `refreshCodeLenses` guards once `IJPL-265559` is fixed in the `intellij-community` sync source; drop the `refreshInlayHints` and `ensureServerStopped` guards once the sync source includes upstream's `ensureServerStopped` disposal guards and `IJPL-263459`.
20. **Make `Lsp4jClient.showMessageRequest` Open (`#657` / `IJPL-265166` / `IJPL-265167`, `patch.py` step `#22`)**:
   - Remove `final` modifier from `showMessageRequest(params: ShowMessageRequestParams)` in `Lsp4jClient.kt` so `DartLsp4jClient` can present modal dialogs when a modal dialog/progress is active (`IJPL-265166`) and always complete the returned `CompletableFuture` on notification expiry/dismissal, empty actions, or project disposal (`IJPL-265167`).
   - Remove this patch (and the `DartLsp4jClient.showMessageRequest` override) once the `intellij-community` sync source / minimum supported IDE version includes fixes for both `IJPL-265166` and `IJPL-265167`.
21. **Alphabetical Sorting in `LspStructureViewModel` (`#908` / `IJPL-266048`, `patch.py` step `#23`)**:
   - Override `getSorters()` in `LspStructureViewModel` (`LspStructureViewFactory.kt`) to return `arrayOf(Sorter.ALPHA_SORTER)`, restoring the *Sort Alphabetically* action in the LSP Structure view. Remove this patch once `IJPL-266048` is fixed in the `intellij-community` sync source.
22. **Catch Failed Requests in `LspHighlightingCache` (`IJPL-265053` / `IJPL-254103` / `2cd728db`, `patch.py` step `#24`)**:
   - Partial backport of upstream commit `2cd728dbcb9abfa1ee9c6b2a08a338bd5523a2ea` (`IJPL-254103`, present in `263+`, not `262`) to `LspHighlightingCache.scheduleHighlightingsUpdate`: wrap `sendRequest` and `responseReceived` in `try`/`catch`/`finally` that rethrows `CancellationException`, logs other `Exception`s (such as `ResponseErrorException` on LSP `ContentModified` `-32801`) with `thisLogger().warn`, and removes `(file, psiModCount)` from `fileToPsiModCountWhenRequestSent` in `finally` so a later `getHighlightings` call at the same PSI modification count can retry.
   - Deviation from full `2cd728db`: backports only the error guard and dedup-guard release, omitting `LspPullResult`, `supportsPull`, quiescence debouncing, in-flight job tracking/cancellation, `Document.modificationStamp` gating, and pull-diagnostics changes to keep the change scoped to `IJPL-265053` on this snapshot (since `fileToInFlightRequest` is absent, `finally` calls `fileToPsiModCountWhenRequestSent.remove(file, psiModCount)` directly on the synchronized map).
   - Remove this patch once the `intellij-community` sync source or minimum supported IDE version includes `2cd728db` (`263+`).
23. **Catch Failed `completionItem/resolve` Requests in `LspCompletionObject` (`IJPL-265053`, `patch.py` step `#25`)**:
   - Route both `completionItem/resolve` calls in `LspCompletionObject` (`resolveCompletionItem` and `computeDocumentation`) through `tryResolveCompletionItem`, which rethrows `CancellationException` and catches other `Exception`s so they do not escape as uncaught coroutine errors (still unguarded on `intellij-community` `master` and 2026.3.2 Preview).
   - Log `ResponseErrorCode.RequestCancelled` (`-32800`) and `ResponseErrorCode.ContentModified` (`-32801`) via `lspServer.logDebug`, and log other exceptions via `lspServer.logWarn`. Leave `resolvedCompletionItem` unset on failure so `completionItem` falls back to `initialCompletionItem` and a later call can retry; keep caching `initialCompletionItem` when the server returns `null`.
   - Remove this patch once `IJPL-265053` is fixed in the `intellij-community` sync source or minimum supported IDE version.
