package com.hilex.feature.conversation.presentation

/** Hilex envelope fields only. Document bodies and extension results may use the same names. */
internal fun recordMetadata(
    name: String,
    path: List<String>,
): Set<String> =
    when (name) {
        in sessionTools -> sessionPaths[path].orEmpty()
        in browserTools -> browserPaths[path].orEmpty()
        in linuxTools -> linuxPaths[path].orEmpty()
        "knowledge_read", "knowledge_search" -> knowledgePaths[path].orEmpty()
        "read_mcp_resource" -> if (path == listOf("resource", "contents", "*")) setOf("contentHash") else emptySet()
        else -> if (path.isEmpty()) rootOnlyFields[name].orEmpty() else emptySet()
    }

private val browserTools =
    setOf(
        "browser_open",
        "browser_navigate",
        "browser_search",
        "browser_tabs",
        "browser_reload",
        "browser_history",
        "browser_snapshot",
        "browser_find",
        "browser_wait",
        "browser_click",
        "browser_type",
        "browser_upload",
        "browser_press",
        "browser_submit",
        "browser_select",
        "browser_screenshot",
        "browser_scroll",
        "browser_download",
    )
private val browserPaths =
    mapOf(
        emptyList<String>() to setOf("tabId", "token", "navigationGeneration"),
        listOf("tabs", "*") to setOf("tabId", "navigationGeneration"),
        listOf("nodes", "*") to setOf("token"),
        listOf("links", "*") to setOf("token"),
        listOf("matches", "*") to setOf("token"),
    )
private val linuxTools = setOf("bash", "code_linux_job_status", "code_linux_job_cancel", "code_linux_job_collect")
private val linuxPaths =
    mapOf(
        emptyList<String>() to setOf("jobId", "originalCallId", "executionId", "terminalCommit"),
        listOf("execution") to setOf("jobId"),
    )
private val rootOnlyFields =
    mapOf(
        "session_create" to setOf("requestKey", "sessionId"),
        "write" to setOf("sha256", "previousSha256"),
        "edit" to setOf("sha256", "previousSha256"),
        "files_copy" to setOf("sha256"),
        "files_move" to setOf("sha256"),
        "files_archive" to setOf("sha256"),
        "view_image" to setOf("artifactId", "sha256"),
        "web_fetch" to setOf("contentHash"),
        "tools_read_result" to setOf("resultRef", "logRef"),
        "code_linux_job_read_log" to setOf("logRef", "contentHash", "executionId", "jobId", "cursor", "nextCursor"),
    )
private val sessionTools =
    setOf(
        "session_history",
        "session_search",
        "session_read",
        "session_status",
        "session_list",
        "session_archive",
        "session_restore",
        "session_rename",
        "session_queue",
        "session_steer",
    )
private val messageIdentity = setOf("messageId", "contentHash", "turnId", "sourceSessionId", "sessionId", "citation")
private val originIdentity = setOf("sourceCallId", "sourceSessionId", "sourceTurnId")
private val sessionPaths =
    mapOf(
        emptyList<String>() to messageIdentity +
            setOf(
                "referenceMessageId",
                "referenceHash",
                "targetSessionId",
                "currentTurnId",
                "activeTurnId",
                "cursor",
                "inputId",
                "requestKey",
                "expectedTurnId",
                "consumedTurnId",
                "requestModelCallId",
            ),
        listOf("entries", "*") to messageIdentity,
        listOf("origin") to originIdentity,
        listOf("entries", "*", "origin") to originIdentity,
    )
private val knowledgeIdentity = setOf("id", "contentHash", "sourceRevision", "citation")
private val knowledgePaths =
    mapOf(
        emptyList<String>() to knowledgeIdentity + setOf("referenceInputId", "referenceHash", "cursor", "nextCursor"),
        listOf("items", "*") to knowledgeIdentity,
        listOf("items", "*", "originalRead") to knowledgeIdentity,
        listOf("originalRead") to knowledgeIdentity,
        listOf("references", "*") to knowledgeIdentity,
        listOf("related", "*") to knowledgeIdentity,
    )
