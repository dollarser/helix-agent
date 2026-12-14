package com.hilex.tools.root

import com.hilex.core.model.Capability
import com.hilex.core.model.Clock
import com.hilex.core.model.ExecutionTargetType
import com.hilex.core.model.NoCancellation
import com.hilex.core.model.ToolOperationClass
import com.hilex.tools.framework.ExecutableToolCall
import com.hilex.tools.framework.ToolExecutorResult
import com.hilex.tools.framework.ToolSchemaValidation
import com.hilex.tools.framework.ToolSchemaValidator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.Instant

class RootToolsTest {
    private val port = FakeOperationPort()
    private val clock =
        object : Clock {
            override fun now() = Instant.parse("2026-09-05T00:00:00Z")
        }
    private val sessions = RootSessionManager(clock, port::status) {}
    private val tools = RootTools(port, sessions)

    @Test fun logReadModelRetainsOnlyTheLineMinimum() {
        val log = tools.descriptors().single { it.name.value == RootTools.LOG_READ }
        val fields = log.modelInputSchema.getValue("properties").jsonObject
        assertEquals(setOf("type", "description", "minimum"), fields.getValue("maxLines").jsonObject.keys)
        assertEquals(setOf("type"), fields.getValue("minPriority").jsonObject.keys)
        assertEquals(setOf("type", "properties"), log.modelInputSchema.keys)
    }

    @Test
    fun contractsExplainEveryInputAndRejectUnsupportedLogSeverity() {
        for (descriptor in tools.descriptors()) {
            assertFalse(descriptor.description.startsWith("High-level bounded Root read"))
            descriptor.inputSchema["properties"]?.jsonObject?.forEach { (name, schema) ->
                assertTrue("${descriptor.name.value}.$name", schema.jsonObject["description"] != null)
            }
        }
        val schema = tools.descriptors().single { it.name.value == RootTools.LOG_READ }.inputSchema
        for (priority in listOf("V", "D", "I", "W", "E", "F", "S")) {
            assertEquals(
                com.hilex.tools.framework.ToolSchemaValidation.Valid,
                com.hilex.tools.framework.ToolSchemaValidator
                    .validate(schema, json("minPriority" to priority)),
            )
        }
        assertTrue(
            com.hilex.tools.framework.ToolSchemaValidator
                .validate(schema, json("minPriority" to "X"))
                is com.hilex.tools.framework.ToolSchemaValidation.Invalid,
        )
        val status = tools.descriptors().single { it.name.value == RootTools.STATUS }
        assertEquals(
            com.hilex.tools.framework.ToolSchemaValidation.Valid,
            com.hilex.tools.framework.ToolSchemaValidator.validate(
                status.outputSchema,
                completed(execute(RootTools.STATUS, JsonObject(emptyMap()))),
            ),
        )
    }

    @Test
    fun integralRepresentationsKeepLimitsAndInvalidValuesDoNotReachRoot() {
        sessions.start()
        for (token in listOf("2", "2.0", "2e0", "20e-1")) {
            completed(
                execute(
                    RootTools.PROCESS_LIST,
                    kotlinx.serialization.json.Json
                        .parseToJsonElement("""{"limit":$token}""")
                        .jsonObject,
                ),
            )
            assertEquals(RootOperationRequest.ProcessList(2), port.requests.last())
        }
        val count = port.requests.size
        for (token in listOf("null", "true", "[]", "{}", "\"2\"", "1.5", "0", "-1", "1e10001")) {
            assertTrue(
                execute(
                    RootTools.PROCESS_LIST,
                    kotlinx.serialization.json.Json
                        .parseToJsonElement("""{"limit":$token}""")
                        .jsonObject,
                ) is ToolExecutorResult.Failed,
            )
        }
        assertEquals(count, port.requests.size)
    }

    @Test
    fun oversizedWindowsReachRootAtTheirOperationBudgets() {
        sessions.start(mapOf("system" to "/system/etc"))
        val huge = JsonPrimitive(2147483648L)
        val files = json("scopeId" to "system", "relativePath" to "hosts")

        fun check(
            name: String,
            input: JsonObject,
            expected: RootOperationRequest,
        ) {
            val schema = tools.descriptors().single { it.name.value == name }.inputSchema
            assertEquals(ToolSchemaValidation.Valid, ToolSchemaValidator.validate(schema, input))
            completed(execute(name, input))
            assertEquals(expected, port.requests.last())
        }
        port.next = RootOperationResult.File(RootFileChunk(byteArrayOf(), 0, 0, true))
        check(
            RootTools.FILE_READ,
            JsonObject(files + ("maxBytes" to huge)),
            RootOperationRequest.FileRead("/system/etc", "/system/etc/hosts", 0, RootTools.MAX_FILE_BYTES),
        )
        port.next = RootOperationResult.Processes(emptyList())
        check(
            RootTools.PROCESS_LIST,
            JsonObject(mapOf("limit" to huge)),
            RootOperationRequest.ProcessList(RootTools.MAX_PROCESSES),
        )
        port.next = RootOperationResult.Logs(emptyList())
        check(
            RootTools.LOG_READ,
            JsonObject(mapOf("maxLines" to huge)),
            RootOperationRequest.LogRead(RootTools.MAX_LOG_LINES, "I"),
        )
    }

    @Test
    fun registryContainsOnlyFiveHighLevelReadsWithCorrectRiskAndTarget() {
        val descriptors = tools.descriptors()
        assertEquals(
            listOf("root_file_read", "root_log_read", "root_package_info", "root_process_list", "root_status"),
            descriptors.map { it.name.value }.sorted(),
        )
        assertFalse(descriptors.any { it.name.value == "root.exec" })
        assertTrue(descriptors.all { it.executionTarget == ExecutionTargetType.LOCAL_ROOT })
        assertEquals(
            ToolOperationClass.READ_ONLY,
            descriptors.single { it.name.value == RootTools.STATUS }.operationClass,
        )
        assertTrue(descriptors.single { it.name.value == RootTools.STATUS }.requiredCapabilities.isEmpty())
        assertEquals(
            ToolOperationClass.READ_ONLY,
            descriptors.single { it.name.value == RootTools.FILE_READ }.operationClass,
        )
        assertEquals(
            setOf(Capability.ROOT_SHELL),
            descriptors
                .single {
                    it.name.value == RootTools.FILE_READ
                }.requiredCapabilities,
        )
    }

    @Test
    fun statusIsObservationalAndDoesNotNeedSession() {
        val output = completed(execute(RootTools.STATUS, buildJsonObject {}))
        assertEquals("granted", output["grant"]?.jsonPrimitive?.content)
        assertEquals("inactive", output["session"]?.jsonPrimitive?.content)
        assertTrue(output.getValue("scopeIds").jsonArray.isEmpty())
        sessions.start(mapOf("config" to "/system/etc"))
        val active = completed(execute(RootTools.STATUS, buildJsonObject {}))
        assertEquals(listOf(JsonPrimitive("config")), active.getValue("scopeIds").jsonArray.toList())
        assertFalse(active.toString().contains("/system/etc"))
        sessions.close()
        assertTrue(completed(execute(RootTools.STATUS, buildJsonObject {})).getValue("scopeIds").jsonArray.isEmpty())
        assertTrue(port.requests.isEmpty())
    }

    @Test
    fun fileReadResolvesOpaqueScopeAndReturnsBoundedUtf8() {
        sessions.start(mapOf("system" to "/system/etc"))
        port.next = RootOperationResult.File(RootFileChunk("hello".toByteArray(), 0, 5, true))
        val output = completed(execute(RootTools.FILE_READ, json("scopeId" to "system", "relativePath" to "hosts")))
        assertEquals("hello", output["content"]?.jsonPrimitive?.content)
        assertEquals("system", output["scopeId"]?.jsonPrimitive?.content)
        assertFalse(output.toString().contains("/system/etc"))
        assertEquals(
            RootOperationRequest.FileRead("/system/etc", "/system/etc/hosts", 0, RootTools.DEFAULT_FILE_BYTES),
            port.requests.single(),
        )
    }

    @Test
    fun processPackageAndLogsStayTypedBoundedAndLogsAreRedacted() {
        sessions.start()
        port.next = RootOperationResult.Package(RootPackageRecord("com.example.app", 1234, "/data/app/base.apk", "1"))
        completed(execute(RootTools.PACKAGE_INFO, json("packageName" to "com.example.app")))
        assertTrue(port.requests.last() is RootOperationRequest.PackageInfo)

        port.next = RootOperationResult.Processes(listOf(RootProcessRecord(42, 1000, "system_server")))
        val processes = completed(execute(RootTools.PROCESS_LIST, buildJsonObject {}))
        assertEquals(1, processes["count"]?.jsonPrimitive?.content?.toInt())

        port.next = RootOperationResult.Logs(listOf("token=abc123 Authorization: Bearer secret.value"))
        val logs = completed(execute(RootTools.LOG_READ, buildJsonObject {})).toString()
        assertFalse(logs.contains("abc123"))
        assertFalse(logs.contains("secret.value"))
        assertTrue(logs.contains("redacted"))
    }

    @Test
    fun logLinesAreBoundedBeforeCrossingTheToolOutputBoundary() {
        sessions.start()
        port.next = RootOperationResult.Logs(List(RootTools.MAX_LOG_LINES) { "x".repeat(4_096) })
        val output = completed(execute(RootTools.LOG_READ, buildJsonObject {}))
        val lines = output.getValue("lines").jsonArray
        assertEquals(RootTools.MAX_LOG_LINES, lines.size)
        assertTrue(lines.all { it.jsonPrimitive.content.length <= RootTools.MAX_LOG_LINE_LENGTH })
    }

    @Test
    fun inactiveSessionAndRootServiceFailureNeverBecomeSuccess() {
        assertTrue(execute(RootTools.PROCESS_LIST, buildJsonObject {}) is ToolExecutorResult.Failed)
        // HXA-095: a rejected call must not reach the Root port at all, so it can never
        // trigger a Root request or a system capability probe.
        assertTrue("a rejected call must never reach the Root port", port.requests.isEmpty())
        sessions.start()
        port.next = RootOperationResult.Failed("ROOT_SERVICE_LOST")
        val failed = execute(RootTools.PROCESS_LIST, buildJsonObject {}) as ToolExecutorResult.Failed
        assertEquals("ROOT_SERVICE_LOST", failed.detail)
        assertTrue(failed.sideEffectFree)
    }

    @Test
    fun structuredBoundaryHasNoGenericCommandOrSecretInput() {
        val fields =
            listOf(
                RootOperationRequest.FileRead::class.java,
                RootOperationRequest.PackageInfo::class.java,
                RootOperationRequest.ProcessList::class.java,
                RootOperationRequest.LogRead::class.java,
            ).flatMap { type -> type.declaredFields.map { field -> field.name } }
        assertFalse(
            fields.any {
                it.contains("command", ignoreCase = true) || it.contains("secret", ignoreCase = true) ||
                    it.contains("token", ignoreCase = true)
            },
        )
    }

    @Test
    fun processListSkipsEntriesThatDieOrAreMalformedDuringTheScan() {
        // A real /proc scan races with the system: a process can exit between the directory
        // listing and the per-entry read (its `status` file vanishes), and some entries can be
        // malformed. The scan must skip those individually instead of failing the whole tool.
        val procRoot =
            Files.createTempDirectory("hxa095-proc").toFile().apply {
                deleteOnExit()
            }
        val live = File(procRoot, "123").apply { mkdirs() }
        File(live, "status").writeText("Name:\tinit\nPid:\t123\nUid:\t0\t0\t0\t0\n")
        val live2 = File(procRoot, "456").apply { mkdirs() }
        File(live2, "status").writeText("Name:\tsurfaceflinger\nPid:\t456\nUid:\t1000\t1000\t1000\t1000\n")
        // Process that died after the listing: numeric dir, but no `status` file.
        File(procRoot, "789").mkdirs()
        // Malformed entry: readable `status` but missing the Name/Uid fields.
        File(File(procRoot, "321").apply { mkdirs() }, "status").writeText("nothing: useful\n")
        // Non-numeric entry: filtered out before reading.
        File(procRoot, "self").mkdirs()

        val operations = RootServiceOperations(null, procRoot)
        val result = operations.execute(RootOperationRequest.ProcessList(100))
        val processes = result as? RootOperationResult.Processes
        assertNotNull("a racing entry must not fail the whole scan", processes)
        assertEquals(
            listOf(
                RootProcessRecord(123, 0, "init"),
                RootProcessRecord(456, 1000, "surfaceflinger"),
            ),
            processes?.records,
        )
    }

    private fun execute(
        name: String,
        args: JsonObject,
    ) = tools.executor(name).execute(
        ExecutableToolCall(
            "call",
            name,
            "1",
            args,
            ExecutionTargetType.LOCAL_ROOT,
            clock.now().plusSeconds(30),
            NoCancellation,
        ),
    )

    private fun completed(result: ToolExecutorResult): JsonObject =
        (result as ToolExecutorResult.Completed).output.jsonObject

    private fun json(vararg pairs: Pair<String, String>) =
        buildJsonObject {
            pairs.forEach { (key, value) -> put(key, JsonPrimitive(value)) }
        }
}

private class FakeOperationPort : RootOperationPort {
    var access = RootAccessStatus(RootGrantState.GRANTED, RootServiceState.CONNECTED)
    var next: RootOperationResult = RootOperationResult.Processes(emptyList())
    val requests = mutableListOf<RootOperationRequest>()

    override fun status() = access

    override fun execute(request: RootOperationRequest): RootOperationResult {
        requests += request
        return next
    }
}
