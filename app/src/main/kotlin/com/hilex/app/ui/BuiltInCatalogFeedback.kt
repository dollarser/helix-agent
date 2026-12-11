package com.hilex.app.ui

import com.hilex.app.R
import com.hilex.app.provider.ProviderRowUi
import com.hilex.feature.conversation.R as ConversationR

internal fun builtInCatalogMessage(row: ProviderRowUi?): Int? =
    when {
        row?.bundled != true || row.builtInCatalog == null -> null
        row.builtInCatalog.failure != null -> R.string.builtin_model_catalog_failed
        row.builtInTaskDeclarationMissing -> ConversationR.string.builtin_model_tasks_missing
        row.builtInCatalog.checkedAt > 0 && row.conversationModels.isEmpty() -> R.string.builtin_model_catalog_empty
        else -> null
    }
