package com.hilex.extensions.documents

/** MS-PPT: CurrentUserAtom -> UserEditAtom chain -> persist directory -> latest DocumentContainer. */
internal class PptBinaryRecords(
    private val bytes: ByteArray,
    current: ByteArray,
) {
    private val persist = HashMap<Int, Int>()
    private val notes = HashMap<Int, Sheet>()
    private var visits = 0
    val slides = mutableListOf<Sheet>()

    init {
        pptValid(current.size >= 24 && current.pptU16(2) == 4086)
        checkDocument(current.pptInt(12) == 0xe391c05f.toInt(), "ENCRYPTED_OR_UNSUPPORTED_SECURITY")
        val doc = resolve(indexEdits(current.pptInt(16)), 1000)
        val groups = HashSet<Int>()
        children(doc) { group ->
            if (group.type == 4080 && group.instance in setOf(0, 2)) {
                pptValid(groups.add(group.instance))
                loadSheets(group)
            }
        }
        pptValid(slides.distinctBy { it.id }.size == slides.size)
        pptValid(slides.distinctBy { it.ref }.size == slides.size)
        slides.forEach { resolve(it.ref, 1006) }
    }

    private fun indexEdits(current: Int): Int {
        var pos = current
        var documentId = 0
        var edits = 0
        var mappings = 0
        do {
            pptBound(++edits <= 4096)
            val edit = at(pos)
            pptValid(edit.type == 4085 && edit.length in setOf(28, 32))
            checkDocument(edit.length == 28, "ENCRYPTED_OR_UNSUPPORTED_SECURITY")
            if (edits == 1) documentId = field(edit, 16)
            val directory = at(field(edit, 12))
            pptValid(directory.type in setOf(6001, 6002) && directory.end <= pos)
            var p = directory.start
            while (p < directory.end) {
                pptValid(directory.end - p >= 4)
                val run = bytes.pptInt(p)
                val first = run and 0xfffff
                val count = run ushr 20
                p += 4
                pptValid(count > 0 && first > 0 && first + count <= 0x100000 && count <= (directory.end - p) / 4)
                mappings += count
                pptBound(mappings <= 100_000)
                repeat(count) { i ->
                    val value = bytes.pptInt(p)
                    pptValid(value in 0 until bytes.size)
                    // Traverse newest first so incremental saves override older definitions.
                    if (first + i !in persist) persist[first + i] = value
                    p += 4
                }
            }
            val previous = field(edit, 8)
            pptValid(previous == 0 || previous in 1 until pos)
            pos = previous
        } while (pos != 0)
        return documentId
    }

    private fun loadSheets(group: Record) {
        var active: Sheet? = null
        children(group) { child ->
            if (child.type == 1011) {
                val sheet = Sheet(field(child, 0), field(child, 12))
                if (group.instance == 0) slides.add(sheet) else pptValid(notes.put(sheet.id, sheet) == null)
                pptBound(slides.size + notes.size <= 16_384)
                active = sheet
            } else if (child.type == 4000 || child.type == 4008 || child.type == 3999) {
                (active ?: throw DocumentException("MALFORMED_DOCUMENT")).outline.add(child)
            }
        }
    }

    fun text(sheet: Sheet): SlideText {
        val slide = resolve(sheet.ref, 1006)
        val body = LimitedText()
        textRuns(sheet.outline, body, false)
        var noteId: Int? = null
        children(slide) { child ->
            when (child.type) {
                1007 -> {
                    pptValid(noteId == null)
                    noteId = field(child, 16)
                }

                1036 -> {
                    drawing(child, body, false, 0)
                }
            }
        }
        val id = noteId ?: throw DocumentException("MALFORMED_DOCUMENT")
        val speaker = LimitedText()
        if (id != 0) {
            val note = notes[id] ?: throw DocumentException("MALFORMED_DOCUMENT")
            val record = resolve(note.ref, 1008)
            var linked = false
            children(record) { child ->
                when (child.type) {
                    1009 -> {
                        pptValid(!linked && field(child, 0) == sheet.id)
                        linked = true
                    }

                    1036 -> {
                        drawing(child, speaker, true, 0)
                    }
                }
            }
            pptValid(linked)
            textRuns(note.outline, speaker, true)
        }
        return SlideText(body.value.toString(), speaker.value.toString(), body.clipped || speaker.clipped)
    }

    // Descend only OfficeArt drawing/group/shape containers. A ClientTextbox embeds PPT records;
    // an outline reference there points to text we already read from its SlideListWithText entry.
    private fun drawing(
        record: Record,
        out: LimitedText,
        notesOnly: Boolean,
        depth: Int,
    ) {
        pptBound(depth < 32)
        children(record) { child ->
            when (child.type) {
                0xf002, 0xf003, 0xf004 -> {
                    drawing(child, out, notesOnly, depth + 1)
                }

                0xf00d -> {
                    var allowed = false
                    children(child) { atom -> allowed = textRun(atom, out, notesOnly, allowed) }
                }
            }
        }
    }

    private fun textRuns(
        records: List<Record>,
        out: LimitedText,
        notesOnly: Boolean,
    ) {
        var allowed = false
        records.forEach { allowed = textRun(it, out, notesOnly, allowed) }
    }

    private fun textRun(
        atom: Record,
        out: LimitedText,
        notesOnly: Boolean,
        allowed: Boolean,
    ): Boolean {
        if (atom.type == 3999) return field(atom, 0) == 2 || !notesOnly
        if (allowed && (atom.type == 4000 || atom.type == 4008)) out.appendText(atom, bytes)
        return allowed
    }

    private fun field(
        record: Record,
        offset: Int,
    ): Int {
        pptValid(record.length - offset >= 4)
        return bytes.pptInt(record.start + offset)
    }

    private fun resolve(
        ref: Int,
        type: Int,
    ): Record = at(persist[ref] ?: throw DocumentException("MALFORMED_DOCUMENT")).also { pptValid(it.type == type) }

    private fun at(
        p: Int,
        limit: Int = bytes.size,
    ): Record {
        pptBound(++visits <= 200_000)
        pptValid(p >= 0 && p <= limit - 8)
        val n = bytes.pptInt(p + 4)
        pptValid(n >= 0 && n <= limit - p - 8)
        return Record(bytes.pptU16(p + 2), bytes.pptU16(p) ushr 4, p + 8, p + 8 + n)
    }

    private inline fun children(
        record: Record,
        visit: (Record) -> Unit,
    ) {
        var p = record.start
        while (p < record.end) {
            val child = at(p, record.end)
            visit(child)
            p = child.end
        }
    }

    data class Record(
        val type: Int,
        val instance: Int,
        val start: Int,
        val end: Int,
    ) {
        val length: Int get() = end - start
    }

    class Sheet(
        val ref: Int,
        val id: Int,
    ) {
        val outline = mutableListOf<Record>()
    }

    data class SlideText(
        val body: String,
        val notes: String,
        val clipped: Boolean,
    )

    private class LimitedText {
        val value = StringBuilder()
        var clipped = false

        fun appendText(
            atom: Record,
            bytes: ByteArray,
        ) {
            val width = if (atom.type == 4000) 2 else 1
            pptValid(atom.length % width == 0)
            if (atom.length > 0) {
                val room = DocumentLimits.TEXT - value.length
                val separator = if (value.isNotEmpty() && room > 0) 1 else 0
                val n = minOf(atom.length / width, room - separator)
                clipped = clipped || n < atom.length / width
                if (separator != 0) value.append('\n')
                // TextBytesAtom stores compressed UTF-16 code units (high byte zero), not Windows-1252.
                for (i in 0 until n) {
                    val p = atom.start + i * width
                    val c = if (width == 2) bytes.pptU16(p).toChar() else (bytes[p].toInt() and 255).toChar()
                    value.append(if (c == '\r' || c == '\u000b') '\n' else c)
                }
                if (clipped &&
                    value.lastOrNull()?.isHighSurrogate() == true
                ) {
                    value.setLength(value.length - 1)
                }
            }
        }
    }
}
