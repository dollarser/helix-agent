package com.hilex.app.plugin

import com.hilex.extensions.skills.SkillInvocationPolicy
import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillListItem
import com.hilex.extensions.skills.SkillSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class ExpertDependenciesTest {
    @Test fun uniqueNamesStayConciseWithoutChangingInvocationPolicy() {
        val skill = skill("notes", SkillSource.USER_IMPORTED, "alpha")
        val choice = expertSkillChoices(listOf(skill)).single()
        assertEquals("notes", choice.name)
        assertNull(choice.pluginName)
        assertEquals(expertSkillReference(skill.key), choice.reference)
        assertFalse(choice.available)
    }

    @Test fun duplicateNamesShowSourceAndOwnerButKeepFullIdentity() {
        val skills =
            listOf(
                skill("notes", SkillSource.USER_IMPORTED, "alpha"),
                skill("notes", SkillSource.USER_IMPORTED, "beta"),
                skill("notes", SkillSource.PROJECT, "alpha"),
                skill("other", SkillSource.BUILT_IN, ""),
            )
        val choices = expertSkillChoices(skills)
        assertEquals(
            listOf(
                "notes (USER_IMPORTED · alpha)",
                "notes (USER_IMPORTED · beta)",
                "notes (PROJECT · alpha)",
                "other",
            ),
            choices.map { it.name },
        )
        assertEquals(skills.map { expertSkillReference(it.key) }, choices.map { it.reference })
        assertEquals(4, choices.map { it.reference }.distinct().size)
    }

    private fun skill(
        name: String,
        source: SkillSource,
        ownerId: String,
    ) = SkillListItem(
        SkillKey(source, name, ownerId),
        "Untrusted description mentioning Browser",
        enabled = false,
        invocation = SkillInvocationPolicy(modelInvocable = false),
    )
}
