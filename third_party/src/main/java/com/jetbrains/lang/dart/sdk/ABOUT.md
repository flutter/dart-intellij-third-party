<!--* freshness: { reviewed: '2026-10-25' } *-->
# sdk

## Overview
Dart SDK model and configuration: the "Dart SDK" and "Dart Packages" project libraries,
SDK discovery and validation, SDK update checks, and the Dart settings page.

## Interface
- `DartSdk`: SDK home path and version, resolved from the project-level "Dart SDK" library
  (`DART_SDK_LIB_NAME`). `getDartSdk(project)` is the usual entry point.
- `DartSdkLibUtil`: creates and updates the "Dart SDK" library and enables or disables it per module
  (`isDartSdkEnabled`, `disableDartSdk`, ...).
- `DartSdkUtil`: SDK home validation (`isDartSdkHome`), SDK path combo setup, and remembered SDK paths.
- `DartSdkLibraryPresentationProvider`: library presentation for the SDK; also `findDartCoreRoot`.
- `DartPackagesLibraryType`, `DartPackagesLibraryProperties`: the "Dart Packages" library kind
  (`DART_PACKAGES_LIBRARY_NAME`) maintained by `DartFileListener`.
- `DartSdkUpdateChecker`: checks for new SDK releases. Its `compareDartSdkVersions` is also used
  across the plugin to gate features on the SDK version.
- `DartSdkUpdateOption`: update-check channel (`DoNotCheck`, `Stable`, `StableAndDev`).
- `DartConfigurable` (+ `.form`): the Dart settings page. Also exposes project flags such as
  `isExperimentalLspFeaturesEnabled`, `isExperimentalLspFeaturesSettingEnabled`,
  `isLspCodeActionsEnabled`, and the webdev port. Applying a change to the experimental LSP
  features (in Bridge mode), the SDK update check or the webdev port reports a `settings_change`
  analytics event (see [analytics](../analytics/ABOUT.md)).

## Invariants
- `DartSdkLibraryPresentationProvider` and `DartPackagesLibraryType` are registered in
  `META-INF/plugin.xml` (`library.presentationProvider`, `library.type`).
- SDK-version feature gates use `DartSdkUpdateChecker.compareDartSdkVersions`.

## Side Effects
- Persists settings in `PropertiesComponent`: known SDK paths, last update check, update channel,
  experimental LSP flag, and webdev port.
- `DartSdkUpdateChecker` reads the latest `VERSION` file from `storage.googleapis.com/dart-archive`
  and can show an update notification. `DartEditorListener` triggers it through
  `mayBeCheckForSdkUpdate` (which resolves `DartSdk` off-EDT inside a pooled read action). Clicks on the notification's actions report action events with
  `place=DartSdkUpdateNotification` (see [analytics](../analytics/ABOUT.md)), never the SDK
  versions; `createSdkUpdateNotification` builds it and takes the actions as parameters, so
  tests open no web page or settings dialog.
- `DartSdkLibUtil` and `DartConfigurable` modify project libraries and module dependencies.
- In Full LSP mode, `DartConfigurable` hides the experimental LSP checkbox and reconciles the
  native LSP server on Apply via `DartLspService.onWorkspaceOrSdkChanged`. In Bridge mode, when
  the experimental LSP setting changes, applying `DartConfigurable` stops the LSP bridge, updates
  client capabilities, and starts the bridge again (`DartBridgeLspServerManager`).
