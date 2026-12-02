/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.google.dart.server.AnalysisServerSocket
import com.google.dart.server.DartLspWorkspaceApplyEditRequestConsumer
import com.google.dart.server.ResponseListener
import com.google.dart.server.ShowMessageRequestConsumer
import com.google.dart.server.internal.remote.ByteLineReaderStream
import com.google.dart.server.internal.remote.RemoteAnalysisServerImpl
import com.google.dart.server.internal.remote.RequestSink
import com.google.dart.server.internal.remote.ResponseStream
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.intellij.application.options.CodeStyle
import com.intellij.codeInsight.hints.declarative.DeclarativeInlayHintsSettings
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.dartlsp.api.Lsp4jServer
import com.intellij.platform.dartlsp.api.LspServer
import com.intellij.platform.dartlsp.api.LspServerManager
import com.intellij.platform.dartlsp.api.LspServerState
import com.intellij.psi.codeStyle.CodeStyleSettingsManager
import com.intellij.psi.codeStyle.CommonCodeStyleSettings
import com.intellij.testFramework.PlatformTestUtil
import com.jetbrains.lang.dart.DartCodeInsightFixtureTestCase
import com.jetbrains.lang.dart.DartLanguage
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService
import com.jetbrains.lang.dart.hints.DartTypesInlayHintsProvider
import org.dartlang.analysis.server.protocol.DartLspApplyWorkspaceEditParams
import org.dartlang.analysis.server.protocol.MessageAction
import org.eclipse.lsp4j.ConfigurationItem
import org.eclipse.lsp4j.DidChangeConfigurationParams
import org.eclipse.lsp4j.services.LanguageClient
import org.eclipse.lsp4j.services.WorkspaceService
import java.lang.reflect.Proxy
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Future

/**
 * Tests when the settings of Settings | Editor | Inlay Hints are pushed to the Dart Analysis
 * Server. The server only reads them when it is told to, and it must not be told more often than
 * necessary, so what matters here is the state machine that notices the drift and the one
 * notification it lets through.
 */
class DartLspConfigurationSyncTest : DartCodeInsightFixtureTestCase() {

    /** The first protocol version of the server that understands a notification from the client. */
    private val newSdkVersion = "3.14.0-258.0.dev"
    private val oldSdkVersion = "3.14.0-257.0.dev"
    private var previousSdkVersion: String? = null

    private val state = DartLspConfigurationPushState()
    private val capturedNotifications = CopyOnWriteArrayList<JsonObject>()
    private val capturedResponses = CopyOnWriteArrayList<JsonObject>()
    private var notificationsAtFirstReply: Int? = null
    private lateinit var capturedListener: ResponseListener
    private lateinit var bridgeServer: DartBridgeLspServer
    private lateinit var stubServer: RemoteAnalysisServerImpl

    /** Whether the stub server refuses to send, the way a server that is going away does. */
    private var sendingNotificationsFails = false

    /** How often the inlay hints were asked to be computed again. */
    private var refreshes = 0
    private lateinit var scheduleRealRefresh: () -> Unit

    override fun setUp() {
        super.setUp()

        stubServer = object : RemoteAnalysisServerImpl(createStubSocket()) {
            override fun isSocketOpen(): Boolean = true
            override fun generateUniqueId(): String = "das_1"

            override fun addResponseListener(listener: ResponseListener) {
                capturedListener = listener
                super.addResponseListener(listener)
            }

            override fun sendResponseToServer(response: JsonObject) {
                if (capturedResponses.isEmpty()) notificationsAtFirstReply = capturedNotifications.size
                capturedResponses.add(response)
            }

            override fun sendNotificationToServer(notification: JsonObject) {
                if (sendingNotificationsFails) throw IllegalStateException("the server is gone")
                capturedNotifications.add(notification)
            }

            override fun server_openUrlRequest(url: String?) {}
            override fun server_showMessageRequest(
                messageType: String?,
                message: String?,
                messageActions: MutableList<MessageAction>?,
                consumer: ShowMessageRequestConsumer?,
            ) {}

            override fun lsp_workspaceApplyEdit(
                params: DartLspApplyWorkspaceEditParams?,
                consumer: DartLspWorkspaceApplyEditRequestConsumer?,
            ) {}
        }
        DartAnalysisServerService.getInstance(project).setServer(stubServer)

        bridgeServer = DartBridgeLspServer(project)
        connectBridgeToTheManager(bridgeServer)
        setSdkVersion(newSdkVersion)

        // The real refresh needs the EDT, a daemon and open editors; what matters here is when it
        // is asked for.
        val sync = DartLspConfigurationSync.getInstance(project)
        scheduleRealRefresh = sync.refreshInlayHints
        sync.refreshInlayHints = { refreshes++ }
    }

    override fun tearDown() {
        try {
            if (::scheduleRealRefresh.isInitialized) {
                DartLspConfigurationSync.getInstance(project).refreshInlayHints = scheduleRealRefresh
            }
            previousSdkVersion?.let { setSdkVersion(it) }
            connectBridgeToTheManager(null)
            if (::bridgeServer.isInitialized) {
                bridgeServer.stop()
            }
            DartAnalysisServerService.getInstance(project).setServer(null)
            capturedNotifications.clear()
            // DeclarativeInlayHintsSettings is an application-level service; reset it so that
            // enabled providers do not leak into other tests.
            DeclarativeInlayHintsSettings.getInstance().loadState(DeclarativeInlayHintsSettings.HintsState())
        } catch (e: Throwable) {
            addSuppressedException(e)
        } finally {
            super.tearDown()
        }
    }

    private fun createStubSocket(): AnalysisServerSocket = object : AnalysisServerSocket {
        override fun getErrorStream(): ByteLineReaderStream? = null
        override fun getRequestSink(): RequestSink? = null
        override fun getResponseStream(): ResponseStream? = null
        override fun isOpen(): Boolean = true
        override fun start() {}
        override fun stop() {}
    }

    /** Fakes the version of the SDK that the running server was started from. */
    private fun setSdkVersion(version: String) {
        val service = DartAnalysisServerService.getInstance(project)
        val field = DartAnalysisServerService::class.java.getDeclaredField("mySdkVersion")
            .apply { isAccessible = true }
        if (previousSdkVersion == null) previousSdkVersion = field.get(service) as String
        field.set(service, version)
    }

    /**
     * Pretends that an LSP client has connected to the bridge; the real connection needs a socket
     * and the LSP client of the platform.
     */
    private fun connectBridgeToTheManager(bridge: DartBridgeLspServer?) {
        val manager = project.service<DartBridgeLspServerManager>()
        val connection = bridge?.let {
            val connectionClass = Class.forName("${DartBridgeLspServerManager::class.java.name}\$ActiveConnection")
            val constructor = connectionClass.getDeclaredConstructor(
                DartBridgeLspServerManager::class.java,
                Socket::class.java,
                DartBridgeLspServer::class.java,
                Future::class.java,
            ).apply { isAccessible = true }
            constructor.newInstance(manager, Socket(), it, CompletableFuture.completedFuture(null))
        }
        DartBridgeLspServerManager::class.java.getDeclaredField("activeConnection")
            .apply { isAccessible = true }
            .set(manager, connection)
    }

    private fun currentSection() = DartLspWorkspaceConfiguration.buildDartSection(project)

    /** Hands the server the settings as they are right now, the way answering its pull does. */
    private fun serverReadsTheSettings() = state.configurationSentToServer(currentSection())

    private fun readDartConfiguration(descriptor: DartLspServerDescriptor): JsonObject =
        descriptor.getWorkspaceConfiguration(ConfigurationItem().apply { section = "dart" }) as JsonObject

    private fun connectConfigurationClient(afterFirstSnapshot: () -> Unit = {}) {
        val descriptor = DartLspServerDescriptor.forBridge(project)
        val clientType = LanguageClient::class.java
        val client = Proxy.newProxyInstance(clientType.classLoader, arrayOf(clientType)) { _, method, _ ->
            check(method.name == "configuration")
            val snapshot = readDartConfiguration(descriptor)
            if (capturedResponses.isEmpty()) afterFirstSnapshot()
            CompletableFuture.completedFuture(listOf(snapshot))
        } as LanguageClient
        bridgeServer.connect(client)
    }

    private fun pullDartConfiguration(): JsonObject {
        val nextReply = capturedResponses.size
        capturedListener.onResponse(
            """{"id":"das_${nextReply + 3}","method":"lsp.handle","params":{"lspMessage":{
              "id":${nextReply + 7},"jsonrpc":"2.0","method":"workspace/configuration",
              "params":{"items":[{"section":"dart"}]}}}}""",
        )
        assertEquals("one reply per configuration request", nextReply + 1, capturedResponses.size)
        return capturedResponses[nextReply].getAsJsonObject("result").getAsJsonObject("lspResponse")
            .getAsJsonArray("result").single().asJsonObject
    }

    private fun applyCodeStyle() {
        CodeStyleSettingsManager.getInstance(project).notifyCodeStyleSettingsChanged()
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
    }

    private fun assertConfigurationNotifications(count: Int = 1) {
        assertEquals(count, capturedNotifications.size)
        for (notification in capturedNotifications) {
            assertEquals("lsp.notification", notification.get("event").asString)
            val lsp = notification.getAsJsonObject("params").getAsJsonObject("lspNotification")
            assertEquals("workspace/didChangeConfiguration", lsp.get("method").asString)
        }
    }

    private fun withDartMargin(test: (CommonCodeStyleSettings) -> Unit) {
        val codeStyle = CodeStyle.getSettings(project)
        val settings = codeStyle.getCommonSettings(DartLanguage.INSTANCE)
        val previousMargin = settings.RIGHT_MARGIN
        val previousGlobalMargin = codeStyle.getRightMargin(null)
        try {
            codeStyle.setRightMargin(null, 137)
            settings.RIGHT_MARGIN = 80
            test(settings)
        } finally {
            settings.RIGHT_MARGIN = previousMargin
            codeStyle.setRightMargin(null, previousGlobalMargin)
        }
    }

    fun testDescriptorPullWithoutABridgeEstablishesBaselineForRunningLspServer() = withDartMargin { settings ->
        val notifications = mutableListOf<DidChangeConfigurationParams>()
        val workspace = Proxy.newProxyInstance(WorkspaceService::class.java.classLoader, arrayOf(WorkspaceService::class.java)) {
            _, method, args ->
            check(method.name == "didChangeConfiguration")
            notifications.add(args.single() as DidChangeConfigurationParams)
            null
        } as WorkspaceService
        val endpoint = Proxy.newProxyInstance(Lsp4jServer::class.java.classLoader, arrayOf(Lsp4jServer::class.java)) {
            _, method, _ ->
            check(method.name == "getWorkspaceService")
            workspace
        } as Lsp4jServer
        val runningServer = Proxy.newProxyInstance(LspServer::class.java.classLoader, arrayOf(LspServer::class.java)) {
            _, method, args ->
            when (method.name) {
                "getState" -> LspServerState.Running
                "sendNotification" -> {
                    @Suppress("UNCHECKED_CAST")
                    val send = args.single() as (Lsp4jServer) -> Unit
                    send(endpoint)
                    null
                }
                else -> error("Unexpected server method: ${method.name}")
            }
        } as LspServer
        val manager = Proxy.newProxyInstance(LspServerManager::class.java.classLoader, arrayOf(LspServerManager::class.java)) {
            _, method, args ->
            when (method.name) {
                "getServersForProvider" -> {
                    assertEquals(DartLspServerSupportProvider::class.java, args.single())
                    listOf(runningServer)
                }
                else -> error("Unexpected server manager method: ${method.name}")
            }
        } as LspServerManager
        lateinit var sync: DartLspConfigurationSync
        val owner = project
        val noBridgeProject = Proxy.newProxyInstance(Project::class.java.classLoader, arrayOf(Project::class.java)) {
            _, method, args ->
            when {
                method.name in setOf("getService", "getServiceIfCreated") -> when (args.single()) {
                    DartBridgeLspServerManager::class.java -> null
                    LspServerManager::class.java -> manager
                    DartLspConfigurationSync::class.java -> sync
                    else -> method.invoke(owner, *args)
                }
                args == null -> method.invoke(owner)
                else -> method.invoke(owner, *args)
            }
        } as Project
        sync = DartLspConfigurationSync(noBridgeProject)
        sync.refreshInlayHints = { refreshes++ }

        settings.RIGHT_MARGIN = 100
        sync.pushConfigurationIfChanged()
        assertTrue("No notification before the first pull", notifications.isEmpty())
        val descriptor = DartLspServerDescriptor(noBridgeProject)
        val initial = readDartConfiguration(descriptor)
        assertEquals(100, initial.get("lineLength").asInt)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertTrue("No notification while the margin is unchanged", notifications.isEmpty())

        settings.RIGHT_MARGIN = 120
        sync.scheduleLineLengthReconciliation()
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertEquals("The descriptor pull established the baseline", 1, notifications.size)
        assertEquals(JsonObject(), notifications.single().settings)
        val updated = readDartConfiguration(descriptor)
        assertEquals(120, updated.get("lineLength").asInt)
        assertEquals(initial.get("inlayHints"), updated.get("inlayHints"))
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertEquals("No repeat notification after the updated pull", 1, notifications.size)
        assertTrue("No notification was sent through the bridge", capturedNotifications.isEmpty())
        assertEquals(0, refreshes)
    }

    fun testApplyingDartMarginNotifiesWithoutAnInlayHintsCycle() = withDartMargin { settings ->
        connectConfigurationClient()
        val initial = pullDartConfiguration()
        assertEquals(80, initial.get("lineLength").asInt)
        assertTrue(capturedNotifications.isEmpty())

        settings.RIGHT_MARGIN = 120
        applyCodeStyle()
        assertConfigurationNotifications()

        val updated = pullDartConfiguration()
        assertEquals(120, updated.get("lineLength").asInt)
        assertEquals(initial.get("inlayHints"), updated.get("inlayHints"))

        applyCodeStyle()
        assertConfigurationNotifications()
        assertEquals(0, refreshes)
    }

    fun testClearingAndRestoringDartMarginNotifiesWithoutAnInlayHintsCycle() = withDartMargin { settings ->
        connectConfigurationClient()
        val initial = pullDartConfiguration()
        assertEquals(80, initial.get("lineLength").asInt)
        assertTrue(capturedNotifications.isEmpty())

        settings.RIGHT_MARGIN = -1
        applyCodeStyle()
        assertConfigurationNotifications()
        val unset = pullDartConfiguration()
        assertFalse("An unset Dart margin must not use the global IDE margin", unset.has("lineLength"))
        assertEquals(initial.get("inlayHints"), unset.get("inlayHints"))
        applyCodeStyle()
        assertConfigurationNotifications()

        settings.RIGHT_MARGIN = 120
        applyCodeStyle()
        assertConfigurationNotifications(2)
        val restored = pullDartConfiguration()
        assertEquals(120, restored.get("lineLength").asInt)
        assertEquals(initial.get("inlayHints"), restored.get("inlayHints"))
        applyCodeStyle()
        assertConfigurationNotifications(2)
        assertEquals(0, refreshes)
    }

    fun testStartupReplyIsWrittenBeforeMarginReplay() = assertStartupMarginReplay(80)

    fun testStartupReplyWithUnsetMarginIsWrittenBeforeMarginReplay() = assertStartupMarginReplay(null)

    fun testStartupPullBeforeBridgePublicationWritesReplyBeforeApplyNotification() = withDartMargin { settings ->
        val manager = project.service<DartBridgeLspServerManager>()
        connectBridgeToTheManager(null)
        // Model connect -> startListening -> activeConnection publication explicitly. The bridge
        // can call its client, but the descriptor cannot find it in the manager during the pull.
        connectConfigurationClient {
            assertNull(manager.bridgeServer)
            assertTrue("The startup reply is still unwritten", capturedResponses.isEmpty())
            connectBridgeToTheManager(bridgeServer)
            assertSame(bridgeServer, manager.bridgeServer)
            settings.RIGHT_MARGIN = 120
            applyCodeStyle()
        }

        val initial = pullDartConfiguration()
        assertEquals(80, initial.get("lineLength").asInt)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertEquals(
            "DAS must get the startup reply (80) before the only change notification for Apply (120)",
            0 to 1,
            notificationsAtFirstReply to capturedNotifications.size,
        )
        assertConfigurationNotifications()
        assertEquals(120, pullDartConfiguration().get("lineLength").asInt)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertConfigurationNotifications()
        assertEquals(0, refreshes)
    }

    private fun assertStartupMarginReplay(initialMargin: Int?) = withDartMargin { settings ->
        settings.RIGHT_MARGIN = initialMargin ?: -1
        connectConfigurationClient {
            settings.RIGHT_MARGIN = 120
            applyCodeStyle()
            assertTrue("The startup reply is still unwritten", capturedResponses.isEmpty())
            assertTrue("The replay must not overtake the reply", capturedNotifications.isEmpty())
        }

        val initial = pullDartConfiguration()
        if (initialMargin == null) assertFalse(initial.has("lineLength"))
        else assertEquals(initialMargin, initial.get("lineLength").asInt)
        assertEquals("No replay before the reply is written", 0, notificationsAtFirstReply)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertConfigurationNotifications()

        assertEquals(120, pullDartConfiguration().get("lineLength").asInt)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertConfigurationNotifications()
        assertEquals(0, refreshes)
    }

    fun testNullLineLengthIsTreatedAsOmitted() = withDartMargin { settings ->
        settings.RIGHT_MARGIN = -1
        connectConfigurationClient()
        val sync = DartLspConfigurationSync.getInstance(project)
        sync.configurationSentToServer(currentSection().apply { add("lineLength", JsonNull.INSTANCE) })
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertTrue(capturedNotifications.isEmpty())

        settings.RIGHT_MARGIN = 120
        applyCodeStyle()
        assertConfigurationNotifications()
        assertEquals(120, pullDartConfiguration().get("lineLength").asInt)
        assertEquals(0, refreshes)
    }

    fun testZeroDartMarginIsSent() = withDartMargin { settings ->
        settings.RIGHT_MARGIN = 0
        connectConfigurationClient()
        assertEquals(0, pullDartConfiguration().get("lineLength").asInt)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertTrue(capturedNotifications.isEmpty())
        assertEquals(0, refreshes)
    }

    fun testLegacySdkPullsTheMarginWithoutReceivingNotifications() = withDartMargin { settings ->
        setSdkVersion(oldSdkVersion)
        connectConfigurationClient()
        settings.RIGHT_MARGIN = 120
        val initial = pullDartConfiguration()
        assertEquals(120, initial.get("lineLength").asInt)
        assertEquals(DartLspInlayHintsConfiguration.SERVER_CATEGORY_KEYS, initial.getAsJsonObject("inlayHints").keySet())

        settings.RIGHT_MARGIN = 90
        applyCodeStyle()
        assertTrue(capturedNotifications.isEmpty())
        assertEquals(90, pullDartConfiguration().get("lineLength").asInt)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue()
        assertTrue(capturedNotifications.isEmpty())
        assertEquals(0, refreshes)
    }

    private fun enableTypeHints() {
        DeclarativeInlayHintsSettings.getInstance()
            .setProviderEnabled(DartTypesInlayHintsProvider.PROVIDER_ID, true)
    }

    private fun disableTypeHints() {
        DeclarativeInlayHintsSettings.getInstance()
            .setProviderEnabled(DartTypesInlayHintsProvider.PROVIDER_ID, false)
    }

    private fun turnOffReturnTypes() {
        DeclarativeInlayHintsSettings.getInstance().setOptionEnabled(
            DartTypesInlayHintsProvider.RETURN_TYPES_OPTION_ID,
            DartTypesInlayHintsProvider.PROVIDER_ID,
            false,
        )
    }

    private fun turnOffVariableTypes() {
        DeclarativeInlayHintsSettings.getInstance().setOptionEnabled(
            DartTypesInlayHintsProvider.VARIABLE_TYPES_OPTION_ID,
            DartTypesInlayHintsProvider.PROVIDER_ID,
            false,
        )
    }

    private fun dartFile(): VirtualFile = myFixture.configureByText("test.dart", "").virtualFile

    // --- The state machine that notices the drift ---

    fun testNothingIsPushedBeforeTheServerHasReadTheSettings() {
        enableTypeHints()

        assertFalse(
            "the first pull of the server hands out the current settings anyway",
            state.beginPush(currentSection()),
        )
    }

    fun testNothingIsPushedWhileTheServerKnowsTheSettings() {
        serverReadsTheSettings()

        assertFalse(state.beginPush(currentSection()))
        assertFalse(state.beginPush(currentSection()))
    }

    fun testAChangedSettingIsPushedExactlyOnce() {
        serverReadsTheSettings()
        enableTypeHints()

        assertTrue(state.beginPush(currentSection()))
        assertFalse(
            "the server must not be notified again before it has read the settings",
            state.beginPush(currentSection()),
        )
        assertFalse(state.beginPush(currentSection()))
    }

    fun testTheNextChangeIsPushedOnceTheServerHasReadTheSettings() {
        serverReadsTheSettings()
        enableTypeHints()
        assertTrue(state.beginPush(currentSection()))

        serverReadsTheSettings()
        assertFalse("the server is up to date again", state.beginPush(currentSection()))

        // A sub-option that only the server can apply: while it is off the server does not even
        // compute the hints of that category, so the client cannot filter them out on its own.
        turnOffReturnTypes()
        assertTrue(state.beginPush(currentSection()))
    }

    fun testTheServerReadingTheSettingsOnItsOwnNeedsNoNewHints() {
        assertFalse(
            "the hints are computed after the server has started up anyway",
            state.configurationSentToServer(currentSection()),
        )
    }

    fun testTheHintsAreComputedAgainOnceTheServerHasAppliedAChange() {
        serverReadsTheSettings()
        enableTypeHints()
        assertTrue(state.beginPush(currentSection()))

        // The server does not send workspace/inlayHint/refresh after it has applied the new
        // configuration, so the hints it computed from the old settings have to be replaced here.
        assertTrue(state.configurationSentToServer(currentSection()))
    }

    fun testAPullThatCarriesNewerSettingsAlsoComputesTheHintsAgain() {
        serverReadsTheSettings()
        enableTypeHints()
        assertTrue(state.beginPush(currentSection()))

        // The server pulls for its own reasons while our notification is still on its way, and the
        // settings moved on in the meantime, so what it read is not what we asked it to read - but
        // it is still a configuration the server did not have before, so the hints it computed from
        // the old one are stale either way.
        turnOffReturnTypes()
        assertTrue(
            "the server changed its mind about which hints to compute",
            state.configurationSentToServer(currentSection()),
        )
    }

    fun testASettingThatIsChangedBackAndForthIsStillPushed() {
        serverReadsTheSettings()
        enableTypeHints()
        assertTrue(state.beginPush(currentSection()))

        // The user goes back to what the server already knows before it has read our change, so
        // the pull it answers with carries the old settings - our notification is obsolete.
        disableTypeHints()
        state.configurationSentToServer(currentSection())

        // The very same change again: an obsolete notification must not block it forever.
        enableTypeHints()
        assertTrue(state.beginPush(currentSection()))
    }

    fun testAnObsoleteNotificationDoesNotBlockTheNextChange() {
        serverReadsTheSettings()
        enableTypeHints()
        assertTrue(state.beginPush(currentSection()))

        turnOffReturnTypes()
        state.configurationSentToServer(currentSection())

        turnOffVariableTypes()
        assertTrue(state.beginPush(currentSection()))
    }

    fun testAPushThatCouldNotBeSentIsRetried() {
        serverReadsTheSettings()
        enableTypeHints()
        assertTrue(state.beginPush(currentSection()))

        state.pushFailed()

        assertTrue(state.beginPush(currentSection()))
    }

    fun testAStoppedServerHasToReadTheSettingsAgain() {
        serverReadsTheSettings()
        state.serverStopped()
        enableTypeHints()

        assertFalse("the next server reads the settings while it starts up", state.beginPush(currentSection()))
    }

    // --- The way from a changed checkbox to the notification on the wire ---

    fun testAnInlayHintRequestCycleNotifiesTheServerOfAChangedSetting() {
        enableTypeHints()
        val sync = DartLspConfigurationSync.getInstance(project)
        sync.configurationSentToServer(currentSection())
        // A sub-option only takes effect while its parent checkbox is on.
        turnOffReturnTypes()

        val support = DartLspInlayHintSupport(project)
        support.shouldAskServerForInlayHints(dartFile())
        support.shouldAskServerForInlayHints(dartFile())

        assertEquals("the server must be notified exactly once", 1, capturedNotifications.size)
        val lspNotification = requireNotNull(
            capturedNotifications[0].getAsJsonObject("params")?.getAsJsonObject("lspNotification")
        ) { "the notification should carry an LSP notification: ${capturedNotifications[0]}" }
        assertEquals("workspace/didChangeConfiguration", lspNotification.get("method").asString)
    }

    fun testTheSettingsAreNotPushedToAServerThatCannotHandleTheNotification() {
        setSdkVersion(oldSdkVersion)
        enableTypeHints()
        val sync = DartLspConfigurationSync.getInstance(project)
        sync.configurationSentToServer(currentSection())
        turnOffReturnTypes()

        val support = DartLspInlayHintSupport(project)
        support.shouldAskServerForInlayHints(dartFile())
        support.shouldAskServerForInlayHints(dartFile())

        assertEquals("an older server logs a notification from the client as an error", 0, capturedNotifications.size)
    }

    fun testTheHintsAreComputedAgainOnlyOnceTheServerHasAnsweredOurNotification() {
        enableTypeHints()
        val sync = DartLspConfigurationSync.getInstance(project)
        sync.configurationSentToServer(currentSection())
        turnOffReturnTypes()

        DartLspInlayHintSupport(project).shouldAskServerForInlayHints(dartFile())
        assertEquals("the server has not applied the change yet", 0, refreshes)

        sync.configurationSentToServer(currentSection())
        assertEquals(1, refreshes)
    }

    fun testAPullThatChangesNothingDoesNotComputeTheHintsAgain() {
        val sync = DartLspConfigurationSync.getInstance(project)
        enableTypeHints()
        sync.configurationSentToServer(currentSection())

        // The server pulls again on its own, and nothing has changed in the meantime.
        sync.configurationSentToServer(currentSection())

        assertEquals("the hints of a pull that changed nothing are up to date already", 0, refreshes)
    }

    fun testANotificationThatCouldNotBeSentIsSentAgainOnTheNextCycle() {
        enableTypeHints()
        val sync = DartLspConfigurationSync.getInstance(project)
        sync.configurationSentToServer(currentSection())
        turnOffReturnTypes()

        sendingNotificationsFails = true
        val support = DartLspInlayHintSupport(project)
        support.shouldAskServerForInlayHints(dartFile())
        assertEquals("the notification never reached the server", 0, capturedNotifications.size)

        sendingNotificationsFails = false
        support.shouldAskServerForInlayHints(dartFile())
        assertEquals("the next cycle has to try again", 1, capturedNotifications.size)
    }

    fun testANotificationThatFoundNoServerIsSentAgainOnTheNextCycle() {
        enableTypeHints()
        val sync = DartLspConfigurationSync.getInstance(project)
        sync.configurationSentToServer(currentSection())
        turnOffReturnTypes()

        // The bridge outlives the analysis server process for a moment, and then there is nothing
        // to send the notification to.
        val das = DartAnalysisServerService.getInstance(project)
        das.setServer(null)
        val support = DartLspInlayHintSupport(project)
        support.shouldAskServerForInlayHints(dartFile())
        assertEquals("there was no server to notify", 0, capturedNotifications.size)

        das.setServer(stubServer)
        support.shouldAskServerForInlayHints(dartFile())
        assertEquals("the next cycle has to try again", 1, capturedNotifications.size)
    }

    fun testTheServerIsNotNotifiedWhileItStillKnowsTheSettings() {
        val sync = DartLspConfigurationSync.getInstance(project)
        sync.configurationSentToServer(currentSection())

        DartLspInlayHintSupport(project).shouldAskServerForInlayHints(dartFile())

        assertEquals(0, capturedNotifications.size)
    }
}
