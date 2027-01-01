// Copyright 2000-2021 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.actions;

import com.intellij.ide.BrowserUtil;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileTypes.FileTypeRegistry;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleUtilCore;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.ui.EditorNotificationPanel;
import com.intellij.ui.EditorNotificationProvider;
import com.jetbrains.lang.dart.DartBundle;
import com.jetbrains.lang.dart.DartFileType;
import com.jetbrains.lang.dart.DartSettingsAnalyticsService;
import com.jetbrains.lang.dart.analytics.AnalyticsConstants;
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService;
import com.jetbrains.lang.dart.flutter.FlutterUtil;
import com.jetbrains.lang.dart.lsp.DartFullLspMode;
import com.jetbrains.lang.dart.lsp.DartLspService;
import com.jetbrains.lang.dart.sdk.*;
import com.jetbrains.lang.dart.util.PubspecYamlUtil;
import icons.DartIcons;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.*;
import java.util.function.Function;

public final class DartEditorNotificationsProvider implements EditorNotificationProvider {
  /**
   * The analytics places of clicks on the links of the banners shown when there is no Dart SDK, when it is too old, and when Dart
   * support isn't enabled, and of the notification shown once it has been enabled.
   */
  static final String NO_SDK_PLACE = "DartNoSdkNotification";
  static final String OLD_SDK_PLACE = "DartOldSdkNotification";
  static final String SUPPORT_NOT_ENABLED_PLACE = "DartSupportNotification";
  static final String SUPPORT_ENABLED_PLACE = "DartSupportEnabledNotification";

  @Override
  public @Nullable Function<? super @NotNull FileEditor, ? extends @Nullable JComponent> collectNotificationData(@NotNull Project project,
                                                                                                                 @NotNull VirtualFile file) {
    if (!file.isInLocalFileSystem()) {
      return null;
    }

    boolean isPubspecFile = PubspecYamlUtil.isPubspecFile(file);

    if (isPubspecFile) {
      final Module module = ModuleUtilCore.findModuleForFile(file, project);
      if (module == null) return null;

      // Defer to the Flutter plugin for package management and SDK configuration if appropriate.
      if (FlutterUtil.isFlutterPluginInstalled() && FlutterUtil.isPubspecDeclaringFlutter(file)) return null;

      final DartSdk sdk = DartSdk.getDartSdk(project);
      if (sdk != null && DartSdkLibUtil.isDartSdkEnabled(module)) {
        return fileEditor -> new PubActionsPanel(fileEditor);
      }
    }

    if (isPubspecFile || FileTypeRegistry.getInstance().isFileOfType(file, DartFileType.INSTANCE)) {
      final DartSdk sdk = DartSdk.getDartSdk(project);

      final PsiFile psiFile = PsiManager.getInstance(project).findFile(file);
      if (psiFile == null) return null;

      final Module module = ModuleUtilCore.findModuleForPsiElement(psiFile);
      if (module == null) return null;

      // no SDK
      if (sdk == null) {
        final String sdkPath = DartSdkUtil.getFirstKnownDartSdkPath();
        if (DartSdkUtil.isDartSdkHome(sdkPath)) {
          return fileEditor -> createNotificationToEnableDartSupport(fileEditor, module);
        }
        else {
          return fileEditor -> createNoDartSdkPanel(fileEditor, project, DartBundle.message("dart.sdk.is.not.configured"));
        }
      }

      // SDK not enabled for this module
      if (!DartSdkLibUtil.isDartSdkEnabled(module)) {
        return fileEditor -> createNotificationToEnableDartSupport(fileEditor, module);
      }

      if (!DartAnalysisServerService.isDartSdkVersionSufficient(sdk)) {
        String message = DartBundle.message("old.dart.sdk.configured", DartAnalysisServerService.MIN_SDK_VERSION, sdk.getVersion());
        return fileEditor -> createSdkPanel(fileEditor, project, message, OLD_SDK_PLACE,
                                            new OpenWebPageRunnable(DartSdkUpdateChecker.SDK_STABLE_DOWNLOAD_URL),
                                            new OpenDartSettingsRunnable(project));
      }
    }

    return null;
  }

  public @NotNull EditorNotificationPanel createNoDartSdkPanel(@NotNull FileEditor fileEditor,
                                                               @NotNull Project project,
                                                               @NlsContexts.Label String message) {
    return createSdkPanel(fileEditor, project, message, NO_SDK_PLACE,
                          new OpenWebPageRunnable(DartSdkUpdateChecker.SDK_STABLE_DOWNLOAD_URL),
                          new OpenDartSettingsRunnable(project));
  }

  /**
   * The banner shown when there is no Dart SDK, or it is too old. Clicks on its links report action events with {@code place} as
   * their place (see {@link #reporting}).
   *
   * @param downloadSdk  opens the SDK download page.
   * @param openSettings opens the Dart settings page.
   */
  @VisibleForTesting
  static @NotNull EditorNotificationPanel createSdkPanel(@NotNull FileEditor fileEditor,
                                                         @NotNull Project project,
                                                         @NlsContexts.Label String message,
                                                         @NotNull String place,
                                                         @NotNull Runnable downloadSdk,
                                                         @NotNull Runnable openSettings) {
    final EditorNotificationPanel panel =
      new EditorNotificationPanel(fileEditor, EditorNotificationPanel.Status.Warning).icon(DartIcons.Dart_16).text(message);
    panel.createActionLabel(DartBundle.message("download.dart.sdk"),
                            reporting(project, AnalyticsConstants.DOWNLOAD_DART_SDK_ID, place, downloadSdk));
    panel.createActionLabel(DartBundle.message("open.dart.settings"),
                            reporting(project, AnalyticsConstants.OPEN_DART_SETTINGS_ID, place, openSettings));
    return panel;
  }

  private static @NotNull EditorNotificationPanel createNotificationToEnableDartSupport(@NotNull FileEditor fileEditor,
                                                                                        @NotNull Module module) {
    return createEnableDartSupportPanel(fileEditor, module, new EnableDartSupportForModule(module),
                                        new OpenDartSettingsRunnable(module.getProject()));
  }

  /**
   * The banner shown when Dart support isn't enabled for the file's module. Clicks on its links report action events with this
   * banner as their place (see {@link #reporting}).
   *
   * @param enableSupport enables Dart support for the module.
   * @param openSettings  opens the Dart settings page.
   */
  @VisibleForTesting
  static @NotNull EditorNotificationPanel createEnableDartSupportPanel(@NotNull FileEditor fileEditor,
                                                                       @NotNull Module module,
                                                                       @NotNull Runnable enableSupport,
                                                                       @NotNull Runnable openSettings) {
    final Project project = module.getProject();
    final String message = DartSdkLibUtil.isIdeWithMultipleModuleSupport()
                           ? DartBundle.message("dart.support.is.not.enabled.for.module.0", module.getName())
                           : DartBundle.message("dart.support.is.not.enabled.for.project");
    final EditorNotificationPanel panel =
      new EditorNotificationPanel(fileEditor, EditorNotificationPanel.Status.Warning).icon(DartIcons.Dart_16).text(message);
    panel.createActionLabel(DartBundle.message("enable.dart.support"),
                            reporting(project, AnalyticsConstants.ENABLE_DART_SUPPORT_ID, SUPPORT_NOT_ENABLED_PLACE, enableSupport));
    panel.createActionLabel(DartBundle.message("open.dart.settings"),
                            reporting(project, AnalyticsConstants.OPEN_DART_SETTINGS_ID, SUPPORT_NOT_ENABLED_PLACE, openSettings));
    return panel;
  }

  /**
   * The notification shown once "Enable Dart support" has enabled it. A click on its link reports an action event with this
   * notification as its place.
   *
   * @param openSettings opens the Dart settings page.
   */
  @VisibleForTesting
  static @NotNull Notification createSupportEnabledNotification(@NotNull Project project,
                                                                @NotNull @NlsContexts.NotificationTitle String title,
                                                                @NotNull @NlsContexts.NotificationContent String message,
                                                                @NotNull Runnable openSettings) {
    return NotificationGroupManager.getInstance()
      .getNotificationGroup("Dart Support")
      .createNotification(title, message, NotificationType.INFORMATION)
      .addAction(NotificationAction.createSimple(
        DartBundle.message("open.dart.settings"),
        reporting(project, AnalyticsConstants.OPEN_DART_SETTINGS_ID, SUPPORT_ENABLED_PLACE, openSettings)));
  }

  /**
   * Wraps a link's {@code action} so that a click first reports an action event with the given id and place. The event is reported
   * once Dart support is usable in the project: most of these notifications are shown when it isn't.
   */
  private static @NotNull Runnable reporting(@NotNull Project project,
                                             @NotNull String id,
                                             @NotNull String place,
                                             @NotNull Runnable action) {
    return () -> {
      DartSettingsAnalyticsService.reportClickWhenUsable(project, id, place);
      action.run();
    };
  }

  @VisibleForTesting
  static final class PubActionsPanel extends EditorNotificationPanel {
    /** The analytics place of clicks on this banner's links. */
    static final String PLACE = "DartPubspecNotification";

    PubActionsPanel(@NotNull FileEditor fileEditor) {
      super(fileEditor, null, EditorColors.GUTTER_BACKGROUND, Status.Info);
      createActionLabel(DartBundle.message("pub.get"), "Dart.pub.get");
      createActionLabel(DartBundle.message("pub.upgrade"), "Dart.pub.upgrade");
      createActionLabel(DartBundle.message("pub.outdated"), "Dart.pub.outdated");

      myLinksPanel.add(new JSeparator(SwingConstants.VERTICAL));
      createActionLabel(DartBundle.message("webdev.build"), "Dart.build");
    }

    /**
     * The place passed to the registered actions the links run. They report their own analytics events, so this is what
     * attributes those events to the banner (the default is "unknown").
     */
    @Override
    protected @NotNull String getActionPlace() {
      return PLACE;
    }
  }

  private static class EnableDartSupportForModule implements Runnable {
    private final Module myModule;

    EnableDartSupportForModule(@NotNull Module module) {
      this.myModule = module;
    }

    @Override
    public void run() {
      final Project project = myModule.getProject();

      ApplicationManager.getApplication().runWriteAction(() -> {
        if (DartSdk.getDartSdk(project) == null) {
          final String sdkPath = DartSdkUtil.getFirstKnownDartSdkPath();
          if (DartSdkUtil.isDartSdkHome(sdkPath)) {
            DartSdkLibUtil.ensureDartSdkConfigured(project, sdkPath);
          }
          else {
            return; // shouldn't happen, sdk path is already checked
          }
        }

        DartSdkLibUtil.enableDartSdk(myModule);
      });

      if (DartFullLspMode.isEnabled()) {
        DartLspService.ensureServerStarted(project);
      }
      else {
        DartAnalysisServerService.getInstance(project).serverReadyForRequest();
      }

      final DartSdk sdk = DartSdk.getDartSdk(project);
      if (sdk != null && DartSdkLibUtil.isDartSdkEnabled(myModule)) {
        final String title = DartSdkLibUtil.isIdeWithMultipleModuleSupport()
                             ? DartBundle.message("dart.support.enabled.for.module.0", myModule.getName())
                             : DartBundle.message("dart.support.enabled");
        final String message = DartBundle.message("dart.sdk.0.open.dart.settings", sdk.getVersion());

        createSupportEnabledNotification(project, title, message, new OpenDartSettingsRunnable(project)).notify(project);
      }
    }
  }

  private static final class OpenWebPageRunnable implements Runnable {
    private final @NotNull String myUrl;

    private OpenWebPageRunnable(@NotNull String url) {
      myUrl = url;
    }

    @Override
    public void run() {
      BrowserUtil.browse(myUrl);
    }
  }

  private static final class OpenDartSettingsRunnable implements Runnable {
    private final @NotNull Project myProject;

    private OpenDartSettingsRunnable(@NotNull Project project) {
      myProject = project;
    }

    @Override
    public void run() {
      DartConfigurable.openDartSettings(myProject);
    }
  }
}
