// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.pubServer;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.process.OSProcessHandler;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Checks the session event of the webdev server that serves a Dart web app through the IDE's built-in web server: one each
 * time its process is about to be started.
 * <p>
 * It calls {@link PubServerService#startProcess}, where the process is started. The service itself can't be constructed
 * here: it needs the built-in web server, which doesn't run in unit tests.
 */
public class PubServerSessionAnalyticsTest extends BasePlatformTestCase {

  public void testAProcessStartReportsARunSession() {
    final AnalyticsData event = assertOneElement(startProcess());

    // Exactly these: nothing of the command, such as the served directory, a path or the port.
    assertEquals(Map.of("id", "web_serve", "type", "run_session"), event.getData());
    assertSame(getProject(), event.getProject());
  }

  public void testEachStartIsReported() {
    assertSize(1, startProcess());
    assertSize(1, startProcess());
  }

  /**
   * Starts a server process as the service does, and returns what that reports. The command can't be run, so no server is
   * started: the event is reported before the start, whether or not it succeeds.
   */
  private @NotNull List<AnalyticsData> startProcess() {
    final File noSuchDart = new File(FileUtil.getTempDirectory(), "no-such-dart-sdk/bin/dart");
    assertFalse(noSuchDart.exists());
    final GeneralCommandLine commandLine =
      new GeneralCommandLine(noSuchDart.getPath(), "pub", "global", "run", "webdev", "serve", "web:53322")
        .withWorkDirectory(FileUtil.getTempDirectory());

    final List<AnalyticsData> events = new ArrayList<>();
    final List<ExecutionException> failures = new ArrayList<>();
    Analytics.withReportObserver(events::add, () -> {
      try {
        final OSProcessHandler process = PubServerService.startProcess(getProject(), commandLine);
        process.destroyProcess();
      }
      catch (ExecutionException e) {
        failures.add(e);
      }
    });
    assertSize(1, failures);
    return events;
  }
}
