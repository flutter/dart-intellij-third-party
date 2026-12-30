// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.errorTreeView;

import com.intellij.ide.util.PropertiesComponent;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.openapi.wm.ex.ToolWindowManagerListener;
import com.intellij.ui.content.Content;
import com.intellij.ui.content.ContentFactory;
import com.jetbrains.lang.dart.DartEditorListener;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.CancellationException;

final class DartAnalysisToolWindowFactory implements ToolWindowFactory, DumbAware {
  private static final String TOOL_WINDOW_VISIBLE_PROPERTY = "dart.analysis.tool.window.visible";

  /** The analytics id of the event reported each time the tool window goes from hidden to visible. */
  static final String SHOW_ID = "dart.problems.view.show";

  /** The analytics place of that event. */
  static final String PLACE = "DartAnalysisToolWindow";

  @Override
  public boolean shouldBeAvailable(@NotNull Project project) {
    return false; // Dart Analysis tool window shouldn't show up in non-Dart projects. Will be made available explicitly if needed.
  }

  @Override
  public void createToolWindowContent(@NotNull Project project, @NotNull ToolWindow toolWindow) {
    DartProblemsView problemsView = DartProblemsView.getInstance(project);
    if (problemsView.getCurrentFile() == null) {
      problemsView.setInitialCurrentFileBeforeServerStart(DartEditorListener.getCurrentOpenFile(project));
    }
    DartProblemsViewPanel panel = new DartProblemsViewPanel(project, problemsView.getPresentationHelper());
    Content content = ContentFactory.getInstance().createContent(panel, "", false);
    toolWindow.getContentManager().addContent(content);
    toolWindow.setAvailable(true);

    problemsView.panelCreated(panel);

    if (PropertiesComponent.getInstance(project).getBoolean(TOOL_WINDOW_VISIBLE_PROPERTY, true)) {
      toolWindow.activate(null, false);
    }
  }

  /**
   * Helps to initialize Dart Analysis tool window with the same visibility state as it was when the project was previously closed.
   * Standard tool window layout serialization in ToolWindowManager doesn't work because Dart Analysis tool window is not available by default.
   * <p>
   * It also reports an action event ({@link #SHOW_ID}, {@link #PLACE}) each time the tool window goes from hidden to visible. The
   * callback doesn't say why it was shown, so that includes the automatic shows (this class's own, and the platform's).
   */
  public static class DartToolWindowManagerListener implements ToolWindowManagerListener {
    private final @NotNull Project myProject;

    public DartToolWindowManagerListener(@NotNull Project project) {
      myProject = project;
    }

    @Override
    public void stateChanged(@NotNull ToolWindowManager toolWindowManager) {
      ToolWindow toolWindow = toolWindowManager.getToolWindow(DartProblemsView.TOOLWINDOW_ID);
      if (toolWindow != null) {
        PropertiesComponent.getInstance(myProject).setValue(TOOL_WINDOW_VISIBLE_PROPERTY, toolWindow.isVisible(), true);
      }
    }

    @Override
    public void toolWindowShown(@NotNull ToolWindow toolWindow) {
      if (!DartProblemsView.TOOLWINDOW_ID.equals(toolWindow.getId())) return;

      // Never fails the tool window: a failure to report is swallowed (a cancellation is passed on).
      try {
        Analytics.report(AnalyticsData.forAction(SHOW_ID, PLACE, myProject));
      }
      catch (CancellationException e) {
        // (A ProcessCanceledException is one too.)
        throw e;
      }
      catch (Exception ignored) {
      }
    }
  }
}
