/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */

package com.jetbrains.lang.dart

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.xdebugger.breakpoints.XBreakpointType
import com.jetbrains.lang.dart.ide.runner.DartExceptionBreakpointType
import com.jetbrains.lang.dart.ide.runner.DartLineBreakpointType
import org.w3c.dom.Document
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Verifies required platform module `<depends>` declarations in `META-INF/plugin.xml` and that
 * registered debugger breakpoint extensions instantiate cleanly.
 *
 * Starting in IntelliJ Platform 2026.3 (build 263), core modules such as `intellij.platform.debugger`
 * and `intellij.spellchecker` run in isolated classloaders. Declaring `com.intellij.modules.xdebugger`
 * explicitly wires the debugger modules, and declaring `com.intellij.modules.platform` and
 * `com.intellij.modules.lang` declares core language support and enables the 2026.3 compatibility
 * shim for extracted core modules such as `intellij.spellchecker`.
 */
class DartPluginDescriptorTest : BasePlatformTestCase() {

  fun testRequiredPlatformModuleDependenciesDeclared() {
    val doc = loadDartPluginXml()
    val required = requiredDepends(doc)
    val uniqueRequired = required.toSet()
    assertEquals("Duplicate required <depends> entries in plugin.xml: $required", uniqueRequired.size, required.size)

    assertExtensionRequiresDepends(doc, uniqueRequired, "xdebugger.", "com.intellij.modules.xdebugger")
    assertExtensionRequiresDepends(doc, uniqueRequired, "lang.", "com.intellij.modules.platform", "com.intellij.modules.lang")
    // In 2026.3 (263), intellij.spellchecker exposes its own com.intellij.modules.spellchecker
    // alias, and declaring platform/lang enables the platform compatibility shim that wires it in.
    assertExtensionRequiresDepends(doc, uniqueRequired, "spellchecker.", "com.intellij.modules.platform", "com.intellij.modules.lang")
    assertExtensionRequiresDepends(doc, uniqueRequired, "xml.", "com.intellij.modules.xml")
  }

  fun testDebuggerBreakpointTypesRegistered() {
    val lineBreakpointType = requireNotNull(
      XBreakpointType.EXTENSION_POINT_NAME.findExtension(DartLineBreakpointType::class.java)
    ) { "DartLineBreakpointType must be registered in xdebugger.breakpointType" }
    val exceptionBreakpointType = requireNotNull(
      XBreakpointType.EXTENSION_POINT_NAME.findExtension(DartExceptionBreakpointType::class.java)
    ) { "DartExceptionBreakpointType must be registered in xdebugger.breakpointType" }

    assertEquals("Dart", lineBreakpointType.id)
    assertEquals("dart-exception", exceptionBreakpointType.id)

    val dartFile = myFixture.addFileToProject("sample.dart", "void main() {}\n").virtualFile
    val textFile = myFixture.addFileToProject("notes.txt", "hello\n").virtualFile
    assertTrue("Expected line breakpoint allowed in .dart file", lineBreakpointType.canPutAt(dartFile, 0, project))
    assertFalse("Expected line breakpoint disallowed in .txt file", lineBreakpointType.canPutAt(textFile, 0, project))
  }

  private fun assertExtensionRequiresDepends(
    doc: Document,
    uniqueRequired: Set<String>,
    extensionPrefix: String,
    vararg moduleIds: String,
  ) {
    assertTrue(
      "Expected at least one <$extensionPrefix*> extension in plugin.xml",
      countExtensions(doc, extensionPrefix) > 0,
    )
    for (moduleId in moduleIds) {
      assertTrue(
        "plugin.xml registers <$extensionPrefix*> extensions and must declare required <depends>$moduleId</depends>",
        moduleId in uniqueRequired,
      )
    }
  }

  private fun loadDartPluginXml(): Document {
    val factory = DocumentBuilderFactory.newInstance()
    factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
    val builder = factory.newDocumentBuilder()
    val resources = javaClass.classLoader.getResources("META-INF/plugin.xml")
    while (resources.hasMoreElements()) {
      resources.nextElement().openStream().use { stream ->
        val candidate = builder.parse(stream)
        val pluginId = childElements(candidate.documentElement, "id").firstOrNull()?.textContent?.trim()
        if (pluginId == "Dart") {
          return candidate
        }
      }
    }
    error("Dart META-INF/plugin.xml not found on test classpath")
  }

  private fun requiredDepends(doc: Document): List<String> =
    childElements(doc.documentElement, "depends")
      .filterNot { it.getAttribute("optional").trim().equals("true", ignoreCase = true) }
      .map { it.textContent.trim() }

  private fun countExtensions(doc: Document, tagPrefix: String): Int =
    childElements(doc.documentElement, "extensions")
      .filter { it.getAttribute("defaultExtensionNs") == "com.intellij" }
      .sumOf { block -> childElements(block).count { it.tagName.startsWith(tagPrefix) } }

  private fun childElements(parent: Element, tagName: String? = null): List<Element> {
    val children = parent.childNodes
    val result = mutableListOf<Element>()
    for (i in 0 until children.length) {
      val node = children.item(i)
      if (node is Element && (tagName == null || node.tagName == tagName)) {
        result.add(node)
      }
    }
    return result
  }
}
