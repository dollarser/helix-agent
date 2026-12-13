package com.hilex.app.runtimebridge

import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.application.tools.SkillReadArguments
import com.hilex.app.application.tools.ToolModelSchemaProjection
import com.hilex.app.proot.ensureInstalledRuntime
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.extensions.skills.SkillEnablementScope
import com.hilex.extensions.skills.SkillKey
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Existing runtime only. Synthetic local scripts/time reads, no external credentials or accounts. */
class ScriptLinuxBridgeDeviceTest {
    @Suppress("LongMethod") // One original task owns settings, imports, resources and cleanup throughout the journey.
    @Test
    fun pythonNodeAndOwnerBoundSkillsUseOriginalWorkspaceAndPersistDelegatedCalls() {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val container = app.appContainer
        val storage = container.storage
        clearBridgeTestSessions(app)
        check(storage.turns.listActive().isEmpty())
        ensureInstalledRuntime(app)
        val settings = HostToolBridgeSettings(app)
        val enabled = settings.enabled

        val identity = UUID.randomUUID().toString()
        val session = "script-linux-$identity"
        val name = "script-$identity"
        val cwd = "bridge-fixture-$identity"
        val workspace = File(app.filesDir, "workspaces/app/$cwd").apply { mkdirs() }
        val source = File(app.cacheDir, name).apply { mkdirs() }
        val keys = mutableListOf<SkillKey>()
        val otherOwner = "bridge-$identity"
        val publicationId = UUID.randomUUID().toString()
        val otherOwnerDirectory = File(app.filesDir, "skills/snapshots/.packages/$otherOwner")
        val now = System.currentTimeMillis()
        storage.sessions.create(session, "Synthetic script Linux", null, null, now)
        storage.turns.start(session, session, now)
        advanceBridgeTestTurn(app, session)
        storage.sessionPermissionConfigs.setForSession(
            session,
            SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
            now,
        )
        var sequence = 0

        fun dispatch(
            tool: String,
            args: JsonObject,
        ) = container.toolExecution.dispatchToolCall("$session-${++sequence}", session, tool, args.toString())

        fun linux(script: String): JsonObject =
            succeeded(
                dispatch(
                    "bash",
                    buildJsonObject {
                        put("script", script)
                        put("workspace", "scope:app:")
                        put("cwd", cwd)
                    },
                ),
            )
        try {
            check(container.profileStore.profile == SafetyProfile.ADVANCED)
            settings.setEnabled(true)
            File(workspace, "probe.py").writeText(pythonSource)
            val python = linux("python3 -I probe.py")
            assertTrue(
                python
                    .getValue("stdout")
                    .jsonPrimitive.content
                    .contains("PYTHON_BRIDGE_OK"),
            )
            File(workspace, "probe.mjs").writeText(nodeSource)
            val node = linux("node probe.mjs")
            assertTrue(
                node
                    .getValue("stdout")
                    .jsonPrimitive.content
                    .contains("NODE_BRIDGE_OK"),
            )
            File(source, "scripts").mkdirs()
            File(source, "SKILL.md").writeText("---\nname: $name\ndescription: Synthetic fixture\n---\nFixture")
            File(source, "scripts/run.py").writeText(skillSource)
            File(source, "scripts/run.mjs").writeText(nodeSource)
            File(source, "scripts/missing.py").writeText("open('must-not-run.txt','x').write('bad')")
            File(source, "scripts/manifest.json").writeText(manifestSource)
            val snapshot =
                container.skillImportService.commit(
                    container.skillImportService.stageDirectory(source.toPath()),
                    File(app.filesDir, "skills/snapshots").toPath(),
                )
            val key = container.skillRepository.registerSnapshot(snapshot).also(keys::add)
            container.skillRepository.setEnabled(key, true, SkillEnablementScope.SESSION, session)

            File(source, "scripts/run.py").writeText("print('OTHER_COPY')")
            val otherSnapshot =
                container.skillImportService.preparePlugin(
                    container.skillImportService.stageDirectory(source.toPath()),
                    File(app.filesDir, "skills/snapshots").toPath(),
                    otherOwner,
                    publicationId,
                )
            container.skillRepository.replacePluginSkills(otherOwner, publicationId, listOf(name))
            val other = SkillKey(otherSnapshot.source, name, otherOwner).also(keys::add)
            assertFalse(other == key)
            val descriptor =
                container.toolPipeline.registry
                    .all()
                    .single { it.name.value == "skills_run" }
            val schema = ToolModelSchemaProjection.project(descriptor, SkillReadArguments.selectors(keys, setOf(key)))

            fun skill(path: String): JsonObject {
                val arguments =
                    buildJsonObject {
                        put("skill", name)
                        put("path", path)
                        put("workspace", "scope:app:")
                        put("cwd", cwd)
                        put("args", JsonArray(listOf("", "a; echo no", "中文").map(::JsonPrimitive)))
                    }
                return Json.parseToJsonElement(SkillReadArguments.bind(schema, arguments.toString())).jsonObject
            }
            val good = succeeded(dispatch("skills_run", skill("scripts/run.py")))
            assertTrue(
                good
                    .getValue("stdout")
                    .jsonPrimitive.content
                    .contains("SKILL_OK"),
            )
            assertEquals("original-workspace", File(workspace, "skill.txt").readText())
            val nodeSkill = succeeded(dispatch("skills_run", skill("scripts/run.mjs")))
            assertTrue(
                nodeSkill
                    .getValue("stdout")
                    .jsonPrimitive.content
                    .contains("NODE_BRIDGE_OK"),
            )
            val missing = dispatch("skills_run", skill("scripts/missing.py"))
            assertTrue(missing.toString(), missing is ToolDispatchOutcome.ExecutionFailed)
            assertFalse(File(workspace, "must-not-run.txt").exists())
            val started =
                succeeded(
                    dispatch(
                        "bash",
                        buildJsonObject {
                            put("run_in_background", true)
                            put("script", "python3 - <<'PY'\n$pythonSource\nPY")
                            put("workspace", "scope:app:")
                            put("cwd", cwd)
                        },
                    ),
                )
            val original = started.getValue("originalCallId").jsonPrimitive.content
            val observed =
                succeeded(
                    dispatch(
                        "jobs_await",
                        buildJsonObject {
                            put("handles", JsonArray(listOf(JsonPrimitive(original))))
                        },
                    ),
                )
            assertEquals(observed.toString(), "CONDITION_MET", observed.getValue("reason").jsonPrimitive.content)
            val collected =
                succeeded(dispatch("code_linux_job_collect", buildJsonObject { put("originalCallId", original) }))
            assertTrue(
                collected.toString(),
                collected
                    .getValue("stdout")
                    .jsonPrimitive.content
                    .contains("PYTHON_BRIDGE_OK"),
            )

            settings.setEnabled(false)
            assertTrue(
                linux("printf PLAIN_OK")
                    .getValue("stdout")
                    .jsonPrimitive.content
                    .contains("PLAIN_OK"),
            )
            val disabled = linux(disabledScript)
            assertTrue(
                disabled.toString(),
                disabled
                    .getValue("stdout")
                    .jsonPrimitive.content
                    .contains("DISABLED_OK"),
            )
            assertEquals(
                5,
                storage.toolCalls.listByTurn(session).count {
                    it.name == "time_now" &&
                        it.state == "COMPLETED"
                },
            )
            assertFalse(File(snapshot.directory.toFile(), "skill.txt").exists())
        } finally {
            settings.setEnabled(enabled)
            storage.deleteSessionPermanently(session)
            container.skillRepository.replacePluginSkills(otherOwner, publicationId, emptyList())
            otherOwnerDirectory.deleteRecursively()
            keys.filter { it.ownerId.isEmpty() }.forEach(container.skillRepository::removePermanentlyForPrivacy)
            source.deleteRecursively()
            workspace.deleteRecursively()
        }
    }

    private fun succeeded(outcome: ToolDispatchOutcome): JsonObject {
        assertTrue(outcome.toString(), outcome is ToolDispatchOutcome.Succeeded)
        return Json.parseToJsonElement((outcome as ToolDispatchOutcome.Succeeded).result.payload).jsonObject
    }

    private val pythonSource =
        """
        import errno, hilex, os
        for path in (hilex.__file__, '/node_modules/hilex/index.mjs', '/node_modules/hilex/package.json'):
            try: fd = os.open(path, os.O_WRONLY)
            except OSError as error: assert error.errno in (errno.EACCES, errno.EPERM, errno.EROFS), error
            else:
                os.close(fd)
                raise AssertionError('SDK file is writable: ' + path)
        r=hilex.call('time_now',{})
        assert r['status']=='SUCCEEDED'
        print('PYTHON_BRIDGE_OK')
        """.trimIndent()
    private val nodeSource =
        """
        import {call} from 'hilex';
        const r=await call('time_now',{});
        if(r.status!=='SUCCEEDED') throw Error('failed');
        console.log('NODE_BRIDGE_OK',process.version);
        """.trimIndent()
    private val disabledScript =
        """
        set -e
        python3 - <<'PY'
        import os, hilex
        assert not any(k.startswith('HELIX_TOOLS_') for k in os.environ)
        try: hilex.call('time_now', {})
        except RuntimeError as error: assert str(error) == 'BRIDGE_DISABLED'
        else: raise AssertionError('unexpected delegation')
        PY
        node --input-type=module - <<'JS'
        import {call} from 'hilex';
        import assert from 'node:assert/strict';
        await assert.rejects(call('time_now',{}), {message:'BRIDGE_DISABLED'});
        console.log('DISABLED_OK');
        JS
        """.trimIndent()
    private val skillSource =
        """
        import hilex, sys
        assert hilex.call('time_now', {})['status'] == 'SUCCEEDED'
        assert sys.argv[1:]==['','a; echo no','中文']
        open('skill.txt','x').write('original-workspace')
        print('SKILL_OK')
        """.trimIndent()
    private val manifestSource =
        """
        {"scripts":{
          "scripts/run.py":{"python":["hilex"]},
          "scripts/run.mjs":{"node":["hilex"]},
          "scripts/missing.py":{"commands":["helix-missing-fixture-command"]}
        }}
        """.trimIndent()
}
