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

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.dart.server.RequestListener;
import com.google.dart.server.ResponseListener;
import com.intellij.psi.search.searches.DefinitionsScopedSearch;
import com.intellij.psi.util.PsiTreeUtil;
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService;
import com.jetbrains.lang.dart.lsp.DartLspServerDescriptor;
import com.jetbrains.lang.dart.lsp.DartBridgeLspServerManager;
import com.jetbrains.lang.dart.lsp.DartLspServerSupportProvider;
import com.jetbrains.lang.dart.psi.DartClass;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import com.intellij.codeInsight.navigation.GotoTargetHandler;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionUiKind;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.dartlsp.api.LspServer;
import com.intellij.platform.dartlsp.api.LspServerManager;
import com.intellij.platform.dartlsp.api.LspServerManagerListener;
import com.jetbrains.lang.dart.sdk.DartConfigurable;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiNamedElement;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.RunAll;
import com.intellij.testFramework.fixtures.CodeInsightFixtureTestCase;
import com.intellij.testFramework.fixtures.CodeInsightTestUtil;
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl;
import com.intellij.testFramework.fixtures.impl.TempDirTestFixtureImpl;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.lang.dart.sdk.DartSdk;
import com.jetbrains.lang.dart.util.DartTestUtils;
import com.jetbrains.lang.dart.DartFileListener;

import java.nio.file.Path;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

public class DartGotoImplementationTest extends CodeInsightFixtureTestCase {
    private DartBridgeLspServerManager bridge;
    private TempDirTestFixtureImpl dependencyFixture;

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
        }, super::tearDown, () -> {
            if (dependencyFixture != null) dependencyFixture.tearDown();
        }).run();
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
                sendTextToServerAndHighlight();
                if (enabled) {
                    startBridge();
                }
                doTestInner(expectedLength);
            }
        } finally {
            DartConfigurable.setExperimentalLspFeaturesEnabled(getProject(), previous);
        }
    }

    /**
     * Makes sure that the server knows the text of the file that was just configured.
     * <p>
     * The fixture writes the file to disk twice: first with the caret marker, then without it. A server that
     * reads the file in between answers from the wrong text until its file watcher reports the second write.
     * Editing the document makes the plugin send the text to the server, as it does when a user edits a file.
     */
    private void sendTextToServerAndHighlight() {
        final var document = myFixture.getEditor().getDocument();
        WriteCommandAction.runWriteCommandAction(getProject(), () -> {
            document.insertString(0, " ");
            document.deleteString(0, 1);
        });
        PsiDocumentManager.getInstance(getProject()).commitDocument(document);
        // Configuring the same file again would conflict with an unsaved document.
        FileDocumentManager.getInstance().saveDocument(document);
        DartAnalysisServerService.getInstance(getProject()).updateFilesContent();
        myFixture.doHighlighting();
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
            sendTextToServerAndHighlight();
            final var reference = myFixture.getFile().findReferenceAt(myFixture.getCaretOffset());
            assertNotNull(reference);
            assertNull("DartResolver is bypassed when LSP navigation is enabled", reference.resolve());
            startBridge();
            doTestInner(1);
        } finally {
            DartConfigurable.setExperimentalLspFeaturesEnabled(getProject(), previous);
        }
    }

    public void testOffersNavigableSdkImplementationOutsideLibraryRoots() {
        final boolean previous = DartConfigurable.isExperimentalLspFeaturesEnabled(getProject());
        try {
            DartConfigurable.setExperimentalLspFeaturesEnabled(getProject(), true);
            final var source = myFixture.configureByText("sdk_implementation.dart", """
                import 'dart:collection';
                int count(Li<caret>stBase<int> items) => items.length;
                """);
            sendTextToServerAndHighlight();
            final var sdk = DartSdk.getDartSdk(getProject());
            assertNotNull(sdk);
            final var sdkFile = LocalFileSystem.getInstance().findFileByNioFile(
                Path.of(sdk.getHomePath(), "lib", "internal", "internal.dart"));
            assertNotNull("The SDK must contain the CodeUnits source file", sdkFile);
            final var document = FileDocumentManager.getInstance().getDocument(sdkFile);
            assertNotNull(document);
            final int declaration = document.getText().indexOf("class CodeUnits");
            assertTrue("The SDK must define CodeUnits", declaration >= 0);
            final int offset = declaration + "class ".length();
            final int line = document.getLineNumber(offset);
            final int column = offset - document.getLineStartOffset(line);
            final var descriptor = new DartLspServerDescriptor(getProject());
            final var sourceUri = descriptor.getFileUri(source.getVirtualFile());
            startBridge();

            final var das = DartAnalysisServerService.getInstance(getProject());
            final var requests = new CopyOnWriteArrayList<JsonObject>();
            final var responses = new ConcurrentHashMap<String, JsonObject>();
            final RequestListener requestListener = json -> {
                final var request = JsonParser.parseString(json).getAsJsonObject();
                if (request.has("method")) requests.add(request);
            };
            final ResponseListener responseListener = json -> {
                final var response = JsonParser.parseString(json).getAsJsonObject();
                if (response.has("id")) responses.put(response.get("id").getAsString(), response);
            };
            das.addRequestListener(requestListener);
            das.addResponseListener(responseListener);
            try {
                final var data = collectImplementationTargets();
                boolean sawCodeUnits = false;
                for (final var request : requests) {
                    final var method = request.get("method").getAsString();
                    assertFalse("No legacy hierarchy fallback", "search.getTypeHierarchy".equals(method));
                    if (!"lsp.handle".equals(method)) continue;
                    final var inner = request.getAsJsonObject("params").getAsJsonObject("lspMessage");
                    if (!"textDocument/implementation".equals(inner.get("method").getAsString())) continue;
                    final var params = inner.getAsJsonObject("params");
                    assertEquals(sourceUri, params.getAsJsonObject("textDocument").get("uri").getAsString());
                    assertEquals(1, params.getAsJsonObject("position").get("line").getAsInt());
                    assertEquals("int count(Li".length(), params.getAsJsonObject("position").get("character").getAsInt());
                    final var response = responses.get(request.get("id").getAsString());
                    // The server can drop a search without a reply. The bridge then sends it again with a new id.
                    if (response == null) continue;
                    final var reply = response.getAsJsonObject("result").getAsJsonObject("lspResponse");
                    assertEquals(inner.get("id"), reply.get("id"));
                    for (final var location : reply.getAsJsonArray("result")) {
                        final var item = location.getAsJsonObject();
                        if (!sdkFile.equals(descriptor.findFileByUri(item.get("uri").getAsString()))) continue;
                        final var start = item.getAsJsonObject("range").getAsJsonObject("start");
                        sawCodeUnits |= start.get("line").getAsInt() == line && start.get("character").getAsInt() == column;
                    }
                }
                assertTrue("Dart returned CodeUnits at its SDK declaration", sawCodeUnits);
                final var candidate = Arrays.stream(data.targets)
                    .filter(target -> sdkFile.equals(target.getContainingFile().getVirtualFile()) && target.getTextOffset() == offset)
                    .findFirst().orElse(null);
                assertNotNull("Go to Implementation must offer the CodeUnits destination returned by Dart", candidate);
                final var navigation = new OpenFileDescriptor(getProject(), candidate.getContainingFile().getVirtualFile(),
                    candidate.getTextOffset());
                final var editor = FileEditorManager.getInstance(getProject()).openTextEditor(navigation, true);
                assertNotNull("The SDK destination must open in the editor", editor);
                assertEquals(offset, editor.getCaretModel().getOffset());
            } finally {
                das.removeResponseListener(responseListener);
                das.removeRequestListener(requestListener);
                NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
            }
        } finally {
            DartConfigurable.setExperimentalLspFeaturesEnabled(getProject(), previous);
        }
    }

    public void testNavigatesToImplementationInExternalPathDependency() throws Exception {
        final boolean previous = DartConfigurable.isExperimentalLspFeaturesEnabled(getProject());
        try {
            DartConfigurable.setExperimentalLspFeaturesEnabled(getProject(), true);
            dependencyFixture = new TempDirTestFixtureImpl();
            dependencyFixture.setUp();
            dependencyFixture.createFile("scope_dependency/pubspec.yaml", "name: scope_dependency\n");
            final String dependencyText = """
                abstract class Worker {
                  void work();
                }
                class ConcreteWorker implements Worker {
                  @override
                  void work() {}
                }
                """;
            final var dependency = dependencyFixture.createFile("scope_dependency/lib/worker.dart", dependencyText);
            final var dependencyRoot = Path.of(dependencyFixture.getTempDirPath(), "scope_dependency");
            myFixture.addFileToProject("pubspec.yaml", "name: scope_probe\ndependencies:\n  scope_dependency:\n    path: " +
                new JsonPrimitive(dependencyRoot.toString().replace('\\', '/')) + "\n");
            // The package config is the offline equivalent of `dart pub get` for this path dependency.
            final var packageEntry = new JsonObject();
            packageEntry.addProperty("name", "scope_dependency");
            packageEntry.addProperty("rootUri", dependencyRoot.toUri().toString());
            packageEntry.addProperty("packageUri", "lib/");
            packageEntry.addProperty("languageVersion", "3.0");
            final var packages = new JsonArray();
            packages.add(packageEntry);
            final var config = new JsonObject();
            config.addProperty("configVersion", 2);
            config.add("packages", packages);
            myFixture.addFileToProject(".dart_tool/package_config.json", config.toString());
            DartFileListener.scheduleDartPackageRootsUpdate(getProject());
            final var fileIndex = ProjectFileIndex.getInstance(getProject());
            PlatformTestUtil.waitWithEventsDispatching("Path dependency is registered as a Dart library",
                () -> ReadAction.compute(() -> fileIndex.isInLibrary(dependency)), 20);
            IndexingTestUtil.waitUntilIndexesAreReady(getProject());
            assertFalse("The package must remain outside project content", fileIndex.isInContent(dependency));

            final var source = myFixture.configureByText("main.dart", """
                import 'package:scope_dependency/worker.dart';
                void invoke(Worker worker) { worker.wo<caret>rk(); }
                void main() => invoke(ConcreteWorker());
                """);
            sendTextToServerAndHighlight();
            final var reference = source.findReferenceAt(myFixture.getCaretOffset());
            assertNotNull(reference);
            assertNull("DartResolver is bypassed when LSP navigation is enabled", reference.resolve());
            final var sourceUri = new DartLspServerDescriptor(getProject()).getFileUri(source.getVirtualFile());
            final int sourceColumn = myFixture.getCaretOffset() - myFixture.getEditor().getDocument().getLineStartOffset(1);
            startBridge();

            final var das = DartAnalysisServerService.getInstance(getProject());
            final var requests = new CopyOnWriteArrayList<JsonObject>();
            final RequestListener listener = json -> {
                final var request = JsonParser.parseString(json).getAsJsonObject();
                if (request.has("method")) requests.add(request);
            };
            das.addRequestListener(listener);
            try {
                final var fileEditorManager = FileEditorManager.getInstance(getProject());
                final int expectedOffset = dependencyText.indexOf("work() {}");
                myFixture.performEditorAction(IdeActions.ACTION_GOTO_IMPLEMENTATION);
                PlatformTestUtil.waitWithEventsDispatching("Navigate to the concrete method in the path dependency",
                    () -> Arrays.asList(fileEditorManager.getSelectedFiles()).contains(dependency) &&
                        fileEditorManager.getSelectedTextEditor() != null &&
                        fileEditorManager.getSelectedTextEditor().getCaretModel().getOffset() == expectedOffset, 10);

                final var implementationRequests = requests.stream()
                    .filter(request -> "lsp.handle".equals(request.get("method").getAsString()))
                    .map(request -> request.getAsJsonObject("params").getAsJsonObject("lspMessage"))
                    .filter(message -> "textDocument/implementation".equals(message.get("method").getAsString()))
                    .toList();
                assertFalse("The action must ask Dart for implementations", implementationRequests.isEmpty());
                for (final var request : implementationRequests) {
                    final var params = request.getAsJsonObject("params");
                    assertEquals(sourceUri, params.getAsJsonObject("textDocument").get("uri").getAsString());
                    assertEquals(1, params.getAsJsonObject("position").get("line").getAsInt());
                    assertEquals(sourceColumn, params.getAsJsonObject("position").get("character").getAsInt());
                }
                assertFalse("The LSP action must not use the legacy hierarchy", requests.stream()
                    .anyMatch(request -> "search.getTypeHierarchy".equals(request.get("method").getAsString())));
            } finally {
                das.removeRequestListener(listener);
                // Opening a different file queues LSP document sync. Finish it before stopping the bridge.
                NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
            }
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
            sendTextToServerAndHighlight();
            final var reference = file.findReferenceAt(myFixture.getCaretOffset() - 1);
            assertNotNull(reference);
            assertNull("DartResolver is bypassed when LSP navigation is enabled", reference.resolve());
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
                sendTextToServerAndHighlight();
                // At the identifier end, the caret itself is on whitespace; resolve the identifier to its left.
                final var reference = myFixture.getFile().findReferenceAt(myFixture.getCaretOffset() - 1);
                assertNotNull(reference);
                if (enabled) {
                    assertNull("DartResolver is bypassed when LSP navigation is enabled", reference.resolve());
                } else {
                    assertNotNull("The real Dart reference must resolve before the action", reference.resolve());
                }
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
            sendTextToServerAndHighlight();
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
        final var data = collectImplementationTargets();
        assertEquals("LSP enabled=" + DartConfigurable.isExperimentalLspFeaturesEnabled(getProject()), expectedLength, data.targets.length);
        return data;
    }

    private GotoTargetHandler.GotoData collectImplementationTargets() {
        final var action = ActionManager.getInstance().getAction(IdeActions.ACTION_GOTO_IMPLEMENTATION);
        final var context = SimpleDataContext.builder()
            .add(CommonDataKeys.PROJECT, getProject())
            .add(CommonDataKeys.EDITOR, myFixture.getEditor())
            .add(CommonDataKeys.PSI_FILE, myFixture.getFile()).build();
        final var event = AnActionEvent.createEvent(action, context, null, "test", ActionUiKind.NONE, null);
        final Ref<GotoTargetHandler.GotoData> result = Ref.create();
        ActionUtil.performDumbAwareWithCallbacks(action, event, () ->
            result.set(CodeInsightTestUtil.gotoImplementation(myFixture.getEditor(), myFixture.getFile())));
        final GotoTargetHandler.GotoData data = result.get();
        assertNotNull("LSP enabled=" + DartConfigurable.isExperimentalLspFeaturesEnabled(getProject()) + ": " + myFixture.getFile(), data);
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
