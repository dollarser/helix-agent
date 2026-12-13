package com.hilex.app.skills

import com.hilex.extensions.skills.SkillEnablementScope
import com.hilex.extensions.skills.SkillImportService
import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillRepository
import java.nio.file.Path

/** Commits only the freshly captured content matching the original private review copy. */
class SkillInstallationService(
    private val authoring: SkillAuthoringService,
    private val importer: SkillImportService,
    private val repository: SkillRepository,
    private val snapshots: Path,
) {
    @Synchronized
    fun install(
        path: String,
        previewId: String,
        sessionId: String? = null,
        cancelled: () -> Boolean = { false },
    ): SkillKey =
        authoring.withReviewedSource(path, previewId, sessionId, cancelled) { staged ->
            repository.withSnapshotReferences {
                check(!cancelled()) { "IMPORT_CANCELLED" }
                repository.registerSnapshot(importer.commit(staged, snapshots))
            }
        }

    fun isEnabled(key: SkillKey): Boolean = repository.list().single { it.key == key }.enabled

    fun enable(key: SkillKey) = repository.setEnabled(key, true, SkillEnablementScope.GLOBAL)
}
