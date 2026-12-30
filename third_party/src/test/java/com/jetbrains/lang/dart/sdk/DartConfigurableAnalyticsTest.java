// Copyright 2026 The Chromium Authors. All rights reserved.
// Use of this source code is governed by a BSD-style license that can be found in the LICENSE file.
package com.jetbrains.lang.dart.sdk;

import com.jetbrains.lang.dart.DartCodeInsightFixtureTestCase;
import com.jetbrains.lang.dart.analytics.Analytics;
import com.jetbrains.lang.dart.analytics.AnalyticsData;
import com.jetbrains.lang.dart.analytics.SettingsChangeData;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class DartConfigurableAnalyticsTest extends DartCodeInsightFixtureTestCase {

  public void testOptOutIsReported() {
    final AnalyticsData event = assertSingleEvent(record(true, true, false));
    assertEquals(Boolean.FALSE, event.getData().get("enabled"));
  }

  public void testOptInIsReported() {
    final AnalyticsData event = assertSingleEvent(record(true, false, true));
    assertEquals(Boolean.TRUE, event.getData().get("enabled"));
  }

  public void testUnchangedValueIsNotReported() {
    assertEmpty(record(true, true, true));
    assertEmpty(record(true, false, false));
  }

  public void testNothingReportedWhenDartSupportDisabled() {
    assertEmpty(record(false, true, false));
    assertEmpty(record(false, false, true));
  }

  public void testSdkUpdateCheckChangeIsReportedWithTheNewOption() {
    assertEquals(Map.of("type", "settings_change", "id", "sdk_update_check", "sdkUpdateCheck", "off"),
                 sdkUpdateCheckChange(DartSdkUpdateOption.Stable, DartSdkUpdateOption.DoNotCheck));
    assertEquals(Map.of("type", "settings_change", "id", "sdk_update_check", "sdkUpdateCheck", "stable"),
                 sdkUpdateCheckChange(DartSdkUpdateOption.DoNotCheck, DartSdkUpdateOption.Stable));
    assertEquals(Map.of("type", "settings_change", "id", "sdk_update_check", "sdkUpdateCheck", "stable_and_dev"),
                 sdkUpdateCheckChange(DartSdkUpdateOption.Stable, DartSdkUpdateOption.StableAndDev));
  }

  public void testUnchangedSdkUpdateCheckIsNotReported() {
    for (final DartSdkUpdateOption option : DartSdkUpdateOption.values()) {
      final List<AnalyticsData> events = new ArrayList<>();
      Analytics.withReportObserver(events::add, () -> DartConfigurable.reportSdkUpdateCheckChange(getProject(), option, option));
      assertEmpty(events);
    }
  }

  public void testWebdevPortChangeIsReportedWithoutThePort() {
    final int custom = DartConfigurable.WEBDEV_PORT_DEFAULT + 1;
    // Exact maps: the port isn't in them.
    assertEquals(Map.of("type", "settings_change", "id", "webdev_port", "customWebdevPort", true),
                 webdevPortChange(DartConfigurable.WEBDEV_PORT_DEFAULT, custom));
    assertEquals(Map.of("type", "settings_change", "id", "webdev_port", "customWebdevPort", false),
                 webdevPortChange(custom, DartConfigurable.WEBDEV_PORT_DEFAULT));
    assertEquals(Map.of("type", "settings_change", "id", "webdev_port", "customWebdevPort", true),
                 webdevPortChange(custom, custom + 1));
  }

  public void testUnchangedWebdevPortIsNotReported() {
    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(events::add, () -> {
      DartConfigurable.reportWebdevPortChange(getProject(), DartConfigurable.WEBDEV_PORT_DEFAULT, DartConfigurable.WEBDEV_PORT_DEFAULT);
      DartConfigurable.reportWebdevPortChange(getProject(), 8080, 8080);
    });
    assertEmpty(events);
  }

  private Map<String, Object> sdkUpdateCheckChange(DartSdkUpdateOption previous, DartSdkUpdateOption current) {
    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(events::add, () -> DartConfigurable.reportSdkUpdateCheckChange(getProject(), previous, current));
    return settingsChangeData(events);
  }

  private Map<String, Object> webdevPortChange(int previousPort, int port) {
    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(events::add, () -> DartConfigurable.reportWebdevPortChange(getProject(), previousPort, port));
    return settingsChangeData(events);
  }

  private Map<String, Object> settingsChangeData(List<AnalyticsData> events) {
    final AnalyticsData event = assertOneElement(events);
    assertInstanceOf(event, SettingsChangeData.class);
    assertSame(getProject(), event.getProject());
    return event.getData();
  }

  private List<AnalyticsData> record(boolean dartSupportEnabled, boolean previouslyEnabled, boolean enabled) {
    final List<AnalyticsData> events = new ArrayList<>();
    Analytics.withReportObserver(events::add, () -> DartConfigurable.reportExperimentalLspFeaturesChange(
      getProject(), dartSupportEnabled, previouslyEnabled, enabled));
    return events;
  }

  private AnalyticsData assertSingleEvent(List<AnalyticsData> events) {
    final AnalyticsData event = assertOneElement(events);
    assertInstanceOf(event, SettingsChangeData.class);
    assertEquals(DartConfigurable.EXPERIMENTAL_LSP_FEATURES_SETTING_ID, event.getId());
    assertSame(getProject(), event.getProject());

    final Map<String, Object> data = event.getData();
    assertEquals("settings_change", data.get("type"));
    assertEquals(DartConfigurable.EXPERIMENTAL_LSP_FEATURES_SETTING_ID, data.get("id"));

    final DartSdk sdk = DartSdk.getDartSdk(getProject());
    assertNotNull(sdk);
    assertEquals(sdk.getVersion(), data.get("sdkVersion"));
    return event;
  }
}
