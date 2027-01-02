// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.runner.test;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.Executor;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.configurations.RunProfileState;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.execution.testframework.sm.runner.SMTRunnerConsoleProperties;
import com.intellij.openapi.ui.ComponentContainer;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import com.jetbrains.lang.dart.ide.runner.DartRunner;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import javax.swing.JPanel;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Checks the session events of test runs: a rerun of the failed tests reports one of its own.
 */
public class DartTestRerunnerActionAnalyticsTest extends BasePlatformTestCase {

  public void testARerunThatIsLaunchedReportsARunSession() throws ExecutionException {
    final Executor executor = DefaultRunExecutor.getRunExecutorInstance();
    final ExecutionEnvironment rerun = rerunEnvironment(executor);
    // What the runner does with the environment: it asks for the state, and executes it.
    final RunProfileState state = rerun.getState();
    assertInstanceOf(state, DartTestRerunner.class);

    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(events::add, () -> {
      try {
        state.execute(executor, rerun.getRunner());
      }
      catch (ExecutionException expected) {
        // The test configuration names no file to test, so the rerun's process can't be started. The session is reported before that.
      }
    });

    assertSessionEvent("run_session", "tests_rerun", events);
  }

  public void testAskingARerunForItsStateReportsNothing() throws ExecutionException {
    // A rerun from a Debug test tab gets no further than this when its state is only requested: the
    // session is reported by executing the state, not by asking for it (see #962).
    final ExecutionEnvironment rerun = rerunEnvironment(DefaultDebugExecutor.getDebugExecutorInstance());

    final List<AnalyticsData> events = new ArrayList<>();
    final List<RunProfileState> states = new ArrayList<>();
    final List<ExecutionException> failures = new ArrayList<>();
    Analytics.withReportObserver(events::add, () -> {
      try {
        states.add(rerun.getState());
      }
      catch (ExecutionException e) {
        failures.add(e);
      }
    });

    assertEmpty(failures);
    assertInstanceOf(assertOneElement(states), DartTestRerunner.class);
    assertEmpty(events);
  }

  public void testTheDebugRunnerAcceptsARerunProfile() throws ExecutionException {
    // A rerun's profile only implements DartRunConfiguration, not DartRunConfigurationBase;
    // DartRunner must still claim it or "Rerun Failed Tests" does nothing from a debug tab
    // (flutter/dart-intellij-third-party#962).
    final ExecutionEnvironment rerun = rerunEnvironment(DefaultDebugExecutor.getDebugExecutorInstance());

    assertTrue(new DartRunner().canRun(DefaultDebugExecutor.EXECUTOR_ID, rerun.getRunProfile()));
  }

  public void testANormalTestRunStillReportsAsTests() throws ExecutionException {
    final Executor executor = DefaultRunExecutor.getRunExecutorInstance();
    final RunConfiguration configuration = testConfiguration();
    final ExecutionEnvironment environment = ExecutionEnvironmentBuilder.create(executor, configuration).build();

    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(events::add, () -> {
      try {
        configuration.getState(executor, environment);
      }
      catch (ExecutionException expected) {
        // The state can't be created here (no Dart SDK, and no file to test). The session is reported before that.
      }
    });

    // A normal run also says which tests it runs (see DartTestSessionAnalyticsTest); a rerun doesn't.
    final AnalyticsData event = assertOneElement(events);
    assertEquals(Map.of("id", "tests", "type", "run_session", "testScope", "file"), event.getData());
    assertSame(getProject(), event.getProject());
  }

  /**
   * The environment that the platform runs when "Rerun Failed Tests" is clicked in the tab of a test run that was started with
   * {@code executor}: the tab's environment, with the rerun's profile in place of the test configuration.
   */
  private @NotNull ExecutionEnvironment rerunEnvironment(@NotNull Executor executor) throws ExecutionException {
    final RunConfiguration configuration = testConfiguration();
    final ExecutionEnvironment tabEnvironment = ExecutionEnvironmentBuilder.create(executor, configuration).build();
    final SMTRunnerConsoleProperties properties =
      new SMTRunnerConsoleProperties(configuration, DartTestRunningState.DART_FRAMEWORK_NAME, executor);
    Disposer.register(getTestRootDisposable(), properties);
    final DartTestRerunnerAction action = new DartTestRerunnerAction(container());
    action.init(properties);
    // (There is no test tree here, so no failed tests to select.)
    final RunConfiguration rerunProfile = action.getRunProfileTestAccessor(tabEnvironment);
    assertNotNull(rerunProfile);
    return new ExecutionEnvironmentBuilder(tabEnvironment).runProfile(rerunProfile).build();
  }

  private void assertSessionEvent(@NotNull String type, @NotNull String id, @NotNull List<AnalyticsData> events) {
    final AnalyticsData event = assertOneElement(events);
    assertEquals(id, event.getId());
    assertEquals(type, event.getData().get("type"));
    // Nothing else: not the tests, what was run, or a testScope.
    assertEquals(Set.of("id", "type"), event.getData().keySet());
    assertSame(getProject(), event.getProject());
  }

  private @NotNull RunConfiguration testConfiguration() {
    return DartTestRunConfigurationType.getInstance().getConfigurationFactories()[0].createTemplateConfiguration(getProject());
  }

  /** What stands in for the test console that owns the button. */
  private @NotNull ComponentContainer container() {
    final JPanel panel = new JPanel();
    final ComponentContainer container = new ComponentContainer() {
      @Override
      public @NotNull JComponent getComponent() {
        return panel;
      }

      @Override
      public JComponent getPreferredFocusableComponent() {
        return panel;
      }

      @Override
      public void dispose() {
      }
    };
    Disposer.register(getTestRootDisposable(), container);
    return container;
  }
}
