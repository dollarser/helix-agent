import org.gradle.api.artifacts.transform.CacheableTransform
import org.gradle.api.artifacts.transform.InputArtifact
import org.gradle.api.artifacts.transform.TransformAction
import org.gradle.api.artifacts.transform.TransformOutputs
import org.gradle.api.artifacts.transform.TransformParameters
import org.gradle.api.attributes.Attribute
import org.gradle.api.file.FileSystemLocation
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

// AGP consumes the upstream classes, manifest, consumer rules and transitive dependencies.
// The runtime module supplies libquickjs from the matching sources through externalNativeBuild.
@CacheableTransform
abstract class ZiplineClassesAar : TransformAction<TransformParameters.None> {
    @get:InputArtifact
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val inputArtifact: Provider<FileSystemLocation>

    override fun transform(outputs: TransformOutputs) {
        ZipFile(inputArtifact.get().asFile).use { upstream ->
            check(upstream.getEntry("jni/x86_64/libquickjs.so") != null)
            ZipOutputStream(outputs.file("zipline-classes.aar").outputStream()).use { target ->
                upstream.entries().asSequence().filter { !it.name.startsWith("jni/") }.forEach { entry ->
                    target.putNextEntry(ZipEntry(entry.name).apply { time = 0 })
                    upstream.getInputStream(entry).use { it.copyTo(target) }
                    target.closeEntry()
                }
            }
        }
    }
}

val artifactType = Attribute.of("artifactType", String::class.java)
dependencies {
    components.withModule("app.cash.zipline:zipline-android") {
        check(id.version == "1.27.0") { "Review the native build before changing Zipline" }
        listOf("releaseApiElements-published", "releaseRuntimeElements-published").forEach { name ->
            withVariant(name) { attributes.attribute(artifactType, "helix-upstream-zipline") }
        }
    }
    registerTransform(ZiplineClassesAar::class) {
        from.attribute(artifactType, "helix-upstream-zipline")
        to.attribute(artifactType, "aar")
    }
}
