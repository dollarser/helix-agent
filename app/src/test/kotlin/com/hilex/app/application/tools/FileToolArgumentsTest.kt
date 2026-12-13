package com.hilex.app.application.tools

import com.hilex.app.application.tools.FileToolArguments
import com.hilex.core.workspace.FileScopePath
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class FileToolArgumentsTest {
    @Test fun deeplyNestedArgumentsRemainUnchangedForOrdinaryRejection() {
        val original = "{\"path\":\"notes.txt\",\"extra\":" + "[".repeat(10000) + "0" + "]".repeat(10000) + "}"
        assertEquals(original, FileToolArguments.bindRequest(original, FileScopePath("first", "project"), "read"))
    }

    @Test fun schemaProjectionPreservesDecimalDefaultsForFileAndOtherTools() {
        val input =
            Json
                .parseToJsonElement(
                    """{"type":"object","properties":{"path":{"type":"string"},""" +
                        """"value":{"type":"number","default":0.7""" +
                        ""","minimum":-1.25e-3,"enum":[0.123456789012345678901,1e400]}}}""",
                ).jsonObject
        for (name in listOf("write", "bfcl_sample")) {
            val descriptor =
                com.hilex.tools.files.WriteTool.descriptor().copy(
                    name =
                        com.hilex.core.model
                            .ToolName(name),
                    inputSchema = input,
                    modelInputOverride = null,
                )
            val projected =
                Json
                    .parseToJsonElement(
                        FileToolArguments.modelSchema(descriptor).inputSchemaJson,
                    ).jsonObject
            assertEquals(input["properties"]!!.jsonObject["value"], projected["properties"]!!.jsonObject["value"])
        }
    }

    @Test fun officeEditFreezesOnlySourcePathBeforeApproval() {
        val descriptor =
            com.hilex.extensions.documents.OfficeTextTool
                .descriptor()
        assertEquals(true, FileToolArguments.handles(descriptor))
        val args = """{"path":"report.docx","filename":"edited.docx","sourceSha256":"pinned","oldText":"../literal"}"""
        val tool = descriptor.name.value
        val bound = FileToolArguments.bindRequest(args, FileScopePath("first", "project"), tool)
        val body = Json.parseToJsonElement(bound).jsonObject
        assertEquals("scope:first:project/report.docx", body.getValue("path").jsonPrimitive.content)
        assertEquals("edited.docx", body.getValue("filename").jsonPrimitive.content)
        assertEquals("pinned", body.getValue("sourceSha256").jsonPrimitive.content)
        assertEquals("../literal", body.getValue("oldText").jsonPrimitive.content)
        assertEquals(bound, FileToolArguments.bindRequest(bound, FileScopePath("changed", "later"), tool))
    }

    @Test fun inPlaceOfficeEditNeverRebindsToALaterDirectory() {
        val descriptor =
            com.hilex.extensions.documents.DocumentTools
                .descriptor("edit")
        assertEquals(true, FileToolArguments.handles(descriptor))
        val args = """{"path":"deck.pptx","sourceSha256":"pinned","newText":"scope:other:not-a-path"}"""
        val tool = descriptor.name.value
        val bound = FileToolArguments.bindRequest(args, FileScopePath("first", "project"), tool)
        val expected = Json.parseToJsonElement(args.replace("deck.pptx", "scope:first:project/deck.pptx"))
        assertEquals(expected, Json.parseToJsonElement(bound))
        assertEquals(bound, FileToolArguments.bindRequest(bound, FileScopePath("other", "later"), tool))
    }

    @Test fun skillImportSourceIsFrozenBeforeApprovalWithoutChangingReviewBinding() {
        for (tool in listOf("skills_preview", "skills_install")) {
            val input =
                if (tool == "skills_install") {
                    """{"path":".agents/skills/demo","previewId":"reviewed"}"""
                } else {
                    """{"path":".agents/skills/demo"}"""
                }
            val bound = FileToolArguments.bindRequest(input, FileScopePath("first", "project"), tool)
            val body = Json.parseToJsonElement(bound).jsonObject
            assertEquals("scope:first:project/.agents/skills/demo", body.getValue("path").jsonPrimitive.content)
            assertEquals(Json.parseToJsonElement(input).jsonObject["previewId"], body["previewId"])
            assertEquals(bound, FileToolArguments.bindRequest(bound, FileScopePath("other", "later"), tool))
        }
    }

    @Test fun skillWorkspaceIsFrozenWithoutRetargetingSnapshotIdentityOrScriptArguments() {
        val input = """{"source":"USER_IMPORTED","name":"demo","path":"scripts/run.py","args":["../literal",""]}"""
        val first = FileToolArguments.bindRequest(input, FileScopePath("first", "project"), "skills_run")
        val body = Json.parseToJsonElement(first).jsonObject
        assertEquals("scope:first:project", body.getValue("workspace").jsonPrimitive.content)
        assertEquals("USER_IMPORTED", body.getValue("source").jsonPrimitive.content)
        assertEquals("scripts/run.py", body.getValue("path").jsonPrimitive.content)
        assertEquals(Json.parseToJsonElement(input).jsonObject.getValue("args"), body.getValue("args"))
        assertEquals(first, FileToolArguments.bindRequest(first, FileScopePath("second", "other"), "skills_run"))
    }

    @Test fun linuxWorkspaceIsBoundBeforeApprovalAndDoesNotFollowLaterDirectorySelection() {
        val original = FileScopePath("first", "project")
        val bound = FileToolArguments.bindRequest("""{"script":"pwd"}""", original, "bash")
        val parsed = Json.parseToJsonElement(bound).jsonObject
        assertEquals("scope:first:project", parsed.getValue("workspace").jsonPrimitive.content)
        val rebound = FileToolArguments.bindRequest(bound, FileScopePath("second", "elsewhere"), "bash")
        assertEquals(parsed, Json.parseToJsonElement(rebound).jsonObject)
    }

    @Test fun modelFacingReadAndWriteRetainExecutionPreconditions() {
        for (descriptor in listOf(
            com.hilex.tools.files.WriteTool
                .descriptor(),
            com.hilex.tools.files.ReadTool
                .descriptor(),
        )) {
            val exposed = FileToolArguments.modelSchema(descriptor)
            assertEquals(descriptor.description, exposed.description)
        }
    }

    @Test fun allFileProjectionsPreserveDescriptionsAtTheLegalLimit() {
        val names =
            listOf(
                "read",
                "write",
                "edit",
                "view_image",
                "files_stat",
                "glob",
                "files_mkdir",
                "files_copy",
                "files_move",
                "files_delete",
                "files_archive",
                "files_extract",
            )
        for (name in names) {
            val original =
                com.hilex.tools.files.WriteTool.descriptor().copy(
                    name =
                        com.hilex.core.model
                            .ToolName(name),
                    description = "x".repeat(1024),
                )
            val exposed = FileToolArguments.modelSchema(original)
            assertEquals(original.description, exposed.description)
            assertEquals(
                original.inputSchema["required"],
                Json.parseToJsonElement(exposed.inputSchemaJson).jsonObject["required"],
            )
        }
    }

    @Test fun imageToolUsesTheSameFrozenDirectoryAndModelPathHelp() {
        val descriptor =
            com.hilex.tools.files.ViewImageTool
                .descriptor()
        org.junit.Assert.assertTrue(FileToolArguments.handles(descriptor))
        val schema = FileToolArguments.modelSchema(descriptor)
        org.junit.Assert.assertTrue(schema.inputSchemaJson.contains("current session working directory"))
        val resolved =
            Json
                .parseToJsonElement(
                    FileToolArguments.bindRequest("""{"path":"chart.png"}""", FileScopePath("ws", "project")),
                ).jsonObject
        assertEquals("scope:ws:project/chart.png", resolved.getValue("path").jsonPrimitive.content)
        assertEquals(resolved, FileToolArguments.normalize(resolved, FileScopePath("elsewhere", "other")))
    }

    @Test fun pdfReadingFreezesTheOriginalDirectoryBeforeApprovalAndDispatch() {
        val tool =
            com.hilex.extensions.documents.DocumentTools
                .descriptor("inspect")
        org.junit.Assert.assertTrue(FileToolArguments.handles(tool))
        val bound = FileToolArguments.bindRequest("""{"path":"paper.pdf","page":2}""", FileScopePath("ws", "project"))
        val args = Json.parseToJsonElement(bound).jsonObject
        assertEquals("scope:ws:project/paper.pdf", args["path"]!!.jsonPrimitive.content)
        assertEquals("2", args["page"]!!.jsonPrimitive.content)
        assertEquals(args, FileToolArguments.normalize(args, FileScopePath("different", "directory")))
        org.junit.Assert.assertTrue(
            FileToolArguments.modelSchema(tool).inputSchemaJson.contains("current session working directory"),
        )
    }

    @Test fun inFlightResponseAndStoredHistoryKeepTheRequestDirectory() {
        val firstRequest = FileToolArguments.directory("app", "scope:app:first")
        val nextRequest = FileToolArguments.directory("app", "scope:app:second")
        val arguments = """{"path":"answer.txt","content":"hello"}"""
        // The response arrives after the session has switched, but carries the old request base.
        val oldResponse = Json.parseToJsonElement(FileToolArguments.bindRequest(arguments, firstRequest)).jsonObject
        assertEquals("scope:app:first/answer.txt", oldResponse["path"]!!.jsonPrimitive.content)
        // Dispatch and provider-history replay cannot reinterpret already bound arguments.
        assertEquals(oldResponse, FileToolArguments.normalize(oldResponse, nextRequest))
        val newResponse = Json.parseToJsonElement(FileToolArguments.bindRequest(arguments, nextRequest)).jsonObject
        assertEquals("scope:app:second/answer.txt", newResponse["path"]!!.jsonPrimitive.content)
    }

    @Test fun jobInputsFreezeButArtifactPathsCwdAndScriptStayUnchanged() {
        val args =
            Json
                .parseToJsonElement(
                    """{"files":["a.txt"],"artifacts":["result.txt"],"cwd":"job","script":"cat a.txt"}""",
                ).jsonObject
        val frozen = FileToolArguments.normalize(args, FileScopePath("first", "project"))
        assertEquals(args["artifacts"], frozen["artifacts"])
        assertEquals(args["cwd"], frozen["cwd"])
        assertEquals(args["script"], frozen["script"])
        assertEquals(frozen, FileToolArguments.normalize(frozen, FileScopePath("second", "")))
        assertEquals(
            "scope:first:project/a.txt",
            (frozen["files"] as kotlinx.serialization.json.JsonArray).single().jsonPrimitive.content,
        )
    }

    @Test fun requestBindingPreservesInvalidArgumentsForOrdinaryRejection() {
        val directory = FileScopePath("app", "old")
        for (arguments in listOf("not json", "[]", """{"path":"../escape"}""", """{"path":"/absolute"}""")) {
            assertEquals(arguments, FileToolArguments.bindRequest(arguments, directory))
        }
    }

    @Test fun toolSchemaExplainsRelativePathsWithoutChangingRequiredFields() {
        val descriptor =
            com.hilex.tools.files.WriteTool
                .descriptor()
        val exposed = FileToolArguments.modelSchema(descriptor)
        val schema = Json.parseToJsonElement(exposed.inputSchemaJson).jsonObject
        assertEquals(descriptor.inputSchema["required"], schema["required"])
        assertEquals(descriptor.modelInputSchema["properties"], schema["properties"])
        val pathHelp =
            schema
                .getValue(
                    "properties",
                ).jsonObject
                .getValue("path")
                .jsonObject
                .getValue("description")
                .jsonPrimitive.content
        org.junit.Assert.assertTrue(pathHelp.contains("current session working directory"))
        org.junit.Assert.assertTrue(pathHelp.contains("explicit scope references"))
        val read =
            com.hilex.tools.files.ReadTool
                .descriptor()
        val readSchema = Json.parseToJsonElement(FileToolArguments.modelSchema(read).inputSchemaJson).jsonObject
        assertEquals(read.modelInputSchema["properties"], readSchema["properties"])
    }

    @Test fun nativePathFieldsExposeAllSupportedFormsAtRequestAssembly() {
        for (descriptor in nativeFileDescriptors()) {
            val projected = ToolModelSchemaProjection.project(descriptor)
            val schema = Json.parseToJsonElement(projected.inputSchemaJson).jsonObject
            val properties = schema.getValue("properties").jsonObject
            val execution = descriptor.inputSchema
            assertEquals(execution.getValue("properties").jsonObject.keys, properties.keys)
            assertEquals(execution["required"], schema["required"])
            assertEquals(descriptor.name.value == "view_image", "additionalProperties" in schema)
            org.junit.Assert.assertFalse("description" in schema)
            for ((key, value) in properties) {
                val field = value.jsonObject
                val original =
                    execution
                        .getValue("properties")
                        .jsonObject
                        .getValue(key)
                        .jsonObject
                assertEquals(original.filterKeys { it in setOf("type", "description", "items") }, field)
            }
            val keys = if ("source" in properties) listOf("source", "destination") else listOf("path")
            for (key in keys) {
                val help =
                    properties
                        .getValue(key)
                        .jsonObject
                        .getValue("description")
                        .jsonPrimitive.content
                for (form in listOf(
                    "current session working directory",
                    "scope:<id>:<relativePath>",
                    "Android absolute path",
                )) {
                    org.junit.Assert.assertTrue("${descriptor.name}.$key: $form", form in help)
                }
            }
        }
        val document =
            com.hilex.extensions.documents.DocumentTools
                .descriptor("inspect")
        org.junit.Assert.assertFalse(
            "Android absolute path" in ToolModelSchemaProjection.project(document).inputSchemaJson,
        )
    }

    private fun nativeFileDescriptors() =
        listOf(
            com.hilex.tools.files.ReadTool
                .descriptor(),
            com.hilex.tools.files.WriteTool
                .descriptor(),
            com.hilex.tools.files.EditTool
                .descriptor(),
            com.hilex.tools.files.ViewImageTool
                .descriptor(),
            com.hilex.tools.files.FilesStatTool
                .descriptor(),
            com.hilex.tools.files.GlobTool
                .descriptor(),
            com.hilex.tools.files.GrepTool
                .descriptor(),
            com.hilex.tools.files.FilesMkdirTool
                .descriptor(),
            com.hilex.tools.files.FilesCopyTool
                .descriptor(),
            com.hilex.tools.files.FilesMoveTool
                .descriptor(),
            com.hilex.tools.files.FilesDeleteTool
                .descriptor(),
            com.hilex.tools.files.FilesArchiveTool
                .descriptor(),
            com.hilex.tools.files.FilesExtractTool
                .descriptor(),
        )

    @Test fun relativeAndExplicitPathsUseOneResolverWithoutChangingContent() {
        val args = Json.parseToJsonElement("""{"path":"cnn.py","content":"../keep this text"}""").jsonObject
        val result = FileToolArguments.normalize(args, FileScopePath("app", "work/project"))
        assertEquals("scope:app:work/project/cnn.py", result["path"]!!.jsonPrimitive.content)
        assertEquals(args["content"], result["content"])
        val explicit = Json.parseToJsonElement("""{"path":"scope:other:output/a"}""").jsonObject
        assertEquals(explicit, FileToolArguments.normalize(explicit, FileScopePath("app", "work")))
    }

    @Test fun traversalAndAbsolutePathsAreRejectedBeforeJoining() {
        for (path in listOf("../x", "/sdcard/x", "a/../../x")) {
            val args =
                kotlinx.serialization.json.buildJsonObject {
                    put("path", kotlinx.serialization.json.JsonPrimitive(path))
                }
            assertThrows(IllegalArgumentException::class.java) {
                FileToolArguments.normalize(args, FileScopePath("app", "work/project"))
            }
        }
    }

    @Test fun copyBothPathsResolveAndListDotUsesSelectedDirectory() {
        val args = Json.parseToJsonElement("""{"source":"a","destination":"b","path":"."}""").jsonObject
        val result = FileToolArguments.normalize(args, FileScopePath("app", ""))
        assertEquals("scope:app:a", result["source"]!!.jsonPrimitive.content)
        assertEquals("scope:app:b", result["destination"]!!.jsonPrimitive.content)
        assertEquals("scope:app:.", result["path"]!!.jsonPrimitive.content)
    }

    // The session prompt (SystemPromptContext) and the file tools resolve the working directory
    // through this one helper, so a `scope:` directoryRef must land exactly where the model put
    // it for the three real requests — never re-wrapped under the default scope (the previous
    // prompt bug rendered scope:app:scope:app:work for a selected subdirectory).
    @Test fun workingDirectoryResolutionCoversTheThreeRealRequests() {
        // Default root: no directoryRef → the default scope root.
        assertEquals("scope:app:.", FileToolArguments.directory("app", null).toModelReference())
        // Selected subdirectory: a scope: ref under the default scope resolves to itself.
        val sub = FileToolArguments.directory("app", "scope:app:work/project")
        assertEquals("app", sub.scopeId)
        assertEquals("scope:app:work/project", sub.toModelReference())
        // Other authorized root: a different scope is preserved, not forced under the default.
        val other = FileToolArguments.directory("app", "scope:other:output")
        assertEquals("other", other.scopeId)
        assertEquals("scope:other:output", other.toModelReference())
    }
}
