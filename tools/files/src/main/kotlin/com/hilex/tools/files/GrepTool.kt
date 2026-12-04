package com.hilex.tools.files

import com.hilex.core.workspace.WorkspaceArtifactStore
import com.hilex.tools.framework.ToolRegistry

object GrepTool {
    fun descriptor() = SearchToolContract.descriptor(content = true)

    fun executor(store: WorkspaceArtifactStore) = SearchToolContract.executor(store, content = true)

    fun register(
        registry: ToolRegistry,
        store: WorkspaceArtifactStore,
    ) = registry.register(descriptor(), executor(store))
}
