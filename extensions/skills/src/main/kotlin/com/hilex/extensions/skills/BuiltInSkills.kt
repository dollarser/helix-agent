package com.hilex.extensions.skills

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.ByteBuffer
import java.security.MessageDigest

object BuiltInSkills {
    fun documents(
        loader: SkillLoader = SkillLoader(),
        helpIdentity: HilexHelpIdentity = HilexHelpIdentity(),
    ): List<SkillDocument> =
        packages
            .map { (name, paths) ->
                val resources = paths.associateWith { packagedText("$name/$it") }
                loader.loadBuiltIn(packagedText("$name/SKILL.md"), name, resources)
            }.plus(hilexDocs(loader, helpIdentity))
            .sortedBy { it.catalogEntry.name }

    private val packages =
        mapOf(
            "data-transform" to listOf("scripts/count-values.js"),
            "mcp-installer" to emptyList(),
            "notification-digest" to emptyList(),
            "organize-files-preview" to emptyList(),
            "repo-inspection" to emptyList(),
            "skill-creator" to emptyList(),
            "skill-installer" to emptyList(),
            "web-research" to emptyList(),
        )

    private val helpManifest by lazy {
        Json.parseToJsonElement(packagedText("hilex-docs/references/manifest.json")).jsonObject
    }

    private val helpPages by lazy {
        val paths =
            helpManifest.getValue("indexes").jsonObject.values +
                helpManifest.getValue("sections").jsonArray.flatMap { item ->
                    val section = item.jsonObject
                    listOf(section.getValue("path")) + section.getValue("translations").jsonObject.values
                }
        paths.map { it.jsonPrimitive.content }.associateWith { path ->
            packagedText("hilex-docs/$path")
        }
    }

    private val helpRevision by lazy {
        val digest = MessageDigest.getInstance("SHA-256")
        helpPages.toSortedMap().forEach { (path, content) ->
            val bytes = content.toByteArray(Charsets.UTF_8)
            val pathBytes = path.toByteArray(Charsets.UTF_8)
            digest.update(ByteBuffer.allocate(Int.SIZE_BYTES).putInt(pathBytes.size).array())
            digest.update(pathBytes)
            digest.update(ByteBuffer.allocate(Long.SIZE_BYTES).putLong(bytes.size.toLong()).array())
            digest.update(bytes)
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun hilexDocs(
        loader: SkillLoader,
        identity: HilexHelpIdentity,
    ): SkillDocument {
        val manifest = identity.bind(helpManifest, helpRevision)
        val instructions = packagedText("hilex-docs/SKILL.md").replace("{{DOCS_REVISION}}", helpRevision)
        return loader
            .loadBuiltIn(instructions, "hilex-docs", helpPages + ("references/manifest.json" to manifest))
            .copy(hostCatalogued = true)
    }

    private fun packagedText(path: String): String =
        requireNotNull(BuiltInSkills::class.java.getResourceAsStream("/$path")) { "Missing bundled Skill file: $path" }
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }
}
