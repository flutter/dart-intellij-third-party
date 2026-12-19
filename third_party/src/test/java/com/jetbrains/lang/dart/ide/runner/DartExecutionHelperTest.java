/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.ide.runner;

import com.intellij.ide.util.PropertiesComponent;
import com.intellij.notification.Notification;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.fixtures.CodeInsightFixtureTestCase;
import com.jetbrains.lang.dart.DartBundle;
import com.jetbrains.lang.dart.ide.errorTreeView.DartProblemsView;
import com.jetbrains.lang.dart.sdk.DartConfigurable;
import com.jetbrains.lang.dart.util.DartTestUtils;
import org.dartlang.analysis.server.protocol.AnalysisError;
import org.dartlang.analysis.server.protocol.AnalysisErrorSeverity;
import org.dartlang.analysis.server.protocol.AnalysisErrorType;
import org.dartlang.analysis.server.protocol.Location;
import org.jetbrains.annotations.NotNull;

import java.util.Collections;
import java.util.List;

/**
 * Uses {@link CodeInsightFixtureTestCase} (real local file system) because {@code DartLocalFileInfo} entries are resolved
 * through {@code LocalFileSystem}.
 */
public class DartExecutionHelperTest extends CodeInsightFixtureTestCase {

  private static final String LSP_EXPERIMENTAL_KEY = "dart.lsp.experimental.enabled";

  @Override
  protected void setUp() throws Exception {
    super.setUp();
    DartTestUtils.configureDartSdk(myModule, myFixture.getTestRootDisposable(), false);
  }

  @Override
  public void tearDown() throws Exception {
    try {
      PropertiesComponent.getInstance(getProject()).unsetValue(LSP_EXPERIMENTAL_KEY);
      DartProblemsView problemsView = DartProblemsView.getInstance(getProject());
      problemsView.clearAll();
      problemsView.clearNotifications();
      DartTestUtils.resetModuleRoots(myModule);
    }
    catch (Throwable e) {
      addSuppressedException(e);
    }
    finally {
      super.tearDown();
    }
  }

  private void setLspEnabled(boolean enabled) {
    PropertiesComponent.getInstance(getProject()).setValue(LSP_EXPERIMENTAL_KEY, enabled, true);
    assertEquals(enabled, DartConfigurable.isExperimentalLspFeaturesEnabled(getProject()));
  }

  private @NotNull VirtualFile addMainFile() {
    return myFixture.addFileToProject("lib/main.dart", "void main() { brokenSyntax }\n").getVirtualFile();
  }

  private static @NotNull AnalysisError createSyntaxError(@NotNull VirtualFile file) {
    Location location = new Location(file.getPath(), 14, 12, 1, 15, 1, 27);
    return new AnalysisError(AnalysisErrorSeverity.ERROR, AnalysisErrorType.SYNTACTIC_ERROR, location,
                             "Expected ';'", null, "expected_token", null, null, false);
  }

  /**
   * Simulates an analysis error being reported to {@link DartProblemsView}, which receives diagnostics from both
   * {@code DartLsp4jClient.publishDiagnostics()} in LSP mode and {@code DartAnalysisServerService} in legacy DAS mode.
   */
  private void reportError(@NotNull VirtualFile file) {
    DartProblemsView.getInstance(getProject()).updateErrorsForFile(file.getPath(), List.of(createSyntaxError(file)));
  }

  private void clearErrors(@NotNull VirtualFile file) {
    DartProblemsView.getInstance(getProject()).updateErrorsForFile(file.getPath(), Collections.emptyList());
  }

  private void assertOpenDartAnalysisNotification() {
    Notification notification = DartProblemsView.getInstance(getProject()).getNotification();
    assertNotNull("Pre-run error notification should be shown", notification);

    String expectedActionText = DartBundle.message("notification.open.dart.analysis.action.text");
    boolean hasExpected = false;
    for (AnAction action : notification.getActions()) {
      if (expectedActionText.equals(action.getTemplateText())) {
        hasExpected = true;
        break;
      }
    }
    assertTrue("Notification should contain '" + expectedActionText + "' action", hasExpected);
  }

  public void testDisplayIssuesNoErrorsDoesNotNotify() {
    VirtualFile file = addMainFile();

    setLspEnabled(true);
    DartExecutionHelper.displayIssues(getProject(), file, "Execution Message", null);
    assertNull(DartProblemsView.getInstance(getProject()).getNotification());

    setLspEnabled(false);
    DartExecutionHelper.displayIssues(getProject(), file, "Execution Message", null);
    assertNull(DartProblemsView.getInstance(getProject()).getNotification());
  }

  public void testDisplayIssuesShowsOpenDartAnalysisNotificationInBothModes() {
    VirtualFile file = addMainFile();
    reportError(file);

    setLspEnabled(true);
    DartExecutionHelper.displayIssues(getProject(), file, "Execution Message", null);
    assertOpenDartAnalysisNotification();

    DartExecutionHelper.clearIssueNotifications(getProject());
    setLspEnabled(false);
    DartExecutionHelper.displayIssues(getProject(), file, "Execution Message", null);
    assertOpenDartAnalysisNotification();

    DartExecutionHelper.clearIssueNotifications(getProject());
    clearErrors(file);
    DartExecutionHelper.displayIssues(getProject(), file, "Execution Message", null);
    assertNull(DartProblemsView.getInstance(getProject()).getNotification());
  }

  public void testClearIssueNotifications() {
    DartProblemsView.getInstance(getProject()).showErrorNotification("Error Title", "Error Content", null, true);
    assertNotNull(DartProblemsView.getInstance(getProject()).getNotification());

    DartExecutionHelper.clearIssueNotifications(getProject());
    assertNull(DartProblemsView.getInstance(getProject()).getNotification());
  }

  public void testDisplayIssuesStripsLegacyOpenDartAnalysisHtmlLink() {
    VirtualFile file = addMainFile();
    reportError(file);
    String htmlContent = "<a href='open.dart.analysis'>Analysis issues</a> may affect the execution of 'main.dart'.";
    DartExecutionHelper.displayIssues(getProject(), file, htmlContent, null);

    Notification notification = DartProblemsView.getInstance(getProject()).getNotification();
    assertNotNull(notification);
    assertEquals("Analysis issues may affect the execution of 'main.dart'.", notification.getContent());
    assertNull("Deprecated Notification.setListener must not be used", notification.getListener());
    assertOpenDartAnalysisNotification();
  }
}
