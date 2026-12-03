// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.generate;

import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import com.jetbrains.lang.dart.ide.generation.BaseDartGenerateHandler;
import com.jetbrains.lang.dart.ide.generation.DartGenerateToStringHandler;
import com.jetbrains.lang.dart.ide.generation.DartImplementMethodHandler;
import com.jetbrains.lang.dart.ide.generation.DartOverrideMethodHandler;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * Checks the analytics events sent when Override Methods and Implement Methods are used in a Dart class.
 */
public class DartOverrideImplementAnalyticsTest extends BasePlatformTestCase {

  public void testOverrideMethodsReports() {
    myFixture.configureByText("a.dart", "class A {\n  void foo() {}\n}\n\nclass B extends A {\n<caret>\n}\n");

    final AnalyticsData event = assertOneElement(invoke(new DartOverrideMethodHandler()));

    assertEquals(DartOverrideMethodHandler.ID, event.getId());
    assertEquals("action", event.getData().get("type"));
    // The platform's Override Methods action runs the handler, so the place isn't known.
    assertEquals(ActionPlaces.UNKNOWN, event.getData().get("place"));
    // The handler still did its work.
    assertTrue(myFixture.getEditor().getDocument().getText().contains("@override"));
  }

  public void testImplementMethodsReports() {
    myFixture.configureByText("a.dart", "abstract class A {\n  void foo();\n}\n\nclass B implements A {\n<caret>\n}\n");

    final AnalyticsData event = assertOneElement(invoke(new DartImplementMethodHandler()));

    assertEquals(DartImplementMethodHandler.ID, event.getId());
    assertEquals(ActionPlaces.UNKNOWN, event.getData().get("place"));
    assertTrue(myFixture.getEditor().getDocument().getText().contains("@override"));
  }

  public void testPlatformOverrideMethodsActionReportsOnce() {
    // The real path: the platform's Override Methods action runs the Dart handler.
    myFixture.configureByText("a.dart", "class A {\n  void foo() {}\n}\n\nclass B extends A {\n<caret>\n}\n");
    final List<AnalyticsData> events = new ArrayList<>();

    Analytics.withReportObserver(events::add, () -> myFixture.performEditorAction("OverrideMethods"));

    assertEquals(DartOverrideMethodHandler.ID, assertOneElement(events).getId());
    assertTrue(myFixture.getEditor().getDocument().getText().contains("@override"));
  }

  public void testInvokingAtAnOffsetReportsToo() {
    // The base class's other public entry point.
    myFixture.configureByText("a.dart", "class A {\n  void foo() {}\n}\n\nclass B extends A {\n<caret>\n}\n");
    final int offset = myFixture.getEditor().getCaretModel().getOffset();
    final List<AnalyticsData> events = new ArrayList<>();

    Analytics.withReportObserver(
      events::add, () -> new DartOverrideMethodHandler().invoke(getProject(), myFixture.getEditor(), myFixture.getFile(), offset));

    assertEquals(DartOverrideMethodHandler.ID, assertOneElement(events).getId());
  }

  public void testGenerateHandlersReportNothingThemselves() {
    // Code > Generate actions report from BaseDartGenerateAction; a report here too would count them twice.
    myFixture.configureByText("a.dart", "class A {\n  int x = 0;\n<caret>\n}\n");

    assertEmpty(invoke(new DartGenerateToStringHandler()));

    assertTrue(myFixture.getEditor().getDocument().getText().contains("toString"));
  }

  private @NotNull List<AnalyticsData> invoke(@NotNull BaseDartGenerateHandler handler) {
    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(events::add, () -> handler.invoke(getProject(), myFixture.getEditor(), myFixture.getFile()));
    return events;
  }
}
