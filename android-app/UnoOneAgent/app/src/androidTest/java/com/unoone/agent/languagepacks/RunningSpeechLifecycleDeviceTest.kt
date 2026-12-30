package com.unoone.agent.languagepacks

import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModel
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.unoone.agent.MainActivity
import com.unoone.agent.UnoOneApplication
import com.unoone.agent.core.runtime.AgentRuntimeGate
import com.unoone.agent.ui.viewmodel.LanguagePacksViewModel
import com.unoone.agent.ui.viewmodel.SettingsViewModel
import com.unoone.agent.voice.VoiceService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** PENDING REAL DEVICE. Disposable app installation; pre-provision verified active/legacy EN + HI,
 * RECORD_AUDIO and FGS permission, ample RAM/disk, and -e runSpeechLiveService true. Exercises the
 * actual Settings + Offline Languages ViewModels with real passive capture, not an idle fixture.
 * Spoken wake-command dispatch + Stop during blocked JNI remain separate physical-device gates. */
@RunWith(AndroidJUnit4::class)
class RunningSpeechLifecycleDeviceTest {
    @Test fun settingsAndOfflineLanguagesDrainRunningCaptureThenRestoreStopMonitoring()=runBlocking {
        assertEquals("true",InstrumentationRegistry.getArguments().getString("runSpeechLiveService"))
        val app=ApplicationProvider.getApplicationContext<UnoOneApplication>()
        assertTrue("Enable the test installation first",AgentRuntimeGate.isEnabled())
        val voice=app.sharedVoiceModule
        val original=voice.currentLanguage()
        val target=if(original=="hi") "en" else "hi"
        val store=ViewModelStore()
        ActivityScenario.launch(MainActivity::class.java).use {
            val provider=ViewModelProvider(store, object: ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST") override fun <T: ViewModel> create(modelClass: Class<T>): T =
                    (if(modelClass==SettingsViewModel::class.java) SettingsViewModel(app) else LanguagePacksViewModel(app)) as T
            })
            val settings=withContext(Dispatchers.Main) { provider[SettingsViewModel::class.java] }
            val offline=withContext(Dispatchers.Main) { provider[LanguagePacksViewModel::class.java] }
            try {
                withContext(Dispatchers.Main) {VoiceService.start(app)}
                withTimeout(30_000) {while(voice.isCaptureIdle()) delay(50)}
                assertFalse("Real passive recorder must own the process mic",voice.isCaptureIdle())
                withContext(Dispatchers.Main) {settings.setVoiceLanguage(target)}
                withTimeout(60_000) {settings.voiceLanguage.first {it==target}}
                assertNull(settings.voiceLanguageError.value)
                assertTrue(voice.isSttInitialized());assertTrue(voice.isTtsInitialized())
                withTimeout(30_000) {while(voice.isCaptureIdle()) delay(50)}
                assertFalse(VoiceService.isForegroundCaptureClaimed())
                val pack=if(original=="hi") "hi-IN-standard" else "en-IN-base"
                withContext(Dispatchers.Main) {offline.requestConsent(pack,activationOnly=true)}
                withTimeout(10_000) {offline.consent.first {it!=null}}
                withContext(Dispatchers.Main) {offline.confirmConsent(false)}
                val result=withTimeout(60_000) {offline.message.first {it?.contains("activated after native speech smoke") == true || it?.contains("failed") == true}}
                assertTrue(result.orEmpty(),result?.contains("activated after native speech smoke")==true)
                assertEquals(original,voice.currentLanguage())
                withTimeout(30_000) {while(voice.isCaptureIdle()) delay(50)}
                assertFalse(VoiceService.isForegroundCaptureClaimed())
            } finally {withContext(Dispatchers.Main) {store.clear()}}
        }
    }
}
