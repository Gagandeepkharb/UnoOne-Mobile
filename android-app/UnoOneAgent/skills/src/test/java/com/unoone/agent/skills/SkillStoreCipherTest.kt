package com.unoone.agent.skills

import com.unoone.agent.core.device.*
import java.io.File
import java.nio.file.Files
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

/** A fresh random key per test; no production dependency on a JVM/test key. */
internal class JvmTestSkillCipher : SkillStoreCipher {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    override fun encrypt(plain: ByteArray, identity: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(identity.toByteArray())
        return cipher.iv + cipher.doFinal(plain)
    }
    override fun decrypt(sealed: ByteArray, identity: String): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed.copyOfRange(0, 12)))
        cipher.updateAAD(identity.toByteArray())
        return cipher.doFinal(sealed.copyOfRange(12, sealed.size))
    }
}

class SkillStoreCipherTest {
    private fun skill(id: String = "private-routine"): SkillsV2 {
        val condition = SkillCondition(ConditionKind.FOREGROUND_PACKAGE, "com.example.app")
        return SkillsV2(id, 1, "Sensitive private title", setOf("observe"), SkillRisk.READ_ONLY,
            mapOf("com.example.app" to 1L), listOf(SkillStep(DeviceAction.Observe,
                preconditions = listOf(condition), postconditions = listOf(condition))))
    }
    private fun directory(action: (File) -> Unit) {
        val dir = Files.createTempDirectory("skills-cipher").toFile()
        try { action(dir) } finally { dir.deleteRecursively() }
    }
    @Test fun directorySyncFailureReturnsFailureButReopensExactAuthenticatedRecord() = directory { dir ->
        val cipher = JvmTestSkillCipher()
        val value = skill()
        val store = SkillsV2Store(dir, cipher, WorkflowPublication(syncDirectory = { error("directory sync injection") }))
        assertTrue(runCatching { store.saveInitial(value, true) }.isFailure)
        val reopened = SkillsV2Store(dir, cipher)
        assertEquals(value, reopened.read(value.id, value.version))
        assertTrue(runCatching { reopened.saveInitial(value, true) }.isFailure)
    }
    @Test fun newDefinitionsAndRunRecordsAreEncryptedAndReadable() = directory { dir ->
        val store = SkillsV2Store(dir, JvmTestSkillCipher())
        val value = skill()
        store.saveInitial(value, true)
        store.recordNativeRun(value, true, value.appVersions, "private-device-build")
        assertEquals(value, store.read(value.id, value.version))
        assertEquals(listOf(value), store.versions())
        assertEquals(1L, store.stats(value).verified)
        assertTrue(dir.listFiles()!!.all { it.name.endsWith(".sealed") })
        assertTrue(dir.listFiles()!!.none { it.readText().contains("Sensitive private title") || it.readText().contains("private-device-build") })
    }
    @Test fun migrationPreservesOriginalAndTamperedSidecarNeverFallsBack() = directory { dir ->
        val value = skill()
        val original = File(dir, "${value.id}-v1.json")
        val source = DeviceActionCodec.json.encodeToString(value)
        original.writeText(source)
        val store = SkillsV2Store(dir, JvmTestSkillCipher())
        assertEquals(value, store.read(value.id, 1))
        assertEquals(source, original.readText())
        val encrypted = File(dir, original.name + ".sealed")
        val damaged = encrypted.readBytes().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        encrypted.writeBytes(damaged)
        assertTrue(runCatching { store.read(value.id, 1) }.isFailure)
        assertEquals(source, original.readText())
        assertArrayEquals(damaged, encrypted.readBytes())
    }
    @Test fun ciphertextCannotBeRenamedToAuthorizeAnotherWorkflow() = directory { dir ->
        val store = SkillsV2Store(dir, JvmTestSkillCipher())
        val value = skill()
        store.saveInitial(value, true)
        File(dir, "${value.id}-v1.json.sealed").copyTo(File(dir, "other-v1.json.sealed"))
        assertTrue(runCatching { store.read("other", 1) }.isFailure)
    }
    @Test fun migrationFailureAndInvalidLegacyPreserveOriginals() = directory { dir ->
        val value = skill()
        val original = File(dir, "${value.id}-v1.json")
        val source = DeviceActionCodec.json.encodeToString(value)
        original.writeText(source)
        val unavailable = object : SkillStoreCipher {
            override fun encrypt(plain: ByteArray, identity: String): ByteArray = error("Key unavailable")
            override fun decrypt(sealed: ByteArray, identity: String): ByteArray = error("Key unavailable")
        }
        val store = SkillsV2Store(dir, unavailable)
        assertTrue(runCatching { store.read(value.id, 1) }.isFailure)
        assertEquals(source, original.readText())
        assertEquals(1, dir.listFiles()!!.size)
        original.writeText("broken original")
        assertTrue(runCatching { store.versions() }.isFailure)
        assertEquals("broken original", original.readText())
    }
    @Test fun wrongKeyNeverResetsOrRewritesExistingEncryptedData() = directory { dir ->
        val value = skill()
        SkillsV2Store(dir, JvmTestSkillCipher()).saveInitial(value, true)
        val encrypted = File(dir, "${value.id}-v1.json.sealed")
        val bytes = encrypted.readBytes()
        val wrongKey = SkillsV2Store(dir, JvmTestSkillCipher())
        assertTrue(runCatching { wrongKey.read(value.id, 1) }.isFailure)
        assertTrue(runCatching { wrongKey.saveInitial(skill("other"), true) }.isFailure)
        assertArrayEquals(bytes, encrypted.readBytes())
        assertEquals(1, dir.listFiles()!!.size)
    }
}
