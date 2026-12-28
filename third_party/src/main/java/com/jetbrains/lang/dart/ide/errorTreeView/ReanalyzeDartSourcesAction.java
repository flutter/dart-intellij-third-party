// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.lang.dart.ide.errorTreeView;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.platform.dartlsp.api.LspServerManager;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService;
import com.jetbrains.lang.dart.lsp.DartFullLspMode;
import com.jetbrains.lang.dart.lsp.DartLspServerSupportProvider;
import com.jetbrains.lang.dart.lsp.DartLspService;
import com.jetbrains.lang.dart.sdk.DartSdk;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class ReanalyzeDartSourcesAction extends AnAction implements DumbAware {

  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.BGT;
  }

  @Override
  public void actionPerformed(final @NotNull AnActionEvent e) {
    final Project project = e.getProject();
    if (isApplicable(project)) {
      if (DartFullLspMode.isEnabled()) {
        if (DartLspService.isServerRunning(project)) {
          DartProblemsView.getInstance(project).clearAll();
          DartLspService.reanalyze(project);
        }
        else {
          DartLspService.restartServer(project);
        }
      }
      else {
        reanalyzeLegacyOrBridge(project);
      }
    }

    Analytics.report(AnalyticsData.forAction(this, e));
  }

  private static void reanalyzeLegacyOrBridge(final @NotNull Project project) {
    final DartAnalysisServerService das = project.getServiceIfCreated(DartAnalysisServerService.class);
    final boolean isLegacyActive = das != null && das.isServerProcessActive();
    final boolean isLspRunning = DartLspService.isServerRunning(project);
    if (isLspRunning || isLegacyActive) {
      String sdkVersion = isLegacyActive ? das.getSdkVersion() : "";
      if (sdkVersion.isEmpty()) {
        final DartSdk sdk = DartSdk.getDartSdk(project);
        sdkVersion = sdk != null ? sdk.getVersion() : "";
      }
      if ((!sdkVersion.isEmpty() && DartAnalysisServerService.isDartSdkVersionSufficientForLspReanalyze(sdkVersion)) ||
          !isLegacyActive) {
        if (isLegacyActive) {
          das.clearCachedErrorHashes();
        }
        DartProblemsView.getInstance(project).clearAll();
        DartLspService.reanalyze(project)
          .whenComplete((succeeded, ex) -> {
            if (!project.isDisposed() && isLegacyActive && (ex != null || !Boolean.TRUE.equals(succeeded))) {
              das.analysis_reanalyze();
            }
          });
      }
      else {
        das.analysis_reanalyze();
      }
    }
    else {
      // Ensure the server is properly stopped.
      LspServerManager.getInstance(project).stopAndRestartIfNeeded(DartLspServerSupportProvider.class);
      DartAnalysisServerService.getInstance(project).restartServer();
    }
  }

  @Override
  public void update(final @NotNull AnActionEvent e) {
    e.getPresentation().setEnabledAndVisible(isApplicable(e.getProject()));
  }

  private static boolean isApplicable(final @Nullable Project project) {
    return project != null && ToolWindowManager.getInstance(project).getToolWindow(DartProblemsView.TOOLWINDOW_ID) != null;
  }
}
