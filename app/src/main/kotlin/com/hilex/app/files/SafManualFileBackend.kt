package com.hilex.app.files

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.core.net.toUri
import com.hilex.core.workspace.FileScopePath
import com.hilex.core.workspace.WorkspaceFileBackend
import com.hilex.core.workspace.WorkspaceFileInfo
import com.hilex.core.workspace.WriteDestinationExists
import com.hilex.feature.files.SafAccessMode
import com.hilex.feature.files.SafGrantStore
import com.hilex.feature.files.SafTreeScopeService
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream

/** Tree URIs stay inside this Android adapter. Provider flags are checked per operation. */
@Suppress("TooManyFunctions") // The backend contract plus tree resolution and metadata helpers.
internal class SafManualFileBackend(
    private val resolver: ContentResolver,
    private val grants: SafGrantStore,
    private val service: SafTreeScopeService,
    private val scopeId: String,
) : WorkspaceFileBackend {
    private data class Node(
        val uri: Uri,
        val name: String,
        val directory: Boolean,
        val size: Long,
        val flags: Long,
    )

    private fun tree(write: Boolean = false): Uri {
        service.resolve(scopeId, if (write) SafAccessMode.WRITE else SafAccessMode.READ)
        return requireNotNull(grants.find(scopeId)).treeUri.toUri()
    }

    @Suppress("ReturnCount") // Stop at a missing path segment.
    private fun lookup(path: String, write: Boolean = false): Node? {
        val relative = FileScopePath(scopeId, path).relativePath
        val tree = tree(write)
        var node =
            metadata(DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)))
        if (relative.isEmpty()) return node
        for (part in relative.split('/')) {
            require(node.directory) { "Parent is not a folder" }
            val matches = entries(node.uri).filter { it.name == part }
            require(matches.size <= 1) { "Provider returned duplicate names" }
            node = matches.singleOrNull() ?: return null
        }
        return node
    }

    private fun metadata(uri: Uri): Node =
        requireNotNull(resolver.query(uri, COLUMNS, null, null, null)).use { cursor ->
            if (!cursor.moveToFirst()) throw FileNotFoundException("Document unavailable")
            Node(
                uri,
                cursor.getString(1),
                cursor.getString(2) == Document.MIME_TYPE_DIR,
                if (cursor.isNull(3)) -1L else cursor.getLong(3),
                cursor.getLong(4),
            )
        }

    private fun entries(parent: Uri): List<Node> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(parent, DocumentsContract.getDocumentId(parent))
        val query = resolver.query(uri, COLUMNS, null, null, null)
        return requireNotNull(query) { "Provider listing failed" }.use { cursor ->
            check(
                !cursor.extras.getBoolean(DocumentsContract.EXTRA_LOADING) &&
                    cursor.extras.getString(DocumentsContract.EXTRA_ERROR) == null,
            ) { "Provider listing is incomplete" }
            buildList {
                while (cursor.moveToNext()) {
                    require(size < 8192) { "Provider directory exceeds bounded listing limit" }
                    val name = cursor.getString(1)
                    require(name.isNotBlank() && name !in listOf(".", "..")) { "Invalid document name" }
                    require(!name.contains('/')) { "Invalid document separator" }
                    require(!name.contains('\\')) { "Invalid document separator" }
                    add(
                        Node(
                            DocumentsContract.buildDocumentUriUsingTree(parent, cursor.getString(0)),
                            name,
                            cursor.getString(2) == Document.MIME_TYPE_DIR,
                            if (cursor.isNull(3)) -1L else cursor.getLong(3),
                            cursor.getLong(4),
                        ),
                    )
                }
            }
        }
    }

    fun supportsMutation(path: String): Boolean {
        val scope = service.resolve(scopeId, SafAccessMode.READ)
        val node = requireNotNull(lookup(path))
        val flags =
            Document.FLAG_SUPPORTS_WRITE or Document.FLAG_SUPPORTS_DELETE or
                Document.FLAG_SUPPORTS_RENAME or Document.FLAG_DIR_SUPPORTS_CREATE
        return scope.writable && node.flags and flags.toLong() != 0L
    }

    fun verifyProjectParent(
        path: String,
        write: Boolean,
    ) {
        val node = requireNotNull(lookup(path, write))
        require(node.directory && (!write || node.flags and Document.FLAG_DIR_SUPPORTS_CREATE.toLong() != 0L))
    }

    fun directoryUri(path: String): String? = lookup(path)?.takeIf { it.directory }?.uri?.toString()

    fun directoryIdentity(path: String): String {
        val node = requireNotNull(lookup(path)) { "Workspace document unavailable" }
        require(node.directory) { "Workspace must be a directory" }
        return witness(node)
    }

    private fun witness(node: Node): String {
        val grant = requireNotNull(grants.find(scopeId))
        return "${node.uri.authority}:${DocumentsContract.getDocumentId(node.uri)}:${grant.grantedAtMillis}"
    }

    /** Never adopt a provider-renamed result or create a replacement while confirming an existing child. */
    fun projectChild(
        path: String,
        allowCreate: Boolean,
    ): Pair<String, Boolean> {
        val existing = lookup(path, write = true)
        if (existing != null) {
            require(existing.directory) { "PROJECT_DIRECTORY_NOT_FOLDER" }
            return witness(existing) to false
        }
        check(allowCreate) { "PROJECT_DIRECTORY_CHANGED" }
        return witness(createNode(path, directory = true)) to true
    }

    /** Best effort only for the platform's local provider. Unsupported directory FDs remain SAF. */
    fun verifiedLocalDirectory(
        path: String,
        access: SharedStorageAccess,
        trustedProvider: (String) -> Boolean,
    ): String? {
        if (!access.isGranted()) return null
        val node = requireNotNull(lookup(path))
        val authority = node.uri.authority
        return if (authority != "com.android.externalstorage.documents" || !node.directory ||
            !trustedProvider(authority)
        ) {
            null
        } else {
            resolver.directoryPathFromDescriptor(node.uri, { access.directories().map { it.scopeId to it.path } }) {
                tree()
                check(access.isGranted())
            }
        }
    }

    override fun validateMutation(path: String) {
        require(!FileScopePath(scopeId, path).isRoot)
        tree(true)
    }

    override fun stat(path: String): WorkspaceFileInfo? =
        lookup(path)?.let {
            WorkspaceFileInfo(
                it.directory,
                it.size,
                it.flags and Document.FLAG_SUPPORTS_WRITE.toLong() != 0L,
            )
        }

    override fun children(path: String): List<String> =
        entries(requireNotNull(lookup(path)).uri).map { it.name }.also {
            require(it.distinct().size == it.size) { "Provider returned duplicate names" }
        }

    override fun read(path: String): InputStream =
        resolver.openInputStream(requireNotNull(lookup(path)).uri)
            ?: throw FileNotFoundException("Cannot read document")

    override fun create(
        path: String,
        directory: Boolean,
    ) {
        createNode(path, directory)
    }

    private fun createNode(
        path: String,
        directory: Boolean,
    ): Node {
        val ref = FileScopePath(scopeId, path)
        require(!ref.isRoot)
        if (lookup(path, true) != null) throw WriteDestinationExists()
        val parent = requireNotNull(lookup(ref.parent.relativePath, true))
        require(parent.flags and Document.FLAG_DIR_SUPPORTS_CREATE.toLong() != 0L) {
            "Provider does not support creating files"
        }
        val uri =
            requireNotNull(
                DocumentsContract.createDocument(
                    resolver,
                    parent.uri,
                    if (directory) Document.MIME_TYPE_DIR else "application/octet-stream",
                    ref.name,
                ),
            ) { "Provider did not create document" }
        val created = requireNotNull(lookup(path)) { "Created document is absent from its parent" }
        check(sameDocument(created.uri, uri)) { "Provider returned a different document" }
        check(
            created.name == ref.name && created.directory == directory,
        ) { "Provider changed the requested name or type" }
        return created.copy(uri = uri)
    }

    override fun createNewOutput(path: String): OutputStream {
        val created = createNode(path, directory = false)
        tree(write = true)
        return openOutput(created)
    }

    override fun write(path: String): OutputStream = openOutput(requireNotNull(lookup(path, true)))

    private fun openOutput(node: Node): OutputStream {
        require(node.flags and Document.FLAG_SUPPORTS_WRITE.toLong() != 0L) { "Provider does not support writing" }
        return resolver.openOutputStream(node.uri, "wt") ?: throw FileNotFoundException("Cannot write document")
    }

    override fun rename(
        path: String,
        destination: String,
    ) {
        val source = FileScopePath(scopeId, path)
        val target = FileScopePath(scopeId, destination)
        require(!source.isRoot && !target.isRoot && source.parent == target.parent)
        val node = requireNotNull(lookup(path, true))
        require(lookup(destination, true) == null) { "Destination already exists" }
        require(node.flags and Document.FLAG_SUPPORTS_RENAME.toLong() != 0L) { "Provider does not support renaming" }
        val result =
            requireNotNull(
                DocumentsContract.renameDocument(resolver, node.uri, target.name),
            ) { "Provider rename failed" }
        val renamed = requireNotNull(lookup(destination)) { "Renamed document is absent from its parent" }
        check(sameDocument(renamed.uri, result) && lookup(path) == null) {
            "Provider rename was not confirmed"
        }
    }

    override fun delete(path: String) {
        require(!FileScopePath(scopeId, path).isRoot)
        val node = requireNotNull(lookup(path, true))
        require(node.flags and Document.FLAG_SUPPORTS_DELETE.toLong() != 0L) { "Provider does not support deletion" }
        check(DocumentsContract.deleteDocument(resolver, node.uri) && lookup(path) == null) {
            "Provider deletion was not confirmed"
        }
    }

    private fun sameDocument(
        expected: Uri,
        actual: Uri,
    ): Boolean =
        expected.authority == actual.authority &&
            DocumentsContract.getDocumentId(expected) == DocumentsContract.getDocumentId(actual)

    companion object {
        private val COLUMNS =
            arrayOf(
                Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE,
                Document.COLUMN_SIZE,
                Document.COLUMN_FLAGS,
            )
    }
}
