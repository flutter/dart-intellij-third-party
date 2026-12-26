// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.dart.analysisServer;

import com.google.dart.server.ResponseListener;
import com.intellij.codeInsight.daemon.HighlightDisplayKey;
import com.intellij.codeInsight.daemon.impl.HighlightVisitorBasedInspection;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInspection.GlobalInspectionTool;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.LoggedErrorProcessor;
import com.intellij.testFramework.fixtures.CodeInsightFixtureTestCase;
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl;
import com.intellij.testFramework.fixtures.impl.TempDirTestFixtureImpl;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService;
import com.jetbrains.lang.dart.util.DartTestUtils;
import org.dartlang.analysis.server.protocol.RequestErrorCode;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

public class DartServerQuickFixTest extends CodeInsightFixtureTestCase {
  @Override
  public void setUp() throws Exception {
    super.setUp();
    DartTestUtils.configureDartSdk(myModule, myFixture.getTestRootDisposable(), true);
    myFixture.setTestDataPath(DartTestUtils.BASE_TEST_DATA_PATH + getBasePath());
    ((CodeInsightTestFixtureImpl)myFixture).canChangeDocumentDuringHighlighting(true);
  }

  @Override
  protected String getBasePath() {
    return "/analysisServer/quickfix";
  }

  private void doQuickFixTest(@NotNull final String intentionStartText) {
    doQuickFixTest(intentionStartText, null, true);
  }

  private void doQuickFixTest(@NotNull final String intentionStartText, @Nullable final VirtualFile fileUpdatedByFix) {
    doQuickFixTest(intentionStartText, fileUpdatedByFix, true);
  }

  /**
   * @param fileUpdatedByFix {@code null} if quick fix updates the file from which it was invoked
   */
  private void doQuickFixTest(@NotNull final String intentionStartText,
                              @Nullable final VirtualFile fileUpdatedByFix,
                              boolean fixAvailable) {
    myFixture.configureByFile(getTestName(false) + ".dart");

    final IntentionAction quickFix = myFixture.findSingleIntention(intentionStartText);
    assertEquals(fixAvailable, quickFix.isAvailable(getProject(), getEditor(), getFile()));
    if (!fixAvailable) return;

    if (fileUpdatedByFix != null) {
      // todo This is a workaround because DartQuickFix.navigate() behaves differently in test environment.
      // Would be great to remove this code and instead check that correct editor becomes open after fix.invoke()
      myFixture.openFileInEditor(fileUpdatedByFix);
    }

    ApplicationManager.getApplication().runWriteAction(() -> quickFix.invoke(getProject(), getEditor(), getFile()));

    final String updatedFileName = fileUpdatedByFix == null ? getTestName(false) : fileUpdatedByFix.getNameWithoutExtension();
    myFixture.checkResultByFile(updatedFileName + ".after.dart");
  }

  public void testCreateMethodInAnotherFile() {
    final VirtualFile partFile = myFixture.copyFileToProject(getTestName(false) + "_part.dart");
    doQuickFixTest("Create method 'doSomething'", partFile);
  }

  public void testCreateClass() {
    doQuickFixTest("Create class 'A'");
  }

  public void testCreatePartFile() {
    myFixture.configureByFile(getTestName(false) + ".dart");

    final IntentionAction quickFix = myFixture.findSingleIntention("Create file 'CreatePartFile_part.dart'");
    assertTrue(quickFix.isAvailable(getProject(), getEditor(), getFile()));

    ApplicationManager.getApplication().runWriteAction(() -> quickFix.invoke(getProject(), getEditor(), getFile()));

    final VirtualFile newFile = myFixture.findFileInTempDir("CreatePartFile_part.dart");
    assertNotNull(newFile);

    // TODO content of created file is not added because DartQuickFix.navigate() behaves differently in test environment
    //myFixture.openFileInEditor(newFile);
    //myFixture.checkResultByFile("CreatePartFile_part.after.dart");
  }

  public void testUseEqEqNull() {
    doQuickFixTest("Use '== null' instead of 'is Null'");
  }

  private void doCrLfAwareTest(@NotNull final String content, @NotNull final String intentionStartText, @NotNull final String after) {
    final VirtualFile file = myFixture.configureByText("foo.dart", content).getVirtualFile();

    // configureByText() has normalized line breaks, save once again
    ApplicationManager.getApplication().runWriteAction(() -> {
      try {
        final int i = content.indexOf("<caret>");
        VfsUtil.saveText(file, content.substring(0, i) + content.substring(i + "<caret>".length()));
      }
      catch (IOException e) {
        throw new RuntimeException(e);
      }
    });

    final IntentionAction quickFix = myFixture.findSingleIntention(intentionStartText);
    ApplicationManager.getApplication().runWriteAction(() -> quickFix.invoke(getProject(), getEditor(), getFile()));

    myFixture.checkResult(after);
  }

  public void testHandleCrlf1() {
    final String content = """
      \r
      \r
       \r\r\s

      class A{\r
      }\r
      foo() {\r
        List a = new A().<caret>bar(1, true, '');\r
      }""";
    final String after = """


      \s

      \s

      class A{
        List<dynamic><caret> bar(int i, bool bool, String s) {}
      }
      foo() {
        List a = new A().bar(1, true, '');
      }""";
    doCrLfAwareTest(content, "Create method", after);
  }

  public void testHandleCrlf2() {
    final String content = """
      \r
      \r
       \r\r\s

      foo() {\r
        List a = new A().<caret>bar(1, true, '');\r
      }\r
      class A{\r
      }""";
    final String after = """


      \s

      \s

      foo() {
        List a = new A().bar(1, true, '');
      }
      class A{
        List<dynamic><caret> bar(int i, bool bool, String s) {}
      }""";
    doCrLfAwareTest(content, "Create method", after);
  }

  public void testQuickFixOrder() {
    myFixture.configureByText("foo.dart", "<caret>ServerSocket f;\nclass ServerSockets{}");
    final List<String> intentions = ContainerUtil.map(myFixture.getAvailableIntentions(), IntentionAction::getText);
    assertOrderedEquals(intentions,
                        "Add 'import' of 'dart:io'",
                        "Add 'import' of 'dart:io' with 'show'",
                        "Create class 'ServerSocket'",
                        "Change to 'ServerSockets'",
                        "Create mixin 'ServerSocket'");
  }

  /**
   * Checks that the Platform doesn't add useless "Inspection 'Annotator' options" quick fix.
   */
  public void testNoQuickFixes() {
    GlobalInspectionTool tool = new HighlightVisitorBasedInspection().setRunAnnotators(true);
    myFixture.enableInspections(tool);
    assertNotNull(HighlightDisplayKey.find(tool.getShortName()));
    myFixture.configureByText("foo.dart", "main(){ print(<caret>); }");
    assertEmpty(myFixture.getAvailableIntentions());
  }

  /**
   * The server rejects the request for a file that it does not analyze. That happens to every file for a short
   * time while the server rebuilds its analysis contexts, and to a file outside the analysis roots at any time.
   */
  public void testNoErrorIsLoggedForFileThatIsNotAnalyzed() throws Exception {
    myFixture.configureByText("foo.dart", "var a;");
    myFixture.doHighlighting();

    final DartAnalysisServerService service = DartAnalysisServerService.getInstance(getProject());
    final List<String> responses = new CopyOnWriteArrayList<>();
    final ResponseListener responseListener = responses::add;
    final List<String> loggedErrors = new CopyOnWriteArrayList<>();
    final TempDirTestFixtureImpl outsideOfProject = new TempDirTestFixtureImpl();
    outsideOfProject.setUp();
    service.addResponseListener(responseListener);
    try {
      final VirtualFile file = outsideOfProject.createFile("outside.dart", "var a;");
      LoggedErrorProcessor.executeWith(new LoggedErrorProcessor() {
        @Override
        public @NotNull Set<Action> processError(@NotNull String category,
                                                 @NotNull String message,
                                                 String @NotNull [] details,
                                                 @Nullable Throwable t) {
          loggedErrors.add(message);
          return Action.NONE;
        }
      }, () -> service.askForFixesAndWaitABitIfReceivedQuickly(file, 0, fixes -> {}));
    }
    finally {
      service.removeResponseListener(responseListener);
      outsideOfProject.tearDown();
    }

    assertTrue("The server must reject the request",
               ContainerUtil.exists(responses, response -> response.contains(RequestErrorCode.GET_FIXES_INVALID_FILE)));
    assertEmpty(loggedErrors);
  }
}
