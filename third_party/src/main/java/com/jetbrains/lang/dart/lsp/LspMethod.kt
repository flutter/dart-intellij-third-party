/*
 * Copyright 2026 The Chromium Authors. All rights reserved.
 * Use of this source code is governed by a BSD-style license that can be
 * found in the LICENSE file.
 */
package com.jetbrains.lang.dart.lsp

enum class LspMethod(
    val method: String,
    val isExperimental: Boolean = false,
    val presentableName: String? = null
) {
    CODE_ACTION("textDocument/codeAction", isExperimental = true, presentableName = "code actions"),
    COMPLETION("textDocument/completion", isExperimental = true, presentableName = "completion"),
    COMPLETION_RESOLVE("completionItem/resolve", isExperimental = false),
    // Not gated by the experimental LSP flag because there is no fallback in legacy mode.
    CONNECT_TO_DTD("dart/connectToDtd", isExperimental = false),
    DEFINITION("textDocument/definition", isExperimental = true, presentableName = "navigation"),
    DIAGNOSTIC_SERVER("dart/diagnosticServer", isExperimental = false),
    DOCUMENT_HIGHLIGHT("textDocument/documentHighlight", isExperimental = false),
    FORMATTING("textDocument/formatting", isExperimental = true, presentableName = "formatting"),
    RANGE_FORMATTING("textDocument/rangeFormatting", isExperimental = true),
    HOVER("textDocument/hover", isExperimental = false),
    IMPLEMENTATION("textDocument/implementation", isExperimental = true, presentableName = "implementation navigation"),
    PUBLISH_DIAGNOSTICS("textDocument/publishDiagnostics", isExperimental = true, presentableName = "errors and warnings"),
    INITIALIZE("initialize"),
    // Not gated by the experimental LSP flag because there is no fallback in legacy mode.
    INLAY_HINT("textDocument/inlayHint", isExperimental = false),
    SEMANTIC_TOKENS_FULL("textDocument/semanticTokens/full", isExperimental = true, presentableName = "syntax highlighting"),
    SHUTDOWN("shutdown"),
    SUPER("dart/textDocument/super", isExperimental = true, presentableName = "super navigation"),
    TYPE_DEFINITION("textDocument/typeDefinition", isExperimental = false),
    PREPARE_RENAME("textDocument/prepareRename", isExperimental = true),
    REFERENCES("textDocument/references", isExperimental = true, presentableName = "references"),
    RENAME("textDocument/rename", isExperimental = true, presentableName = "rename"),
    DOCUMENT_SYMBOL("textDocument/documentSymbol", isExperimental = true, presentableName = "document symbols"),
    // Not gated by the experimental LSP flag because the legacy implementation has been deleted.
    SIGNATURE_HELP("textDocument/signatureHelp", isExperimental = false),
    // Not gated by the experimental LSP flag because it is an internal server lifecycle command.
    REANALYZE("dart/reanalyze", isExperimental = false),
    // Not gated by the experimental LSP flag because there is no workspace/willRenameFiles equivalent in legacy mode.
    WILL_RENAME_FILES("workspace/willRenameFiles", isExperimental = false);

    companion object {
        fun fromMethod(method: String): LspMethod? = entries.find { it.method == method }

        fun getExperimentalFeatures(): List<LspMethod> = entries.filter { it.isExperimental }
    }
}
