// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.lang.dart.projectWizard;

import com.intellij.ide.util.projectWizard.ModuleBuilder;
import com.intellij.ide.util.projectWizard.ModuleWizardStep;
import com.intellij.ide.util.projectWizard.WizardContext;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleType;
import com.intellij.openapi.module.WebModuleBuilder;
import com.intellij.openapi.module.WebModuleTypeBase;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModifiableModelsProvider;
import com.intellij.openapi.roots.ModifiableRootModel;
import com.intellij.openapi.roots.libraries.LibraryTable;
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.VirtualFile;
import com.jetbrains.lang.dart.DartBundle;
import com.jetbrains.lang.dart.DartSettingsAnalyticsService;
import com.jetbrains.lang.dart.analytics.AnalyticsConstants;
import com.jetbrains.lang.dart.analytics.ProjectWizardData;
import com.jetbrains.lang.dart.ide.actions.DartPubGetAction;
import com.jetbrains.lang.dart.sdk.DartSdk;
import com.jetbrains.lang.dart.sdk.DartSdkLibUtil;
import com.jetbrains.lang.dart.sdk.DartSdkUtil;
import com.jetbrains.lang.dart.util.PubspecYamlUtil;
import icons.DartIcons;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.io.IOException;
import java.util.Collection;

public final class DartModuleBuilder extends ModuleBuilder {
  private static final Key<Boolean> PUB_GET_SCHEDULED_KEY = Key.create("PUB_GET_SCHEDULED_KEY");

  private DartProjectWizardData myWizardData;

  @Override
  public @Nullable @NonNls String getBuilderId() {
    return "DartModuleBuilder";
  }

  @Override
  public String getName() {
    return DartBundle.message("dart.title");
  }

  @Override
  public String getPresentableName() {
    return DartBundle.message("dart.title");
  }

  @Override
  public String getDescription() {
    return DartBundle.message("dart.project.description");
  }

  @Override
  public Icon getNodeIcon() {
    return DartIcons.Dart_16;
  }

  @Override
  public ModuleType<?> getModuleType() {
    return WebModuleTypeBase.getInstance();
  }

  @Override
  public String getParentGroup() {
    return WebModuleBuilder.GROUP_NAME;
  }

  @Override
  public @NotNull ModuleWizardStep getCustomOptionsStep(final WizardContext context, final Disposable parentDisposable) {
    final DartModuleWizardStep step = new DartModuleWizardStep(context);
    Disposer.register(parentDisposable, step);
    return step;
  }

  void setWizardData(final DartProjectWizardData wizardData) {
    myWizardData = wizardData;
  }

  @Override
  public void setupRootModel(final @NotNull ModifiableRootModel modifiableRootModel) {
    final ContentEntry contentEntry = doAddContentEntry(modifiableRootModel);
    final VirtualFile baseDir = contentEntry == null ? null : contentEntry.getFile();
    if (baseDir != null) {
      setupProject(modifiableRootModel, baseDir, myWizardData);
    }
  }

  static void setupProject(final @NotNull ModifiableRootModel modifiableRootModel,
                           final @NotNull VirtualFile baseDir,
                           final @NotNull DartProjectWizardData wizardData) {
    setupSdk(modifiableRootModel, wizardData);

    final Project project = modifiableRootModel.getProject();
    if (wizardData.myTemplate != null) {
      ApplicationManager.getApplication().executeOnPooledThread(
        () -> generateProjectContent(modifiableRootModel, baseDir, wizardData, wizardData.myTemplate, project));
    }
    else {
      reportProjectCreated(project, null, true);
    }
  }

  /**
   * Generates the template's content in the new project or module, and reports the project wizard analytics event for it.
   * Called on a pooled thread.
   */
  static void generateProjectContent(final @NotNull ModifiableRootModel modifiableRootModel,
                                     final @NotNull VirtualFile baseDir,
                                     final @NotNull DartProjectWizardData wizardData,
                                     final @NotNull DartProjectTemplate template,
                                     final @NotNull Project project) {
    try {
      final Module module = modifiableRootModel.getModule();
      final String dartSdkPath = wizardData.dartSdkPath;
      final Collection<VirtualFile> generatedFiles;
      try {
        generatedFiles = template.generateProject(
                dartSdkPath,
                module,
                baseDir
        );
      }
      catch (IOException | RuntimeException e) {
        // Also a RuntimeException, not only the IOException handled below: it would otherwise report nothing.
        reportProjectCreated(project, template, false);
        throw e;
      }
      reportProjectCreated(project, template, true);

      WriteAction.runAndWait(() -> {
        for (VirtualFile file : generatedFiles) {
          file.refresh(false, true);
        }
      });

      if (!generatedFiles.isEmpty()) {
        scheduleFilesOpeningAndPubGet(modifiableRootModel.getModule(), generatedFiles);
      }
    }
    catch (IOException ignore) {/*unlucky*/}
  }

  /**
   * Reports the project wizard analytics event for a project or module the wizard has set up in {@code project}: the template
   * (none when the wizard created no sample content) and whether generating its content succeeded. Never the project's name or
   * location.
   * <p>
   * A new project isn't open yet and can't deliver events, so the event is reported once the project is open and Dart support is
   * usable in it.
   */
  private static void reportProjectCreated(final @NotNull Project project,
                                           final @Nullable DartProjectTemplate template,
                                           final boolean success) {
    // Analytics must not fail project creation: failures here are swallowed (a cancellation is passed on).
    try {
      if (project.isDisposed()) return;
      final String outcome = success ? AnalyticsConstants.OUTCOME_SUCCESS : AnalyticsConstants.OUTCOME_ERROR;
      DartSettingsAnalyticsService.getInstance(project)
        .reportWhenUsable(new ProjectWizardData(AnalyticsConstants.DART_CREATE, analyticsTemplateFor(template), outcome, project));
    }
    catch (ProcessCanceledException e) {
      throw e;
    }
    catch (Exception ignored) {
    }
  }

  /**
   * The template's value in the project wizard analytics event: always one of a fixed set of values, whatever the template returns.
   */
  private static @NotNull String analyticsTemplateFor(final @Nullable DartProjectTemplate template) {
    if (template == null) return AnalyticsConstants.TEMPLATE_NONE;
    final String id = template.getAnalyticsId();
    // (Set.of rejects a null lookup.)
    final boolean known =
      id != null && (DartCreateProjectTemplate.KNOWN_TEMPLATE_IDS.contains(id) || CmdLineAppTemplate.ANALYTICS_ID.equals(id));
    return known ? id : AnalyticsConstants.TEMPLATE_OTHER;
  }

  private static void setupSdk(final @NotNull ModifiableRootModel modifiableRootModel,
                               final @NotNull DartProjectWizardData wizardData) {
    // similar to DartConfigurable.apply()
    if (DartSdkUtil.isDartSdkHome(wizardData.dartSdkPath)) {
      final Project project = modifiableRootModel.getProject();
      DartSdkUtil.updateKnownSdkPaths(project, wizardData.dartSdkPath);

      final LibraryTable.ModifiableModel libraryTableModifiableModel =
        ModifiableModelsProvider.getInstance().getLibraryTableModifiableModel(project);

      DartSdkLibUtil.ensureDartSdkConfigured(project, libraryTableModifiableModel, wizardData.dartSdkPath);

      if (libraryTableModifiableModel.isChanged()) {
        libraryTableModifiableModel.commit();
      }
      else {
        ModifiableModelsProvider.getInstance().disposeLibraryTableModifiableModel(libraryTableModifiableModel);
      }

      modifiableRootModel.addInvalidLibrary(DartSdk.DART_SDK_LIB_NAME, LibraryTablesRegistrar.PROJECT_LEVEL);
    }
  }

  public static boolean isPubGetScheduledForNewlyCreatedProject(final @NotNull Project project) {
    return project.getUserData(PUB_GET_SCHEDULED_KEY) == Boolean.TRUE;
  }

  private static void scheduleFilesOpeningAndPubGet(final @NotNull Module module, final @NotNull Collection<VirtualFile> files) {
    module.getProject().putUserData(PUB_GET_SCHEDULED_KEY, Boolean.TRUE);
    runWhenNonModalIfModuleNotDisposed(() -> {
      module.getProject().putUserData(PUB_GET_SCHEDULED_KEY, null);

      final FileEditorManager manager = FileEditorManager.getInstance(module.getProject());
      for (VirtualFile file : files) {
        manager.openFile(file, true);

        if (PubspecYamlUtil.PUBSPEC_YAML.equals(file.getName())) {
          final AnAction pubGetAction = ActionManager.getInstance().getAction("Dart.pub.get");
          if (pubGetAction instanceof DartPubGetAction) {
            ((DartPubGetAction)pubGetAction).performPubAction(module, file, false);
          }
        }
      }
    }, module);
  }

  static void runWhenNonModalIfModuleNotDisposed(final @NotNull Runnable runnable, final @NotNull Module module) {
    // runnable must not be executed immediately because the new project model might be not yet committed, so Dart SDK won't be found.
    // DumbService.runWhenSmart waits for the project to be fully initialized, loaded, and indexed.
    // This perfectly handles both WebStorm (already initialized) and IntelliJ IDEA (needs to wait).

    DumbService.getInstance(module.getProject()).runWhenSmart(() -> {
      if (module.isDisposed()) return;
      if (ModalityState.current() == ModalityState.nonModal()) {
        runnable.run();
      }
      else {
        ApplicationManager.getApplication().invokeLater(
                runnable,
                ModalityState.nonModal(),
                o -> module.isDisposed()
        );
      }
    });
  }
}