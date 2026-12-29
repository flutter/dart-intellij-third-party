// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.runner.test;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.Executor;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import com.jetbrains.lang.dart.ide.runner.test.DartTestRunnerParameters.Scope;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Checks the session event of a test run: it says which tests the run covers, as a {@code testScope}.
 */
public class DartTestSessionAnalyticsTest extends BasePlatformTestCase {

  public void testAFolderRunReportsDirectory() {
    assertEquals(Map.of("id", "tests", "type", "run_session", "testScope", "directory"),
                 launch(Scope.FOLDER, DefaultRunExecutor.getRunExecutorInstance()));
  }

  public void testAFileRunReportsFile() {
    assertEquals(Map.of("id", "tests", "type", "run_session", "testScope", "file"),
                 launch(Scope.FILE, DefaultRunExecutor.getRunExecutorInstance()));
  }

  public void testARunByNameReportsName() {
    assertEquals(Map.of("id", "tests", "type", "run_session", "testScope", "name"),
                 launch(Scope.GROUP_OR_TEST_BY_NAME, DefaultRunExecutor.getRunExecutorInstance()));
  }

  public void testADebugSessionCarriesTheScopeToo() {
    assertEquals(Map.of("id", "tests", "type", "debug_session", "testScope", "name"),
                 launch(Scope.GROUP_OR_TEST_BY_NAME, DefaultDebugExecutor.getDebugExecutorInstance()));
  }

  public void testEveryScopeHasOneOfTheThreeValues() {
    for (final Scope scope : Scope.values()) {
      final String value = DartTestRunConfiguration.analyticsScopeFor(scope);
      assertTrue(scope + ": " + value, Set.of("name", "file", "directory").contains(value));
    }
    // Every scope but the folder and the file filters by name.
    for (final Scope scope : Scope.values()) {
      if (scope != Scope.FOLDER && scope != Scope.FILE) {
        assertEquals(scope.name(), "name", DartTestRunConfiguration.analyticsScopeFor(scope));
      }
    }
  }

  /**
   * Asks a test configuration with {@code scope} for its state, as a launch does, and returns the data of the one event
   * that reports. The exact map is compared: the configuration's file and test name must not be in it.
   */
  private @NotNull Map<String, Object> launch(@NotNull Scope scope, @NotNull Executor executor) {
    final DartTestRunConfiguration configuration = (DartTestRunConfiguration)DartTestRunConfigurationType.getInstance()
      .getConfigurationFactories()[0].createTemplateConfiguration(getProject());
    configuration.getRunnerParameters().setScope(scope);
    configuration.getRunnerParameters().setFilePath("/no/such/package/test/secret_test.dart");
    configuration.getRunnerParameters().setTestName("a secret test name");
    final ExecutionEnvironment environment = ExecutionEnvironmentBuilder.create(executor, configuration).build();

    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(events::add, () -> {
      try {
        configuration.getState(executor, environment);
      }
      catch (ExecutionException expected) {
        // The state can't be created here (no Dart SDK, and no such file). The session is reported before that.
      }
    });

    final AnalyticsData event = assertOneElement(events);
    assertSame(getProject(), event.getProject());
    return event.getData();
  }
}
