package com.unoone.agent.languagepacks

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.unoone.agent.core.model.Result
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.modelmanager.ModelManager
import com.unoone.agent.voice.VoiceModule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** PENDING DEVICE EXECUTION. Opt in with -e runSpeechColdNetwork true on a disposable,
 * enabled, arm64 device, unmetered network and ample live RAM/disk. Uses the SAME review/approve
 * manager API called by Offline Languages' explicit dialog, not manually sealed fixture stages.
 * Every downloaded byte is pinned by the shipped catalogue. Never deletes a legacy model root. */
@RunWith(AndroidJUnit4::class)
class ColdSpeechAdmissionDeviceTest {
    private class Isolated(base: Context): ContextWrapper(base) {
        val namespace="cold-speech-${UUID.randomUUID()}"
        val root=File(base.filesDir,namespace).apply {mkdirs()}
        override fun getApplicationContext(): Context=this
        override fun getFilesDir()=root
        override fun getCacheDir()=File(root,"cache").apply {mkdirs()}
        override fun getExternalFilesDir(type: String?)=File(root,type ?: "external").apply {mkdirs()}
        override fun getSharedPreferences(name:String,mode:Int)=super.getSharedPreferences("$namespace-$name",mode)
        override fun startService(intent:android.content.Intent):android.content.ComponentName?=null
    }
    @Test fun hindiEmptyRootReviewDownloadSmokeCommitAndRevocation() = coldPath("hi-IN-standard", "hi")
    @Test fun englishEmptyRootReviewDownloadSmokeCommitAndRevocation() = coldPath("en-IN-base", "en")

    private fun coldPath(id: String, language: String)=runBlocking {
        assertEquals("Explicit device/network test opt-in required", "true", InstrumentationRegistry.getArguments().getString("runSpeechColdNetwork"))
        val context=Isolated(ApplicationProvider.getApplicationContext())
        val oldEnabled=AgentRuntimeGate.isEnabled();AgentRuntimeGate.setEnabled(true)
        val packs=LanguagePackManager(context);val models=ModelManager(context);val voice=VoiceModule(context)
        try {
            val dependencies=packs.find(id)!!.requiredModelIds
            assertTrue("Fresh scoped settings",context.getSharedPreferences("unoone_settings",Context.MODE_PRIVATE).all.isEmpty())
            assertTrue(dependencies.all {models.stagedBundle(it)==null})
            assertTrue("No implicit consent",packs.install(id) is LanguagePackOperationResult.Failure)
            assertTrue(dependencies.all {models.stagedBundle(it)==null})
            val review=packs.review(id)
            assertFalse("Changed review rejected",packs.approve(id,"wrong-identity",false))
            assertTrue(packs.approve(id,review.identity,false))
            assertTrue("Actual pinned network installer must stage",packs.install(id) is LanguagePackOperationResult.Staged)
            assertTrue(dependencies.all {models.stagedBundle(it)!=null})
            assertTrue(dependencies.none {models.modelHealth(it).verified})
            AgentRuntimeGate.setEnabled(false)
            val disabled=voice.reinitForLanguage("",language,true)
            assertTrue(disabled.first is Result.Error);assertFalse(voice.isSttInitialized())
            AgentRuntimeGate.setEnabled(true)
            models.revokeManualInstall(dependencies.first())
            assertTrue(voice.reinitForLanguage("",language,true).first is Result.Error)
            assertTrue(dependencies.none {models.modelHealth(it).verified})
            assertTrue(packs.approve(id,packs.review(id).identity,false))
            val activated=voice.reinitForLanguage("",language,true)
            assertTrue("Real native init/decode/synthesis, not a fixture receipt: $activated",activated.first is Result.Success && activated.second is Result.Success)
            assertTrue(dependencies.all {models.modelHealth(it,forceVerify=true).verified})
            assertEquals(language,voice.currentLanguage())
            // Recreate the runtime only after acknowledged disposal. Startup must resolve the
            // real committed routes; no stage fixture or candidate override is supplied here.
            voice.releaseAsync().join()
            val fresh=VoiceModule(context)
            try {
                val restarted=fresh.reinitForLanguage("")
                assertTrue("Fresh runtime must resolve committed downloaded bytes: $restarted",
                    restarted.first is Result.Success && restarted.second is Result.Success)
                assertEquals(language,fresh.currentLanguage())
            } finally {fresh.releaseAsync().join()}
        } finally {
            voice.releaseAsync().join();AgentRuntimeGate.setEnabled(oldEnabled)
            // Test-only UUID root. Ordinary/legacy model bytes are never touched.
            context.root.deleteRecursively()
        }
    }
}
