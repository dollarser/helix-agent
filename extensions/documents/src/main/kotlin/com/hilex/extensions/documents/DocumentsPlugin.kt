package com.hilex.extensions.documents

import android.content.Context
import com.hilex.extensions.plugin.HelixPlugin
import com.hilex.extensions.plugin.PluginManifestReader
import com.hilex.extensions.skills.SkillLoader
import com.hilex.tools.framework.ToolImagePublication

class DocumentsPlugin(
    context: Context,
    snapshots: DocumentSnapshots,
    parser: DocumentParser,
    images: ToolImagePublication,
    pdfExport: com.hilex.tools.framework.ToolExecutor,
    editText: com.hilex.tools.framework.ToolExecutor,
) : HelixPlugin {
    override val manifest =
        context.assets.open("plugins/documents/plugin.json").use {
            PluginManifestReader.parse(it.readBytes())
        }
    override val skills =
        listOf(
            readSkill(
                context.assets
                    .open(
                        "plugins/documents/skills/document-reading/SKILL.md",
                    ).bufferedReader()
                    .use {
                        it.readText()
                    },
            ),
        )
    override val requiredInstructions =
        context.assets
            .open("plugins/documents/required.md")
            .bufferedReader()
            .use { it.readText() }
    override val preferredTools = DocumentTools.names
    private val bindings =
        DocumentTools.bindings(snapshots, parser, images) +
            com.hilex.tools.framework
                .ToolBinding(HtmlPdfTool.descriptor(), pdfExport) +
            com.hilex.tools.framework
                .ToolBinding(OfficeTextTool.descriptor(), editText)

    init {
        require(manifest.name == DocumentTools.origin.pluginId)
        require(
            manifest.version == DocumentTools.origin.pluginVersion &&
                manifest.helixRuntimeId == DocumentTools.origin.runtimeId,
        )
    }

    override fun tools() = bindings

    override fun runtimeTarget() =
        "PDF/DOCX reading, PPT/PPTX slide text, HTML to PDF creation and DOCX/PPTX text edits in place or to a copy. " +
            "No slides rendered, macros or downloads."

    companion object {
        const val SKILL_NAME = "document-reading"

        internal fun readSkill(content: String) = SkillLoader().loadBuiltIn(content, SKILL_NAME)
    }
}
