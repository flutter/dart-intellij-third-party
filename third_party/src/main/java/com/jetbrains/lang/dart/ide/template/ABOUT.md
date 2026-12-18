<!--* freshness: { reviewed: '2026-10-25' } *-->

# template

## Overview

Live templates and postfix templates for Dart.

## Interface

- `DartTemplateContextType`: the `DART` (`Generic`) and `DART_STATEMENT`
  (`Statement`) live-template contexts.
- `macro/`: live-template macros built on `DartMacroBase`:
  `DartClassNameMacro`, `DartMethodNameMacro`,
  `DartClassNameMethodNameMacro`, `DartMethodParametersMacro`,
  `DartMethodReturnTypeMacro`, `DartListVariableMacro`,
  `DartIterableVariableMacro`, `DartSuggestIndexNameMacro`,
  `DartSuggestVariableNameMacro`, and `DartFilterByClassMacro`.
- `postfix/DartPostfixTemplateProvider`: postfix templates whose
  definitions come from the analysis server.
- `postfix/DartRemotePostfixTemplate`: applies one server-defined postfix
  template through `DartAnalysisServerService`, and reports an analytics
  event for the expansion.
- `DartLiveTemplateListener`: reports an analytics event for each use of one
  of the plugin's live templates.

## Invariants

- No postfix templates are available until the analysis server is running.
- Macros and contexts are registered in `META-INF/plugin.xml`.
- `DartLiveTemplateListener` is a project listener (`plugin.xml`) that the
  platform calls for every live template it starts, in any language. It
  reports only templates in the `Dart` group whose abbreviation is in its
  fixed list (`KEYS`: `iter`, `itar`, `sout`, `soutm`), as an action event
  with `place=DartLiveTemplate` and `id=Dart.liveTemplate.<abbreviation>`
  (see [analytics](../../analytics/ABOUT.md)). A template added to
  `liveTemplates/dart_miscellaneous.xml` must be added to `KEYS` too; a test
  checks that the two match.
- A postfix expansion reports an action event with
  `place=DartPostfixTemplate` and `id=Dart.postfixTemplate.<name>`, once the
  server's edit has been handed to `AssistUtils.applySourceChange` and that
  didn't fail. The names come from the server, so only those in a fixed
  list are reported as they are (`!` as `bang`); any other is reported as
  `other`. A request that the server answers with no edits reports nothing.
- Postfix templates go through the legacy analysis server protocol, also
  when the plugin's LSP features are on (read from the code; not run with
  them on).

## Side Effects

- Postfix expansion sends requests to the analysis server.
- Sends an analytics event when a live or postfix template is used.

## Verification

- `com.jetbrains.lang.dart.ide.DartLiveTemplatesTest`,
  `com.jetbrains.lang.dart.ide.DartTemplateMacrosTest`
- `com.jetbrains.lang.dart.ide.template.DartLiveTemplateAnalyticsTest`,
  `com.jetbrains.lang.dart.ide.template.postfix.DartPostfixTemplateIdTest`
- `com.jetbrains.dart.analysisServer.DartPostfixTemplateAnalyticsTest`
  (against a real analysis server)
