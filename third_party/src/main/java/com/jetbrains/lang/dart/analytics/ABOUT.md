<!--* freshness: { reviewed: '2026-10-25' } *-->
# analytics

## Overview
Reports Dart plugin usage to Dart unified analytics (not the IntelliJ/FUS statistics service).
Events go to the DTD-hosted `UnifiedAnalytics` service. Consent and telemetry state are read
from a short-lived [`DTDProcess`](../dtd/ABOUT.md).

## Interface
- `Analytics` (`Analytics.kt`): entry point. `getConfiguration(sdk, project)`, `report(data)`,
  `updateEnvironment(...)`, and the `suppressAnalytics` flag. Public attribution helpers for the
  Flutter plugin, available since Dart plugin 512.0.0 (Flutter callers that support older Dart
  plugins must catch `LinkageError` or gate on the Dart plugin version):
  - `tool` (Java: `getTool()`): the unified analytics tool label, `android-studio-plugins` in
    Android Studio (product code `AI`) and `intellij-plugins` everywhere else.
  - `productCode` (Java: `getProductCode()`): the raw IDE product code (`IC`, `IU`, `AI`, `WS`,
    ...). Report it as its own field; never use it as the tool label.
  - `pluginVersion(id)`: the version of an enabled plugin, or `null` if it is missing or disabled.
    Not cached; cache it on hot paths. Plugin ids are `AnalyticsConstants.DART_PLUGIN_ID` and
    `FLUTTER_PLUGIN_ID`.
- `AnalyticsData` and subclasses `ActionData`, `AssistData`, `FixData`,
  `LegacyRefactoringData`, `SettingsData`, `SettingsChangeData`, `SessionData`,
  `ProjectWizardData`: typed event
  payloads. `SettingsData` reports settings state once per project session (the first time Dart
  support is usable; see `DartSettingsAnalyticsService`), plus attribution:
  `dartPluginVersion`, `productCode`, and `flutterPluginVersion` (only when io.flutter is
  enabled). `SettingsChangeData` (`type=settings_change`) reports a single user-initiated
  change, such as toggling experimental LSP features (`id=experimental_lsp_features`, `enabled`,
  `sdkVersion`) from `DartConfigurable.apply()`. `ProjectWizardData` (`type=project_wizard`)
  reports a project or module created by a new-project wizard; the Dart wizard's is
  `id=dart_create` with `template` and `outcome` (see Invariants).
- `AnalyticsConstants`: shared event field names (for example `DURATION_MS`, `ENABLED`,
  `SDK_VERSION`, `DART_PLUGIN_VERSION`, `FLUTTER_PLUGIN_VERSION`, `PRODUCT_CODE`, `OUTCOME`,
  `TEMPLATE`) and values (`OUTCOME_SUCCESS`, `OUTCOME_ERROR`, `TEMPLATE_NONE`,
  `TEMPLATE_OTHER`, `DART_CREATE`).
- `AnalyticsConfiguration`: consent prompt and telemetry state for the session.
- `AnalyticsReporter`: delivery strategy chosen from the configuration.
- `DataValue`, `StringValue`, `IntValue`, `BooleanValue`: typed event field descriptors.
- `DartNavigationActionListener`: `AnActionListener` that reports goto-super,
  goto-implementation, type/method hierarchy, and Go to Test actions in a Dart context.
- `DartNavigationAnalytics`: enum of gutter-icon navigation events (`dart.gutter.*`).

## Invariants
- Analytics are suppressed by default (`suppressAnalytics = true`) until DTD reports that
  telemetry is enabled and no consent prompt is pending.
- In unit-test mode, `getConfiguration` returns a default, suppressed configuration without
  starting DTD.
- A failed resolution (the DTD fails to start, exits before it starts, or an RPC throws or times
  out) isn't cached for the session. `ConfigRetryPolicy` schedules a retry after 1 min, then 5 min,
  then gives up. Until a retry succeeds, analytics stay suppressed. A late success helps later
  process starts (new projects, analysis-server restarts, later DTD and child-process starts) and a
  pending consent prompt. Processes that already started (the analysis server, the project DTD)
  keep the suppressed environment they started with.
- Starting a run or debug session reports a session event (`Analytics.recordRunOrDebugSession`,
  or `Analytics.recordTestSession` for `tests`):
  `type` is `debug_session` for the Debug executor and `run_session` for any other, and `id`
  says what was started: `app`, `tests`, `remote` or `web` (reported from the run
  configuration's `getState`), or `tests_rerun` for Rerun Failed Tests (from
  `DartTestRerunner.execute`).
  - A `tests` session also carries `testScope`, from the test configuration's scope:
    `directory` (all in a folder, which may be the whole package), `file` (all in a file) or
    `name` (a test group or a single test, by name). The key and the values are the Flutter
    plugin's. Never the test's name or a path.
    - `name` is a configuration made from a place inside a `test` or `group` call, a later
      launch of that configuration, or one edited by hand. The place can be the caret (the
      context menu or the Run shortcut), a node of the test tree, or the Flutter plugin's
      gutter icon. The Dart plugin adds no gutter icons for tests, but the Flutter plugin's
      also shows in a package that doesn't use Flutter when the project's Dart SDK is a Flutter
      SDK's, and a click then launches a Dart test configuration (read from both plugins'
      sources, not run). `testScope` doesn't say which of these started the run.
    - Name or tag filters typed into the configuration's test runner options aren't reflected:
      a `file` or `directory` session may run fewer tests than its scope says.
    - With the registry flag `dart.projects.without.pubspec` and a target name, a `directory`
      session runs that target, not the folder.
    - It is the configuration's scope when the session is launched: a launch that then fails
      (the process can't be started, say) has still reported it.
    - `tests_rerun` has no `testScope`. A rerun always runs the failed tests by name, whatever
      the scope of the run they came from.
  - A rerun has a run profile of its own, which doesn't go through the test configuration, so
    it is reported separately: test sessions are `tests` plus `tests_rerun`. Like the others,
    it is reported when it is launched, before its process starts, so a launch that then
    fails still counts.
  - A rerun from a test tab that was started with Debug isn't reported, because it doesn't
    run: `DartRunner` has no case for a rerun's profile
    (flutter/dart-intellij-third-party#962).
  - A tab that a rerun produced reruns that rerun: its own Rerun button, and auto-test, each
    report `tests_rerun` again, as they report `tests` again on a normal test tab.
- A `webdev serve` process that the plugin starts for the IDE's built-in web server reports a
  session event with `type=run_session` and `id=web_serve` (`Analytics.recordWebServeSession`),
  from `PubServerService` in [pubServer](../pubServer/ABOUT.md), each time one is about to be
  started. Never the served directory, a path or the port.
  - It counts start attempts: not what the user did, and not web apps. A request to the
    built-in server for a path under a direct subdirectory of a Dart package starts a process,
    unless that directory's process is already running or starting. Every subdirectory but
    `build`, `lib` and `packages` counts (`test/`, `example/` or `doc/` as well as `web/`), and
    the package needn't be a web app. Open in Browser on an HTML file there sends such a
    request (the platform's part of that wasn't traced).
  - A reload of a served page isn't a new request to the IDE: the browser was redirected to
    webdev's own address. A reload of the error page that a failed start leaves is one.
  - While starts fail (the process can't be started, or it exits while the plugin waits for
    it), every such request is an attempt and reports again: one event per request, with no
    limit. A client that asks again by itself reports each time.
  - There is one process per served directory at a time (two requests that arrive just as a
    start fails can each attempt one). After it has ended on its own or was stopped, the next
    request starts one again.
  - No executor starts it, so the type is always `run_session`. The Dart Web run
    configuration is another way to serve an app: it runs `webdev daemon` and reports
    `id=web`.
  - Like the other session events, it is reported before the process starts. It comes after
    the attempt to activate `webdev`, whatever that attempt's result. Without a Dart SDK
    nothing is started, and nothing is reported.
  - Whether serving this way still works with current SDKs wasn't checked (not run).
- The settings event (`type=settings`) also carries the plugin's own settings, read by
  `DartSettingsAnalytics.values`. Fixed values only: never the SDK's path, the port or the line
  length itself.
  - `sdkUpdateCheck`: "Check for SDK updates" on the Dart settings page: `off`, `stable` or
    `stable_and_dev`. Left out when the project's Dart SDK is part of a Flutter SDK, where the
    page disables the check.
    - `off` is often not the user's choice. The option is IDE-wide, and the Flutter plugin
      sets it to off each time its own settings page is applied with a valid SDK (read from
      the Flutter plugin's `FlutterSdkUtil`, not run). So in an IDE where that has happened,
      the Dart projects that don't use a Flutter SDK report `off`, until the user turns the
      check on again on the Dart page.
  - `customWebdevPort`: whether the webdev port on that page isn't the default one.
  - `insertDefaultArgValues`: "Insert default argument values" (Code Completion).
  - `collapseParts` and `collapseGenericParameters`: the two Dart options of Code Folding.
  - `closingLabelHints`, `typeHints` and `parameterNameHints` (`none`, `literal` or `all`): the
    Dart checkboxes of Inlay Hints. `typeHints` is the parent checkbox only, not its five
    options.
  - `lineLength`: the Dart code style's line length, as `80`, `100`, `120` or `other`. It is
    the IDE's setting, not the width the formatter ends up using: a `formatter.page_width` in
    `analysis_options.yaml` overrides it, and a scheme edited by hand to hold no margin reports
    `other` while the formatter uses its default.
  - These are the values read when Dart support is first found usable in the project session,
    just before the event is built (the wait for the analytics configuration comes between). A
    change made later shows in the next session's event.
  - The webdev port is per project, and the line length follows the project's code style
    scheme. The rest are IDE-wide, so every project of an IDE session reports the same values
    for them.
  - A setting that can't be read is left out of the event.
- Three settings of the Dart settings page report a `settings_change` event when a change to
  them is applied (`DartConfigurable.apply`), with the value changed to:
  `id=experimental_lsp_features` with `enabled` and `sdkVersion`, `id=sdk_update_check` with
  `sdkUpdateCheck`, and `id=webdev_port` with `customWebdevPort` (a change from one custom port
  to another reports `true` again). Only a value that was stored is reported. The page's other
  changes (the SDK path, enabling Dart, the modules) report no such event.
  - `sdk_update_check` counts changes applied on this page, not every change. The Flutter
    plugin's write of `off` (above) reports nothing. And the page itself selects "stable and
    dev" when the SDK path typed is a dev build's: with the check on, applying that reports
    `stable_and_dev` though the user didn't touch the option.
  - The settings on the platform's pages (completion, folding, inlay hints, code style) report
    no change event: they show in the settings event only.
- The Dart project wizard reports one `project_wizard` event (`id=dart_create`) per project or
  module it sets up, from `DartModuleBuilder` (the New Project / New Module wizard and the
  WebStorm-style generator both go through its `setupProject`):
  - `template` is the `dart create` template id when it's one the plugin knows (`cli`,
    `console`, `console-simple`, `package`, `server-shelf`, `web`), `builtin_cmdline` for the
    built-in fallback template (offered only when `dart create --list-templates` returns
    nothing), `none` when the wizard's sample-content option is off, and `other` for any other
    template (in practice, one newer than this list). Template ids come from the SDK, so an
    unknown one is never passed on; `DartModuleBuilder` checks the value against the fixed list.
  - The untouched default is sample content on and the first listed template (`cli` on current
    SDKs). The wizard remembers the last choice, including "no sample content", per IDE
    installation.
  - `outcome` is `success` once the content is generated (or there's none to generate), and
    `error` when generating it failed: `dart create` exited with an error or didn't finish in 30
    seconds (it isn't stopped then, so it may still complete), or the template threw. The
    project is then left empty. `success` says nothing about the `pub get` that follows.
  - `productCode` is the IDE's product code, as in the settings event (`IU`, `WS`, ...): the
    tool label only tells Android Studio from every other IDE. The event carries no plugin or
    SDK version; the settings event has those.
  - Never the project's name or location. New Project and New Module aren't told apart, and
    projects created outside the wizard (`dart create` in a terminal, clones) aren't counted.
  - A new project isn't open yet when it's created, so the event goes through
    `DartSettingsAnalyticsService.reportWhenUsable`: it's reported once the project is open and
    Dart support is usable in it, at the moments the settings event is. If the analytics
    configuration is still resolving after the bounded wait (possible for the first Dart
    project of an IDE session), the event is dropped, as the settings event is: the project's
    DTD has then started suppressed (see Side Effects), so it would drop the event anyway.
  - Counting: count events, not clients. To count created projects, or to compare with the
    Flutter plugin's `flutter_create` (which reports successes only), filter on
    `outcome=success`. The `project_wizard` type and some `template` values (`package`, `other`)
    are shared with `flutter_create`, so filter on `id` and group by `id` and `template`
    together. `none` is always `success`: leave it out of error rates.
  - The counts are a lower bound. Missing are users with telemetry off; every creation in an IDE
    session in which the analytics notice still had to be shown (analytics stay off for that
    session, so a new user's first projects aren't counted); projects whose SDK is older than
    3.4, which can't run the DTD; creations made while the analytics configuration was still
    resolving after the bounded wait, or had failed to resolve (it's retried a minute later,
    but the event isn't); and projects closed before the event could be sent.
- The pub actions report action events with their registered ids, from `DartPubActionBase` in
  [actions](../ide/actions/ABOUT.md). Never a package name, a path or the command's output.
  - `Dart.pub.get`, `Dart.pub.upgrade` and `Dart.pub.outdated` are reported on the click, before
    the Dart SDK is checked. So they are also reported when nothing runs: all three when the
    SDK's `dart` executable is missing, and Get and Upgrade when no Dart SDK is set up (Outdated
    is hidden then).
  - `Dart.build` (Webdev Build) and `Dart.pub.cache.repair` ask first (the build's folders, a
    confirmation), so they are reported once the command is about to run: a Dart SDK with its
    `dart` executable is set up and the dialog was confirmed. For the build, `webdev` was also
    activated, or its activation wasn't cancelled. A cancelled dialog reports nothing.
  - Both used to be reported on the click, so their counts step down from the first plugin
    version with this change: compare across it with care.
  - "About to run" isn't "ran": the event doesn't say whether the process started or how it
    ended. A command is skipped, without a message, when another pub command is already running
    (one that started while the dialog was open, say); it is reported all the same.
  - The `pub get` that the project wizard runs reports nothing here. The pub console's Rerun
    button reports `Dart.pub.rerun`.
- Uses of the plugin's templates report action events, from [template](../ide/template/ABOUT.md).
  Never a template's text, what was typed into it, or the code.
  - Live templates: `place=DartLiveTemplate` and `id=Dart.liveTemplate.<abbreviation>`, one of
    `iter`, `itar`, `sout`, `soutm`. An event means the platform started the template, however
    it was invoked (the abbreviation and Tab, completion, or Insert Live Template); one that is
    cancelled or undone straight away still counts. What counts is a template in the `Dart`
    group with one of the four abbreviations: a shipped template whose text a user edited
    still counts, one whose abbreviation or group a user changed doesn't.
  - Postfix templates: `place=DartPostfixTemplate` and `id=Dart.postfixTemplate.<name>`,
    reported when the analysis server answered with an edit and applying it didn't fail. With
    several carets, each caret's expansion is reported. The templates and their names come
    from the server: `assert`, `else`, `for`, `fori`, `if`, `iter`, `nn`, `not`, `notnull`,
    `null`, `par`, `return`, `switch`, `try`, `tryon` and `while` are reported by name, `!` as
    `bang`, and any other (one that a later SDK adds, say) as `other` until it is added to the
    list in `DartRemotePostfixTemplate`; a test against a real server fails when the server
    has a template that isn't in the list.
- Uses of Surround With report action events with `place=DartSurroundWith` and
  `id=Dart.surroundWith.<name>`, from [surroundWith](../ide/surroundWith/ABOUT.md): one of
  `parentheses`, `notParentheses` (`!(expr)`), `brackets`, `if`, `ifElse`, `while`, `doWhile`,
  `for`, `tryCatch` and `tryCatchFinally`. Never the code.
  - Reported once the plugin's surrounder has changed the code; one that fails reports
    nothing. A surround that is undone afterwards still counts.
  - One event per use, however many statements or carets it covers (unlike the postfix
    templates, which report each caret's expansion), and however it was invoked: the Surround
    With popup, or the editor's floating toolbar, whose Surround menu matches a surrounder by
    its label (`if`, `try / catch` and `try / catch / finally` match; read from the 2026.1
    platform, not tried).
  - Only the plugin's own surrounders. The Surround With popup also lists live templates that
    take a selection; none of the plugin's templates does, so those are the user's or other
    plugins', and aren't reported as Surround With events.
  - The surrounders work on any Dart file, so the events also come from Flutter projects.
- Clicks on the links of the notifications about the Dart SDK and Dart support report action
  events whose `place` names the notification and whose `id` says what was clicked. The links
  aren't registered actions, so the ids are the plugin's own (`AnalyticsConstants`):
  `Dart.sdk.download` ("Download Dart SDK"), `Dart.settings.open` ("Open Dart settings") and
  `Dart.support.enable` ("Enable Dart support"). Never the notification's text, an SDK version
  or a URL.
  - Places: `DartNoSdkNotification` and `DartOldSdkNotification` (the editor banner shown when
    there is no Dart SDK, or it is older than the analysis server supports: download, settings),
    `DartSupportNotification` (the banner shown when Dart support isn't enabled for the file's
    module: enable, settings), `DartSupportEnabledNotification` (the balloon shown once "Enable
    Dart support" has enabled it: settings) and `DartSdkUpdateNotification` (the "Dart SDK
    update available" balloon: download, settings).
  - These notifications are shown when Dart support isn't usable, or may not be, so the clicks
    go through `DartSettingsAnalyticsService.reportClickWhenUsable`: a click is reported once
    Dart support is usable in the project (an SDK of 3.4 or newer, with Dart enabled in a
    module), which is at once if it already is.
  - The counts are a lower bound. A click is lost if Dart support doesn't become usable before
    the project is closed, and for the reasons the project wizard event is (above): telemetry
    off, an IDE session in which the analytics notice still had to be shown (which is when new
    users see these banners), or an analytics configuration that is slow or fails to resolve.
    So:
    - `DartNoSdkNotification` and `DartOldSdkNotification` clicks come only from project
      sessions in which a usable SDK was set up afterwards, by whatever route. They can't show
      how often a click didn't help.
    - `DartSdkUpdateNotification` clicks are missing for SDKs older than 3.4, unless the SDK
      is replaced in the same session.
    - A held click is sent when Dart support becomes usable, so its time is that moment's,
      not the click's.
  - Only clicks are reported, not that a notification was shown, so there are counts but no
    click-through rate.
- Clicks on the actions of the notifications about analysis and the webdev server report action
  events the same way (a `place` that names the notification, the plugin's own ids, clicks only,
  through `reportClickWhenUsable`). Never the notification's text, which can hold an error
  message or a file name. A click is reported at once when Dart support is usable. These
  notifications can also appear when it isn't (an SDK from 2.12 up to 3.4 runs the analysis
  server but not the DTD; the server can also run with Dart enabled in no module): the click
  is then held, and lost unless Dart support becomes usable in the same project session, as
  for the notifications above.
  - `DartAnalysisNotification`: the notification about analysis errors, shown when a launch
    finds some (the Flutter plugin's launches show it too). `Dart.analysis.open` is a click on
    "Open Dart Analysis", `Dart.notification.dismiss` on "Don't show for this session", and
    `Dart.notification.disable` on "Never show again" (the last two are in
    `AnalyticsConstants`). Closing the notification any other way isn't reported, so the two
    that turn it away undercount.
  - `DartAnalysisIssueNotification`: the notification about an analysis server error, which
    only appears in the Notifications tool window. `Dart.analysisIssue.viewDetails` is a click
    on "View Details".
  - `DartAnalysisServerNotification`: a question from the analysis server.
    `Dart.analysisServer.promptAction` is a click on any of its actions: the actions come from
    the server, so the event doesn't say which one it was, or what the question was. It counts
    answered questions, "yes" and "no" alike. In the current SDK sources the questions are the
    "dart fix" prompt (at most once per server session) and the confirmations of a rename or
    refactoring that has problems.
  - `DartWebdevNotification`: the notification that the webdev server's output has errors or
    warnings. `Dart.webdev.open` is a click on "Open Dart Webdev Server".
- The Dart Analysis tool window reports two more action events, from
  [errorTreeView](../ide/errorTreeView/ABOUT.md), next to those of its toolbar and table actions
  (`dart.problems.view.*`). Never a problem's message or a file name.
  - `dart.problems.view.autoscrollToSource`, with `place=DartProblemsView` (the toolbar's, as
    for its other actions): a click on the toolbar's autoscroll-to-source toggle (labelled
    "Navigate with Single Click" on the 2026.1 platform), with `enabled`, the state it was
    switched to. The toggle is the platform's own action and doesn't pass its event on, so the
    place is a constant, not read from the click.
  - `dart.problems.view.show`, with `place=DartAnalysisToolWindow` (not the toolbar's place):
    the tool window went from hidden to visible. `toolWindowShown`, the callback it is reported
    from, doesn't say why, so this is not a count of user opens. It is also reported when the
    window is shown automatically, and when the user moves the window to another side, changes
    its view mode or switches layouts (read from the 2026.1 platform, not run).
  - The automatic show comes when the window's content is first created: usually soon after
    the project opens, but it can be later in the session. The plugin re-opens the window if it
    was visible when the project was closed, which is the default for a new project, and the
    platform restores it from its saved layout (read from the 2026.1 platform, not run).
  - The causes could be told apart later: `stateChanged` on the same listener has an event
    type that names the operation (activated, made available, anchor or layout changed), though
    not who asked for it. Which shows carry which type wasn't traced, and it isn't used here.
  - A show that comes before the session's analytics configuration has resolved isn't sent,
    and the automatic one can be that early. So automatic shows are counted only in part; how
    large that part is isn't known (not measured).
  - A user who never hides the window reports no show that they made themselves.
  - "Open Dart Analysis" on the analysis-errors notification reports its own click
    (`Dart.analysis.open`), and a show as well if the window was hidden. The Flutter plugin's
    "View Issues" link on its "Reload not performed" notification opens this window too: that
    is a show here, next to the Flutter plugin's own click event.
- Following a file link in a console reports an action event with `place=DartConsole` and
  `id=Dart.console.openFile`, from `DartConsoleLinks` in [runner](../ide/runner/ABOUT.md): the
  links that `DartConsoleFilter` (`file:`, `dart:` and `package:` references) and
  `DartRelativePathsConsoleFilter` (paths relative to the working directory) add. One id for
  all of them. Never the path or the line of output.
  - The event is reported before the file is opened, so it counts even if that then fails
    (the file is gone, say). A link is followed by a click, or from the keyboard.
  - `DartConsoleFilter` is on most consoles of a project, not only the Dart ones (see
    [runner](../ide/runner/ABOUT.md)): the Flutter plugin's run and test consoles have it, and
    so do other plugins' consoles and the Terminal (read from the 2026.1 platform, not run).
    So the events also come from Flutter projects, and this isn't a Dart-only signal. The
    Flutter plugin reports the links of its own filter separately (`place=FlutterConsole`).
  - Not counted: the VM service link, and links from other filters (URLs, the Flutter
    plugin's). Where two filters link the same text, only one of the links is followed.
  - It is reported at once, like an action. With no usable Dart support in the project there
    is nothing to send it through: it is discarded, or left in the project's bounded queue of
    unsent requests and sent only if a Dart Tooling Daemon connection starts later in the
    session.
- Go to Test (Navigate | Test, or Test Subject in a test file) reports an action event with
  `id=GotoTest`, from `DartNavigationActionListener`. It is the platform's action, so the id
  and the place are the platform's; its targets come from `DartTestFinder` in
  [testIntegration](../ide/testIntegration/ABOUT.md). Never a file name, a path or a test name.
  - An event is one invocation of the action in an editor on a Dart file. Both directions
    (a file to its test, a test to its subject) report the same id: the event doesn't say
    which it was.
  - It is reported before the action runs, so it counts whether or not anything was found,
    and, when there are several targets, whether or not one was then chosen.
  - It has its own context check: the editor's file is Dart, wherever the caret is. The action
    works on that file and the element at the caret, not on the element that the editor's
    context names (for a reference, its target, which may be in another file). With the caret
    in a fragment injected into a Dart string (a regular expression, say), the platform hands
    the action the injected fragment; the event is still reported (read from the 2026.1
    platform, not run).
  - Only Dart files. `DartTestFinder` takes any file as a source, so the action is also
    enabled in other editors; those invocations aren't reported, and neither is one on Dart
    embedded in an HTML file, where the editor's file is HTML (not tried). The action needs
    an editor, so it isn't offered in the Project view (read from the 2026.1 platform, not
    run).
  - Any Dart file counts, so the events also come from Flutter projects.
  - Related Symbol (`GotoRelated`) lists the same tests and subjects, through the platform's
    `GotoTestRelatedProvider`. It is another action, and isn't counted (read from the 2026.1
    platform, not run).
- Events are delivered with `DartToolingDaemonService.sendRequest("UnifiedAnalytics.send")`.
  If the socket closes mid-send, the `WebSocketException` is caught and the event is dropped
  (never an IDE error).
- Silent drops go through `Analytics.recordDrop(reason)`, which logs each one at debug under the
  `com.jetbrains.lang.dart.analytics.Analytics` category (enable it in Help | Diagnostic Tools |
  Debug Log Settings). The `Analytics.DropReason` values are: an event without an id (`no_id`),
  without a project or with the default project (`no_project`), whose project was disposed
  (`project_disposed`), a failed send (`send_failed`), a DTD error response (`dtd_error`, logged
  with the error code only), and a field whose value isn't a `String`, `Boolean` or `Int`
  (`unsupported_value`; the rest of the event is still sent). Tests observe them with
  `setDropObserverForTests` (reasons only, never details). The DTD queue cap logs its own drops (see
  [toolingDaemon](../ide/toolingDaemon/ABOUT.md)).

## Side Effects
- On first `getConfiguration`, starts a `DTDProcess` on a pooled thread and blocks the caller
  for up to 700 ms while consent and telemetry state are queried.
- `DartToolingDaemonService.startServiceIfNeeded` (before starting the project DTD) and
  `DartSettingsAnalyticsService.reportIfNeeded` (before deciding whether to send the settings
  event) wait off the read
  lock, up to 3 s, for that configuration to resolve or fail, via the internal
  `awaitConfigurationResolved`. A DTD started earlier would keep the provisional
  `DASH__SUPPRESS_ANALYTICS=true` and drop every IDE event for the session.
  Resolution slower than that still starts the DTD suppressed (logged at info). The consent DTD
  exiting early also releases the wait.
- When DTD says a consent message must be shown, posts a notification in the
  "Dart Analysis Server" group. Its OK action confirms with `clientShowedMessage` and then
  terminates the DTD process.
- `updateEnvironment` adds `DASH__*` variables (tool, IDE, plugin, suppression) to child
  process environments.
- Sends telemetry events when analytics are not suppressed.

## Verification
- Tests live under `third_party/src/test/java/com/jetbrains/lang/dart/analytics` (payloads and
  attribution) and `third_party/src/test/java/com/jetbrains/dart/analytics` (environment
  propagation).
