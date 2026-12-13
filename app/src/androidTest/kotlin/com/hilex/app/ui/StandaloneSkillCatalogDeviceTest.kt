package com.hilex.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.hilex.app.R
import com.hilex.extensions.skills.BuiltInSkills
import com.hilex.extensions.skills.SkillKey
import com.hilex.extensions.skills.SkillListItem
import com.hilex.extensions.skills.SkillSource
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class StandaloneSkillCatalogDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val rows =
        BuiltInSkills.documents().map { doc ->
            SkillListItem(
                SkillKey(
                    doc.catalogEntry.source,
                    doc.catalogEntry.name,
                    doc.catalogEntry.ownerId,
                ),
                doc.catalogEntry.description,
                true,
            )
        }

    @Test fun builtInsAreGroupedAndDetailsDoNotAddEmptyConfiguration() {
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    StandaloneSkillCatalog(rows, {})
                }
            }
        }
        compose.onNodeWithTag("skill-card-BUILT_IN-hilex-docs").assertDoesNotExist()
        compose.onNodeWithTag("builtin-skills-group").performClick()
        compose.onNodeWithTag("skill-header-BUILT_IN-hilex-docs").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.skill_catalog_hilex_docs)).assertIsDisplayed()
        compose.onNodeWithText("hilex-docs").assertDoesNotExist()
        compose.onNodeWithTag("skill-header-BUILT_IN-hilex-docs").performClick()
        compose
            .onNodeWithText(context.getString(R.string.standalone_skill_identifier, "hilex-docs"))
            .performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.plugin_configuration)).assertDoesNotExist()
        compose.onNodeWithTag("builtin-skills-group").performScrollTo().performClick()
        compose.onNodeWithTag("skill-card-BUILT_IN-hilex-docs").assertDoesNotExist()
    }

    @Test fun searchMatchesLocalizedNamesAndStableIdentifiersAndClearsBackToGroup() {
        val query = mutableStateOf(context.getString(R.string.skill_catalog_hilex_docs))
        compose.setContent { MaterialTheme { StandaloneSkillCatalog(rows, {}, query.value) } }
        compose.onNodeWithTag("skill-header-BUILT_IN-hilex-docs").assertIsDisplayed()
        compose.onNodeWithTag("skill-header-BUILT_IN-mcp-installer").assertDoesNotExist()
        compose.runOnIdle { query.value = "mcp-installer" }
        compose.onNodeWithTag("skill-header-BUILT_IN-mcp-installer").assertIsDisplayed()
        compose.onNodeWithTag("skill-header-BUILT_IN-hilex-docs").assertDoesNotExist()
        compose.runOnIdle { query.value = "no-such-skill-1783" }
        compose.onNodeWithTag("builtin-skills-group").assertDoesNotExist()
        compose.runOnIdle { query.value = "" }
        compose.onNodeWithTag("builtin-skills-group").assertIsDisplayed()
        compose.onNodeWithTag("skill-header-BUILT_IN-hilex-docs").assertDoesNotExist()
    }

    @Test fun importedNamesDoNotSpoofBuiltInLabelsAndUseDoesNotMutateRows() {
        val imported =
            rows
                .first { it.key.name == "hilex-docs" }
                .copy(
                    key = SkillKey(SkillSource.USER_IMPORTED, "hilex-docs"),
                    description = "Imported workflow",
                    enabled = false,
                )
        var uses = 0
        compose.setContent { MaterialTheme { StandaloneSkillCatalog(listOf(imported), { uses++ }) } }
        compose.onNodeWithText("hilex-docs").assertIsDisplayed()
        compose.onNodeWithText("Imported workflow").assertIsDisplayed()
        compose.onNodeWithTag("builtin-skills-group").assertDoesNotExist()
        compose.onNodeWithTag("skill-use-USER_IMPORTED-hilex-docs").performClick()
        compose.runOnIdle {
            assertEquals(1, uses)
            assertEquals(false, imported.enabled)
        }
    }

    @Test fun replacingOwnerResetsDetailsAndEmptyCatalogAddsNoGroup() {
        val current = mutableStateOf(listOf(rows.first()))
        compose.setContent { MaterialTheme { StandaloneSkillCatalog(current.value, {}, "hilex-docs") } }
        compose.runOnIdle { current.value = listOf(rows.first { it.key.name == "hilex-docs" }) }
        compose.onNodeWithTag("skill-header-BUILT_IN-hilex-docs").performClick()
        compose
            .onNodeWithText(
                context.getString(R.string.standalone_skill_identifier, "hilex-docs"),
            ).assertIsDisplayed()
        compose.runOnIdle { current.value = current.value.map { it.copy(description = "Updated description") } }
        compose
            .onNodeWithText(context.getString(R.string.standalone_skill_identifier, "hilex-docs"))
            .assertIsDisplayed()
        compose.runOnIdle { current.value = current.value.map { it.copy(key = it.key.copy(ownerId = "other-owner")) } }
        compose
            .onNodeWithText(
                context.getString(R.string.standalone_skill_identifier, "hilex-docs"),
            ).assertDoesNotExist()
        compose.runOnIdle { current.value = emptyList() }
        compose.onNodeWithTag("builtin-skills-group").assertDoesNotExist()
    }
}
