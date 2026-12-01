package com.helix.ui.shared

import kotlinx.serialization.json.JsonPrimitive

private val previewNonce = Regex("[a-zA-Z0-9_-]{16,64}")

internal fun requirePreviewParameters(
    nonce: String,
    size: Float,
) {
    require(nonce.matches(previewNonce))
    require(size.isFinite() && size in 10f..64f)
}

internal fun previewScriptString(source: String): String =
    JsonPrimitive(source)
        .toString()
        .replace("<", "\\u003c")
        .replace(">", "\\u003e")
        .replace("\u2028", "\\u2028")
        .replace("\u2029", "\\u2029")
