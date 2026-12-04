package com.hilex.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.hilex.core.model.citation.Citation
import com.hilex.core.model.citation.CitationContent
import com.hilex.app.R
import kotlinx.coroutines.CancellationException
import com.hilex.ui.shared.R as SharedR

@Composable
@Suppress("FunctionName", "TooGenericExceptionCaught")
internal fun CitationPreviewDialog(
    citation: Citation,
    resolve: suspend (Citation) -> CitationContent?,
    onDismiss: () -> Unit,
) {
    var loaded by remember(citation) { mutableStateOf(false) }
    var content by remember(citation) { mutableStateOf<CitationContent?>(null) }
    LaunchedEffect(citation) {
        try {
            content = resolve(citation)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            content = null
        }
        loaded = true
    }
    BackHandler(enabled = !loaded, onBack = onDismiss)
    if (!loaded) return
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(content?.title ?: stringResource(R.string.citation_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).testTag("citation-preview")) {
                Text(stringResource(R.string.citation_range, citation.start, citation.end))
                content?.page?.let { Text(stringResource(R.string.citation_page, it)) }
                content?.block?.let { Text(stringResource(R.string.citation_block, it)) }
                content?.slide?.let { Text(stringResource(R.string.citation_slide, it)) }
                SelectionContainer {
                    Text(
                        if (content?.noText == true) {
                            stringResource(R.string.citation_no_text)
                        } else {
                            content?.excerpt ?: stringResource(R.string.citation_unavailable)
                        },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(SharedR.string.common_cancel)) }
        },
    )
}
