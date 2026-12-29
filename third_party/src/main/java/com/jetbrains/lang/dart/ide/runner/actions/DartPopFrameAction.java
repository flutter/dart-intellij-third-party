
// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.lang.dart.ide.runner.actions;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.project.DumbAware;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.frame.XStackFrame;
import com.intellij.xdebugger.impl.ui.DebuggerUIUtil;
import com.jetbrains.lang.dart.DartBundle;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import com.jetbrains.lang.dart.ide.runner.server.vmService.frame.DartVmServiceStackFrame;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

public class DartPopFrameAction extends AnAction implements DumbAware {
  /** The analytics id. Debug sessions create their own instances, which aren't registered with the ActionManager. */
  public static final String ID = "Dart.debugger.dropFrame";

  public DartPopFrameAction() {
    Presentation presentation = getTemplatePresentation();
    presentation.setText(DartBundle.messagePointer("dart.pop.frame.action.text"));
    presentation.setDescription(DartBundle.messagePointer("dart.pop.frame.action.description"));
    presentation.setIcon(AllIcons.Actions.PopFrame);
  }

  @Override
  public void actionPerformed(@NotNull AnActionEvent e) {
    if (dropCurrentFrame(e)) {
      // The frame is never reported.
      Analytics.report(AnalyticsData.forAction(ID, e));
    }
  }

  /**
   * Asks the debugger to drop the current frame of the event's debug session, if that is a Dart frame. Overridden in tests, which
   * have no debug session.
   *
   * @return whether there was a Dart frame, and so a drop was requested
   */
  @VisibleForTesting
  boolean dropCurrentFrame(@NotNull AnActionEvent e) {
    DartVmServiceStackFrame frame = getStackFrame(e);
    if (frame == null) return false;
    frame.dropFrame();
    return true;
  }

  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.BGT;
  }

  @Override
  public void update(@NotNull AnActionEvent e) {
    String place = e.getPlace();
    DartVmServiceStackFrame frame = getStackFrame(e);
    boolean enabled = frame != null && frame.canDrop();
    boolean isMainMenuOrSearch = ActionPlaces.MAIN_MENU.equals(place) || ActionPlaces.ACTION_SEARCH.equals(place);

    if (isMainMenuOrSearch || ActionPlaces.DEBUGGER_TOOLBAR.equals(place)) {
      e.getPresentation().setEnabled(enabled);
    }
    else {
      e.getPresentation().setVisible(enabled);
    }
  }

  private static @Nullable DartVmServiceStackFrame getStackFrame(final @NotNull AnActionEvent e) {
    XDebugSession session = DebuggerUIUtil.getSession(e);
    if (session != null) {
      XStackFrame frame = session.getCurrentStackFrame();
      if (frame instanceof DartVmServiceStackFrame) {
        return ((DartVmServiceStackFrame)frame);
      }
    }

    return null;
  }
}
