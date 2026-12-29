// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.runner;

import com.intellij.execution.filters.HyperlinkInfo;
import com.intellij.execution.filters.OpenFileHyperlinkInfo;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.CancellationException;

/**
 * The file links that {@link DartConsoleFilter} and {@link DartRelativePathsConsoleFilter} add to a console. Following one reports an
 * action event with {@link #PLACE} as its place and {@link #OPEN_FILE_ID} as its id: never the path, or the line of output.
 */
final class DartConsoleLinks {
  /** The analytics place of the links that the Dart console filters add. */
  static final String PLACE = "DartConsole";

  /** The analytics id of a link to a file, which opens in the editor. */
  static final String OPEN_FILE_ID = "Dart.console.openFile";

  private DartConsoleLinks() {
  }

  /** A link that opens {@code file} in the editor, as the platform's link does, and reports that it was followed. */
  static @NotNull HyperlinkInfo openFile(@NotNull Project project, @NotNull VirtualFile file, int line, int column) {
    return new OpenFileLink(project, file, line, column);
  }

  // A subclass, not a wrapper: the link is still an OpenFileHyperlinkInfo (and a FileHyperlinkInfo) to the platform.
  private static final class OpenFileLink extends OpenFileHyperlinkInfo {
    OpenFileLink(@NotNull Project project, @NotNull VirtualFile file, int line, int column) {
      super(project, file, line, column);
    }

    @Override
    public void navigate(@NotNull Project project) {
      reportFollowed(project);
      super.navigate(project);
    }
  }

  /** Never fails the link: a failure to report is swallowed (a cancellation is passed on). */
  private static void reportFollowed(@NotNull Project project) {
    try {
      Analytics.report(AnalyticsData.forAction(OPEN_FILE_ID, PLACE, project));
    }
    catch (CancellationException e) {
      // (A ProcessCanceledException is one too.)
      throw e;
    }
    catch (Exception ignored) {
    }
  }
}
