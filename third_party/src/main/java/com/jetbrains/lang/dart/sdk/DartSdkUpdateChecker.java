// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.lang.dart.sdk;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.ide.BrowserUtil;
import com.intellij.ide.util.PropertiesComponent;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.util.Couple;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.io.HttpRequests;
import com.jetbrains.lang.dart.DartBundle;
import com.jetbrains.lang.dart.DartSettingsAnalyticsService;
import com.jetbrains.lang.dart.analytics.AnalyticsConstants;
import com.jetbrains.lang.dart.flutter.FlutterUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import java.util.Objects;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class DartSdkUpdateChecker {
  public static final String SDK_STABLE_DOWNLOAD_URL = "https://dart.dev/redirects/sdk-download-stable";
  private static final String SDK_DEV_DOWNLOAD_URL = "https://dart.dev/redirects/sdk-download-dev";

  private static final String SDK_STABLE_UPDATE_CHECK_URL =
    "https://storage.googleapis.com/dart-archive/channels/stable/release/latest/VERSION";
  private static final String SDK_DEV_UPDATE_CHECK_URL = "https://storage.googleapis.com/dart-archive/channels/dev/release/latest/VERSION";

  @VisibleForTesting
  static final String DART_LAST_SDK_CHECK_KEY = "DART_LAST_SDK_CHECK_KEY";
  private static final long CHECK_INTERVAL = TimeUnit.DAYS.toMillis(1);
  private static final Object CHECK_LOCK = new Object();

  @VisibleForTesting
  static final String NOTIFICATION_GROUP_ID = "Dart SDK Update";
  @VisibleForTesting
  static final String NOTIFICATION_DISPLAY_ID = "dart.sdk.update.available";

  /** The analytics place of clicks on the actions of the "Dart SDK update available" notification. */
  @VisibleForTesting
  static final String PLACE = "DartSdkUpdateNotification";

  private static final Pattern SEMANTIC_VERSION_PATTERN = Pattern.compile("(\\d+\\.\\d+\\.\\d+)([0-9A-Za-z\\-+.]*)");

  public static void mayBeCheckForSdkUpdate(final @NotNull Project project) {
    mayBeCheckForSdkUpdate(project, DartSdk::getDartSdk, DartSdkUpdateChecker::getSdkUpdateInfo);
  }

  @VisibleForTesting
  static @Nullable Future<?> mayBeCheckForSdkUpdate(
    final @NotNull Project project,
    final @NotNull Function<? super Project, ? extends @Nullable DartSdk> sdkProvider,
    final @NotNull Function<? super DartSdkUpdateOption, ? extends @Nullable SdkUpdateInfo> updateInfoFetcher
  ) {
    if (Registry.is("dart.projects.without.pubspec", false)) return null;

    final DartSdkUpdateOption option = DartSdkUpdateOption.getDartSdkUpdateOption();
    if (option == DartSdkUpdateOption.DoNotCheck) return null;

    final long lastCheckedMillis = PropertiesComponent.getInstance().getLong(DART_LAST_SDK_CHECK_KEY, 0);
    if (System.currentTimeMillis() - lastCheckedMillis < CHECK_INTERVAL) return null;

    return ApplicationManager.getApplication().executeOnPooledThread(() -> {
      final DartSdk sdk = ApplicationManager.getApplication().runReadAction(
        (Computable<@Nullable DartSdk>)() -> project.isDisposed() ? null : sdkProvider.apply(project)
      );
      if (sdk == null) return;

      if (FlutterUtil.getFlutterRoot(sdk.getHomePath()) != null) return; // Dart SDK inside Flutter SDK is updated using another mechanism

      synchronized (CHECK_LOCK) {
        if (project.isDisposed()) return;
        final long now = System.currentTimeMillis();
        if (now - PropertiesComponent.getInstance().getLong(DART_LAST_SDK_CHECK_KEY, 0) < CHECK_INTERVAL) return;
        PropertiesComponent.getInstance().setValue(DART_LAST_SDK_CHECK_KEY, String.valueOf(now));
      }

      final String currentSdkVersion = sdk.getVersion();
      final SdkUpdateInfo sdkUpdateInfo = updateInfoFetcher.apply(option);

      if (sdkUpdateInfo != null && compareDartSdkVersions(sdkUpdateInfo.myVersion, currentSdkVersion) > 0) {
        ApplicationManager.getApplication().invokeLater(
          () -> notifySdkUpdateAvailable(project, currentSdkVersion, sdkUpdateInfo.myVersion, sdkUpdateInfo.myDownloadUrl),
          ModalityState.nonModal(),
          project.getDisposed()
        );
      }
    });
  }

  static @Nullable SdkUpdateInfo getSdkUpdateInfo(final @NotNull DartSdkUpdateOption updateOption) {
    boolean checkForStable = updateOption == DartSdkUpdateOption.Stable || updateOption == DartSdkUpdateOption.StableAndDev;
    boolean checkForDev = updateOption == DartSdkUpdateOption.StableAndDev;

    final SdkUpdateInfo stableSdkInfo = checkForStable ? getSdkUpdateInfo(SDK_STABLE_UPDATE_CHECK_URL, SDK_STABLE_DOWNLOAD_URL) : null;
    final SdkUpdateInfo devSdkInfo = checkForDev ? getSdkUpdateInfo(SDK_DEV_UPDATE_CHECK_URL, SDK_DEV_DOWNLOAD_URL) : null;

    final SdkUpdateInfo sdkUpdateInfo;
    if (stableSdkInfo == null) {
      sdkUpdateInfo = devSdkInfo;
    }
    else if (devSdkInfo == null) {
      sdkUpdateInfo = stableSdkInfo;
    }
    else if (compareDartSdkVersions(devSdkInfo.myVersion, stableSdkInfo.myVersion) > 0) {
      sdkUpdateInfo = devSdkInfo;
    }
    else {
      sdkUpdateInfo = stableSdkInfo;
    }

    return sdkUpdateInfo;
  }

  public static int compareDartSdkVersions(final @NotNull String version1, final @NotNull String version2) {
    // Dart SDK follows Semantic Versioning. There are 3 kind of versions:
    // stable release like "1.11.0"
    // dev preview like "1.11.0-dev.3.0"
    // bleeding edge (nightly build) like "1.11.0-edge.131801"
    // According to spec: "1.11.0" > "1.11.0-edge.131801" > "1.11.0-dev.3.0"

    final Couple<String> version1Parts = getMajorMinorPatchAndRemainder(version1);
    final Couple<String> version2Parts = getMajorMinorPatchAndRemainder(version2);

    if (version1Parts == null || version2Parts == null) {
      // spec violation
      return StringUtil.compareVersionNumbers(version1, version2);
    }

    final String majorMinorPatch1 = version1Parts.first;
    final String remainder1 = version1Parts.second;
    final String majorMinorPatch2 = version2Parts.first;
    final String remainder2 = version2Parts.second;

    final int result = StringUtil.compareVersionNumbers(majorMinorPatch1, majorMinorPatch2);
    if (result != 0 || Objects.equals(remainder1, remainder2)) return result;

    if (remainder1.isEmpty()) return 1;
    if (remainder2.isEmpty()) return -1;
    return StringUtil.compareVersionNumbers(remainder1, remainder2);
  }

  private static @Nullable Couple<String> getMajorMinorPatchAndRemainder(final @NotNull String semanticVersion) {
    final Matcher matcher = SEMANTIC_VERSION_PATTERN.matcher(semanticVersion);
    if (matcher.matches()) {
      return Couple.of(matcher.group(1), matcher.group(2));
    }
    return null;
  }

  @VisibleForTesting
  static void notifySdkUpdateAvailable(final @NotNull Project project,
                                       final @NotNull String currentSdkVersion,
                                       final @NotNull String availableSdkVersion,
                                       final @NotNull String downloadUrl) {
    createSdkUpdateNotification(project, currentSdkVersion, availableSdkVersion,
                                () -> BrowserUtil.browse(downloadUrl), () -> DartConfigurable.openDartSettings(project))
      .notify(project);
  }

  /**
   * The "Dart SDK update available" notification. Clicks on its actions report action events with this notification as their place:
   * never the SDK versions.
   *
   * @param downloadSdk  opens the SDK download page.
   * @param openSettings opens the Dart settings page.
   */
  @VisibleForTesting
  static @NotNull Notification createSdkUpdateNotification(final @NotNull Project project,
                                                           final @NotNull String currentSdkVersion,
                                                           final @NotNull String availableSdkVersion,
                                                           final @NotNull Runnable downloadSdk,
                                                           final @NotNull Runnable openSettings) {
    final String title = DartBundle.message("dart.sdk.update.title");
    final String message = DartBundle.message("new.dart.sdk.available.for.download..notification", availableSdkVersion, currentSdkVersion);

    final Notification notification = NotificationGroupManager.getInstance()
      .getNotificationGroup(NOTIFICATION_GROUP_ID)
      .createNotification(title, message, NotificationType.INFORMATION)
      .setDisplayId(NOTIFICATION_DISPLAY_ID);

    notification.addAction(NotificationAction.createSimple(DartBundle.message("download.dart.sdk"),()-> {
      DartSettingsAnalyticsService.reportClickWhenUsable(project, AnalyticsConstants.DOWNLOAD_DART_SDK_ID, PLACE);
      notification.expire();
      downloadSdk.run();
    }));

    notification.addAction(NotificationAction.createSimple(DartBundle.message("open.dart.settings"), ()-> {
      DartSettingsAnalyticsService.reportClickWhenUsable(project, AnalyticsConstants.OPEN_DART_SETTINGS_ID, PLACE);
      notification.expire();
      openSettings.run();
    }));
    return notification;
  }

  private static @Nullable SdkUpdateInfo getSdkUpdateInfo(final @NotNull String updateCheckUrl, final @NotNull String sdkDownloadUrl) {
    try {
      // { "date"     : "2015-05-28",
      //   "version"  : "1.11.0-dev.3.0",
      //   "revision" : "6072062d4185614c32bf96c3ba833dcc18ab4348" }
      final String versionFileContents = HttpRequests.request(updateCheckUrl).readString(null);
      final JsonObject versionObject = JsonParser.parseString(versionFileContents).getAsJsonObject();
      if (versionObject.has("version")) {
        final String version = versionObject.get("version").getAsString();
        return new SdkUpdateInfo(sdkDownloadUrl, version);
      }
    }
    catch (Exception e) {/* unlucky */}

    return null;
  }

  static class SdkUpdateInfo {
    final @NotNull String myDownloadUrl;
    final @NotNull String myVersion;

    SdkUpdateInfo(final @NotNull String downloadUrl, final @NotNull String version) {
      myDownloadUrl = downloadUrl;
      myVersion = version;
    }
  }
}
