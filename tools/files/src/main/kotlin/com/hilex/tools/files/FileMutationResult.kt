package com.hilex.tools.files

import com.hilex.tools.framework.ToolExecutorResult
import kotlinx.serialization.json.JsonObject

internal fun fileMutationResult(
    output: JsonObject,
    additionalHostFields: Set<String> = emptySet(),
): ToolExecutorResult.Completed =
    ToolExecutorResult.Completed(
        output = output,
        modelContent = JsonObject(output - "usageBytesAfter" - additionalHostFields),
    )
