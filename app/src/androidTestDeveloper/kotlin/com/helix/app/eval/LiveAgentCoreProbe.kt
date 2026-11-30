package com.helix.app.eval
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.app.HelixApplication
import com.helix.app.provider.BuiltInModel
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import java.io.File

class LiveAgentCoreProbe {
    @Test fun observe() =
        runBlocking {
            check(accountCoreEnabled())
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            app.account.restore()
            val c = app.awaitAppContainer()
            val d = File(app.filesDir, "hxa100")
            d.mkdirs()
            val o = JSONObject()
            o.put("signedIn", app.account.signedIn.value)
            val p = c.storage.providerConfigs.resolve(BuiltInModel.PROVIDER_ID)
            o.put("provider", p.id)
            o.put("model", p.model)
            o.put("protocol", p.protocol)
            val id = InstrumentationRegistry.getArguments().getString("identityCase")
            if (id !=
                null
            ) {
                require(Regex("(file|js|skill|goal)-[0-9]{3}").matches(id))
                val f = File(d, "$id.session")
                val a = JSONArray()
                if (f.isFile) {
                    for (t in c.storage.turns.listBySession(f.readText())) {
                        for (m in c.storage.modelCalls.listByTurn(t.id)) {
                            val snap = JSONObject(m.providerSnapshot)
                            a.put(
                                JSONObject()
                                    .put(
                                        "provider",
                                        snap.optString("providerId"),
                                    ).put("model", snap.optString("model"))
                                    .put("state", m.state),
                            )
                        }
                    }
                }
                o.put("calls", a)
            }
            File(d, "probe.json").writeText(o.toString())
            Unit
        }
}
