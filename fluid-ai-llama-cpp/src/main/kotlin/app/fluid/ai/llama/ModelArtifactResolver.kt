package app.fluid.ai.llama

import app.fluid.ai.catalog.ModelArtifact
import app.fluid.ai.catalog.ModelManifest
import java.io.File

/** Resolves an already-intaken artifact inside the owning app's private storage. */
fun interface ModelArtifactResolver {
    fun resolve(manifest: ModelManifest, artifact: ModelArtifact): File
}

/** Simple app-private-root resolver; relative-path validation remains enforced by the catalog. */
class AppPrivateModelArtifactResolver(
    private val root: File,
) : ModelArtifactResolver {
    override fun resolve(manifest: ModelManifest, artifact: ModelArtifact): File {
        val canonicalRoot = root.canonicalFile
        val target = File(canonicalRoot, artifact.fileName).canonicalFile
        val rootPath = canonicalRoot.path + File.separator
        require(target.path.startsWith(rootPath)) {
            "Model artifact escaped the app-private storage root."
        }
        return target
    }
}
