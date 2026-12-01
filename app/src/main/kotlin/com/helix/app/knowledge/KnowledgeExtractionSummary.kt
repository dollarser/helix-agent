package com.helix.app.knowledge

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import com.helix.app.R
import com.helix.core.storage.knowledge.CollectedSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

@Composable
@Suppress("FunctionName")
internal fun KnowledgeExtractionSummary(source: CollectedSource) {
    val reports =
        remember(source.extraction) {
            runCatching { (Json.parseToJsonElement(source.extraction) as? JsonArray)?.filterIsInstance<JsonObject>() }
                .getOrNull()
                .orEmpty()
        }
    val hasPdf = source.filesJson.contains("application/pdf")
    if (reports.isEmpty() && !hasPdf) return
    Text(stringResource(R.string.knowledge_pdf_text_only), style = MaterialTheme.typography.bodySmall)
    reports.forEach { report ->
        val format = (report["format"] as? JsonPrimitive)?.content
        val (label, unit) =
            when (format) {
                "docx" -> R.string.knowledge_office_blocks to "Blocks"
                "ppt", "pptx" -> R.string.knowledge_office_slides to "Slides"
                else -> R.string.knowledge_pdf_coverage to "Pages"
            }
        val processed = (report["processed$unit"] as? JsonPrimitive)?.intOrNull
        val total = (report["total$unit"] as? JsonPrimitive)?.intOrNull
        if (processed != null && total != null) {
            Text(stringResource(label, processed, total), style = MaterialTheme.typography.bodySmall)
        } else if (unit == "Pages") {
            Text(stringResource(R.string.knowledge_pdf_coverage_unknown), style = MaterialTheme.typography.bodySmall)
        }
    }
    if (hasPdf && reports.isEmpty()) {
        Text(stringResource(R.string.knowledge_pdf_coverage_unknown), style = MaterialTheme.typography.bodySmall)
    }
}
