package com.unoone.agent.storage.cache

import org.junit.Assume.assumeTrue
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Pins [PlaintextUpgradeFiles.regular] symlink behavior. Regression this protects against
 * (2026-10-18 phone round): `canonicalFile == absoluteFile` was required in addition to the
 * NOFOLLOW regular-file check, and MIUI/HyperOS makes `/data/user/0` itself a symlink to
 * `/data/data` (reversed vs AOSP) — so the app's OWN database path was refused as
 * "Unsafe upgrade path" on every Xiaomi open. Parent symlinks are normal; final-component
 * symlinks remain refused.
 *
 * Both symlink tests Assume-skipped when the test filesystem cannot create links (Windows
 * gate machines without Developer Mode); CI/Linux runs them.
 */
class PlaintextUpgradeFilesRegularTest {

    private fun linksSupported(root: Path): Boolean =
        try {
            val probe = Files.createTempFile(root, "probe-link", ".tmp").also { Files.delete(it) }
            Files.createSymbolicLink(Files.createTempFile(root, "probe", ".tmp").also { Files.delete(it) }, probe)
            true
        } catch (_: Exception) { false }

    @Test
    fun `file under a symlinked parent directory passes regular`() {
        val base = Files.createTempDirectory("unoone-regular")
        assumeTrue(linksSupported(base))
        val linked = Files.createSymbolicLink(base.resolve("linked"), base)
        val file = Files.createTempFile(linked, "child", ".dat")
        // Must NOT throw: parent symlink is normal on OEM devices.
        PlaintextUpgradeFiles.regular(file.toFile())
    }

    @Test
    fun `symlink as final component still refused`() {
        val base = Files.createTempDirectory("unoone-regular")
        assumeTrue(linksSupported(base))
        val target = Files.createTempFile(base, "target", ".dat")
        val link = Files.createSymbolicLink(base.resolve("alias.dat"), target)
        val threw = try { PlaintextUpgradeFiles.regular(link.toFile()); false } catch (_: IllegalArgumentException) { true }
        assertTrue("symlink final component must be refused", threw)
    }

    @Test
    fun `plain regular file passes unchanged`() {
        val file = Files.createTempFile("unoone-regular", ".dat")
        PlaintextUpgradeFiles.regular(file.toFile())
    }
}