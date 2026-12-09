package com.hilex.app.projects

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.net.toUri
import com.hilex.app.AppContainer
import com.hilex.app.files.SharedStorageAccess
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.ScopeRootResolver
import com.hilex.core.workspace.resolveFileScopePath
import com.hilex.feature.files.SafAccessMode
import kotlinx.coroutines.CancellationException
import java.nio.file.Files
import java.nio.file.Path

internal const val LOCAL_DOCUMENTS = "com.android.externalstorage.documents"
internal const val ROOT_PATH = "Documents/Helix"
private const val ROOT_ID = "primary:$ROOT_PATH"

internal data class ProjectParentLocation(
    val reference: String,
    val displayName: String,
    val label: String,
)

internal fun FileScopePath.below(relative: String): FileScopePath =
    FileScopePath(scopeId, listOf(relativePath, relative).filter(String::isNotEmpty).joinToString("/"))

/** Only OS authority counts. Suggestions and cached registry records confer no access. All methods run on IO. */
@Suppress("TooManyFunctions") // One authority probe shared by projects, the file manager and recovery.
internal class PublicHelixRoot(
    private val context: Context,
    private val container: AppContainer,
) {
    private val resolver = context.contentResolver
    private val shared = SharedStorageAccess(context)
    private val store get() = container.featureFiles.grantStore
    private val trees get() = container.safTree
    private val exact = DocumentsContract.buildTreeDocumentUri(LOCAL_DOCUMENTS, ROOT_ID)

    fun rootReference(): String = FileScopePath(store.deriveScopeId(exact.toString()), "").toModelReference()

    fun rootPickerStart(): Uri = DocumentsContract.buildDocumentUri(LOCAL_DOCUMENTS, ROOT_ID)

    fun root(): ProjectParentLocation? = access("")

    fun access(
        relative: String,
        write: Boolean = true,
    ): ProjectParentLocation? {
        require(FileScopePath("check", relative).relativePath == relative)
        val label = listOf(ROOT_PATH, relative).filter(String::isNotEmpty).joinToString("/")
        val id = "primary:$label"
        val tree = coveringTree(id, write)
        val path =
            if (tree != null) {
                val grant =
                    store.find(store.deriveScopeId(tree.toString()))
                        ?: trees.grant(tree.toString(), directoryName(tree, write))
                trees.resolve(grant.scopeId, if (write) SafAccessMode.WRITE else SafAccessMode.READ)
                FileScopePath(grant.scopeId, id.removePrefix(DocumentsContract.getTreeDocumentId(tree)).trimStart('/'))
            } else {
                if (!(if (write) shared.isWritable() else shared.isGranted())) return null
                FileScopePath(SharedStorageAccess.SCOPE_ID, label)
            }
        return ProjectParentLocation(path.toModelReference(), label.substringAfterLast('/'), label)
    }

    /** Return the document URI inside the actual OS-authorized tree, not a fabricated exact-root grant. */
    fun readableDocumentDirectory(path: FileScopePath): Uri? {
        require(path.scopeId == SharedStorageAccess.SCOPE_ID)
        val target = "primary:${path.relativePath}"
        val tree = coveringTree(target, false) ?: return null
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, target)
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE)
        return available {
            resolver.query(uri, columns, null, null, null)?.use { cursor ->
                uri.takeIf {
                    cursor.moveToFirst() && cursor.getString(0) == target &&
                        cursor.getString(1) == Document.MIME_TYPE_DIR
                }
            }
        }
    }

    fun directDirectory(path: FileScopePath): Path? {
        require(path.scopeId == SharedStorageAccess.SCOPE_ID)
        if (!shared.isGranted()) return null
        return resolveFileScopePath(path, ScopeRootResolver(shared::resolveRoot))
            .takeIf { Files.isDirectory(it) && Files.isReadable(it) }
    }

    /** Comparison only. A stored system tree locator never grants access to its corresponding volume. */
    fun primaryLocation(path: FileScopePath): FileScopePath? {
        val id =
            store
                .find(path.scopeId)
                ?.let { it.treeUri.toUri() }
                ?.takeIf { it.authority == LOCAL_DOCUMENTS && systemProvider() && isTree(it) }
                ?.let(DocumentsContract::getTreeDocumentId)
                ?.takeIf { it.startsWith("primary:") } ?: return null
        return FileScopePath(SharedStorageAccess.SCOPE_ID, id.removePrefix("primary:")).below(path.relativePath)
    }

    private fun systemProvider(): Boolean {
        val info = context.packageManager.resolveContentProvider(LOCAL_DOCUMENTS, 0) ?: return false
        val system =
            android.content.pm.ApplicationInfo.FLAG_SYSTEM or android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        return info.applicationInfo.flags and system != 0
    }

    private fun coveringTree(
        target: String,
        write: Boolean,
    ): Uri? =
        resolver.persistedUriPermissions
            .asSequence()
            .filter { it.isReadPermission && (!write || it.isWritePermission) }
            .map { it.uri }
            .filter { tree ->
                tree.authority == LOCAL_DOCUMENTS && systemProvider() && isTree(tree) &&
                    DocumentsContract.getTreeDocumentId(tree).let { id ->
                        id == target || id == "primary:" || target.startsWith("$id/")
                    }
            }.sortedByDescending { DocumentsContract.getTreeDocumentId(it).length }
            .firstOrNull { available { directoryName(it, write) } != null }

    fun confirmRoot(result: Intent): ProjectParentLocation {
        require(result.data == exact && systemProvider()) { "Select Documents/Helix itself" }
        register(result, true)
        return requireNotNull(root())
    }

    fun rootRelative(result: Intent): String? {
        val uri =
            result.data?.takeIf { isTree(it) && it.authority == LOCAL_DOCUMENTS && systemProvider() } ?: return null
        val id = DocumentsContract.getTreeDocumentId(uri)
        return when {
            id == ROOT_ID -> {
                ""
            }

            id.startsWith("$ROOT_ID/") -> {
                id.removePrefix("$ROOT_ID/").also { relative ->
                    require(FileScopePath("check", relative).relativePath == relative && relative.isNotEmpty())
                }
            }

            else -> {
                null
            }
        }
    }

    internal fun register(
        result: Intent,
        write: Boolean,
    ): FileScopePath {
        val tree = requireNotNull(result.data)
        require(isTree(tree))
        val required =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                (if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        require(result.flags and required == required) { "Missing required tree permissions" }
        val name = directoryName(tree, write)
        container.featureFiles.persistTreePermission(tree.toString(), result.flags)
        check(
            resolver.persistedUriPermissions.any {
                it.uri == tree && it.isReadPermission &&
                    (!write || it.isWritePermission)
            },
        )
        val grant = trees.grant(tree.toString(), name)
        trees.resolve(grant.scopeId, if (write) SafAccessMode.WRITE else SafAccessMode.READ)
        return FileScopePath(grant.scopeId, "")
    }

    private fun isTree(uri: Uri): Boolean =
        uri.scheme == "content" && DocumentsContract.isTreeUri(uri) &&
            DocumentsContract.buildTreeDocumentUri(uri.authority, DocumentsContract.getTreeDocumentId(uri)) == uri

    private fun directoryName(
        tree: Uri,
        write: Boolean,
    ): String {
        val id = DocumentsContract.getTreeDocumentId(tree)
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
        val columns =
            arrayOf(
                Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE,
                Document.COLUMN_FLAGS,
            )
        return requireNotNull(resolver.query(uri, columns, null, null, null)).use { cursor ->
            check(cursor.moveToFirst() && cursor.getString(0) == id && cursor.getString(2) == Document.MIME_TYPE_DIR)
            check(!write || cursor.getInt(3) and Document.FLAG_DIR_SUPPORTS_CREATE != 0)
            requireNotNull(cursor.getString(1)).also { check(it.isNotBlank() && !cursor.moveToNext()) }
        }
    }
}

@Suppress("SwallowedException", "TooGenericExceptionCaught")
internal fun <T> available(operation: () -> T): T? =
    try {
        operation()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null // Read-only availability probe. Execution paths propagate actual failures.
    }
