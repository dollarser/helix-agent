package com.hilex.app.eval

import androidx.test.core.app.ApplicationProvider
import com.hilex.app.HelixApplication
import com.hilex.app.runtimebridge.HostToolBridgeSettings
import com.hilex.app.runtimebridge.advanceBridgeTestTurn
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.model.ToolDispatchOutcome
import com.hilex.core.policy.SessionPermissionConfig
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Test
import java.util.UUID

/** Deterministic mechanism control, not a model discovery or model-delivery pass. */
class ScriptPagedDeliveryDeviceTest {
    @Test
    fun boundedReadsAndEditsDeliverOneFile() = deliver(pageScript, 1000, "edit")

    @Test
    fun appendInSmallBatches() = deliver(appendScript, 1000, "append")

    @Test
    fun appendInLargerBatches() = deliver(appendScript, 3000, "append")

    private fun deliver(
        script: String,
        rowsPerBatch: Int,
        operation: String,
    ) = runBlocking {
        val app = ApplicationProvider.getApplicationContext<HelixApplication>()
        val c = app.appContainer
        val session = createSession(app)
        val binding = requireNotNull(c.storage.workspaces.binding(session))
        val root =
            c.storage.workspaces
                .managedDirectory(binding.workspaceId)
                .resolve(binding.relativePath)
                .toFile()
        val bridge = HostToolBridgeSettings(app)
        val enabled = bridge.enabled
        val turn = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val expected = sampleRows()
        try {
            bridge.setEnabled(true)
            val config = SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS)
            c.sessionPermissionEdit.saveSessionConfig(session, config, now)
            c.storage.turns.start(turn, session, now)
            advanceBridgeTestTurn(app, turn)
            prepareWorkspace(root, expected)
            val prefix = "scope:${binding.workspaceId}:"
            val started = android.os.SystemClock.elapsedRealtime()
            val batches = expected.size / rowsPerBatch
            repeat(batches) { page ->
                val input = JSONObject().put("prefix", prefix).put("page", page).put("rows", rowsPerBatch)
                val args = JSONObject().put("code", script).put("access", "isolated").put("input", input)
                val result =
                    c.toolExecution.dispatchToolCall(
                        UUID.randomUUID().toString(),
                        turn,
                        "code_javascript_run",
                        args.toString(),
                    )
                check(result is ToolDispatchOutcome.Succeeded) { "Page $page: $result" }
                val receipt = JSONObject(JSONObject(result.result.payload).getString("result"))
                check(receipt.getInt("rows") == rowsPerBatch)
                check(receipt.getInt("nextOffset") == (page + 1) * rowsPerBatch * 41)
            }
            val elapsed = android.os.SystemClock.elapsedRealtime() - started
            val output = root.resolve("clean.txt").readBytes()
            check(output.contentEquals(expected.joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8)))
            val calls = c.storage.toolCalls.listByTurn(turn)
            check(calls.all { it.state == "COMPLETED" })
            check(calls.count { it.name == "edit" } == if (operation == "edit") batches - 1 else 0)
            check(calls.size == 4 * batches - 1)
            println("PAGED_DELIVERY $operation rows=$rowsPerBatch bytes=${output.size} calls=${calls.size} ms=$elapsed")
        } finally {
            bridge.setEnabled(enabled)
            c.storage.deleteSessionPermanently(session)
        }
    }

    private fun createSession(app: HelixApplication): String {
        val c = app.appContainer
        check(
            c.storage.turns
                .listActive()
                .isEmpty(),
        )
        val id = UUID.randomUUID().toString()
        c.storage.sessions.create(id, "Synthetic paged capability", null, null, System.currentTimeMillis())
        return id
    }

    private fun prepareWorkspace(
        root: java.io.File,
        expected: List<String>,
    ) {
        root.resolve("samples.txt").bufferedWriter().use { out ->
            expected.forEach { out.appendLine("RAW|$it") }
        }
        check(!root.resolve("clean.txt").exists())
    }

    private fun sampleRows() =
        (0 until 9000).map {
            val bytes = "page-fixture-$it".toByteArray(Charsets.UTF_8)
            UUID.nameUUIDFromBytes(bytes).toString()
        }

    private val appendScript =
        """
        function call(name,args) {
            const r=helix.call(name,args);
            if(r.status!=='SUCCEEDED' || r.truncated) throw Error(name+':'+r.status);
            return r.output;
        }
        const src=input.prefix+'samples.txt', dst=input.prefix+'clean.txt';
        const offset=input.page*input.rows*41;
        const data=call('read',{path:src,offset,maxBytes:input.rows*41});
        const rows=data.text.split('\n');
        if(rows.pop()!=='' || rows.length!==input.rows) throw Error('page boundary');
        const content=rows.map(row=>{
            if(!row.startsWith('RAW|')) throw Error('prefix');
            return row.slice(4)+'\n';
        }).join('');
        const prior=input.page*input.rows*37;
        if(prior && call('read',{path:dst,maxBytes:1,includeSha256:true}).sizeBytes!==prior) throw Error('size');
        const args={path:dst,content};
        if(prior) args.append=true;
        if(call('write',args).sizeBytes!==prior+content.length) throw Error('write size');
        return {rows:rows.length,nextOffset:data.nextOffset};
        """.trimIndent()

    private val pageScript =
        """
        function call(name,args){
            const r=helix.call(name,args);
            if(r.status!=='SUCCEEDED')throw Error(name+':'+r.status+':'+r.detail);
            return r.output;
        }
        const src=input.prefix+'samples.txt', dst=input.prefix+'clean.txt', marker='END_OF_BATCH';
        const data=call('read',{path:src,offset:41000*input.page,maxBytes:41000});
        const rows=data.text.split('\n');
        if(rows.pop()!=='' || rows.length!==1000)throw Error('page boundary');
        const block=rows.map(x=>{
            if(!x.startsWith('RAW|'))throw Error('prefix');
            return x.slice(4)+'\n';
        }).join('');
        const content=block+(input.page===8?'':marker);
        if(input.page===0)call('write',{path:dst,content});
        else {
            call('read',{path:dst,maxBytes:1,includeSha256:true});
            call('edit',{path:dst,oldText:marker,newText:content});
        }
        return {rows:rows.length,nextOffset:data.nextOffset};
        """.trimIndent()
}
