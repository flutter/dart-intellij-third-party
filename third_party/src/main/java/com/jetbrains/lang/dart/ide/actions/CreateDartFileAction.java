// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.actions;

import com.intellij.ide.actions.CreateFileFromTemplateAction;
import com.intellij.ide.actions.CreateFileFromTemplateDialog;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiFile;
import com.jetbrains.lang.dart.DartBundle;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import com.jetbrains.lang.dart.sdk.DartSdk;
import icons.DartIcons;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class CreateDartFileAction extends CreateFileFromTemplateAction {
  /** The plugin.xml id, also the analytics id. */
  public static final String ID = "Dart.NewDartFile";

  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.BGT;
  }

  @Override
  protected boolean isAvailable(@NotNull DataContext dataContext) {
    Project project = CommonDataKeys.PROJECT.getData(dataContext);
    return super.isAvailable(dataContext) && project != null && DartSdk.getDartSdk(project) != null;
  }

  @Override
  protected String getActionName(PsiDirectory directory, @NotNull String newName, String templateName) {
    return DartBundle.message("title.create.dart.file.0", newName);
  }

  @Override
  protected void buildDialog(@NotNull Project project,
                             @NotNull PsiDirectory directory,
                             @NotNull CreateFileFromTemplateDialog.Builder builder) {
    builder
      .setTitle(DartBundle.message("new.dart.file.title"))
      .addKind(DartBundle.message("list.item.dart.file"), DartIcons.Dart_file, "Dart File");
  }

  @Override
  protected @Nullable PsiFile createFile(String name, String templateName, PsiDirectory dir) {
    final PsiFile file = super.createFile(name, templateName, dir);
    if (file != null) {
      // Reported once the file is created, so a cancelled dialog isn't counted. `actionPerformed` is final in super, so
      // there's no action event here and the place isn't known.
      Analytics.report(AnalyticsData.forAction(ID, dir.getProject()));
    }
    return file;
  }
}
