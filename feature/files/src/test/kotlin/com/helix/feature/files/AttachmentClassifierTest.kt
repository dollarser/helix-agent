package com.helix.feature.files

import com.helix.core.model.AttachmentCategory
import com.helix.core.model.AttachmentClassification
import com.helix.core.model.TextAttachmentKind
import com.helix.core.model.input.InputAttachmentLimits
import com.helix.core.workspace.ContentProbe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * HXA-049: [AttachmentClassifier] — closed classification of an imported file.
 *
 * The security-critical axis is the trusted, byte-derived [ContentProbe.Encoding]: only clean UTF-8
 * can ever become a materializable text attachment; UTF-16 / binary / empty are unsupported no
 * matter what the (untrusted) file name claims. The extension only picks a *label* (which text
 * kind, which closed unsupported category).
 */
class AttachmentClassifierTest {
    private fun utf8(name: String?) = AttachmentClassifier.classify(probe(ContentProbe.Encoding.UTF8), name)

    private fun utf16(name: String?) = AttachmentClassifier.classify(probe(ContentProbe.Encoding.UTF16), name)

    private fun binary(
        name: String?,
        mime: String,
    ) = AttachmentClassifier.classify(probe(ContentProbe.Encoding.BINARY, mime), name)

    private fun probe(
        encoding: ContentProbe.Encoding,
        mime: String = "application/octet-stream",
    ): ContentProbe.Result {
        val isText = encoding == ContentProbe.Encoding.UTF8 || encoding == ContentProbe.Encoding.UTF16
        return ContentProbe.Result(mime, encoding, isText, sizeBytes = 128L, sampleCrc32 = 0L, truncated = false)
    }

    @Test
    fun eachFirstBatchKindIsMaterializable() {
        assertEquals(AttachmentClassification.TextAttachment(TextAttachmentKind.TXT), utf8("notes.txt"))
        assertEquals(AttachmentClassification.TextAttachment(TextAttachmentKind.MARKDOWN), utf8("readme.md"))
        assertEquals(AttachmentClassification.TextAttachment(TextAttachmentKind.CSV), utf8("data.csv"))
        assertEquals(AttachmentClassification.TextAttachment(TextAttachmentKind.JSON), utf8("config.json"))
    }

    @Test
    fun textKindsMatchCaseInsensitively() {
        assertEquals(AttachmentClassification.TextAttachment(TextAttachmentKind.TXT), utf8("NOTES.TXT"))
        assertEquals(AttachmentClassification.TextAttachment(TextAttachmentKind.MARKDOWN), utf8("README.Markdown"))
    }

    @Test
    fun utf8TextOfAnUnlistedKindIsUnsupportedOther() {
        assertEquals(unsupported(AttachmentCategory.OTHER), utf8("app.log"))
        assertEquals(unsupported(AttachmentCategory.OTHER), utf8("noextension"))
        assertEquals(unsupported(AttachmentCategory.OTHER), utf8("trailing."))
        assertEquals(unsupported(AttachmentCategory.OTHER), utf8(null))
    }

    @Test
    fun utf16IsNeverATextAttachmentRegardlessOfName() {
        // Even a .txt name cannot promote UTF-16: the byte-derived encoding wins.
        assertEquals(unsupported(AttachmentCategory.TEXT_ENCODING), utf16("notes.txt"))
        assertEquals(unsupported(AttachmentCategory.TEXT_ENCODING), utf16(null))
    }

    @Test
    fun binaryImagesAreImageAttachmentsWithTheMagicDerivedMediaType() {
        // HXA-055 (ADR-0014 §4): a magic-confirmed image is the ImageAttachment branch; the
        // media type comes from the BYTES (the probe's magic table), never from the name — a
        // .png-named file whose bytes are JPEG is an image/jpeg attachment.
        assertEquals(
            AttachmentClassification.ImageAttachment("image/png"),
            binary("photo.png", "image/png"),
        )
        assertEquals(
            AttachmentClassification.ImageAttachment("image/jpeg"),
            binary("pic.jpg", "image/jpeg"),
        )
        assertEquals(
            AttachmentClassification.ImageAttachment("image/webp"),
            binary("pic.webp", "image/webp"),
        )
        assertEquals(
            AttachmentClassification.ImageAttachment("image/gif"),
            binary("anim.gif", "image/gif"),
        )
        // The bytes win over the name: a .png extension with jpeg bytes is an image/jpeg.
        assertEquals(
            AttachmentClassification.ImageAttachment("image/jpeg"),
            binary("renamed.png", "image/jpeg"),
        )
    }

    @Test
    fun aNonImageBinaryStaysUnsupportedOther() {
        assertEquals(unsupported(AttachmentCategory.OTHER), binary("archive.zip", "application/zip"))
        assertEquals(
            unsupported(AttachmentCategory.OTHER),
            binary("mystery.bin", "application/octet-stream"),
        )
    }

    @Test
    fun aNonClosedImageMediaTypeIsRejectedInTheClassification() {
        // The ImageAttachment media type is the closed ImageReference set — a synthetic probe
        // result with an image mime outside it must be refused by the value itself.
        var thrown: Throwable? = null
        try {
            AttachmentClassification.ImageAttachment("image/bmp")
        } catch (e: Throwable) {
            thrown = e
        }
        assertTrue("an out-of-set image mediaType must be refused", thrown is IllegalArgumentException)
    }

    @Test
    fun binaryDocumentsAudioAndVideoMapToTheirClosedCategory() {
        // Office .doc (OLE2, not a zip) and audio/video remain closed-unsupported: a magic-recognized
        // document container (PDF / DOCX) now becomes a text attachment instead (see below).
        assertEquals(unsupported(AttachmentCategory.DOCUMENT), binary("report.doc", "application/octet-stream"))
        assertEquals(unsupported(AttachmentCategory.AUDIO), binary("song.mp3", "application/octet-stream"))
        assertEquals(unsupported(AttachmentCategory.VIDEO), binary("clip.mp4", "application/octet-stream"))
    }

    @Test
    fun aMagicRecognizedDocumentIsAnExtractedTextAttachment() {
        // P0-B document batch (doc PX-05): a magic-recognized container is an extracted-document
        // text attachment — the BYTES (magic) win; the extension only breaks the zip-family tie
        // (a .docx is a zip). A zip NOT named .docx stays an unsupported archive.
        assertEquals(
            AttachmentClassification.TextAttachment(TextAttachmentKind.PDF),
            binary("spec.pdf", "application/pdf"),
        )
        assertEquals(
            AttachmentClassification.TextAttachment(TextAttachmentKind.DOCX),
            binary("report.docx", "application/zip"),
        )
        assertEquals(
            AttachmentClassification.TextAttachment(TextAttachmentKind.DOCX),
            binary("REPORT.Docx", "application/zip"),
        )
        assertEquals(unsupported(AttachmentCategory.OTHER), binary("archive.zip", "application/zip"))
        // A .docx-named file whose bytes are NOT a zip (octet-stream) is not promoted: the magic
        // must confirm the container, the extension alone never does.
        assertEquals(unsupported(AttachmentCategory.DOCUMENT), binary("fake.docx", "application/octet-stream"))
    }

    @Test
    fun presentationLabelsRequireMatchingContainerMagicAndExtension() {
        val cfb = byteArrayOf(-48, -49, 17, -32, -95, -79, 26, -31)
        val zip = byteArrayOf(80, 75, 3, 4, 20, 0)

        fun classify(
            bytes: ByteArray,
            name: String,
        ) = AttachmentClassifier.classify(ContentProbe.probeBytes(bytes, bytes.size.toLong()), name)
        assertEquals(AttachmentClassification.TextAttachment(TextAttachmentKind.PPT), classify(cfb, "deck.PpT"))
        assertEquals(AttachmentClassification.TextAttachment(TextAttachmentKind.PPTX), classify(zip, "deck.PPTX"))
        assertEquals(unsupported(AttachmentCategory.DOCUMENT), classify(cfb, "deck.pptx"))
        assertEquals(unsupported(AttachmentCategory.DOCUMENT), classify(zip, "deck.ppt"))
        assertEquals(unsupported(AttachmentCategory.DOCUMENT), classify(cfb.dropLast(1).toByteArray(), "deck.ppt"))
        assertEquals(unsupported(AttachmentCategory.DOCUMENT), classify(cfb, "budget.xls"))
    }

    @Test
    fun utf8HtmlIsAnExtractedTextAttachment() {
        // HTML is UTF-8 text (it passes the encoding gate); the extension picks the kind and the
        // extractor parses the real bytes.
        assertEquals(AttachmentClassification.TextAttachment(TextAttachmentKind.HTML), utf8("page.html"))
        assertEquals(AttachmentClassification.TextAttachment(TextAttachmentKind.HTML), utf8("page.htm"))
        assertEquals(AttachmentClassification.TextAttachment(TextAttachmentKind.HTML), utf8("PAGE.Html"))
    }

    @Test
    fun anEmptyFileIsUnsupportedOther() {
        val empty = ContentProbe.Result("application/octet-stream", ContentProbe.Encoding.EMPTY, false, 0L, 0L, false)
        assertEquals(unsupported(AttachmentCategory.OTHER), AttachmentClassifier.classify(empty, "empty.txt"))
    }

    @Test
    fun limitsAreTheClosedAdrValues() {
        assertEquals(10L shl 20, AttachmentClassifier.MAX_ATTACHMENT_BYTES)
        assertEquals(4, InputAttachmentLimits.MAX_ATTACHMENTS_PER_MESSAGE)
    }

    private fun unsupported(category: AttachmentCategory) = AttachmentClassification.UnsupportedAttachment(category)
}
