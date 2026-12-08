// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.lang.dart.ide.completion;

import com.intellij.codeInsight.completion.CompletionContributor;
import com.intellij.codeInsight.completion.CompletionContributorEP;
import com.intellij.codeInsight.completion.CompletionParameters;
import com.intellij.codeInsight.completion.CompletionResultSet;
import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementBuilder;
import com.intellij.codeInsight.lookup.LookupEx;
import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.openapi.extensions.DefaultPluginDescriptor;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.lang.dart.DartCodeInsightFixtureTestCase;
import com.jetbrains.lang.dart.DartLanguage;
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService;
import com.jetbrains.lang.dart.sdk.DartConfigurable;
import com.jetbrains.lang.dart.sdk.DartSdk;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Field;

/**
 * Tests for {@link DartPsiCompletionContributor#beforeCompletion}: accepting an LSP completion item with {@code Tab}
 * ({@link Lookup#REPLACE_SELECT_CHAR}) must not delete enclosing delimiters.
 * <p>
 * Every fixture here fails if {@link DartPsiCompletionContributor} is not registered. The URI and incomplete-reference
 * ({@code PsiErrorElement}) branches keep the legacy behavior and are covered in DAS mode by
 * {@code DartServerCompletionTest} (e.g. {@code testDoNotEatAwaitOnTab}); with LSP completion the platform default
 * already produces the expected result for them.
 */
public class DartPsiCompletionContributorTest extends DartCodeInsightFixtureTestCase {

  public void testDoNotEatNewExpressionParenOnTab() throws Exception {
    doTabCompletionTest(
      """
        main() {
          var o;
          new DateTime.fromMicrosecondsSinceEpoch(o.<caret>);
        }""",
      "hashCode",
      """
        main() {
          var o;
          new DateTime.fromMicrosecondsSinceEpoch(o.hashCode<caret>);
        }"""
    );
  }

  public void testDoNotEatParenthesizedExpressionParenOnTab() throws Exception {
    doTabCompletionTest(
      """
        main() {
          var o;
          var x = (o.<caret>);
        }""",
      "hashCode",
      """
        main() {
          var o;
          var x = (o.hashCode<caret>);
        }"""
    );
  }

  public void testDoNotEatListBracketOnTab() throws Exception {
    doTabCompletionTest(
      """
        main() {
          return [
            Container(color: Colors.<caret>)
          ];
        }""",
      "red",
      """
        main() {
          return [
            Container(color: Colors.red<caret>)
          ];
        }"""
    );
  }

  public void testDoNotEatSetOrMapBraceOnTab() throws Exception {
    doTabCompletionTest(
      """
        main() {
          return {
            'a': Container(color: Colors.<caret>)
          };
        }""",
      "red",
      """
        main() {
          return {
            'a': Container(color: Colors.red<caret>)
          };
        }"""
    );
  }

  public void testDoNotEatClosureBraceOnTab() throws Exception {
    doTabCompletionTest(
      "Function get goo => (() {int.<caret>});",
      "parse",
      "Function get goo => (() {int.parse<caret>});"
    );
  }

  private void doTabCompletionTest(@NotNull String beforeText,
                                   @NotNull String itemToSelect,
                                   @NotNull String expectedAfterText) throws Exception {
    DartSdk sdk = DartSdk.getDartSdk(getProject());
    assertNotNull(sdk);
    Field versionField = DartSdk.class.getDeclaredField("myVersion");
    versionField.setAccessible(true);
    String originalVersion = sdk.getVersion();

    try {
      versionField.set(sdk, "3.15.0");
      DartConfigurable.setExperimentalLspFeaturesEnabled(getProject(), true);
      assertTrue(DartAnalysisServerService.isLspCompletionEnabled(getProject()));

      CompletionContributorEP ep = new CompletionContributorEP(
        DartLanguage.INSTANCE.getID(),
        StubLookupCompletionContributor.class.getName(),
        new DefaultPluginDescriptor("test")
      );
      CompletionContributor.EP.getPoint().registerExtension(ep, getTestRootDisposable());

      myFixture.configureByText("test.dart", beforeText);
      myFixture.complete(CompletionType.BASIC);

      LookupEx activeLookup = LookupManager.getActiveLookup(myFixture.getEditor());
      assertNotNull("Expected active lookup popup", activeLookup);
      LookupElement target = ContainerUtil.find(activeLookup.getItems(), item -> itemToSelect.equals(item.getLookupString()));
      assertNotNull("Expected '" + itemToSelect + "' in lookup items", target);

      activeLookup.setCurrentItem(target);
      myFixture.finishLookup(Lookup.REPLACE_SELECT_CHAR);
      myFixture.checkResult(expectedAfterText);
    }
    finally {
      DartConfigurable.setExperimentalLspFeaturesEnabled(getProject(), false);
      versionField.set(sdk, originalVersion);
    }
  }

  public static final class StubLookupCompletionContributor extends CompletionContributor {
    @Override
    public void fillCompletionVariants(@NotNull CompletionParameters parameters, @NotNull CompletionResultSet result) {
      result.addElement(LookupElementBuilder.create("hashCode"));
      result.addElement(LookupElementBuilder.create("runtimeType"));
      result.addElement(LookupElementBuilder.create("red"));
      result.addElement(LookupElementBuilder.create("parse"));
      result.addElement(LookupElementBuilder.create("fooBar"));
      result.addElement(LookupElementBuilder.create("fooOther"));
      result.addElement(LookupElementBuilder.create("package:foo/bar.dart"));
      result.addElement(LookupElementBuilder.create("package:foo/baz.dart"));
    }
  }
}
