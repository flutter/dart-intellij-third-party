// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.lang.dart.ide.errorTreeView;

import com.google.common.annotations.VisibleForTesting;
import com.intellij.execution.runners.ExecutionUtil;
import com.intellij.ide.projectView.ProjectView;
import com.intellij.ide.projectView.impl.ProjectViewPane;
import com.intellij.notification.*;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.components.*;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.NlsContexts.TabTitle;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.psi.search.SearchScope;
import com.intellij.ui.content.Content;
import com.intellij.util.Alarm;
import com.intellij.util.ModalityUiUtil;
import com.intellij.util.PathUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.lang.dart.DartBundle;
import com.jetbrains.lang.dart.DartSettingsAnalyticsService;
import com.jetbrains.lang.dart.analytics.AnalyticsConstants;
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerMessages;
import icons.DartIcons;
import org.dartlang.analysis.server.protocol.AnalysisError;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import javax.swing.*;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service(Service.Level.PROJECT)
@State(
  name = "DartProblemsView",
  storages = @Storage(StoragePathMacros.WORKSPACE_FILE)
)
public final class DartProblemsView implements PersistentStateComponent<DartProblemsViewSettings>, Disposable {
  public static final @NonNls String TOOLWINDOW_ID = "Dart Analysis"; // the same as in plugin.xml, this is not a user-visible string

  /**
   * The analytics place of clicks on the actions of the notification about analysis errors, shown when a launch finds some, and the id
   * of its "Open Dart Analysis" action.
   */
  @VisibleForTesting
  static final String NOTIFICATION_PLACE = "DartAnalysisNotification";
  @VisibleForTesting
  static final String OPEN_ANALYSIS_ID = "Dart.analysis.open";

  private static final int TABLE_REFRESH_PERIOD = 300;

  private final Project myProject;
  private final DartProblemsPresentationHelper myPresentationHelper;

  private final Object myLock = new Object(); // use this lock to access myScheduledFilePathToErrors, myCurrentFilePathToErrors, and myAlarm
  private final Map<String, List<? extends AnalysisError>> myScheduledFilePathToErrors = new HashMap<>();
  private final Map<String, List<? extends AnalysisError>> myCurrentFilePathToErrors = new HashMap<>();
  private final Set<String> myFilePathsWithErrors = new HashSet<>();
  private final Map<String, Integer> myFolderPathsWithErrors = new HashMap<>();
  private final Alarm myAlarm;

  private @NotNull Icon myCurrentIcon = DartIcons.Dart_13;
  private boolean myAnalysisIsBusy;

  private int myFilesWithErrorsHash;
  private Notification myNotification;
  private boolean myDisabledForSession;

  private final Runnable myUpdateRunnable = new Runnable() {
    @Override
    public void run() {
      if (ProjectViewPane.ID.equals(ProjectView.getInstance(myProject).getCurrentViewId())) {
        final int hash = getFilePathsWithErrorsHash();
        if (myFilesWithErrorsHash != hash) {
          // refresh red squiggles managed by com.jetbrains.lang.dart.projectView.DartNodeDecorator
          myFilesWithErrorsHash = hash;
          ProjectView.getInstance(myProject).refresh();
        }
      }

      DartProblemsViewPanel panel = getProblemsViewPanel();
      if (panel == null) {
        // Panel not yet created (tool window not opened yet).
        // Errors are preserved in myCurrentFilePathToErrors and will be populated
        // via panelCreated() when the tool window content is created.
        synchronized (myLock) {
          myScheduledFilePathToErrors.clear();
        }
        return;
      }

      final Map<String, List<? extends AnalysisError>> filePathToErrors;
      synchronized (myLock) {
        filePathToErrors = new HashMap<>(myScheduledFilePathToErrors);
        myScheduledFilePathToErrors.clear();
      }

      populatePanel(panel, filePathToErrors);
    }
  };

  private void populatePanel(final @NotNull DartProblemsViewPanel panel,
                             final @NotNull Map<String, List<? extends AnalysisError>> filePathToErrors) {
    ReadAction.nonBlocking(() -> {
        Map<String, List<DartProblem>> filePathToDartProblems = new HashMap<>();

        for (Map.Entry<String, List<? extends AnalysisError>> entry : filePathToErrors.entrySet()) {
          String filePath = entry.getKey();
          List<? extends AnalysisError> analysisErrors = entry.getValue();

          VirtualFile vFile = findVirtualFile(filePath);
          boolean fileOk = vFile != null && ProjectFileIndex.getInstance(myProject).isInContent(vFile);
          List<DartProblem> dartProblems = fileOk
                                           ? ContainerUtil.map(analysisErrors, analysisError -> new DartProblem(myProject, analysisError))
                                           : Collections.emptyList();
          filePathToDartProblems.put(filePath, dartProblems);
        }

        return filePathToDartProblems;
      })
      .expireWith(getInstance(myProject))
      .finishOnUiThread(ModalityState.nonModal(), panel::setErrors)
      .submit(AppExecutorUtil.getAppExecutorService());
  }

  private static @Nullable VirtualFile findVirtualFile(final @NotNull String filePath) {
    VirtualFile vFile = LocalFileSystem.getInstance().findFileByPath(filePath);
    if (vFile == null && ApplicationManager.getApplication().isUnitTestMode()) {
      vFile = VirtualFileManager.getInstance().findFileByUrl("temp://" + filePath);
    }
    return vFile;
  }

  public DartProblemsView(@NotNull Project project) {
    myProject = project;
    myPresentationHelper = new DartProblemsPresentationHelper(project);
    myAlarm = new Alarm(Alarm.ThreadToUse.SWING_THREAD, this);

    project.getMessageBus().connect().subscribe(
      DartAnalysisServerMessages.DART_ANALYSIS_TOPIC, new DartAnalysisServerMessages.DartAnalysisNotifier() {
        @Override
        public void analysisStarted() {
          myAnalysisIsBusy = true;
          ModalityUiUtil.invokeLaterIfNeeded(ModalityState.nonModal(), myProject.getDisposed(), () -> updateIcon());
        }

        @Override
        public void analysisFinished() {
          myAnalysisIsBusy = false;
          ModalityUiUtil.invokeLaterIfNeeded(ModalityState.nonModal(), myProject.getDisposed(), () -> updateIcon());
        }
      }
    );
  }

  @VisibleForTesting
  public @NotNull DartProblemsPresentationHelper getPresentationHelper() {
    return myPresentationHelper;
  }

  private @Nullable ToolWindow getDartAnalysisToolWindow() {
    ToolWindow toolWindow = ToolWindowManager.getInstance(myProject).getToolWindow(TOOLWINDOW_ID);
    if (toolWindow != null && !toolWindow.isAvailable()) {
      ModalityUiUtil.invokeLaterIfNeeded(ModalityState.nonModal(), myProject.getDisposed(), () -> {
        ToolWindow tw = ToolWindowManager.getInstance(myProject).getToolWindow(TOOLWINDOW_ID);
        if (tw != null && !tw.isAvailable()) {
          tw.setAvailable(true);
        }
      });
    }
    return toolWindow;
  }

  private @Nullable DartProblemsViewPanel getProblemsViewPanel() {
    ToolWindow toolWindow = getDartAnalysisToolWindow();
    if (toolWindow == null) return null;
    Content content = toolWindow.getContentManager().getContentCount() > 0
                      ? toolWindow.getContentManager().getContent(0)
                      : null;
    return content != null ? (DartProblemsViewPanel)content.getComponent() : null;
  }

  // Inlined from `ActionCenter` (where it was removed).
  // see: https://github.com/flutter/dart-intellij-third-party/issues/80
  private static @Nullable ToolWindow getToolWindow(@Nullable Project project) {
    return project == null ? null : ToolWindowManager.getInstance(project).getToolWindow("Notifications");
  }

  void setTabTitle(@TabTitle @NotNull String tabTitle) {
    ToolWindow toolWindow = getDartAnalysisToolWindow();
    if (toolWindow == null || toolWindow.getContentManager().getContentCount() == 0) return;
    Content content = toolWindow.getContentManager().getContent(0);
    if (content != null) {
      content.setDisplayName(tabTitle);
    }
  }

  void setToolWindowIcon(@NotNull Icon icon) {
    myCurrentIcon = icon;
    updateIcon();
  }

  private void updateIcon() {
    ToolWindow toolWindow = getDartAnalysisToolWindow();
    if (toolWindow == null) return;

    if (myAnalysisIsBusy) {
      toolWindow.setIcon(ExecutionUtil.getLiveIndicator(myCurrentIcon));
    }
    else {
      toolWindow.setIcon(myCurrentIcon);
    }
  }

  public static @NotNull DartProblemsView getInstance(final @NotNull Project project) {
    return project.getService(DartProblemsView.class);
  }

  public VirtualFile getCurrentFile() {
    return myPresentationHelper.getCurrentFile();
  }

  public void showErrorNotificationTerse(@NotNull @NlsContexts.NotificationTitle String title) {
    showNotification(NotificationType.ERROR, title, null, null, true, false);
  }

  public void showErrorNotification(@NotNull @NlsContexts.NotificationTitle String title,
                                    @Nullable @NlsContexts.NotificationContent String content,
                                    @Nullable Icon icon,
                                    boolean addOpenAnalysisAction) {
    showNotification(NotificationType.ERROR, title, content, icon, false, addOpenAnalysisAction);
  }

  public void clearNotifications() {
    if (myNotification != null) {
      myNotification.expire();
      myNotification = null;
    }
  }

  @VisibleForTesting
  public @Nullable Notification getNotification() {
    return myNotification;
  }

  /** Lets a test show the notification again: the light test project, and so this service, is shared between tests. */
  @TestOnly
  void resetNotificationsForTests() {
    clearNotifications();
    myDisabledForSession = false;
  }

  private void showNotification(@NotNull NotificationType notificationType,
                                @NotNull @NlsContexts.NotificationTitle String title,
                                @Nullable @NlsContexts.NotificationContent String content,
                                @Nullable Icon icon,
                                boolean terse,
                                boolean addOpenAnalysisAction) {
    clearNotifications();

    if (myDisabledForSession) return;

    // TODO(https://github.com/flutter/dart-intellij-third-party/issues/455): Remove this workaround once older
    // flutter-intellij releases that embed `<a href='open.dart.analysis'>...</a>` have aged out.
    // Legacy callers (such as flutter-intellij's LaunchState) may embed `<a href='open.dart.analysis'>...</a>`;
    // strip the inline anchor tag so we rely solely on the native NotificationAction button below and avoid
    // calling the deprecated Notification.setListener API (blocked by Plugin Verifier baselines).
    final String sanitizedContent = content == null
                                    ? ""
                                    : content.replaceAll("<a\\s+href=['\"]open\\.dart\\.analysis['\"]>(.*?)</a>", "$1");

    final Notification notification = NotificationGroupManager.getInstance().getNotificationGroup("Dart Analysis")
      .createNotification(title, sanitizedContent, notificationType);

    if (addOpenAnalysisAction) {
      notification.addAction(NotificationAction.createSimple(
        DartBundle.message("notification.open.dart.analysis.action.text"),
        () -> {
          DartSettingsAnalyticsService.reportClickWhenUsable(myProject, OPEN_ANALYSIS_ID, NOTIFICATION_PLACE);
          notification.expire();
          ToolWindow toolWindow = getDartAnalysisToolWindow();
          if (toolWindow != null) {
            toolWindow.activate(null);
          }
        }
      ));
    }

    if (!terse) {
      notification.addAction(NotificationAction.createSimple(
        DartBundle.message("notification.don.t.show.for.this.session.action.text"),
        () -> {
          DartSettingsAnalyticsService.reportClickWhenUsable(myProject, AnalyticsConstants.NOTIFICATION_DISMISS_ID, NOTIFICATION_PLACE);
          notification.expire();
          myDisabledForSession = true;
        }
      ));

      notification.addAction(NotificationAction.createSimple(
        DartBundle.message("notification.never.show.again.action.text"),
        () -> {
          DartSettingsAnalyticsService.reportClickWhenUsable(myProject, AnalyticsConstants.NOTIFICATION_DISABLE_ID, NOTIFICATION_PLACE);
          notification.expire();

          final Notification innerNotification = NotificationGroupManager.getInstance().getNotificationGroup("Dart Analysis")
            .createNotification(
              DartBundle.message("notification.title.warning.disabled"),
              DartBundle.message("notification.content.you.can.enable.it.back.in.the.settings", ActionCenter.getToolwindowName()),
              NotificationType.INFORMATION
            );

          innerNotification.addAction(NotificationAction.createSimple(
            DartBundle.message("notification.restore.settings.action.text", ActionCenter.getToolwindowName()),
            () -> {
              innerNotification.expire();
              final ToolWindow toolWindow = getToolWindow(myProject);
              if (toolWindow != null) toolWindow.activate(null);
            }
          ));

          innerNotification.notify(myProject);

          NotificationsConfiguration.getNotificationsConfiguration()
            .setDisplayType(notification.getGroupId(), NotificationDisplayType.NONE);
        }
      ));
    }

    if (icon != null) {
      notification.setIcon(icon);
    }

    myNotification = notification;
    notification.notify(myProject);
  }

  @Override
  public DartProblemsViewSettings getState() {
    return myPresentationHelper.getSettings();
  }

  @Override
  public void loadState(@NotNull DartProblemsViewSettings state) {
    myPresentationHelper.setSettings(state);
  }

  /**
   * Unlike {@link #setCurrentFile(VirtualFile)} this method may be called not from the EDT
   */
  public void setInitialCurrentFileBeforeServerStart(final @Nullable VirtualFile file) {
    myPresentationHelper.setCurrentFile(file);
  }

  public void setCurrentFile(final @Nullable VirtualFile file) {
    ThreadingAssertions.assertEventDispatchThread();

    // Calling getProblemsViewPanel() here also ensures that the tool window contents becomes visible when Analysis server starts
    DartProblemsViewPanel panel = getProblemsViewPanel();
    if (myPresentationHelper.setCurrentFile(file) &&
        panel != null &&
        myPresentationHelper.getFileFilterMode() != DartProblemsViewSettings.FileFilterMode.All) {
      panel.fireGroupingOrFilterChanged();
    }
  }

  public void updateErrorsForFile(final @NotNull String filePath, @NotNull List<? extends AnalysisError> errors) {
    synchronized (myLock) {
      if (errors.isEmpty()) {
        myCurrentFilePathToErrors.remove(filePath);
      }
      else {
        myCurrentFilePathToErrors.put(filePath, errors);
      }

      boolean hasSevereProblems = false;
      for (AnalysisError error : errors) {
        if ("ERROR".equals(error.getSeverity())) {
          hasSevereProblems = true;
          break;
        }
      }

      if (hasSevereProblems) {
        if (myFilePathsWithErrors.add(filePath)) {
          String parentPath = PathUtil.getParentPath(filePath);
          while (!parentPath.isEmpty()) {
            int count = myFolderPathsWithErrors.getOrDefault(parentPath, 0);
            myFolderPathsWithErrors.put(parentPath, count + 1);
            parentPath = PathUtil.getParentPath(parentPath);
          }
        }
      }
      else {
        if (myFilePathsWithErrors.remove(filePath)) {
          String parentPath = PathUtil.getParentPath(filePath);
          while (!parentPath.isEmpty()) {
            Integer count = myFolderPathsWithErrors.get(parentPath);
            if (count != null) {
              if (count > 1) {
                myFolderPathsWithErrors.put(parentPath, count - 1);
              }
              else {
                myFolderPathsWithErrors.remove(parentPath);
              }
            }
            parentPath = PathUtil.getParentPath(parentPath);
          }
        }
      }

      if (myScheduledFilePathToErrors.isEmpty()) {
        myAlarm.addRequest(myUpdateRunnable, TABLE_REFRESH_PERIOD, ModalityState.nonModal());
      }

      myScheduledFilePathToErrors.put(filePath, errors);
    }
  }

  public void panelCreated(final @NotNull DartProblemsViewPanel panel) {
    final Map<String, List<? extends AnalysisError>> snapshot;
    synchronized (myLock) {
      myAlarm.cancelAllRequests();
      myScheduledFilePathToErrors.clear();
      if (myCurrentFilePathToErrors.isEmpty()) {
        return;
      }
      snapshot = new HashMap<>(myCurrentFilePathToErrors);
    }
    populatePanel(panel, snapshot);
  }

  public @NotNull Map<String, List<? extends AnalysisError>> getCurrentFilePathToErrors() {
    synchronized (myLock) {
      return new HashMap<>(myCurrentFilePathToErrors);
    }
  }

  public boolean hasErrorsInScope(final @NotNull SearchScope scope) {
    final Set<String> filePaths;
    synchronized (myLock) {
      if (myFilePathsWithErrors.isEmpty()) {
        return false;
      }
      filePaths = new HashSet<>(myFilePathsWithErrors);
    }
    for (String filePath : filePaths) {
      VirtualFile vFile = findVirtualFile(filePath);
      if (vFile != null && scope.contains(vFile)) {
        return true;
      }
    }
    return false;
  }

  public boolean isFileWithErrors(final @NotNull VirtualFile file) {
    synchronized (myLock) {
      return file.isDirectory()
             ? myFolderPathsWithErrors.getOrDefault(file.getPath(), 0) > 0
             : myFilePathsWithErrors.contains(file.getPath());
    }
  }

  public int getFilePathsWithErrorsHash() {
    synchronized (myLock) {
      return myFilePathsWithErrors.hashCode();
    }
  }

  public void clearAll() {
    ThreadingAssertions.assertEventDispatchThread();

    ProjectView.getInstance(myProject).refresh(); // refresh red waves managed by com.jetbrains.lang.dart.projectView.DartNodeDecorator

    synchronized (myLock) {
      myAlarm.cancelAllRequests();
      myScheduledFilePathToErrors.clear();
      myCurrentFilePathToErrors.clear();
      myFilePathsWithErrors.clear();
      myFolderPathsWithErrors.clear();
    }

    DartProblemsViewPanel panel = getProblemsViewPanel();
    if (panel != null) {
      panel.clearAll();
    }
  }

  @Override
  public void dispose() {}
}
