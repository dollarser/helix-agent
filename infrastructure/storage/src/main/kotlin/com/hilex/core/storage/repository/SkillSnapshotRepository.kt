package com.hilex.core.storage.repository

import com.hilex.core.storage.dao.SkillSnapshotDao
import com.hilex.core.storage.entity.SkillSnapshotEntity

class SkillSnapshotRepository(
    private val dao: SkillSnapshotDao,
) {
    fun record(
        runId: String,
        skillId: String,
        catalogEntry: String,
    ): SkillSnapshotEntity {
        require(runId.isNotBlank()) { "runId must not be blank" }
        require(skillId.isNotBlank()) { "skillId must not be blank" }
        require(catalogEntry.isNotBlank()) { "catalogEntry must not be blank" }
        val entity = SkillSnapshotEntity(runId, skillId, catalogEntry)
        dao.insert(entity)
        return entity
    }

    fun listByRun(runId: String): List<SkillSnapshotEntity> = dao.listByRun(runId)
}
