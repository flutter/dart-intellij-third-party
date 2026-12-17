<!--* freshness: { reviewed: '2026-10-25' } *-->
# generation

## Overview
Code > Generate support for Dart classes: constructors, named constructors, getters/setters, `==`/`hashCode`, `toString`, and override/implement members. Built on PSI with member-chooser dialogs.

## Interface
- `BaseDartGenerateAction` - abstract `AnAction` base; subclasses `DartGenerateConstructorAction`, `DartGenerateNamedConstructorAction`, `DartGenerateGetterAction`, `DartGenerateSetterAction`, `DartGenerateGetterSetterAction`, `DartGenerateEqualsAndHashcodeAction`, `DartGenerateToStringAction`.
- `BaseDartGenerateHandler` - abstract `LanguageCodeInsightActionHandler` (member chooser + fix); subclasses `DartGenerateConstructorHandler`, `DartGenerateNamedConstructorHandler`, `DartGenerateAccessorHandler` (abstract), `DartGenerateEqualsAndHashcodeHandler`, `DartGenerateToStringHandler`, `DartOverrideMethodHandler`, `DartImplementMethodHandler`. The generate actions report action analytics from `BaseDartGenerateAction`. The override and implement handlers are run by the platform's Override Methods and Implement Methods actions, so they report themselves when invoked, with the explicit ids `Dart.OverrideMethods` and `Dart.ImplementMethods` (no place is available).
- `BaseCreateMethodsFix<T>` - abstract template-based code inserter; subclasses `CreateConstructorFix`, `CreateNamedConstructorFix`, `CreateGetterSetterFix`, `CreateEqualsAndHashcodeFix`, `CreateToStringFix`, `OverrideImplementMethodFix`.

## Invariants
- Candidates come from PSI; `CreateEqualsAndHashcodeFix` additionally queries `search_getTypeHierarchy` to detect a superclass `==`.

## Side Effects
- Inserts generated members into the class body via live templates (write action).

## Verification
- Tests under `third_party/src/test/java/com/jetbrains/lang/dart/generate/` (`DartGenerateActionTest`, `DartOverrideImplementAnalyticsTest`); verify manually via Code > Generate, Override Methods and Implement Methods in a Dart class.
