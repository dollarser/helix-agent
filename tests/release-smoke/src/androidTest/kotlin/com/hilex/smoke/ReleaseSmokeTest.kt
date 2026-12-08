package com.hilex.smoke

import android.content.pm.ApplicationInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Runs in the independent test APK; it never shares the target's class loader or UID. */
@RunWith(AndroidJUnit4::class)
class ReleaseSmokeTest {
    private val ui = ReleaseUiTestSupport()

    @Before fun requireIsolatedRelease() {
        check(ui.context.packageName.startsWith("com.hilex.validation."))
        assertEquals(0, ui.context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE)
        ui.ready()
    }

    @Test fun modelSetupNavigationReturnsToConversation() {
        ui.click("应用导航", "App navigation")
        ui.click("模型", "Models")
        ui.await("API 服务", "API services", "API")
        ui.back()
        ui.await("应用导航", "App navigation")
    }

    @Test fun offlineResourcesAreVisibleBeforeCloudConfiguration() {
        ui.click("应用导航", "App navigation")
        ui.activate("设置", "Settings")
        ui.activate("通用", "General")
        ui.await("语音服务", "Speech services")
        ui.scrollTo("语音服务", "Speech services")
        ui.click("语音服务", "Speech services")
        ui.await("离线语音识别", "Offline speech recognition")
        ui.scrollTo("离线回复朗读", "Offline speech playback")
        ui.await("离线回复朗读", "Offline speech playback")
        ui.scrollTo("云端语音 · 主动启用", "Cloud voice · explicitly enabled")
        assertFalse("Cloud endpoint fields must stay hidden until enabled", ui.nodes().any { it.isEditable })
        ui.click("在线语音", "Online speech")
        ui.scrollTo("ASR 转写完整地址", "Full ASR transcription URL")
        ui.await("ASR 转写完整地址", "Full ASR transcription URL")
    }

    @Test fun settingsAndAboutExposeDistributionActions() {
        ui.click("应用导航", "App navigation")
        ui.activate("设置", "Settings")
        ui.activate("通用", "General")
        ui.await("语音服务", "Speech services")

        fun verify(vararg labels: String) {
            ui.scrollTo(*labels)
            ui.await(*labels)
        }
        verify("关于 Hilex", "About Hilex")
        verify("项目主页和源码", "Project homepage and source code")
        verify("下载", "Download")
        verify("检查更新", "Check for updates")
        verify("反馈问题", "Report an issue")
    }
}
