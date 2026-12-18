// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.surroundWith;

import com.intellij.codeInsight.generation.surroundWith.SurroundWithHandler;
import com.intellij.lang.surroundWith.Surrounder;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import com.jetbrains.lang.dart.ide.surroundWith.expression.DartWithParenthesisExpressionSurrounder;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Checks the analytics events sent when code is surrounded with one of the plugin's Surround With surrounders.
 */
public class DartSurroundWithAnalyticsTest extends BasePlatformTestCase {
  // A named argument, which is where the popup offers every expression surrounder: it only offers the brackets one there. (The
  // handler that these tests use doesn't ask a surrounder whether it applies.)
  private static final String EXPRESSION = "main() {\n  foo(child: <selection>bar</selection>);\n}\n";
  private static final String STATEMENT = "main() {\n  <selection>print(1);</selection>\n}\n";

  /** The ids as they are sent, by the surrounder's class name. */
  private static final Map<String, String> EXPECTED_IDS = Map.ofEntries(
    Map.entry("DartWithParenthesisExpressionSurrounder", "Dart.surroundWith.parentheses"),
    Map.entry("DartWithNotParenthesisExpressionSurrounder", "Dart.surroundWith.notParentheses"),
    Map.entry("DartWithBracketsExpressionSurrounder", "Dart.surroundWith.brackets"),
    Map.entry("DartWithIfSurrounder", "Dart.surroundWith.if"),
    Map.entry("DartWithIfElseSurrounder", "Dart.surroundWith.ifElse"),
    Map.entry("DartWithWhileSurrounder", "Dart.surroundWith.while"),
    Map.entry("DartWithDoWhileSurrounder", "Dart.surroundWith.doWhile"),
    Map.entry("DartWithForSurrounder", "Dart.surroundWith.for"),
    Map.entry("DartWithTryCatchSurrounder", "Dart.surroundWith.tryCatch"),
    Map.entry("DartWithTryCatchFinallySurrounder", "Dart.surroundWith.tryCatchFinally"));

  public void testEachSurrounderReportsItsOwnId() {
    final Map<Surrounder, String> surrounders = surroundersAndWhatTheySurround();
    // Every surrounder that the plugin offers: one that is added without a name here fails this test.
    assertEquals(EXPECTED_IDS.keySet(), namesOf(surrounders.keySet()));

    surrounders.forEach((surrounder, code) -> {
      final String name = surrounder.getClass().getSimpleName();
      myFixture.configureByText("surround.dart", code);
      final String before = myFixture.getEditor().getDocument().getText();

      final List<AnalyticsData> events = surround(surrounder);

      final AnalyticsData event = assertOneElement(events);
      assertEquals(name, EXPECTED_IDS.get(name), event.getId());
      assertEquals("action", event.getData().get("type"));
      assertEquals(DartSurroundWithAnalytics.PLACE, event.getData().get("place"));
      // Nothing else: not the code.
      assertEquals(Set.of("id", "type", "place"), event.getData().keySet());
      assertSame(getProject(), event.getProject());
      // The surrounder still does its job.
      assertFalse(name, before.equals(myFixture.getEditor().getDocument().getText()));
    });
  }

  public void testASurrounderThatIsNotListedReportsNothing() {
    // A subclass could surround with anything: it isn't reported under its parent's name.
    final Surrounder unlisted = new DartWithParenthesisExpressionSurrounder() {
    };

    assertEquals(Optional.empty(), DartSurroundWithAnalytics.analyticsIdFor(unlisted));
    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(events::add, () -> DartSurroundWithAnalytics.reportSurrounded(unlisted, getProject()));
    assertEmpty(events);

    assertEquals(Optional.of("Dart.surroundWith.parentheses"),
                 DartSurroundWithAnalytics.analyticsIdFor(new DartWithParenthesisExpressionSurrounder()));
  }

  /** The surrounders that the plugin's two descriptors offer, each with code that has a selection it can surround. */
  private static @NotNull Map<Surrounder, String> surroundersAndWhatTheySurround() {
    final Map<Surrounder, String> result = new LinkedHashMap<>();
    for (Surrounder surrounder : new DartExpressionSurroundDescriptor().getSurrounders()) {
      result.put(surrounder, EXPRESSION);
    }
    for (Surrounder surrounder : new DartStatementsSurroundDescriptor().getSurrounders()) {
      result.put(surrounder, STATEMENT);
    }
    return result;
  }

  private static @NotNull Set<String> namesOf(@NotNull Set<Surrounder> surrounders) {
    final Set<String> names = new HashSet<>();
    for (Surrounder surrounder : surrounders) {
      names.add(surrounder.getClass().getSimpleName());
    }
    return names;
  }

  /** Surrounds the selection with {@code surrounder} through the platform, and returns the analytics events reported meanwhile. */
  private @NotNull List<AnalyticsData> surround(@NotNull Surrounder surrounder) {
    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(
      events::add, () -> SurroundWithHandler.invoke(getProject(), myFixture.getEditor(), myFixture.getFile(), surrounder));
    return events;
  }
}
