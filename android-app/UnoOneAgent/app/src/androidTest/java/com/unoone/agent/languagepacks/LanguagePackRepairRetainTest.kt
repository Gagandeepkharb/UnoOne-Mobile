package com.unoone.agent.languagepacks

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Device retention gate. Safe removal requires a future native drain proof; no download occurs. */
class LanguagePackRepairRetainTest {

    @Test
    fun unsafeUninstallRefusesAndRetainsSharedAndPrivateDependencies() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val lpm = LanguagePackManager(ctx)
        val ml = "ml-IN-standard"

        // Prerequisite: Phase 6 installed all baseline packs. Skip honestly if not.
        assumeTrue("ml must be installed before the uninstall test (Phase 6 prerequisite)",
            lpm.state(ml)?.installed == true)
        assumeTrue("hi must be installed (shared-asr retention needs a dependent)",
            lpm.state("hi-IN-standard")?.installed == true)

        // Without native lifecycle/drain authority removal is deliberately unsupported.
        val before = lpm.state(ml)
        val un = lpm.uninstall(ml)
        assertTrue("unsafe speech removal must refuse: ${un.self}", un is LanguagePackOperationResult.Failure)
        assertTrue("all prior files and state retained", lpm.state(ml) == before)
        val hi = lpm.state("hi-IN-standard")
        assertTrue("shared ASR remains healthy", hi != null && hi.installed && hi.healthy)

    }
}

/** Local shim to expose the sealed result message without a public accessor. */
private val LanguagePackOperationResult.self: String
    get() = when (this) {
        is LanguagePackOperationResult.Staged -> message
        is LanguagePackOperationResult.Success -> message
        is LanguagePackOperationResult.Failure -> message
    }
