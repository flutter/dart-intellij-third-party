/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.ToNumberPolicy
import com.google.gson.TypeAdapter
import com.google.gson.TypeAdapterFactory
import com.google.gson.annotations.JsonAdapter
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.platform.dartlsp.api.Lsp4jServer
import com.intellij.platform.dartlsp.api.LspServer
import com.intellij.platform.dartlsp.api.LspServerManager
import com.intellij.platform.dartlsp.api.LspServerState
import com.intellij.util.concurrency.AppExecutorUtil
import com.jetbrains.lang.dart.analyzer.DartAnalysisServerService
import com.jetbrains.lang.dart.sdk.DartSdk
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.TextDocumentPositionParams
import org.eclipse.lsp4j.jsonrpc.json.adapters.JsonElementTypeAdapter
import org.eclipse.lsp4j.jsonrpc.services.JsonNotification
import org.eclipse.lsp4j.jsonrpc.services.JsonRequest
import org.eclipse.lsp4j.services.LanguageClient
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.CompletableFuture

/**
 * Custom Language Server interface for Dart to support custom LSP requests.
 */
interface DartLanguageServer : Lsp4jServer {
    /** The single effective superclass, overridden member or super constructor, if any. */
    @JsonRequest("dart/textDocument/super")
    fun getSuper(params: TextDocumentPositionParams): CompletableFuture<Location?>

    /**
     * Returns the port of the diagnostic server.
     */
    @JsonRequest("dart/diagnosticServer")
    fun diagnosticServer(): CompletableFuture<DiagnosticServerResult>

    /**
     * Connects the analysis server to the Dart Tooling Daemon (DTD) at the given URI.
     */
    @JsonRequest("dart/connectToDtd")
    fun connectToDtd(params: ConnectToDtdParams): CompletableFuture<Any>
	
	/**
     * Forces re-reading of all potentially changed files, clearing of caches, and re-analysis of everything.
     */
    @JsonRequest("dart/reanalyze")
    fun reanalyze(): CompletableFuture<Any>

    /**
     * Resolves an interactive command by returning form fields requiring user input or updated command arguments.
     */
    @JsonRequest("command/resolve")
    fun resolveCommand(params: InteractiveExecuteCommandParams): CompletableFuture<InteractiveExecuteCommandParams>
}

/**
 * Custom Language Client interface for Dart to support custom LSP notifications from the server.
 */
interface DartLanguageClient : LanguageClient {
    @JsonNotification("dart/textDocument/publishClosingLabels")
    fun publishClosingLabels(params: DartPublishClosingLabelsParams)
}

data class DiagnosticServerResult(
    val port: Int
)

data class ConnectToDtdParams(
    val uri: String
)

/**
 * Gson adapter for interactive form `LSPAny` values ([FormAnswer.value] and [FormField.defaultValue]).
 *
 * Preserves integer JSON numbers as [Long] rather than Gson's default [Double] so integers do not
 * widen to `42.0` across the LSP4J TCP bridge hop, keeps primitive strings and booleans as native
 * Kotlin values, maps JSON `null` to Kotlin `null`, and preserves structured objects/arrays as
 * [JsonElement].
 */
internal class LspFormValueTypeAdapterFactory : TypeAdapterFactory {
    @Suppress("UNCHECKED_CAST")
    override fun <T> create(gson: Gson, type: TypeToken<T>): TypeAdapter<T> {
        val jsonElementAdapter = gson.getAdapter(JsonElement::class.java)
        return object : TypeAdapter<Any?>() {
            override fun read(reader: JsonReader): Any? = when (reader.peek()) {
                JsonToken.NULL -> {
                    reader.nextNull()
                    null
                }
                JsonToken.BOOLEAN -> reader.nextBoolean()
                JsonToken.STRING -> reader.nextString()
                JsonToken.NUMBER -> ToNumberPolicy.LONG_OR_DOUBLE.readNumber(reader)
                else -> jsonElementAdapter.read(reader)
            }

            override fun write(out: JsonWriter, value: Any?) {
                when (value) {
                    null -> out.nullValue()
                    is JsonElement -> jsonElementAdapter.write(out, value)
                    else -> gson.toJson(value, value.javaClass, out)
                }
            }
        } as TypeAdapter<T>
    }
}

/**
 * Request and response payload for the Dart LSP `command/resolve` endpoint, extending standard
 * `ExecuteCommandParams` with interactive form fields, user answers, and opaque server [data].
 *
 * Matches `InteractiveExecuteCommandParams` in the Dart SDK's `protocol_custom_generated.dart`.
 */
data class InteractiveExecuteCommandParams(
    val command: String,
    val arguments: List<Any?>? = null,
    @JsonAdapter(JsonElementTypeAdapter.Factory::class)
    val data: Any? = null,
    val formAnswers: List<FormAnswer>? = null,
    val formFields: List<FormField>? = null,
)

/**
 * A single answer for a [FormField], linked by [id].
 *
 * Matches `FormAnswer` in the Dart SDK's `protocol_custom_generated.dart`, where [value] is a
 * nullable `LSPAny`.
 */
data class FormAnswer(
    val id: String,
    @JsonAdapter(LspFormValueTypeAdapterFactory::class)
    val value: Any? = null,
)

/**
 * A single prompt and its validation state returned by `command/resolve`.
 *
 * Matches `FormField` in the Dart SDK's `protocol_custom_generated.dart`.
 */
data class FormField(
    val id: String,
    val description: String,
    val type: FormFieldType,
    val required: Boolean,
    @SerializedName("default")
    @JsonAdapter(LspFormValueTypeAdapterFactory::class)
    val defaultValue: Any? = null,
    val error: String? = null,
)

/**
 * Type descriptor and client-side constraints for a [FormField].
 *
 * When [kind] is [KIND_FILE], [existence] is a bitmask of [FILE_EXISTENCE_NEW] and
 * [FILE_EXISTENCE_EXISTING], and [type] is a bitmask of [FILE_TYPE_REGULAR] and
 * [FILE_TYPE_DIRECTORY] (test with bitwise `and`, not `==`).
 */
data class FormFieldType(
    val kind: String,
    val validators: List<RegexValidator>? = null,
    val existence: Int? = null,
    val filters: List<String>? = null,
    val type: Int? = null,
) {
    companion object {
        const val KIND_STRING = "string"
        const val KIND_FILE = "file"
        const val KIND_BOOL = "bool"
        const val KIND_NUMBER = "number"
        @JvmField
        val SUPPORTED_KINDS: List<String> = Collections.unmodifiableList(
            listOf(KIND_STRING, KIND_FILE, KIND_BOOL, KIND_NUMBER)
        )

        const val FILE_EXISTENCE_NEW = 1
        const val FILE_EXISTENCE_EXISTING = 2

        const val FILE_TYPE_REGULAR = 1
        const val FILE_TYPE_DIRECTORY = 2
    }
}

/**
 * A client-side field validator from [FormFieldType.validators].
 *
 * Per the Dart SDK protocol, clients must ignore unsupported validator kinds; callers should check
 * `kind == KIND_REGEX && pattern != null` before evaluating [pattern] and [matchIsValid].
 */
data class RegexValidator(
    val kind: String = KIND_REGEX,
    val pattern: String? = null,
    val matchIsValid: Boolean = false,
    val message: String,
    val severity: Int,
) {
    companion object {
        const val KIND_REGEX = "regex"

        const val SEVERITY_INFO = 1
        const val SEVERITY_WARNING = 2
        const val SEVERITY_ERROR = 3
    }
}

object DartLspService {
    private val connectedDtdUriByServer: MutableMap<LspServer, String> =
        Collections.synchronizedMap(WeakHashMap())

    @JvmStatic
    fun isServerRunning(project: Project): Boolean {
        if (project.isDisposed) return false
        return LspServerManager.getInstance(project)
            .getServersForProvider(DartLspServerSupportProvider::class.java)
            .any { it.state == com.intellij.platform.dartlsp.api.LspServerState.Running }
    }

    @JvmStatic
    fun getDiagnosticServerPort(project: Project): CompletableFuture<Int?> {
        return sendRequestAsync(project) {
            (it as DartLanguageServer).diagnosticServer()
        }.thenApply { it?.port }
    }
    @JvmStatic
    fun connectToDtd(project: Project, uri: String): CompletableFuture<Any?> {
        return CompletableFuture.supplyAsync({
            if (project.isDisposed) return@supplyAsync null
            // Connection to DTD is used for server-initiated edits (workspace/applyEdit), which require Dart 3.8+.
            val sdk = DartSdk.getDartSdk(project) ?: return@supplyAsync null
            if (!DartAnalysisServerService.isDartSdkVersionSufficientForWorkspaceApplyEdits(sdk.version)) {
                return@supplyAsync null
            }
            val server = LspServerManager.getInstance(project)
                .getServersForProvider(DartLspServerSupportProvider::class.java)
                .firstOrNull() ?: return@supplyAsync null
            if (server.state != LspServerState.Running) {
                return@supplyAsync null
            }
            synchronized(connectedDtdUriByServer) {
                if (connectedDtdUriByServer[server] == uri) {
                    return@supplyAsync null
                }
                connectedDtdUriByServer[server] = uri
            }
            var dispatched = false
            try {
                var result: Any? = null
                ProgressManager.getInstance().executeNonCancelableSection {
                    var requestStarted = false
                    result = server.sendRequestSync { lspServer ->
                        val future = (lspServer as DartLanguageServer).connectToDtd(ConnectToDtdParams(uri))
                            .whenComplete { _, error ->
                                if (error != null) {
                                    evictConnectedDtdUri(server, uri)
                                }
                            }
                        requestStarted = true
                        future
                    }
                    dispatched = requestStarted
                }
                result
            } finally {
                if (!dispatched) {
                    evictConnectedDtdUri(server, uri)
                }
            }
        }, AppExecutorUtil.getAppExecutorService())
    }

    private fun evictConnectedDtdUri(server: LspServer, uri: String) {
        connectedDtdUriByServer.remove(server, uri)
    }

    @JvmStatic
    fun reanalyze(project: Project): CompletableFuture<Boolean> {
        return sendRequestAsync(project) {
            (it as DartLanguageServer).reanalyze().thenApply { true }
        }.thenApply { it == true }
    }

    private fun <T> sendRequestAsync(
        project: Project,
        request: (Lsp4jServer) -> CompletableFuture<T>,
    ) : CompletableFuture<T?> {
        return CompletableFuture.supplyAsync ({
            if (project.isDisposed) return@supplyAsync null
            val server = LspServerManager.getInstance(project)
                .getServersForProvider(DartLspServerSupportProvider::class.java)
                .firstOrNull() ?: return@supplyAsync null
            var result: T? = null
            ProgressManager.getInstance().executeNonCancelableSection {
                result = server.sendRequestSync(lsp4jSender = request)
            }
            result
        }, AppExecutorUtil.getAppExecutorService())
    }
}
