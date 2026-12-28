// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.template;

import com.intellij.codeInsight.template.TemplateManagerListener;
import com.intellij.codeInsight.template.impl.TemplateImpl;
import com.intellij.codeInsight.template.impl.TemplateState;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;

/**
 * Reports each use of one of the plugin's live templates as an action event: the id says which template, and the place is
 * {@link #PLACE}. Never the template's text, or what was typed into it.
 * <p>
 * Registered as a project listener in {@code plugin.xml}; the platform calls it for every live template it starts, in any language.
 */
public final class DartLiveTemplateListener implements TemplateManagerListener {
  /** The analytics place of the events. */
  @VisibleForTesting
  static final String PLACE = "DartLiveTemplate";

  /** What a template's abbreviation is appended to for the event's id. */
  private static final String ID_PREFIX = "Dart.liveTemplate.";

  /** The group and abbreviations of the plugin's templates, as in {@code resources/liveTemplates/dart_miscellaneous.xml}. */
  @VisibleForTesting
  static final String GROUP = "Dart";
  @VisibleForTesting
  static final Set<String> KEYS = Set.of("iter", "itar", "sout", "soutm");

  @Override
  public void templateStarted(@NotNull TemplateState state) {
    // Never fails the template: a failure to report is swallowed (a cancellation is passed on).
    try {
      analyticsIdFor(state.getTemplate()).ifPresent(id -> Analytics.report(AnalyticsData.forAction(id, PLACE, state.getProject())));
    }
    catch (CancellationException e) {
      // (A ProcessCanceledException is one too.)
      throw e;
    }
    catch (Exception ignored) {
    }
  }

  /**
   * The id of the event for a use of {@code template}, if it counts as one of the plugin's templates: its group is the plugin's and
   * its abbreviation is one of the plugin's four, whatever its text.
   * <p>
   * So only one of four fixed ids can be reported. A template a user adds to the group isn't reported, unless it takes one of the
   * four abbreviations; a shipped template whose abbreviation or group a user changed isn't either.
   */
  @VisibleForTesting
  static @NotNull Optional<String> analyticsIdFor(@Nullable TemplateImpl template) {
    if (template == null || !GROUP.equals(template.getGroupName())) return Optional.empty();
    final String key = template.getKey();
    // (Set.of rejects a null lookup.)
    return key != null && KEYS.contains(key) ? Optional.of(ID_PREFIX + key) : Optional.empty();
  }
}
