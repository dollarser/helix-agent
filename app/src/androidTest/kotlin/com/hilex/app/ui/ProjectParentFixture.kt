package com.hilex.app.ui

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.platform.app.InstrumentationRegistry
import com.hilex.app.HelixApplication
import com.hilex.app.files.SystemSafPickerControls
import com.hilex.app.projects.ProjectParentDirectory
import java.util.UUID

/** Exercise the shared root, but own only UUID-named project folders and newly obtained URI modes. */
internal class ProjectParentFixture : AutoCloseable {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as HelixApplication
    private val parent = ProjectParentDirectory(app, app.appContainer)
    private val prefs = app.getSharedPreferences("project-parent-directory", Context.MODE_PRIVATE)
    private val defaults = listOf("reference", "label", "rootRelative").associateWith { prefs.getString(it, null) }
    private val root =
        DocumentsContract.buildTreeDocumentUri(
            "com.android.externalstorage.documents",
            "primary:Documents/Helix",
        )
    private val registry = app.appContainer.featureFiles.grantStore
    private val originalEntry = registry.list().singleOrNull { it.treeUri == root.toString() }
    private val originalModes = modes()
    private val childGrants = descendantGrants()
    private val path = "/sdcard/Documents/Helix/Projects"
    private val owned = mutableSetOf<String>()
    private val markers = mutableSetOf<String>()
    private var requested = false

    init {
        check(prefs.edit().apply { defaults.keys.forEach { remove(it) } }.commit())
        shell("mkdir -p /sdcard/Documents/Helix")
    }

    fun freshName(prefix: String): String {
        require(prefix.matches(Regex("[A-Za-z]+")))
        val name = "$prefix-${UUID.randomUUID()}"
        check(shell("ls -d $path/$name").trim() != "$path/$name")
        owned += name
        return name
    }

    fun needsGrant() = parent.root() == null

    fun assertExpectedAccess(missing: Boolean) {
        when (val expected = InstrumentationRegistry.getArguments().getString("projectRootAccess")) {
            null -> Unit
            "granted" -> check(!missing) { "Application must reuse live root access without a picker" }
            "denied" -> check(missing) { "Application must request access through DocumentsUI" }
            else -> error("Invalid projectRootAccess: $expected")
        }
    }

    fun cancelSelection(
        compose: ComposeTestRule,
        returnTag: String = "project-name",
        initiate: () -> Unit = {
            compose.onNodeWithTag("project-save").performClick()
        },
    ) {
        check(needsGrant())
        initiate()
        val automation = instrumentation.uiAutomation
        val expectedOwner = if (Build.VERSION.SDK_INT >= 30) "settings" else "permissioncontroller"
        compose.waitUntil(15_000) {
            val owner =
                automation.rootInActiveWindow
                    ?.packageName
                    ?.toString()
                    .orEmpty()
            owner.endsWith(".$expectedOwner") || (Build.VERSION.SDK_INT < 30 && owner.endsWith(".packageinstaller"))
        }
        check(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
        compose.waitUntil(10_000) {
            automation.rootInActiveWindow?.packageName == app.packageName &&
                compose.onAllNodesWithTag(returnTag).fetchSemanticsNodes().isNotEmpty()
        }
        check(needsGrant())
        check(modes() == originalModes)
    }

    /** The host snapshots/restores the UID AppOp outside instrumentation. Never toggle an existing grant. */
    @androidx.annotation.RequiresApi(30)
    fun allowInSystemSettingsAndReturn(compose: ComposeTestRule) {
        val automation = instrumentation.uiAutomation
        check(!android.os.Environment.isExternalStorageManager() && needsGrant())
        compose.onNodeWithTag("project-save").performClick()

        fun switch(): AccessibilityNodeInfo? {
            val root =
                automation.rootInActiveWindow?.takeIf { it.packageName.toString().endsWith(".settings") } ?: return null
            val nodes = ArrayDeque<AccessibilityNodeInfo>()
            nodes.add(root)
            val controls = mutableListOf<AccessibilityNodeInfo>()
            while (nodes.isNotEmpty()) {
                val node = nodes.removeFirst()
                if (node.isCheckable && node.isEnabled) controls.add(node)
                for (i in 0 until node.childCount) node.getChild(i)?.let(nodes::addLast)
            }
            return controls.singleOrNull()
        }
        compose.waitUntil(15_000) { switch() != null }
        var control = requireNotNull(switch())
        check(!control.isChecked)
        while (!control.isClickable) control = requireNotNull(control.parent)
        check(control.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        compose.waitUntil(10_000) { android.os.Environment.isExternalStorageManager() }
        check(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))
    }

    private fun openDocumentsUi(compose: ComposeTestRule) {
        val before = parent.pickerStart()
        check(
            DocumentsContract.getDocumentId(before) == "primary:Documents/Helix",
        ) { "Unexpected initial document: $before" }
        compose.onNodeWithTag("project-system-folder").performScrollTo().performClick()
        // Launch is async (Compose scope -> IO lookup -> main); drive Compose until the system owns the window.
        compose.waitUntil(15_000) {
            instrumentation.uiAutomation.rootInActiveWindow
                ?.packageName
                ?.toString()
                ?.endsWith(".documentsui") == true
        }
    }

    private fun projectName(compose: ComposeTestRule): String =
        compose
            .onNodeWithTag("project-name")
            .fetchSemanticsNode()
            .config[SemanticsProperties.EditableText]
            .text

    private fun cancelDocumentsUi(
        compose: ComposeTestRule,
        expectedName: String,
    ) {
        val automation = instrumentation.uiAutomation
        check(
            automation.rootInActiveWindow
                ?.packageName
                ?.toString()
                ?.endsWith(".documentsui") == true,
        )
        SystemSafPickerControls().closeOwnedPicker()
        compose.waitUntil(10_000) { automation.rootInActiveWindow?.packageName?.toString() == app.packageName }

        fun visible(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        compose.waitUntil(10_000) { visible("project-system-folder") || visible("project-name") }
        check(modes() == originalModes)
        if (!visible("project-system-folder")) {
            check(projectName(compose) == expectedName)
            compose.onNodeWithTag("project-choose-folder").performScrollTo().performClick()
        }
    }

    fun submit(
        compose: ComposeTestRule,
        cancelBeforeChoosing: Boolean = true,
    ) {
        if (needsGrant()) {
            // An explicit DocumentsUI choice is independent of the maximum-access request on Save.
            val name = projectName(compose)
            compose.onNodeWithTag("project-choose-folder").performScrollTo().performClick()
            openDocumentsUi(compose)
            val picker = SystemSafPickerControls()
            if (cancelBeforeChoosing) {
                cancelDocumentsUi(compose, name)
                check(needsGrant() && modes() == originalModes)
                openDocumentsUi(compose)
            }
            requested = true
            picker.selectExactFolder("Helix", requireVisibleFolder = false)
            compose.waitUntil(10_000) {
                !needsGrant() && compose.onAllNodesWithTag("project-use-default").fetchSemanticsNodes().isNotEmpty()
            }
            check(modes() == (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
            check(projectName(compose) == name)
            compose.onNodeWithTag("project-use-default").performScrollTo().performClick()
        }
        compose.onNodeWithTag("project-save").performClick()
        check(descendantGrants() == childGrants)
    }

    fun verifyNestedPreferenceOnReopen(name: String) {
        require(name in owned && exists(name))
        val prefsName = "project-location-${UUID.randomUUID()}"
        val isolated =
            object : ContextWrapper(app) {
                override fun getSharedPreferences(
                    name: String,
                    mode: Int,
                ): SharedPreferences = app.getSharedPreferences(prefsName, mode)
            }
        try {
            val location = ProjectParentDirectory(isolated, app.appContainer)
            val nested = location.withinRoot("Projects/$name")
            check(location.choose(nested.reference) == nested)
            check(ProjectParentDirectory(isolated, app.appContainer).current() == nested)
            check(descendantGrants() == childGrants)
        } finally {
            app.deleteSharedPreferences(prefsName)
        }
    }

    fun seedFolder(name: String) {
        require(name in owned)
        shell("mkdir -p $path")
        shell("mkdir $path/$name")
        seedMarker(name)
    }

    fun seedMarker(name: String) {
        require(name in owned && exists(name))
        shell("touch $path/$name/keep.txt")
        markers += name
    }

    fun exists(name: String): Boolean {
        require(name in owned)
        return shell("stat -c %F $path/$name").trim() == "directory"
    }

    fun hasMarker(name: String): Boolean {
        require(name in markers)
        return shell("ls -d $path/$name/keep.txt").trim() == "$path/$name/keep.txt"
    }

    private fun modes(): Int {
        val entry = app.contentResolver.persistedUriPermissions.singleOrNull { it.uri == root } ?: return 0
        return (if (entry.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION else 0) or
            (if (entry.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
    }

    private fun descendantGrants() =
        app.contentResolver.persistedUriPermissions
            .filter {
                it.uri.authority == root.authority && DocumentsContract.isTreeUri(it.uri) &&
                    DocumentsContract.getTreeDocumentId(it.uri).startsWith("primary:Documents/Helix/")
            }.map { Triple(it.uri, it.isReadPermission, it.isWritePermission) }
            .toSet()

    fun releaseOwnedModes() {
        check(requested)
        val acquired = modes() and originalModes.inv()
        if (acquired != 0) app.contentResolver.releasePersistableUriPermission(root, acquired)
    }

    override fun close() {
        try {
            SystemSafPickerControls().closeOwnedPicker()
            check(descendantGrants() == childGrants)
        } finally {
            try {
                restoreGrant()
            } finally {
                check(prefs.edit().apply { defaults.forEach { (key, value) -> putString(key, value) } }.commit())
                markers.forEach { shell("rm -f $path/$it/keep.txt") }
                owned.filter(::exists).forEach {
                    shell("rmdir $path/$it")
                    check(!exists(it))
                }
            }
        }
    }

    private fun restoreGrant() {
        if (requested) releaseOwnedModes()
        val entry = registry.list().singleOrNull { it.treeUri == root.toString() }
        if (entry != null && originalEntry == null) registry.revoke(entry.scopeId)
        if (originalEntry != null &&
            entry != originalEntry
        ) {
            registry.grant(originalEntry.treeUri, originalEntry.displayName)
        }
        check(modes() == originalModes)
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor
            .AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader()
            .use { it.readText() }
}
