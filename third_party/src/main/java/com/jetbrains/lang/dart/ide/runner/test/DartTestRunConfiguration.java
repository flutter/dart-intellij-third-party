// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.lang.dart.ide.runner.test;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.Executor;
import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.configurations.RunProfileState;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.openapi.options.SettingsEditor;
import com.intellij.openapi.project.Project;
import com.intellij.util.PathUtil;
import com.jetbrains.lang.dart.DartBundle;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsConstants;
import com.jetbrains.lang.dart.ide.runner.base.DartRunConfigurationBase;
import com.jetbrains.lang.dart.ide.runner.test.ui.DartTestConfigurationEditorForm;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

public class DartTestRunConfiguration extends DartRunConfigurationBase {

  private @NotNull DartTestRunnerParameters myRunnerParameters = new DartTestRunnerParameters();

  protected DartTestRunConfiguration(final Project project, final ConfigurationFactory factory, final String name) {
    super(project, factory, name);
  }

  @Override
  public @NotNull DartTestRunnerParameters getRunnerParameters() {
    return myRunnerParameters;
  }

  @Override
  public @NotNull SettingsEditor<? extends RunConfiguration> getConfigurationEditor() {
    return new DartTestConfigurationEditorForm(getProject());
  }

  @Override
  public @Nullable RunProfileState getState(@NotNull Executor executor, @NotNull ExecutionEnvironment env) throws ExecutionException {
    Analytics.recordTestSession(analyticsScopeFor(myRunnerParameters.getScope()), executor, getProject());
    return new DartTestRunningState(env);
  }

  /**
   * The {@code testScope} that a session with this scope reports. Written out, so that renaming an enum constant doesn't
   * change what is reported.
   */
  @VisibleForTesting
  @SuppressWarnings("removal") // GROUP and METHOD are named, so that the switch needs no default.
  static @NotNull String analyticsScopeFor(@NotNull DartTestRunnerParameters.Scope scope) {
    // No default: a new scope doesn't compile until it is given a value here.
    return switch (scope) {
      case FOLDER -> AnalyticsConstants.TEST_SCOPE_DIRECTORY;
      case FILE -> AnalyticsConstants.TEST_SCOPE_FILE;
      // The last three aren't normally a configuration's scope, and filter by name too: setScope replaces the deprecated
      // GROUP and METHOD, and MULTIPLE_NAMES is set on a rerun's own copy.
      case GROUP_OR_TEST_BY_NAME, GROUP, METHOD, MULTIPLE_NAMES -> AnalyticsConstants.TEST_SCOPE_NAME;
    };
  }

  @Override
  public @Nullable String suggestedName() {
    final String path = myRunnerParameters.getFilePath();
    final String groupOrTestName = myRunnerParameters.getTestName();
    if (path == null) return null;

    final String fileOrDirName = PathUtil.getFileName(path);
    switch (myRunnerParameters.getScope()) {
      case GROUP_OR_TEST_BY_NAME:
        if (groupOrTestName != null) {
          return DartBundle.message("test.0.in.1", groupOrTestName, fileOrDirName);
        }
        // fall through
      case FILE:
        return DartBundle.message("all.tests.in.0", fileOrDirName);
      case FOLDER:
        final String dirName;
        if ("test".equals(fileOrDirName)) {
          final String parentPath = PathUtil.getParentPath(path);
          final String parentDirName = PathUtil.getFileName(parentPath);
          dirName = parentDirName.isEmpty() ? fileOrDirName : parentDirName + "/" + fileOrDirName;
        }
        else {
          dirName = fileOrDirName;
        }
        return DartBundle.message("all.tests.in.0", dirName);
      default:
        return null;
    }
  }

  @Override
  public RunConfiguration clone() {
    final DartTestRunConfiguration clone = (DartTestRunConfiguration)super.clone();
      try {
          clone.myRunnerParameters = myRunnerParameters.clone();
      } catch (CloneNotSupportedException e) {
          throw new RuntimeException(e);
      }
      return clone;
  }
}
