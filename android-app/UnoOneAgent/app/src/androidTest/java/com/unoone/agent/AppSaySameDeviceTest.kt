package com.unoone.agent

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 2026-12-20 owner say-same forensic probe (device truth, not a pass/fail expectation): prints the
 * REAL launcher-discovery rows for the WhatsApp family and the exact resolver verdicts for the
 * owner's accent-mangled asks, so any mismatch between JVM fixtures and this device is visible
 * in logcat. Assertions intentionally minimal: the finder MUST resolve "whatsapp" (known app).
 */
@RunWith(AndroidJUnit4::class)
class AppSaySameDeviceTest {
    @Test fun printDiscoveryAndSaySameVerdicts() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val apps = com.unoone.agent.phonecontrol.AppRegistry(context).discover()
            .map { com.unoone.agent.core.voice.SpokenCommand.App(it.packageName, it.label) }
        android.util.Log.i("UnoOneDiscovery", "TOTAL=${apps.size}")
        apps.filter { it.packageName.contains("whatsapp", true) }.forEach {
            android.util.Log.i("UnoOneDiscovery", "APP pkg=${it.packageName} label=[${it.label}] key=[${com.unoone.agent.core.voice.SpokenCommand.key(it.label)}] loose=[${com.unoone.agent.core.voice.SpokenCommand.looseKey(it.label)}]")
        }
        val finder = com.unoone.agent.phonecontrol.AppFinder(context)
        for (spoken in listOf("whatsop", "whatsapp", "whatsapp business", "business")) {
            android.util.Log.i("UnoOneDiscovery", "spoken=[$spoken] -> ${finder.find(spoken)}")
        }
        org.junit.Assert.assertNotNull("open whatsapp must resolve", finder.find("whatsapp"))
    }
}
