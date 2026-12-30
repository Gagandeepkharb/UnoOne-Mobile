package com.unoone.agent.localbrain

import java.io.File

/**
 * Routes LiteRT-LM's derived xnnpack caches OUT of ModelBundleStore bundles.
 *
 * LitertLM's [Engine] writes per-artifact derived caches named
 * `<model>.xnnpack_cache_<hash>_<size>` next to the model file when no [EngineConfig.cacheDir]
 * is set. Before this seam they landed INSIDE the sealed bundle whose `.bundle-manifest-v1`
 * is a hash-bound inventory, so every post-load re-verify failed ("Bundle changed during load"),
 * the pointer was never committed, and the app reported NO MODEL — then re-downloaded the same
 * 2.4 GB forever (owner-reported 2026-11-14).
 *
 * Caches live bundle-external in a sibling of the bundle-root store, keyed by artifact hash in
 * LiteRT's own filename, so a re-download of the same artifact safely reuses them. The directory
 * sits under the app's external files root, so Android removes it on uninstall, and it never
 * enters any bundle inventory.
 */
internal object NativeEngineCaches {
    private const val BUNDLES_DIR = ".bundles-v1"
    private const val MODELS_DIR = "models"
    const val DIR_NAME = ".native-cache-v1"

    /** Given the runtime model path, returns an absolute bundle-external cache directory. */
    fun forModelPath(modelPath: String): String {
        val parent = File(modelPath).parentFile
        val base = walkUp(parent, BUNDLES_DIR) ?: walkUp(parent, MODELS_DIR)
        val root = base ?: parent ?: throw IllegalArgumentException("Model path has no parent: $modelPath")
        return File(root, DIR_NAME)
            .also { check(it.isDirectory || it.mkdirs()) { "Native cache dir refused: $it" } }
            .absolutePath
    }

    private fun walkUp(start: File?, name: String): File? {
        var dir = start
        while (dir != null) {
            if (dir.isDirectory && dir.name == name) return dir.parentFile
            dir = dir.parentFile
        }
        return null
    }
}
