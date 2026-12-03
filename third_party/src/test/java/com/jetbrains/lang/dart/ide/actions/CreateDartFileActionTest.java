// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.actions;

import com.intellij.ide.actions.CreateFileFromTemplateDialog;
import com.intellij.ide.fileTemplates.FileTemplate;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.application.WriteAction;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/**
 * Checks when the New Dart File action reports its analytics event.
 */
public class CreateDartFileActionTest extends BasePlatformTestCase {

  public void testCreatingTheFileReports() throws IOException {
    final PsiDirectory dir = createDir();
    final List<AnalyticsData> events = new ArrayList<>();
    final PsiFile[] created = new PsiFile[1];

    // What the dialog does when it's confirmed.
    Analytics.withReportObserver(events::add, () -> created[0] = actionThatCreates(true).createFile("widget", "Dart File", dir));

    assertNotNull(created[0]);
    final AnalyticsData event = assertOneElement(events);
    assertEquals(CreateDartFileAction.ID, event.getId());
    assertEquals("action", event.getData().get("type"));
    assertEquals(ActionPlaces.UNKNOWN, event.getData().get("place"));
  }

  public void testFailedCreationReportsNothing() throws IOException {
    final PsiDirectory dir = createDir();
    final List<AnalyticsData> events = new ArrayList<>();

    Analytics.withReportObserver(events::add, () -> actionThatCreates(false).createFile("widget", "Dart File", dir));

    assertEmpty(events);
  }

  public void testOpeningTheDialogReportsNothing() throws IOException {
    final PsiDirectory dir = createDir();
    final List<AnalyticsData> events = new ArrayList<>();

    // What the action does before the dialog is shown; a cancelled dialog goes no further.
    Analytics.withReportObserver(events::add, () -> new CreateDartFileAction().buildDialog(getProject(), dir, dialogBuilder()));

    assertEmpty(events);
  }

  public void testIdIsTheRegisteredAction() {
    assertInstanceOf(ActionManager.getInstance().getAction(CreateDartFileAction.ID), CreateDartFileAction.class);
  }

  /**
   * The action, with the template step replaced: rendering a file template doesn't work in tests run with coverage
   * instrumentation.
   */
  private static @NotNull CreateDartFileAction actionThatCreates(boolean succeeds) {
    return new CreateDartFileAction() {
      @Override
      protected PsiFile createFileFromTemplate(String name, FileTemplate template, PsiDirectory dir) {
        return succeeds ? WriteAction.compute(() -> dir.createFile(name + ".dart")) : null;
      }
    };
  }

  private @NotNull PsiDirectory createDir() throws IOException {
    final PsiDirectory dir = PsiManager.getInstance(getProject()).findDirectory(myFixture.getTempDirFixture().findOrCreateDir("lib"));
    assertNotNull(dir);
    return dir;
  }

  /**
   * A dialog builder that accepts the action's configuration and shows nothing. It's a proxy so that the test doesn't
   * have to implement every method of the platform interface, which would tie it to one platform version.
   */
  private static @NotNull CreateFileFromTemplateDialog.Builder dialogBuilder() {
    return (CreateFileFromTemplateDialog.Builder)Proxy.newProxyInstance(
      CreateFileFromTemplateDialog.Builder.class.getClassLoader(),
      new Class<?>[]{CreateFileFromTemplateDialog.Builder.class},
      (proxy, method, args) -> method.getReturnType().isInstance(proxy) ? proxy : null);
  }
}
