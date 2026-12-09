package com.hilex.app.chat

import com.hilex.core.model.AttachmentCategory
import com.hilex.core.model.ProviderProtocol
import com.hilex.core.model.ProviderResidence
import com.hilex.core.model.TextAttachmentKind
import com.hilex.core.model.attachment.AttachmentMaterialization
import com.hilex.core.model.attachment.AttachmentSendDecision
import com.hilex.core.model.attachment.SnapshotKind
import com.hilex.core.model.input.ConversationReferenceKind
import com.hilex.core.model.input.ConversationReferenceSnapshotInput
import com.hilex.feature.conversation.R
import com.hilex.feature.conversation.application.EgressDisclosure
import com.hilex.feature.conversation.application.attachment.AttachmentSendAdmission
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachmentSendAdmissionTest {
    @Test fun knowledgeMetadataRequiresConfirmationAndScansTitles() {
        val reference =
            com.hilex.core.model.input.KnowledgeReference(
                "NOTE",
                "synthetic",
                "Synthetic note",
                "a".repeat(64),
                20,
            )

        fun admission(text: String) =
            AttachmentSendAdmission.admit(
                AttachmentSendDecision.Ready(emptyList()),
                "",
                target,
                strings,
                knowledge = listOf(reference.copy(title = text)),
                destinationBoundSend = true,
            ) as AttachmentSendAdmission.Outcome.Egress
        assertTrue(admission("Safe text").decision is EgressDisclosure.Decision.Confirm)
        assertTrue(admission("key is sk-abcdefghijklmnopq").decision is EgressDisclosure.Decision.Rejected)
    }

    private val target =
        EgressDisclosure.EgressTarget(
            providerId = "prov_1",
            providerName = "OpenAI",
            protocol = ProviderProtocol.OPENAI_CHAT_COMPLETIONS,
            origin = "https://api.openai.com",
            residence = ProviderResidence.PUBLIC_CLOUD,
        )

    private val strings: (Int, Array<out Any>) -> String = { id, args ->
        "<$id" + (if (args.isEmpty()) "" else args.joinToString(prefix = "(", postfix = ")")) + ">"
    }

    private fun att(
        fileName: String,
        content: String,
        kind: TextAttachmentKind = TextAttachmentKind.TXT,
    ) = AttachmentMaterialization.Text(
        fileName = fileName,
        kind = kind,
        content = content,
        sha256 = SHA,
        truncated = false,
        sizeBytes = content.toByteArray().size.toLong(),
    )

    @Test
    fun pureTextSendProceedsUnchanged() {
        // No attachments: the admission reproduces today's pure-text egress exactly — no regression.
        val outcome = AttachmentSendAdmission.admit(AttachmentSendDecision.Ready(emptyList()), "你好", target, strings)
        val egress = outcome as AttachmentSendAdmission.Outcome.Egress
        assertTrue(egress.decision is EgressDisclosure.Decision.Proceed)
        assertEquals(0, egress.attachments.size)
    }

    @Test
    fun pureTextCredentialIsRejected() {
        val outcome =
            AttachmentSendAdmission.admit(
                AttachmentSendDecision.Ready(emptyList()),
                "key is sk-abcdefghijklmnopq",
                target,
                strings,
            )
        val egress = outcome as AttachmentSendAdmission.Outcome.Egress
        assertTrue(egress.decision is EgressDisclosure.Decision.Rejected)
    }

    @Test
    fun boundSendAdmitsOnlyThisRequestsVerifiedAttachments() {
        val attachments = listOf(att("note.txt", "正文"), imageAtt("photo.png"))
        val gate = AttachmentSendDecision.Ready(attachments)
        for (destination in listOf(
            target,
            target.copy(protocol = null, origin = "", residence = ProviderResidence.ON_DEVICE_LOCAL),
        )) {
            val admitted =
                AttachmentSendAdmission.admit(gate, "", destination, strings, destinationBoundSend = true)
                    as AttachmentSendAdmission.Outcome.Egress
            assertEquals(EgressDisclosure.Decision.Proceed, admitted.decision)
            assertEquals(attachments, admitted.attachments)
        }
        val next = AttachmentSendAdmission.admit(gate, "", target, strings) as AttachmentSendAdmission.Outcome.Egress
        assertTrue(next.decision is EgressDisclosure.Decision.Confirm)
    }

    @Test
    fun unboundSendDisclosesTextAttachment() {
        val gate = AttachmentSendDecision.Ready(listOf(att("note.txt", "正文")))
        val outcome = AttachmentSendAdmission.admit(gate, "看看", target, strings)
        val egress = outcome as AttachmentSendAdmission.Outcome.Egress
        val confirm = egress.decision as EgressDisclosure.Decision.Confirm
        // A FileText source is high-sensitivity: the send is HELD for per-send confirmation — it
        // must never Proceed (auto-pass) just because the gate is Ready.
        assertTrue(confirm.summary.categories.contains(EgressDisclosure.DataCategory.HIGH_SENSITIVE_FILE_TEXT))
    }

    @Test
    fun attachmentOnlyUnboundSendConfirms() {
        // An explicit send carrying ONLY an attachment (no typed text) is valid and still held for
        // confirmation — it is not an empty send and not auto-passed.
        val gate = AttachmentSendDecision.Ready(listOf(att("note.txt", "正文")))
        val outcome = AttachmentSendAdmission.admit(gate, "", target, strings)
        val egress = outcome as AttachmentSendAdmission.Outcome.Egress
        assertTrue(egress.decision is EgressDisclosure.Decision.Confirm)
    }

    @Test
    fun aFrozenConversationReferenceWithBlankTextStillForcesPerSendConfirmation() {
        val reference =
            ConversationReferenceSnapshotInput(
                sourceSessionId = "source",
                sourceSessionTitle = "Source",
                selectionKind = ConversationReferenceKind.HISTORY,
                sourceMessageIds = listOf("message"),
                content =
                    com.hilex.core.model.input
                        .ConversationReferenceManifest(
                            1,
                            "a".repeat(64),
                            1,
                            42,
                        ).encode(),
            )
        val outcome =
            AttachmentSendAdmission.admit(
                AttachmentSendDecision.Ready(emptyList()),
                "",
                target,
                strings,
                reference,
                destinationBoundSend = true,
            )
        val egress = outcome as AttachmentSendAdmission.Outcome.Egress
        val confirm = egress.decision as EgressDisclosure.Decision.Confirm
        assertTrue(
            confirm.summary.categories.contains(
                EgressDisclosure.DataCategory.HIGH_SENSITIVE_CONVERSATION_REFERENCE,
            ),
        )
    }

    @Test
    fun aCredentialInsideReferenceMetadataIsRejected() {
        val reference =
            ConversationReferenceSnapshotInput(
                sourceSessionId = "source",
                sourceSessionTitle = "key is sk-abcdefghijklmnopq",
                selectionKind = ConversationReferenceKind.HISTORY,
                sourceMessageIds = listOf("message"),
                content =
                    com.hilex.core.model.input
                        .ConversationReferenceManifest(
                            1,
                            "a".repeat(64),
                            1,
                            42,
                        ).encode(),
            )
        val outcome =
            AttachmentSendAdmission.admit(
                AttachmentSendDecision.Ready(emptyList()),
                "",
                target,
                strings,
                reference,
                destinationBoundSend = true,
            )
        val egress = outcome as AttachmentSendAdmission.Outcome.Egress
        assertTrue(egress.decision is EgressDisclosure.Decision.Rejected)
    }

    @Test
    fun aCredentialInsideAttachmentContentIsRejected() {
        // ADR-0014 §5 「凭据类内容仍拒绝出网」: the credential guard scans the attachment's inlined
        // text too, so a secret shaped to live inside a file is rejected, not just one typed in.
        val outcome =
            AttachmentSendAdmission.admit(
                AttachmentSendDecision.Ready(listOf(att("creds.txt", "key is sk-abcdefghijklmnopq"))),
                "帮我总结",
                target,
                strings,
                destinationBoundSend = true,
            )
        val egress = outcome as AttachmentSendAdmission.Outcome.Egress
        assertTrue(egress.decision is EgressDisclosure.Decision.Rejected)
    }

    @Test
    fun rejectionNeverEchoesTheMatchedAttachmentContent() {
        val secret = "sk-abcdefghijklmnopq"
        val egress =
            AttachmentSendAdmission.admit(
                AttachmentSendDecision.Ready(listOf(att("creds.txt", secret))),
                "hi",
                target,
                strings,
            ) as AttachmentSendAdmission.Outcome.Egress
        val rejected = egress.decision as EgressDisclosure.Decision.Rejected
        assertTrue(secret !in rejected.reason)
    }

    @Test
    fun aFullFileCredentialDetectedAtTheGateIsARefusalNeverProceedOrConfirm() {
        // ADR-0014 §5: a credential found in the FULL attachment content (scanned at the gate)
        // is a REFUSAL — the same outcome class as one typed in the box: never Proceed, never
        // Confirm, the guard reason is carried, and no attachment materialization rides out.
        val gate =
            AttachmentSendDecision.CredentialDetected("creds.txt", "检测到凭据形态内容（API key / token / 密码 / 私钥），已拒绝发送；请移除后重试")
        val outcome = AttachmentSendAdmission.admit(gate, "帮我总结", target, strings, destinationBoundSend = true)
        val egress = outcome as AttachmentSendAdmission.Outcome.Egress
        val rejected = egress.decision as EgressDisclosure.Decision.Rejected
        assertEquals(gate.reason, rejected.reason)
        assertEquals(0, egress.attachments.size)
    }

    @Test
    fun anUnsupportedAttachmentBlocksBeforeAnyEgress() {
        val blocked =
            AttachmentSendAdmission.admit(
                AttachmentSendDecision.UnsupportedType("photo.png", AttachmentCategory.OTHER),
                "hi",
                target,
                strings,
            ) as AttachmentSendAdmission.Outcome.Blocked
        assertTrue(blocked.reason.contains("photo.png"))
        assertTrue(blocked.reason.contains("<${R.string.admission_unsupported}"))
    }

    @Test
    fun theUnsupportedReasonNamesTheClosedCategory() {
        val blocked =
            AttachmentSendAdmission.admit(
                AttachmentSendDecision.UnsupportedType("notes.txt", AttachmentCategory.TEXT_ENCODING),
                "hi",
                target,
                strings,
            ) as AttachmentSendAdmission.Outcome.Blocked
        assertTrue(blocked.reason.contains("<${R.string.category_text_encoding}"))
    }

    @Test
    fun aTamperedSnapshotFailsClosedAndBlocks() {
        val blocked =
            AttachmentSendAdmission.admit(
                AttachmentSendDecision.SnapshotBroken("a.txt", SnapshotKind.TAMPERED),
                "hi",
                target,
                strings,
            ) as AttachmentSendAdmission.Outcome.Blocked
        assertTrue(blocked.reason.contains("<${R.string.admission_snapshot_tampered}"))
    }

    @Test
    fun aMissingSnapshotFailsClosedAndBlocks() {
        val blocked =
            AttachmentSendAdmission.admit(
                AttachmentSendDecision.SnapshotBroken("a.txt", SnapshotKind.MISSING),
                "hi",
                target,
                strings,
            ) as AttachmentSendAdmission.Outcome.Blocked
        assertTrue(blocked.reason.contains("<${R.string.admission_snapshot_missing}"))
    }

    @Test
    fun anEmptySendWithNoAttachmentIsBlocked() {
        // No typed text AND no Ready attachment: an empty send can never reach the model, even if a
        // caller forgets its own blank-text guard.
        val blocked =
            AttachmentSendAdmission.admit(AttachmentSendDecision.Ready(emptyList()), "", target, strings)
                as AttachmentSendAdmission.Outcome.Blocked
        assertTrue(blocked.reason.contains("<${R.string.admission_empty_message}"))
    }

    @Test
    fun theReadyOutcomeCarriesTheMaterializedAttachmentsInStagedOrder() {
        val first = att("a.txt", "one")
        val second = att("b.md", "two", kind = TextAttachmentKind.MARKDOWN)
        val egress =
            AttachmentSendAdmission.admit(AttachmentSendDecision.Ready(listOf(first, second)), "hi", target, strings)
                as AttachmentSendAdmission.Outcome.Egress
        assertEquals(listOf(first, second), egress.attachments)
    }

    @Test
    fun unboundImageSendConfirmsWithImageCategory() {
        // HXA-055: an image attachment is high-sensitivity (the PIXELS leave the device) — the
        // send is held for per-send confirmation exactly like text, and the mixed materialization
        // list rides out for the turn's bindings.
        val image = imageAtt("photo.jpg")
        val gate = AttachmentSendDecision.Ready(listOf(att("note.txt", "正文"), image))
        val egress =
            AttachmentSendAdmission.admit(gate, "看看", target, strings) as AttachmentSendAdmission.Outcome.Egress
        val confirm = egress.decision as EgressDisclosure.Decision.Confirm
        assertTrue(confirm.summary.categories.contains(EgressDisclosure.DataCategory.HIGH_SENSITIVE_IMAGE))
        assertTrue(confirm.summary.categories.contains(EgressDisclosure.DataCategory.HIGH_SENSITIVE_FILE_TEXT))
        assertEquals(listOf(att("note.txt", "正文"), image), egress.attachments)
    }

    private fun imageAtt(fileName: String) =
        AttachmentMaterialization.Image(
            fileName = fileName,
            mediaType = "image/jpeg",
            sha256 = SHA,
            sizeBytes = 123_456L,
            width = 1024,
            height = 768,
        )

    private companion object {
        // The admission never verifies the hash (the gate does); a fixed 64-hex value is enough.
        const val SHA = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    }
}
