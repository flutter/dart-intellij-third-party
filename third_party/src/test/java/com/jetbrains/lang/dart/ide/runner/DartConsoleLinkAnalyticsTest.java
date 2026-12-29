// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.runner;

import com.intellij.execution.filters.Filter;
import com.intellij.execution.filters.HyperlinkInfo;
import com.intellij.execution.filters.OpenFileHyperlinkInfo;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Checks the analytics events sent when the file links that the Dart console filters add are followed.
 */
public class DartConsoleLinkAnalyticsTest extends BasePlatformTestCase {

  public void testAFileUrlLinkReportsAndOpensTheFile() throws IOException {
    final VirtualFile file = localFile("bin/main.dart");
    final String line = "#0      main (file://" + (file.getPath().startsWith("/") ? "" : "/") + file.getPath() + ":1:1)";

    final HyperlinkInfo link = linkFor(new DartConsoleFilter(getProject()), line);

    assertLinkEvent(follow(link));
    // The link still does its job.
    assertOpens(file);
  }

  public void testAPackageUrlLinkReports() {
    myFixture.addFileToProject("pubspec.yaml", "name: my_project\n");
    final VirtualFile file = myFixture.addFileToProject("lib/foo.dart", "void foo() {}\n").getVirtualFile();

    final HyperlinkInfo link = linkFor(new DartConsoleFilter(getProject()), "#1      foo (package:my_project/foo.dart:1:1)");

    assertLinkEvent(follow(link));
    assertOpens(file);
  }

  public void testALinkWithNoPositionReports() {
    myFixture.addFileToProject("pubspec.yaml", "name: my_project\n");
    final VirtualFile file = myFixture.addFileToProject("lib/foo.dart", "void foo() {}\n").getVirtualFile();

    // No line or column follows the reference.
    final HyperlinkInfo link = linkFor(new DartConsoleFilter(getProject()), "Unhandled exception in 'package:my_project/foo.dart'");

    assertLinkEvent(follow(link));
    assertOpens(file);
  }

  public void testTheVmServiceLinkIsNotAFileLink() {
    // The form of the URL that the filter links. (Not followed here: that opens a browser.)
    final HyperlinkInfo link =
      linkFor(new DartConsoleFilter(getProject()), DartConsoleFilter.DART_VM_LISTENING_ON + "http://127.0.0.1:8181");

    // Only the file links report.
    assertFalse(link instanceof OpenFileHyperlinkInfo);
  }

  public void testARelativePathLinkReports() throws IOException {
    final VirtualFile file = localFile("test/my_test.dart");
    final String baseDir = file.getParent().getParent().getPath();

    final HyperlinkInfo link = linkFor(new DartRelativePathsConsoleFilter(getProject(), baseDir), "test/my_test.dart 1:1  main");

    assertLinkEvent(follow(link));
    assertOpens(file);
  }

  /** The link that {@code filter} adds to {@code line}. */
  private static @NotNull HyperlinkInfo linkFor(@NotNull Filter filter, @NotNull String line) {
    final Filter.Result result = filter.applyFilter(line, line.length());
    assertNotNull("The filter added no link to: " + line, result);
    final HyperlinkInfo link = result.getFirstHyperlinkInfo();
    assertNotNull("The filter added no link to: " + line, link);
    return link;
  }

  /** Follows {@code link}, as a click on it does, and returns the analytics events reported meanwhile. */
  private @NotNull List<AnalyticsData> follow(@NotNull HyperlinkInfo link) {
    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(events::add, () -> link.navigate(getProject()));
    return events;
  }

  private void assertLinkEvent(@NotNull List<AnalyticsData> events) {
    final AnalyticsData event = assertOneElement(events);
    assertEquals(DartConsoleLinks.OPEN_FILE_ID, event.getId());
    assertEquals("action", event.getData().get("type"));
    assertEquals(DartConsoleLinks.PLACE, event.getData().get("place"));
    // Nothing else: not the path, or the line of output.
    assertEquals(Set.of("id", "type", "place"), event.getData().keySet());
    assertSame(getProject(), event.getProject());
  }

  private void assertOpens(@NotNull VirtualFile file) {
    PlatformTestUtil.waitWithEventsDispatching(
      "The file wasn't opened", () -> FileEditorManager.getInstance(getProject()).isFileOpen(file), 10);
  }

  /** An (empty) file on the local file system, at {@code relativePath} under a directory of its own. */
  private static @NotNull VirtualFile localFile(@NotNull String relativePath) throws IOException {
    // Under the test's temp directory, which is deleted when the test ends.
    final File dir = FileUtil.createTempDirectory("dart_console_links", null);
    final File ioFile = new File(dir, relativePath);
    FileUtil.writeToFile(ioFile, "");
    final VirtualFile file = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(ioFile);
    assertNotNull(file);
    return file;
  }
}
