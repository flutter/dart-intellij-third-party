// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.actions;

import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.UIUtil;
import com.jetbrains.lang.dart.DartBundle;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import com.jetbrains.lang.dart.ide.actions.DartEditorNotificationsProvider.PubActionsPanel;
import com.jetbrains.lang.dart.sdk.DartSdk;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * Checks that clicks on the pubspec.yaml banner's links are reported with the banner's place.
 */
public class DartPubspecBannerAnalyticsTest extends BasePlatformTestCase {

  public void testPubGetLinkReportsWithTheBannerPlace() {
    final PubActionsPanel panel = createBanner();
    // Without a Dart SDK the action only asks whether to set one up (answered "no" here) and runs nothing.
    assertNull(DartSdk.getDartSdk(getProject()));
    TestDialogManager.setTestDialog(TestDialog.NO, getTestRootDisposable());

    final AnalyticsData event = assertOneElement(click(panel, DartBundle.message("pub.get")));

    assertEquals("Dart.pub.get", event.getId());
    assertEquals("action", event.getData().get("type"));
    assertEquals(PubActionsPanel.PLACE, event.getData().get("place"));
  }

  private @NotNull PubActionsPanel createBanner() {
    myFixture.configureByText("pubspec.yaml", "name: demo\n");
    final FileEditor fileEditor = FileEditorManager.getInstance(getProject()).getSelectedEditor(myFixture.getFile().getVirtualFile());
    assertNotNull(fileEditor);
    return new PubActionsPanel(fileEditor);
  }

  private static @NotNull List<AnalyticsData> click(@NotNull PubActionsPanel panel, @NotNull String linkText) {
    final HyperlinkLabel link = assertOneElement(
      ContainerUtil.filter(UIUtil.findComponentsOfType(panel, HyperlinkLabel.class), label -> linkText.equals(label.getText())));
    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(events::add, link::doClick);
    return events;
  }
}
