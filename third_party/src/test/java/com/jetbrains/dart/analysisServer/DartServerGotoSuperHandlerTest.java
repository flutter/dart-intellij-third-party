package com.jetbrains.dart.analysisServer;

import com.intellij.codeInsight.CodeInsightActionHandler;
import com.intellij.lang.CodeInsightActions;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.dartlsp.api.LspServer;
import com.intellij.platform.dartlsp.api.LspServerManager;
import com.intellij.platform.dartlsp.api.LspServerManagerListener;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.RunAll;
import com.intellij.testFramework.fixtures.CodeInsightFixtureTestCase;
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl;
import com.jetbrains.lang.dart.DartLanguage;
import com.jetbrains.lang.dart.lsp.DartBridgeLspServerManager;
import com.jetbrains.lang.dart.lsp.DartLspServerSupportProvider;
import com.jetbrains.lang.dart.util.DartTestUtils;

import java.util.concurrent.atomic.AtomicBoolean;

public class DartServerGotoSuperHandlerTest extends CodeInsightFixtureTestCase {
  private DartBridgeLspServerManager myBridge;

  @Override
  public void setUp() throws Exception {
    super.setUp();
    DartTestUtils.configureDartSdk(myModule, myFixture.getTestRootDisposable(), true);
    myFixture.setTestDataPath(DartTestUtils.BASE_TEST_DATA_PATH + getBasePath());
  }

  @Override
  protected void tearDown() throws Exception {
    new RunAll(() -> {
      if (myBridge != null) {
        // Drain pending file-open synchronization (e.g. dart:core/object.dart) before stopping the bridge.
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        myBridge.stopBridgeServer();
        final LspServerManager manager = LspServerManager.getInstance(getProject());
        PlatformTestUtil.waitWithEventsDispatching(
          "Bridge client stopped",
          () -> manager.getServersForProvider(DartLspServerSupportProvider.class).isEmpty(),
          10
        );
      }
    }, super::tearDown).run();
  }

  @Override
  protected String getBasePath() {
    return "/analysisServer/gotoSuper";
  }

  public void testSuperClass() {
    doTest();
  }

  public void testSuperClassMethod() {
    doTest();
  }

  public void testSuperInterface() {
    // Unlike legacy search.getTypeHierarchy (which filtered out dart:core's Object client-side),
    // LSP dart/textDocument/super navigates a class implementing an interface to its superclass Object.
    myFixture.configureByFile(getTestName(false) + ".dart");
    initServer();
    startBridge();
    final CodeInsightActionHandler handler = CodeInsightActions.GOTO_SUPER.forLanguage(DartLanguage.INSTANCE);
    handler.invoke(getProject(), myFixture.getEditor(), myFixture.getFile());
    final Editor selectedEditor = FileEditorManager.getInstance(getProject()).getSelectedTextEditor();
    assertNotNull(selectedEditor);
    final VirtualFile targetFile = FileDocumentManager.getInstance().getFile(selectedEditor.getDocument());
    assertNotNull(targetFile);
    assertEquals("object.dart", targetFile.getName());
  }

  public void testSuperInterfaceMethod() {
    myFixture.configureByText("SuperInterfaceMethod.dart", """
      class A {
        mmm() {}
      }
      class B implements A {
        mm<caret>m() {}
      }
      """);
    initServer();
    startBridge();
    final CodeInsightActionHandler handler = CodeInsightActions.GOTO_SUPER.forLanguage(DartLanguage.INSTANCE);
    handler.invoke(getProject(), myFixture.getEditor(), myFixture.getFile());
    myFixture.checkResult("""
      class A {
        <caret>mmm() {}
      }
      class B implements A {
        mmm() {}
      }
      """);
  }

  public void testSuperOperator() {
    doTest();
  }

  private void doTest() {
    myFixture.configureByFile(getTestName(false) + ".dart");
    initServer();
    startBridge();
    final CodeInsightActionHandler handler = CodeInsightActions.GOTO_SUPER.forLanguage(DartLanguage.INSTANCE);
    handler.invoke(getProject(), myFixture.getEditor(), myFixture.getFile());
    myFixture.checkResultByFile(getTestName(false) + ".after.dart");
  }

  private void initServer() {
    ((CodeInsightTestFixtureImpl)myFixture).canChangeDocumentDuringHighlighting(true);
    myFixture.doHighlighting(); // make sure server is warmed up
  }

  private void startBridge() {
    final AtomicBoolean opened = new AtomicBoolean();
    LspServerManager.getInstance(getProject()).addLspServerManagerListener(
      new LspServerManagerListener() {
        @Override
        public void fileOpened(LspServer server, VirtualFile file) {
          if (file.equals(myFixture.getFile().getVirtualFile())) {
            opened.set(true);
          }
        }
      },
      myFixture.getTestRootDisposable(),
      true
    );
    myBridge = getProject().getService(DartBridgeLspServerManager.class);
    myBridge.startBridgeServer();
    PlatformTestUtil.waitWithEventsDispatching("Bridge opened source", opened::get, 10);
  }
}
