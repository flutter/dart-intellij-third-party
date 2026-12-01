// Copyright 2000-2018 JetBrains s.r.o.
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
// http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.
package com.jetbrains.dart.analysisServer;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.dart.server.RequestListener;
import com.intellij.psi.search.searches.DefinitionsScopedSearch;
import com.intellij.psi.util.PsiTreeUtil;
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService;
import com.jetbrains.lang.dart.lsp.DartLspServerDescriptor;
import com.jetbrains.lang.dart.lsp.DartBridgeLspServerManager;
import com.jetbrains.lang.dart.lsp.DartLspServerSupportProvider;
import com.jetbrains.lang.dart.psi.DartClass;
import java.util.concurrent.CopyOnWriteArrayList;
import com.intellij.codeInsight.navigation.GotoTargetHandler;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.dartlsp.api.LspServer;
import com.intellij.platform.dartlsp.api.LspServerManager;
import com.intellij.platform.dartlsp.api.LspServerManagerListener;
import com.jetbrains.lang.dart.sdk.DartConfigurable;
import com.intellij.psi.PsiNamedElement;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.RunAll;
import com.intellij.testFramework.fixtures.CodeInsightFixtureTestCase;
import com.intellij.testFramework.fixtures.CodeInsightTestUtil;
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.lang.dart.sdk.DartSdk;
import com.jetbrains.lang.dart.util.DartTestUtils;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

public class DartGotoImplementationTest extends CodeInsightFixtureTestCase {
    private DartBridgeLspServerManager bridge;

    @Override
    public void setUp() throws Exception {
        super.setUp();
        DartTestUtils.configureDartSdk(myModule, myFixture.getTestRootDisposable(), true);
        myFixture.setTestDataPath(DartTestUtils.BASE_TEST_DATA_PATH + getBasePath());
        ((CodeInsightTestFixtureImpl) myFixture).canChangeDocumentDuringHighlighting(true);
    }

    @Override
    protected void tearDown() throws Exception {
        new RunAll(() -> {
            if (bridge != null) {
                bridge.stopBridgeServer();
                final var manager = LspServerManager.getInstance(getProject());
                PlatformTestUtil.waitWithEventsDispatching("Bridge client stopped",
                    () -> manager.getServersForProvider(DartLspServerSupportProvider.class).isEmpty(), 10);
            }
        }, super::tearDown).run();
    }

    @Override
    protected String getBasePath() {
        return FileUtil.toSystemDependentName("/analysisServer/gotoImplementation");
    }

    protected void doTest(int expectedLength) {
        final boolean previous = DartConfigurable.isExperimentalLspFeaturesEnabled(getProject());
        try {
            for (boolean enabled : new boolean[]{false, true}) {
                DartConfigurable.setExperimentalLspFeaturesEnabled(getProject(), enabled);
                myFixture.configureByFile(getTestName(false) + ".dart");
                myFixture.doHighlighting();
                if (enabled) {
                    startBridge();
                }
                doTestInner(expectedLength);
            }
        } finally {
            DartConfigurable.setExperimentalLspFeaturesEnabled(getProject(), previous);
        }
    }

    private void startBridge() {
        // Production startup deliberately skips the bridge in unit-test mode.
        final var opened = new AtomicBoolean();
        LspServerManager.getInstance(getProject()).addLspServerManagerListener(
            new LspServerManagerListener() {
                @Override
                public void fileOpened(LspServer server,
                                       VirtualFile file) {
                    if (file.equals(myFixture.getFile().getVirtualFile())) opened.set(true);
                }
            }, myFixture.getTestRootDisposable(), true);
        bridge = getProject().getService(DartBridgeLspServerManager.class);
        bridge.startBridgeServer();
        PlatformTestUtil.waitWithEventsDispatching("Bridge opened source", opened::get, 10);
    }

    public void testResolvedReferenceUsesPlatformImplementation() {
        final boolean previous = DartConfigurable.isExperimentalLspFeaturesEnabled(getProject());
        try {
            DartConfigurable.setExperimentalLspFeaturesEnabled(getProject(), true);
            myFixture.configureByText("reference.dart",
                "abstract class Base {}\nclass Concrete implements Base {}\nvoid main(Ba<caret>se value) {}\n");
            myFixture.doHighlighting();
            final var reference = myFixture.getFile().findReferenceAt(myFixture.getCaretOffset());
            assertNotNull(reference);
            assertNotNull("The real Dart reference must resolve before the action", reference.resolve());
            startBridge();
            doTestInner(1);
        } finally {
            DartConfigurable.setExperimentalLspFeaturesEnabled(getProject(), previous);
        }
    }

    public void testResolvedMethodCallAtIdentifierEndUsesAdjustedCaret() {
        final boolean previous = DartConfigurable.isExperimentalLspFeaturesEnabled(getProject());
        try {
            DartConfigurable.setExperimentalLspFeaturesEnabled(getProject(), true);
            final var file = myFixture.configureByText("worker.dart",
                "abstract class Worker { void work(); }\n" +
                "class Concrete implements Worker { @override void work() {} }\n" +
                "void main(Worker worker) { worker.work<caret>(); }\n");
            myFixture.doHighlighting();
            final var reference = file.findReferenceAt(myFixture.getCaretOffset() - 1);
            assertNotNull(reference);
            assertNotNull("The real method reference must resolve before the action", reference.resolve());
            startBridge();

            final var das = DartAnalysisServerService.getInstance(getProject());
            final var requests = new CopyOnWriteArrayList<JsonObject>();
            final RequestListener listener = json -> {
                final var request = JsonParser.parseString(json).getAsJsonObject();
                if (request.has("method")) requests.add(request);
            };
            das.addRequestListener(listener);
            try {
                final int targetOffset = file.getText().indexOf("@override void work") + "@override void ".length();
                myFixture.performEditorAction(IdeActions.ACTION_GOTO_IMPLEMENTATION);
                PlatformTestUtil.waitWithEventsDispatching("Navigated to Concrete.work",
                    () -> myFixture.getCaretOffset() == targetOffset, 10);

                final var implementations = requests.stream()
                    .filter(request -> "lsp.handle".equals(request.get("method").getAsString()))
                    .map(request -> request.getAsJsonObject("params").getAsJsonObject("lspMessage"))
                    .filter(message -> "textDocument/implementation".equals(message.get("method").getAsString()))
                    .toList();
                assertFalse("The real action must send textDocument/implementation", implementations.isEmpty());
                for (final var message : implementations) {
                    final var params = message.getAsJsonObject("params");
                    assertEquals(new DartLspServerDescriptor(getProject()).getFileUri(file.getVirtualFile()),
                        params.getAsJsonObject("textDocument").get("uri").getAsString());
                    final var position = params.getAsJsonObject("position");
                    assertEquals(2, position.get("line").getAsInt());
                    assertEquals("void main(Worker worker) { worker.work".length() - 1, position.get("character").getAsInt());
                }
                assertFalse("LSP action must not request legacy hierarchy", requests.stream()
                    .anyMatch(request -> "search.getTypeHierarchy".equals(request.get("method").getAsString())));
            } finally {
                das.removeRequestListener(listener);
            }
        } finally {
            DartConfigurable.setExperimentalLspFeaturesEnabled(getProject(), previous);
        }
    }

    public void testResolvedReferenceAtIdentifierEndUsesPlatformImplementation() {
        checkResolvedReferenceImplementation("Base<caret>");
    }

    private void checkResolvedReferenceImplementation(String referenceText) {
        final boolean previous = DartConfigurable.isExperimentalLspFeaturesEnabled(getProject());
        try {
            for (boolean enabled : new boolean[]{false, true}) {
                DartConfigurable.setExperimentalLspFeaturesEnabled(getProject(), enabled);
                myFixture.configureByText("reference.dart",
                    "abstract class Base {}\nclass Concrete implements Base {}\nvoid main(" + referenceText + " value) {}\n");
                myFixture.doHighlighting();
                // At the identifier end, the caret itself is on whitespace; resolve the identifier to its left.
                final var reference = myFixture.getFile().findReferenceAt(myFixture.getCaretOffset() - 1);
                assertNotNull(reference);
                assertNotNull("The real Dart reference must resolve before the action", reference.resolve());
                if (enabled) startBridge();
                final var das = DartAnalysisServerService.getInstance(getProject());
                final var requests = new CopyOnWriteArrayList<JsonObject>();
                final RequestListener listener = json -> {
                    final var request = JsonParser.parseString(json).getAsJsonObject();
                    if (request.has("method")) requests.add(request);
                };
                das.addRequestListener(listener);
                final int adjustedColumn = myFixture.getCaretOffset() - 1 - myFixture.getEditor().getDocument().getLineStartOffset(2);
                try {
                    final var data = doTestInner(enabled ? 1 : 2);
                    final var names = Arrays.stream(data.targets)
                        .map(target -> ((PsiNamedElement) target).getName()).sorted().toList();
                    assertEquals("The legacy action includes the declaration itself; LSP returns the implementor",
                        enabled ? List.of("Concrete") : List.of("Base", "Concrete"), names);
                    final var target = Arrays.stream(data.targets)
                        .filter(element -> "Concrete".equals(((PsiNamedElement) element).getName()))
                        .findFirst().orElseThrow();
                    assertEquals("Concrete", ((PsiNamedElement) target).getName());
                    assertEquals(myFixture.getFile().getVirtualFile(), target.getContainingFile().getVirtualFile());
                    assertEquals(myFixture.getFile().getText().indexOf("Concrete"), target.getTextOffset());
                    if (enabled) {
                        final var implementations = requests.stream()
                            .filter(request -> "lsp.handle".equals(request.get("method").getAsString()))
                            .map(request -> request.getAsJsonObject("params").getAsJsonObject("lspMessage"))
                            .filter(message -> "textDocument/implementation".equals(message.get("method").getAsString()))
                            .toList();
                        assertFalse("The real action must send textDocument/implementation", implementations.isEmpty());
                        for (final var message : implementations) {
                            final var params = message.getAsJsonObject("params");
                            assertEquals(new DartLspServerDescriptor(getProject())
                                .getFileUri(myFixture.getFile().getVirtualFile()),
                                params.getAsJsonObject("textDocument").get("uri").getAsString());
                            final var position = params.getAsJsonObject("position");
                            assertEquals(2, position.get("line").getAsInt());
                            // The platform lookup steps back into the identifier at its end.
                            assertEquals(adjustedColumn, position.get("character").getAsInt());
                        }
                        assertFalse("LSP action must not request legacy hierarchy", requests.stream()
                            .anyMatch(request -> "search.getTypeHierarchy".equals(request.get("method").getAsString())));
                    }
                } finally {
                    das.removeRequestListener(listener);
                }
            }
        } finally {
            DartConfigurable.setExperimentalLspFeaturesEnabled(getProject(), previous);
        }
    }

    public void testDirectDeclarationDefinitionsPreserveImplementorWithExperimentalLsp() {
        final boolean previous = DartConfigurable.isExperimentalLspFeaturesEnabled(getProject());
        final var das = DartAnalysisServerService.getInstance(getProject());
        try {
            DartConfigurable.setExperimentalLspFeaturesEnabled(getProject(), false);
            final var file = myFixture.configureByText("direct.dart",
                "abstract class Base {}\nclass Concrete implements Base {}\n");
            myFixture.doHighlighting();
            final var declaration = PsiTreeUtil.findChildOfType(file,
                DartClass.class);
            assertNotNull(declaration);
            assertEquals("Base", declaration.getName());
            for (boolean enabled : new boolean[]{false, true}) {
                DartConfigurable.setExperimentalLspFeaturesEnabled(getProject(), enabled);
                if (enabled) startBridge();
                final var requests = new CopyOnWriteArrayList<JsonObject>();
                final RequestListener listener = json -> {
                    final var request = JsonParser.parseString(json).getAsJsonObject();
                    if (request.has("method")) requests.add(request);
                };
                das.addRequestListener(listener);
                try {
                    // Deliberately query the real declaration, outside any implementation action/POM lookup.
                    final var targets = DefinitionsScopedSearch.search(declaration).findAll();
                    final long legacyCount = requests.stream()
                        .filter(request -> "search.getTypeHierarchy".equals(request.get("method").getAsString())).count();
                    final long lspCount = requests.stream()
                        .filter(request -> "lsp.handle".equals(request.get("method").getAsString()))
                        .map(request -> request.getAsJsonObject("params").getAsJsonObject("lspMessage"))
                        .filter(message -> "textDocument/implementation".equals(message.get("method").getAsString())).count();
                    final String routing = "LSP enabled=" + enabled + ", implementation requests=" + lspCount +
                        ", legacy hierarchy requests=" + legacyCount;
                    assertEquals(routing + ": direct declaration search must retain its implementor", 1, targets.size());
                    final var target = targets.iterator().next();
                    assertEquals(routing, "Concrete", ((PsiNamedElement) target).getName());
                    assertEquals(routing, file.getVirtualFile(), target.getContainingFile().getVirtualFile());
                    assertEquals(routing, file.getText().indexOf("Concrete"), target.getTextOffset());
                    if (enabled) {
                        // The existing legacy searcher may reuse the immediately preceding query's weak cache.
                        assertTrue(routing, legacyCount == 0L || legacyCount == 1L);
                    } else {
                        assertEquals(routing, 1L, legacyCount);
                    }
                    assertEquals(routing, 0L, lspCount);
                } finally {
                    das.removeRequestListener(listener);
                }
            }
        } finally {
            DartConfigurable.setExperimentalLspFeaturesEnabled(getProject(), previous);
        }
    }

    private GotoTargetHandler.GotoData doTestInner(int expectedLength) {
        final var action = ActionManager.getInstance().getAction(IdeActions.ACTION_GOTO_IMPLEMENTATION);
        final var context = SimpleDataContext.builder()
            .add(CommonDataKeys.PROJECT, getProject())
            .add(CommonDataKeys.EDITOR, myFixture.getEditor())
            .add(CommonDataKeys.PSI_FILE, myFixture.getFile()).build();
        final var event = AnActionEvent.createFromAnAction(action, null, "test", context);
        final Ref<GotoTargetHandler.GotoData> result = Ref.create();
        ActionUtil.performDumbAwareWithCallbacks(action, event, () ->
            result.set(CodeInsightTestUtil.gotoImplementation(myFixture.getEditor(), myFixture.getFile())));
        final GotoTargetHandler.GotoData data = result.get();
        assertNotNull("LSP enabled=" + DartConfigurable.isExperimentalLspFeaturesEnabled(getProject()) + ": " + myFixture.getFile(), data);
        assertEquals("LSP enabled=" + DartConfigurable.isExperimentalLspFeaturesEnabled(getProject()), expectedLength, data.targets.length);
        return data;
    }

    public void testGti1() {
        doTest(2);
    }

    public void testGti2() {
        doTest(1);
    }

    public void testGti3() {
        doTest(2);
    }

    public void testGti4() {
        doTest(1);
    }

    public void testMixin1() {
        doTest(1);
    }

    public void testOperator() {
        doTest(3);
    }

    // See: https://github.com/flutter/dart-intellij-third-party/issues/86
    public void ignore_testIterableSubclasses() throws Throwable {
        myFixture.configureByText("foo.dart", "Iterable i;");
        myFixture.doHighlighting();
        final DartSdk sdk = DartSdk.getDartSdk(getProject());
        assertNotNull(sdk);

        final GotoTargetHandler.GotoData data = CodeInsightTestUtil.gotoImplementation(myFixture.getEditor(), myFixture.getFile());
        final List<String> actual = ContainerUtil.map(data.targets,
                psiElement -> psiElement instanceof PsiNamedElement
                        ? ((PsiNamedElement) psiElement).getName()
                        : psiElement.toString());

        assertContainsElements(actual, "UnmodifiableListView", "ListBase", "Set", "_SplayTreeValueIterable", "LinkedHashSet", "Runes", "List");
    }
}
