// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.dartlsp.api.customization

// Backported from 67f5675eadc535e5a1e524db1a1715fe68db8b88 (IJPL-189562).
sealed class LspGoToImplementationCustomizer

open class LspGoToImplementationSupport : LspGoToImplementationCustomizer()

object LspGoToImplementationDisabled : LspGoToImplementationCustomizer()
