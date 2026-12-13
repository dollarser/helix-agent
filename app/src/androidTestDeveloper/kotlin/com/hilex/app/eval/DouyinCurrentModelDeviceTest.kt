package com.hilex.app.eval

import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.provider.BuiltInModel
import com.hilex.app.submitLiveTestMessage
import com.hilex.core.model.AgentMode
import com.hilex.core.model.SafetyProfile
import com.hilex.core.model.SessionPermissionMode
import com.hilex.core.policy.SessionPermissionConfig
import com.hilex.extensions.mobileuse.automation.AutomationPermissionCenter
import com.hilex.extensions.mobileuse.automation.AutomationServiceState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Owner-opted single real-model attempt; preserves the original session and test evidence. */
class DouyinCurrentModelDeviceTest {
    @Test
    @Suppress("LongMethod") // Keep owner opt-in, the single attempt and state restoration in one lifecycle.
    fun installWithTheExistingModelOnce() =
        runBlocking {
            val args = InstrumentationRegistry.getArguments()
            assumeTrue(args.getString("helixDouyinInstall") == "true")
            val coolapk = args.getString("helixInstallApp") == "coolapk"
            val appName = if (coolapk) "酷安" else "抖音"
            val packageName = if (coolapk) "com.coolapk.market" else "com.ss.android.ugc.aweme"
            val app = ApplicationProvider.getApplicationContext<HelixApplication>()
            val c = app.appContainer
            val original = requireNotNull(c.storage.sessions.find(requireNotNull(args.getString("helixSourceSession"))))
            val provider = builtInEvaluationProvider()
            val model = BuiltInModel.MODEL_ID
            val center = AutomationPermissionCenter(app)

            val session =
                args.getString("helixResumeSession")?.also { id ->
                    val resumed = c.storage.sessions.resolve(id)
                    check(resumed.providerId == provider && resumed.modelId == model)
                } ?: c.chatService.createSession("${appName}自主安装验证", provider, model)
            try {
                waitUntil(15_000) { center.serviceState() == AutomationServiceState.CONNECTED }
                check(c.profileStore.profile == com.hilex.core.model.SafetyProfile.ADVANCED)
                c.sessionPermissionEdit.saveSessionConfig(
                    session,
                    SessionPermissionConfig.of(SessionPermissionMode.FULL_ACCESS),
                    System.currentTimeMillis(),
                )
                check(
                    com.hilex.app.eval
                        .selectMobileUseForTest(session, emptySet(), true),
                )
                c.chatService.openSession(session)
                c.chatService.setMode(AgentMode.ACT)
                waitUntil(10_000) { c.chatService.screen.value.openSessionId == session }
                println("INSTALL_TEST_SESSION=$session;APP=$appName;MODEL=$model")
                val prompt =
                    args.getString("helixInstallPrompt") ?: (
                        "帮我从${appName}官方来源安装$appName。可以使用已授权的 Mobile Use 操作浏览器和系统安装界面。" +
                            "如果设备下载目录已有官方安装包，可以核查复用；否则自行找到官方下载。" +
                            "安装后核查应用是否存在，不登录账号、不接受应用内用户协议、不操作已有微信数据。"
                    )
                requireWholePhoneForMobileModel(session)
                val turnId = c.chatService.submitLiveTestMessage(session, prompt)
                val turn = awaitModelTurnOutcome(c.storage, turnId)
                check(turn.state == "COMPLETED") { "${turn.id}: ${turn.state} ${turn.errorCode}" }
                println("INSTALL_RESULT=$appName;STATE=${turn.state};ERROR=${turn.errorCode}")
                assertTrue(
                    "$appName not installed; inspect preserved session $session",
                    runCatching { app.packageManager.getPackageInfo(packageName, 0) }.isSuccess,
                )
            } finally {
                c.chatService.stop()
                com.hilex.app.eval
                    .deselectMobileUseForTest(session)
                c.chatService.openSession(original.id)
            }
        }

    private fun waitUntil(
        timeout: Long,
        condition: () -> Boolean,
    ) {
        val deadline = SystemClock.elapsedRealtime() + timeout
        while (!condition() && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
        check(condition()) { "Timed out after $timeout ms" }
    }
}
