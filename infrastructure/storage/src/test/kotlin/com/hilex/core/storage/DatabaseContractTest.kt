package com.hilex.core.storage

import com.hilex.core.storage.backup.PortableTables
import com.hilex.core.storage.internal.MiniJson
import com.hilex.core.storage.internal.Value
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Current schema and retained security/transaction contracts; pre-launch baseline stays at version 1. */
class DatabaseContractTest {
    private val expectedTables =
        setOf(
            "sessions",
            "session_access_grants",
            "session_creation_grants",
            "session_creation_receipts",
            "projects",
            "project_sessions",
            "conversation_start_project",
            "workspaces",
            "session_workspaces",
            "model_call_workspaces",
            "connector_installations",
            "session_connectors",
            "connector_endpoints",
            "messages",
            "message_search",
            "message_attachments",
            "message_reference_snapshots",
            "document_snapshots",
            "turns",
            "model_calls",
            "tool_calls",
            "script_call_parents",
            "tool_results",
            "approvals",
            "interaction_receipts",
            "job_observations",
            "proot_jobs",
            "subscription_jobs",
            "executions",
            "artifacts",
            "provider_configs",
            "runtime_installs",
            "plans",
            "goals",
            "goal_runs",
            "goal_turn_bindings",
            "goal_usage_reservations",
            "mcp_servers",
            "mcp_capabilities",
            "skills",
            "skill_snapshots",
            "capability_grants",
            "execution_targets",
            "high_sensitivity_rules",
            "a2a_agents",
            "a2a_capabilities",
            "a2a_tasks",
            "goal_controls",
            "session_permission_configs",
            "tool_availability",
            "session_permission_defaults",
            "session_permission_drafts",
            "session_experts",
            "experts",
            "session_run_controls",
            "session_inputs",
            "session_delegation_receipts",
            "session_input_attachments",
            "tool_call_reviews",
            "turn_runtime_records",
            "turn_review_receipts",
        )

    private fun schemaPath(): File {
        val property = System.getProperty("helix.schema.dir")
        val candidate =
            if (property.isNullOrBlank()) {
                File("src/androidTest/assets/com.hilex.core.storage.HelixDatabase/1.json")
            } else {
                File(property, "com.hilex.core.storage.HelixDatabase/1.json")
            }
        assertTrue("schema export not found at ${candidate.absolutePath}", candidate.isFile)
        return candidate
    }

    private fun database(): Value.Obj {
        val root = MiniJson.parse(schemaPath().readText()) as? Value.Obj ?: error("schema export must be an object")
        return root.entries.getValue("database") as Value.Obj
    }

    private fun entities(): List<Value.Obj> =
        ((database().entries.getValue("entities") as Value.Arr).items).map { it as Value.Obj }

    private fun entity(table: String): Value.Obj =
        entities().single { (it.entries.getValue("tableName") as Value.Str).value == table }

    private fun columns(table: String): List<String> =
        (entity(table).entries.getValue("fields") as Value.Arr).items.map {
            ((it as Value.Obj).entries.getValue("columnName") as Value.Str).value
        }

    @Test fun `saved expert library has independent identity without a session foreign key`() {
        assertEquals(setOf("id", "displayName", "instruction"), columns("experts").toSet())
        assertFalse(entity("experts").entries.containsKey("foreignKeys"))
    }

    @Test
    fun `exported schema is the complete current version`() {
        val database = database()
        assertEquals(1L, (database.entries.getValue("version") as Value.Num).value)
        val tables = entities().map { (it.entries.getValue("tableName") as Value.Str).value }
        assertEquals(expectedTables, tables.toSet())
        assertEquals(expectedTables.size, tables.size)
    }

    @Test fun crossSessionScopeAndCreationReceiptsHaveDistinctDurableIdentities() {
        assertEquals(
            listOf("sourceSessionId", "targetSessionId", "readHistory", "manageMetadata", "revision", "delegateTasks"),
            columns("session_access_grants"),
        )
        assertEquals(
            listOf("sourceSessionId", "inputId", "requestKey").toSet(),
            columns("session_delegation_receipts").toSet(),
        )
        assertTrue(
            setOf(
                "inputOrigin",
                "delegationSourceSessionId",
                "delegationSourceTurnId",
                "delegationSourceCallId",
                "delegationRequestKey",
                "delegationGrantRevision",
            ).all { it in columns("session_inputs") },
        )
        assertEquals(listOf("sourceSessionId", "allowed", "revision"), columns("session_creation_grants"))
        assertEquals(
            listOf(
                "sourceSessionId",
                "requestKey",
                "title",
                "createdSessionId",
                "sourceTurnId",
                "sourceCallId",
                "grantRevision",
                "createdAt",
            ),
            columns("session_creation_receipts"),
        )
        mapOf(
            "session_access_grants" to listOf("sourceSessionId", "targetSessionId"),
            "session_creation_grants" to listOf("sourceSessionId"),
            "session_delegation_receipts" to listOf("sourceSessionId", "requestKey"),
            "session_creation_receipts" to listOf("sourceSessionId", "requestKey"),
        ).forEach { (table, key) ->
            val primaryKey = entity(table).entries.getValue("primaryKey") as Value.Obj
            val names = primaryKey.entries.getValue("columnNames") as Value.Arr
            assertEquals(key, names.items.map { (it as Value.Str).value })
        }
    }

    @Test
    fun `every portable backup table and typed column exists in the current schema`() {
        assertEquals(PortableTables.columns.keys, PortableTables.integers.keys)
        val localOnly =
            setOf(
                "conversation_start_project",
                "session_access_grants",
                "session_creation_grants",
                "session_creation_receipts",
                "message_search",
                "approvals",
                "interaction_receipts",
                "job_observations",
                "runtime_installs",
                "goal_usage_reservations",
                "mcp_capabilities",
                "capability_grants",
                "execution_targets",
                "high_sensitivity_rules",
                "a2a_capabilities",
                "a2a_tasks",
                "session_permission_configs",
                "tool_availability",
                "session_permission_defaults",
                "session_permission_drafts",
                "session_delegation_receipts",
                "turn_runtime_records",
                "proot_jobs",
                "subscription_jobs",
            )
        assertEquals(expectedTables - localOnly, PortableTables.columns.keys)
        PortableTables.columns.forEach { (table, portableColumns) ->
            // Only the original host can attest that a job handle is a current observation.
            val excluded = if (table == "tool_calls") setOf("jobObservation") else emptySet()
            assertEquals("Portable fields in $table", columns(table).toSet() - excluded, portableColumns.toSet())
            assertEquals("Duplicate portable column in $table", portableColumns.size, portableColumns.toSet().size)
            val fields = (entity(table).entries.getValue("fields") as Value.Arr).items.map { it as Value.Obj }
            val integers = fields.filter { (it.entries.getValue("affinity") as Value.Str).value == "INTEGER" }
            assertEquals(
                "Portable integer fields in $table",
                integers.map { (it.entries.getValue("columnName") as Value.Str).value }.toSet() - excluded,
                PortableTables.integers.getValue(table),
            )
        }
    }

    @Test fun documentSnapshotsAndInternalObservationsAreDurableFacts() {
        assertEquals(listOf("id", "sessionId", "sourcePath", "format", "contentRef"), columns("document_snapshots"))
        assertTrue("purpose" in columns("artifacts"))
        val entity = entities().single { (it.entries.getValue("tableName") as Value.Str).value == "document_snapshots" }
        val sql = (entity.entries.getValue("createSql") as Value.Str).value
        assertTrue(sql.contains("REFERENCES `sessions`(`id`)"))
        assertTrue(sql.contains("ON DELETE CASCADE"))
    }

    @Test
    fun `foreign-key metadata is reflected in every relation create statement`() {
        entities().forEach { entity ->
            val table = (entity.entries.getValue("tableName") as Value.Str).value
            val createSql = (entity.entries.getValue("createSql") as Value.Str).value
            val foreignKeys = entity.entries["foreignKeys"] as? Value.Arr
            assertTrue("$table createSql is empty", createSql.isNotBlank())
            if (foreignKeys?.items?.isNotEmpty() == true) {
                assertTrue("$table must declare FOREIGN KEY", createSql.contains("FOREIGN KEY"))
            }
        }
    }

    @Test
    fun `current turn recovery and review facts are first-class baseline columns`() {
        assertTrue("recoveryFromTurnId" in columns("turns"))
        assertEquals(
            listOf(
                "id",
                "turnId",
                "callId",
                "name",
                "version",
                "argsJson",
                "argsHash",
                "state",
                "modelIntent",
                "modelCallId",
                "callIndex",
                "ordinal",
                "createdAt",
                "executionStarted",
                "jobObservation",
                "correctableRejection",
            ),
            columns("tool_calls"),
        )
        assertEquals(
            listOf(
                "turnId",
                "version",
                "providerId",
                "modelId",
                "providerSnapshot",
                "mode",
                "chatToolsEnabled",
                "budgetsJson",
                "reasoning",
                "goalBudgetsJson",
                "expertProfileJson",
                "consumedModelCalls",
                "consumedTokens",
                "admittedToolRounds",
            ),
            columns("turn_runtime_records"),
        )
        assertEquals(
            listOf("turnId", "clientActionId", "actionFingerprint"),
            columns("turn_review_receipts"),
        )
        assertEquals(
            listOf("toolCallId", "decision", "reviewedAt"),
            columns("tool_call_reviews"),
        )
    }

    @Test
    fun `session workbench facts are first class baseline columns`() {
        assertEquals(
            listOf(
                "sessionId",
                "mode",
                "chatToolsEnabled",
                "turnOutputBudgetJson",
                "reasoning",
                "goalContinuationBudgetJson",
                "configVersion",
                "revision",
                "createdAtEpoch",
                "updatedAtEpoch",
                "immediateMessages",
            ),
            columns("session_run_controls"),
        )
        assertEquals(
            listOf(
                "sessionId",
                "profileId",
                "displayName",
                "instruction",
                "recommendedSkillIdsJson",
                "recommendedConnectorIdsJson",
                "recommendedMode",
                "revision",
                "createdAtEpoch",
                "updatedAtEpoch",
            ),
            columns("session_experts"),
        )
        assertEquals(
            listOf(
                "rowId",
                "messageId",
                "ordinal",
                "sourceSessionId",
                "sourceSessionTitle",
                "selectionKind",
                "sourceMessageIdsJson",
                "contentRef",
                "contentSha256",
                "createdAtEpoch",
            ),
            columns("message_reference_snapshots"),
        )
        assertTrue("referenceContentRef" in columns("session_inputs"))
        assertTrue("referenceContentSha256" in columns("session_inputs"))
        assertTrue("knowledgeReferencesJson" in columns("session_inputs"))
    }

    @Test
    fun `approval binding and secret storage stay fail closed in the baseline`() {
        assertEquals(
            listOf("id", "toolCallId", "bindingHash", "decision", "decidedAt", "consumedAt", "expiresAt"),
            columns("approvals"),
        )
        for (table in listOf("provider_configs", "mcp_servers")) {
            val lower = columns(table).map(String::lowercase)
            assertFalse(lower.any { it in setOf("apikey", "api_key", "token", "secret", "password") })
        }
        assertTrue("secretAlias" in columns("provider_configs"))
    }

    @Test
    fun `legacy internal tables are absent from the baseline`() {
        val tables = entities().map { (it.entries.getValue("tableName") as Value.Str).value }.toSet()
        assertFalse("audit_events" in tables)
        assertFalse("tool_approval_preferences" in tables)
        assertFalse("tool_registration_baseline" in tables)
        assertFalse("tool_baseline_meta" in tables)
        assertFalse("composer_drafts" in tables)
    }
}
