package com.hilex.extensions.skills

/** One path contract for bounded snapshot data. Reading code never executes or authorizes it. */
internal fun skillResourceParts(relativePath: String): List<String> {
    require(relativePath.isNotBlank() && relativePath.length <= SkillImportLimits().maxRelativePathLength) {
        "Invalid skill resource path"
    }
    require(!relativePath.startsWith('/') && '\\' !in relativePath && '\u0000' !in relativePath) {
        "Skill resource path must be relative"
    }
    val parts = relativePath.split('/')
    require(parts.size > 1 && parts.none { it.isBlank() || it == "." || it == ".." }) {
        "Skill resource path contains traversal"
    }
    require(parts.first() in setOf("references", "assets", "scripts")) {
        "Only references, assets and scripts can be read as skill resources"
    }
    return parts
}
