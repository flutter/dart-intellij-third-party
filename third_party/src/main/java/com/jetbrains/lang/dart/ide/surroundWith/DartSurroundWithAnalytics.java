// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.surroundWith;

import com.intellij.lang.surroundWith.Surrounder;
import com.intellij.openapi.project.Project;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import com.jetbrains.lang.dart.ide.surroundWith.expression.DartWithBracketsExpressionSurrounder;
import com.jetbrains.lang.dart.ide.surroundWith.expression.DartWithNotParenthesisExpressionSurrounder;
import com.jetbrains.lang.dart.ide.surroundWith.expression.DartWithParenthesisExpressionSurrounder;
import com.jetbrains.lang.dart.ide.surroundWith.statement.DartWithDoWhileSurrounder;
import com.jetbrains.lang.dart.ide.surroundWith.statement.DartWithForSurrounder;
import com.jetbrains.lang.dart.ide.surroundWith.statement.DartWithIfElseSurrounder;
import com.jetbrains.lang.dart.ide.surroundWith.statement.DartWithIfSurrounder;
import com.jetbrains.lang.dart.ide.surroundWith.statement.DartWithTryCatchFinallySurrounder;
import com.jetbrains.lang.dart.ide.surroundWith.statement.DartWithTryCatchSurrounder;
import com.jetbrains.lang.dart.ide.surroundWith.statement.DartWithWhileSurrounder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.VisibleForTesting;

import java.util.Optional;
import java.util.concurrent.CancellationException;

/**
 * The plugin's Surround With surrounders, by the names their uses are reported by.
 * <p>
 * A use reports an action event with {@link #PLACE} as its place and an id for the surrounder (see {@link #analyticsIdFor}): never
 * the code. A surrounder that is added must be added here to be reported.
 */
public enum DartSurroundWithAnalytics {
  PARENTHESES("parentheses", DartWithParenthesisExpressionSurrounder.class),
  NOT_PARENTHESES("notParentheses", DartWithNotParenthesisExpressionSurrounder.class),
  BRACKETS("brackets", DartWithBracketsExpressionSurrounder.class),
  IF("if", DartWithIfSurrounder.class),
  IF_ELSE("ifElse", DartWithIfElseSurrounder.class),
  WHILE("while", DartWithWhileSurrounder.class),
  DO_WHILE("doWhile", DartWithDoWhileSurrounder.class),
  FOR("for", DartWithForSurrounder.class),
  TRY_CATCH("tryCatch", DartWithTryCatchSurrounder.class),
  TRY_CATCH_FINALLY("tryCatchFinally", DartWithTryCatchFinallySurrounder.class);

  /** The analytics place of a use of Surround With. */
  @VisibleForTesting
  static final String PLACE = "DartSurroundWith";

  /** What a surrounder's name is appended to for the event's id. */
  private static final String ID_PREFIX = "Dart.surroundWith.";

  private final @NotNull String myAnalyticsName;
  private final @NotNull Class<? extends Surrounder> mySurrounderClass;

  DartSurroundWithAnalytics(@NotNull String analyticsName, @NotNull Class<? extends Surrounder> surrounderClass) {
    myAnalyticsName = analyticsName;
    mySurrounderClass = surrounderClass;
  }

  /**
   * Reports that {@code surrounder} surrounded code in {@code project}. Never fails the surround: a failure to report is swallowed (a
   * cancellation is passed on).
   */
  public static void reportSurrounded(@NotNull Surrounder surrounder, @NotNull Project project) {
    try {
      analyticsIdFor(surrounder).ifPresent(id -> Analytics.report(AnalyticsData.forAction(id, PLACE, project)));
    }
    catch (CancellationException e) {
      // (A ProcessCanceledException is one too.)
      throw e;
    }
    catch (Exception ignored) {
    }
  }

  /** The id of the event for a use of {@code surrounder}, if it is one of the surrounders listed here (and not a subclass of one). */
  @VisibleForTesting
  static @NotNull Optional<String> analyticsIdFor(@NotNull Surrounder surrounder) {
    for (DartSurroundWithAnalytics value : values()) {
      if (value.mySurrounderClass == surrounder.getClass()) return Optional.of(ID_PREFIX + value.myAnalyticsName);
    }
    return Optional.empty();
  }
}
