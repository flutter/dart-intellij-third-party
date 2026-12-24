// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.actions;

import com.intellij.lang.LanguageCodeInsightActionHandler;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.jetbrains.lang.dart.DartLanguage;
import com.jetbrains.lang.dart.lsp.DartLspNavigationService;
import org.jetbrains.annotations.NotNull;

public final class DartServerGotoSuperHandler implements LanguageCodeInsightActionHandler {
  @Override
  public void invoke(@NotNull Project project, @NotNull Editor editor, @NotNull PsiFile psiFile) {
    DartLspNavigationService.gotoSuper(project, editor, psiFile);
  }

  @Override
  public boolean isValidFor(Editor editor, PsiFile file) {
    return file.getLanguage() == DartLanguage.INSTANCE;
  }

  @Override
  public boolean startInWriteAction() {
    return false;
  }
}
