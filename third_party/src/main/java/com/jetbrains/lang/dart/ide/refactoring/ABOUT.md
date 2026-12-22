<!--* freshness: { reviewed: '2026-11-23' } *-->

# refactoring

## Overview

Rename, extract, inline, and move-file refactorings. By default symbol
refactorings are driven by the legacy analysis server (DAS) refactoring
protocol. When LSP code actions are enabled, Extract Method, Extract Local
Variable, and Inline instead run as LSP `textDocument/codeAction` refactorings
(no options dialog). When experimental LSP features are enabled and the SDK
supports it, Dart symbols are renamed in place by the platform's
`LspRenameHandler` (`textDocument/prepareRename` and `textDocument/rename`, no
preview). File and directory renames and moves use the platform LSP
`LspWillRenameFilesHandler` (`workspace/willRenameFiles`, backported from
`IJPL-249183`) for all users whenever the Dart LSP server is running.

## Interface

- `ServerRefactoring`: the base wrapper around a DAS refactoring. It tracks
  initial, options, and final `RefactoringStatus` values and the resulting
  `SourceChange`, and it collects analytics.
- `ServerRenameRefactoring`, `ServerExtractLocalVariableRefactoring`,
  `ServerExtractMethodRefactoring`, `ServerInlineLocalRefactoring`,
  `ServerInlineMethodRefactoring`: the concrete DAS refactorings.
- `DartServerRenameHandler` + `DartRenameDialog`: the rename UI (registered
  as `renameHandler`). Not available while
  `DartAnalysisServerService.isLspRenameEnabled` (experimental LSP features and
  an SDK of at least `MIN_LSP_RENAME_SDK_VERSION`). Then the platform's
  `LspRenameHandler` renames Dart symbols, enabled by the `renameCustomizer` of
  `DartLspServerDescriptor`. Its copy handles the caret and the selection like
  IntelliJ's in-place rename and asks for the name in a dialog when the server's
  placeholder isn't the text at the range (`patch-copied-lsp-sources`,
  `apply_rename_handler_patches` in `patch.py`).
- `DartInlineHandler`: the `inlineActionHandler`. Delegates to
  `DartLspRefactoringHelper.performInline` when LSP code actions are enabled.
- `ServerRefactoringDialog`: the shared preview and status dialog.
- `DartRefactoringSupportProvider`: connects the extract handlers to the
  platform.
- `DartLspRenamePsiElementProcessor`: `renamePsiElementProcessor` (`order="first"`,
  extending `RenamePsiFileProcessor`) that filters out `DartFileReference` PSI rename
  usages when renaming Dart files while a `willRename`-capable Dart LSP server is
  running (preserving non-Dart references and falling back to local `DartFileReference`
  rename when no LSP server is running; directory renames are left to the default
  platform processor).
- `DartLspRefactoringHelper`: object that turns the caret or selection into a
  `textDocument/codeAction` request (`refactor.extract` / `refactor.inline`),
  picks the matching enabled action by title, and applies it. Shows an error
  hint when the refactoring isn't available at that location.
- `extract/DartServerExtractMethodHandler`,
  `introduce/DartServerExtractLocalVariableHandler`: the action handlers. Both
  delegate to `DartLspRefactoringHelper` when LSP code actions are enabled.
- `status/`: `RefactoringStatus`, `RefactoringStatusEntry`,
  `RefactoringStatusContext`, and `RefactoringStatusSeverity`.

## Invariants

- The LSP file/directory rename and move path (`LspWillRenameFilesHandler`) runs
  for all users (not gated on experimental LSP features); legacy DAS
  `MoveFileRefactoring` / `DartServerMoveDartFileHandler` have been removed.
- The LSP extract/inline path runs only when
  `DartConfigurable.isLspCodeActionsEnabled(project)` is true and a Dart SDK
  is configured.
- While `DartAnalysisServerService.isLspRenameEnabled`, `LspRenameHandler` must
  be the only available `renameHandler` for Dart symbols:
  `DartServerRenameHandler` is off, and `DartRefactoringSupportProvider` turns
  off the platform's variable in-place rename. Otherwise IntelliJ asks the user
  which rename to run.
- `LspRenameHandler` also renames `my_widget.dart` when the user renames
  `class MyWidget`, if the server asks for it. *Rename files with classes* on
  the Dart settings page (`DartRenameFilesWithClasses`) decides that. The class,
  the imports and the file name change in one undo step. The imports are always
  updated here, because the code would not compile without that. If the server
  has no import updates or the new file name is taken, only the class is renamed.
- `DartLspRenamePsiElementProcessor.findReferences` filters out
  `DartFileReference` (preserving non-Dart references) so `DartFileReference`
  does not duplicate or corrupt edits applied by `LspWillRenameFilesHandler`.

## Side Effects

- Applies workspace edits inside the refactoring write action or a
  `WriteCommandAction`.
- Sends `analysis_*` / `edit_getRefactoring` requests to DAS, or
  `textDocument/codeAction` to LSP (`workspace/willRenameFiles` is sent by
  `LspWillRenameFilesHandler` in `platform-lsp`).

## Verification

- `com.jetbrains.lang.dart.ide.refactoring.DartLspWillRenameFilesTest`
- `com.jetbrains.lang.dart.ide.refactoring.DartLspRenamePsiElementProcessorTest`
- `com.jetbrains.lang.dart.ide.refactoring.DartLspRenameHandlersTest`
- `com.jetbrains.lang.dart.ide.refactoring.DartLspRenameFilesWithClassesTest`
- `com.jetbrains.lang.dart.ide.refactoring.DartLspRefactoringHelperTest`
- `DartServerRenameTest`, `DartExtract*RefactoringTest`,
  `DartInline*RefactoringTest`, `DartRefactoringAnalyticsTest` (in
  `com.jetbrains.dart.analysisServer`)
