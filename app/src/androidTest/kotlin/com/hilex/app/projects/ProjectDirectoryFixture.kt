package com.hilex.app.projects

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.helix.core.storage.HelixStorage
import com.helix.core.workspace.FileScopePath
import com.helix.core.workspace.ScopeRootResolver
import com.helix.feature.files.SafGrantStore
import com.helix.feature.files.SafTreeGrantCheck
import com.helix.feature.files.SafTreeGrantFacts
import com.helix.feature.files.SafTreeScopeService
import com.hilex.app.chat.SessionWorkspaceService
import com.hilex.app.files.SafManualFileBackend
import java.io.File
import java.util.UUID

internal fun fixtureProjectService(storage: HelixStorage): ProjectService {
    val context: Context = ApplicationProvider.getApplicationContext()
    val roots =
        ScopeRootResolver { id ->
            require(id == "fixture-root")
            context.cacheDir.toPath()
        }
    val sessions = SessionWorkspaceService(storage.workspaces, roots) { error("Not a fixture document") }
    val access = projectDirectoryAccess(storage.workspaces, sessions, roots, { error("Not a fixture tree") }, { null })
    return ProjectService(storage, access)
}

/** Real DocumentsContract adapter; only the OS picker grant facts are injected. */
internal class ProjectDirectoryFixture(
    storage: HelixStorage,
) : AutoCloseable {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val authority = "${instrumentation.context.packageName}.manualfiles"
    private val registry = File(context.cacheDir, "project-grants-${UUID.randomUUID()}.json")
    private val grants = SafGrantStore(registry.toPath())
    var writable = true
    private val scopes =
        SafTreeScopeService(
            grants,
            SafTreeGrantCheck { uri ->
                SafTreeGrantFacts(true, authority, DocumentsContract.getTreeDocumentId(Uri.parse(uri)), true, writable)
            },
        )
    val scope = grant("root")
    val folder = "project-${UUID.randomUUID()}"
    val projects = "$folder/Projects"
    val backend: SafManualFileBackend
    val parent: ProjectDirectoryTarget.UnderParent
    val service: ProjectService

    init {
        backend = adapter(scope)
        backend.create(folder, true)
        backend.create(projects, true)
        parent = ProjectDirectoryTarget.UnderParent(FileScopePath(scope, projects).toModelReference())
        val roots = ScopeRootResolver { error("Fixture has no direct roots") }
        val sessions =
            SessionWorkspaceService(storage.workspaces, roots) { path ->
                adapter(path.scopeId).directoryIdentity(path.relativePath)
            }
        service =
            ProjectService(
                storage,
                projectDirectoryAccess(storage.workspaces, sessions, roots, ::adapter, {
                    null
                }),
            )
    }

    fun grant(document: String): String =
        grants.grant(DocumentsContract.buildTreeDocumentUri(authority, document).toString(), "Fixture").scopeId

    private fun adapter(id: String) = SafManualFileBackend(context.contentResolver, grants, scopes, id)

    override fun close() {
        writable = true
        adapter(scope).let { backend ->
            fun remove(path: String) {
                if (backend.stat(path)?.directory == true) backend.children(path).forEach { remove("$path/$it") }
                backend.delete(path)
            }
            remove(folder)
        }
        registry.delete()
    }
}
