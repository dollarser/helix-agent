package com.hilex.app.vision

import com.hilex.app.application.tools.BoundFileIdentity
import com.hilex.core.model.ArtifactRef
import com.hilex.core.model.ImageBinding
import com.hilex.core.model.ImageReference
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.core.storage.content.FileContentStore
import com.hilex.core.storage.entity.ToolCallEntity
import com.hilex.core.storage.entity.ToolResultEntity
import com.hilex.core.workspace.FileScopePath
import com.hilex.tools.files.ViewImageTool
import com.hilex.tools.framework.SessionPermissionDecisionAudit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolImageDisclosurePolicyTest {
    private val full = SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS)
    private val trusted = SessionPermissionConfig.of(SessionPermissionMode.WORKSPACE_TRUSTED)
    private val root = FileScopePath("ws", "photos")
    private val inside = "scope:ws:photos/a.png"
    private val outside = "scope:ws:photos-other/a.png"

    @Test fun onlyTheActualPresetsWaiveDisclosure() {
        assertTrue(permits(full, "browser_screenshot", "{}"))
        assertTrue(permits(full, "view_image", """{"path":"$outside"}"""))
        assertFalse(permits(full, "mobile_capture_series", "{}"))
        assertFalse(permits(full, "mobile_screen", """{"view":"image"}"""))
        val args = """{"path":"$inside"}"""
        assertTrue(permits(trusted, "view_image", args))
        listOf(SessionPermissionMode.READ_ONLY, SessionPermissionMode.APPROVAL_REQUIRED).forEach {
            assertFalse(permits(SessionPermissionConfig.of(it), "view_image", args))
        }
        assertFalse(permits(SessionPermissionConfig.custom(full.rules), "view_image", args))
        assertFalse(permits(full.copy(rules = emptyMap()), "view_image", args))
    }

    @Test fun workspaceMeansSourceNotOutputOrModelClaims() {
        assertFalse(permits(trusted, "view_image", """{"path":"$outside"}"""))
        assertFalse(permits(trusted, "view_image", """{"path":"scope:other:photos/a.png"}"""))
        assertFalse(permits(trusted, "browser_screenshot", """{"path":"$inside"}"""))
        val args = """{"documentRef":"snapshot","path":"$inside"}"""
        assertTrue(permits(trusted, "documents_view", args, inside))
        assertFalse(permits(trusted, "documents_view", args, outside))
        assertFalse(permits(trusted, "documents_view", args))
        assertFalse(
            sourcePermitted(trusted, "view_image", """{"path":"$inside"}""", BoundFileIdentity(), { null }, { null }),
        )
    }

    @Test fun fullAccessStillRequiresTheSameVerifiedProducerAndOriginalArguments() {
        val args = """{"path":"$inside"}"""
        val call =
            ToolCallEntity(
                "local",
                "t",
                "local",
                "view_image",
                "1",
                args,
                FileContentStore.sha256Hex(args.toByteArray()),
                "COMPLETED",
            )
        val result = ToolResultEntity("result", call.id, "SUCCEEDED", "", null, true)
        assertTrue(verifiedImageProducer(call, result, call.name))
        assertFalse(verifiedImageProducer(call, null, call.name))
        assertFalse(verifiedImageProducer(call, result.copy(toolCallId = "other"), call.name))
        assertFalse(verifiedImageProducer(call, result.copy(verified = false), call.name))
        assertFalse(verifiedImageProducer(call.copy(state = "NEEDS_REVIEW"), result, call.name))
        assertFalse(verifiedImageProducer(call.copy(argsJson = "{}"), result, call.name))
        assertFalse(verifiedImageProducer(call, result, "documents_view"))
    }

    @Test fun onlyTheLocalCallReferenceAndOrderedBoundVisualIdentifyTheSource() {
        val hash = "a".repeat(64)
        val image = ImageReference(ArtifactRef("asset"), "image/png", ImageBinding("s", "m", hash, "t"))
        val fact = """{"artifactId":"asset","sha256":"$hash","mediaType":"image/png"}"""
        val body = """{"id":"wire","callRef":"t/local","status":"SUCCEEDED","visualArtifacts":[$fact]}"""

        fun local(
            json: String,
            ordinal: Int = 0,
        ) = observationCallId(Json.parseToJsonElement(json).jsonObject, image, ordinal)
        assertEquals("local", local(body))
        assertNull(local(body, 1))
        assertNull(local(body.replace("t/local", "other/local")))
        assertNull(local(body.replace("callRef", "suggestedRef")))
        assertNull(local(body.replace("asset", "other")))
        assertNull(local(body.replace(hash, "b".repeat(64))))
    }

    @Test fun externalApprovalOnlyOffersDeliveryForADeterminedWorkspaceTrustedRead() {
        val descriptor = ViewImageTool.descriptor()
        val decision =
            SessionPermissionDecisionAudit(
                mode = "WORKSPACE_TRUSTED",
                configVersion = 1,
                effects = listOf("FILE_READ_EXTERNAL"),
                undeterminedEffects = emptyList(),
                rmCommandHit = false,
                outcome = "REQUIRES_APPROVAL",
            )
        assertTrue(offersSnapshotApproval(descriptor, decision))
        assertFalse(offersSnapshotApproval(descriptor, decision.copy(mode = "READ_ONLY")))
        assertFalse(offersSnapshotApproval(descriptor, decision.copy(effects = listOf("FILE_READ_WORKSPACE"))))
        assertFalse(offersSnapshotApproval(descriptor, decision.copy(undeterminedEffects = decision.effects)))
        assertFalse(offersSnapshotApproval(descriptor, decision.copy(outcome = "DENIED")))
    }

    private fun permits(
        config: SessionPermissionConfig,
        tool: String,
        args: String,
        documentSource: String? = null,
    ) = sourcePermitted(config, tool, args, BoundFileIdentity(), { root }, {
        documentSource.takeIf { _ ->
            it ==
                "snapshot"
        }
    })
}
