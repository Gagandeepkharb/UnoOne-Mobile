package com.unoone.agent.model

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.unoone.agent.core.task.NativeModelLoadBoundary
import com.unoone.agent.core.task.ProcessTaskResources
import com.unoone.agent.core.task.TaskId
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Device dispatcher regression, using a blocking FAKE constructor through the production boundary.
 * No model artifact/JNI is exercised and this is not a backend qualification test.
 */
@RunWith(AndroidJUnit4::class)
class ModelLoadCancellationDeviceTest {
    @Test fun cancellingMainOwnerWhileNativeInitializationPublishesClosesUnderSameOwner() = runBlocking {
        withTimeout(10_000) {
            for (runtime in listOf("Gemma", "Qwen", "Owl")) {
                val owner = TaskId("device-load-$runtime")
                val nativePublished = CompletableDeferred<Unit>()
                val releaseNative = CountDownLatch(1)
                var occupied = false
                var identity: String? = null
                var closeAck = false
                val load = launch(Dispatchers.Main) {
                    ProcessTaskResources.model.withLease(owner, {}) {
                        NativeModelLoadBoundary.run<Boolean>(
                            { requireNotNull(ProcessTaskResources.model.currentLease()).checkActive() },
                            {
                                withContext(Dispatchers.IO) {
                                    occupied = true
                                    nativePublished.complete(Unit)
                                    check(releaseNative.await(5, TimeUnit.SECONDS))
                                    true
                                }
                            }, { it }, { identity = "$runtime|exact-path|exact-spec|backend" },
                            {
                                ProcessTaskResources.model.withCleanupLease(owner) {
                                    assertEquals(owner, ProcessTaskResources.model.owner())
                                    occupied = false
                                    identity = null
                                    closeAck = true
                                    true
                                }
                            })
                    }
                }
                nativePublished.await()
                load.cancel()
                releaseNative.countDown()
                load.join()
                assertTrue(closeAck)
                assertFalse(occupied)
                assertNull(identity)
                assertNull(ProcessTaskResources.model.owner())
            }
        }
    }
}
