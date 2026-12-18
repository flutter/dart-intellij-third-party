// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.ide.template.postfix;

import junit.framework.TestCase;

/**
 * Checks the analytics ids of the postfix templates. (The events themselves are checked against a real analysis server, in
 * {@code com.jetbrains.dart.analysisServer.DartPostfixTemplateAnalyticsTest}.)
 */
public class DartPostfixTemplateIdTest extends TestCase {

  public void testAnalyticsIdFor() {
    assertEquals("Dart.postfixTemplate.if", DartRemotePostfixTemplate.analyticsIdFor(".if"));
    assertEquals("Dart.postfixTemplate.tryon", DartRemotePostfixTemplate.analyticsIdFor(".tryon"));
    // The "!" template, which has no name of its own.
    assertEquals("Dart.postfixTemplate.bang", DartRemotePostfixTemplate.analyticsIdFor("!"));
  }

  public void testAKeyThatIsNotInTheListIsNeverReportedAsItIs() {
    // The keys come from the server.
    for (String key : new String[]{".somethingNew", ".bang", "if", ".!", "!x", "..if", ".", ""}) {
      assertEquals(key, "Dart.postfixTemplate.other", DartRemotePostfixTemplate.analyticsIdFor(key));
    }
  }
}
