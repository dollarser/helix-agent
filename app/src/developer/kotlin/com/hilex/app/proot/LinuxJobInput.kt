package com.hilex.app.proot

import com.hilex.runtime.proot.core.JobManifest
import com.hilex.runtime.proot.core.JobManifestCodec
import com.hilex.runtime.proot.core.JobZipWriter
import java.io.File

/** The job transport binds an input manifest hash; live workspace files are never copied into it. */
internal fun writeEmptyJobInput(target: File): String {
    val manifest = JobManifestCodec.encode(JobManifest(emptyList()))
    JobZipWriter(target.outputStream()).use { it.writeManifest(manifest) }
    return LinuxRunTool.sha256Hex(manifest.encodeToByteArray())
}
