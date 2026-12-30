package com.unoone.agent.life
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.unoone.agent.core.model.BrainModelRegistry
import com.unoone.agent.core.model.BrainModelSpec
import com.unoone.agent.core.task.ModelSelectionState
import com.unoone.agent.memory.MemoryModule
import com.unoone.agent.storage.db.UnoOneDatabase
import com.unoone.agent.storage.entity.ConversationTurnEntity
import com.unoone.agent.storage.entity.ScheduledTaskEntity
import com.unoone.agent.mail.MailPreview
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],manifest=Config.NONE,application=android.app.Application::class)
class ContinuityTest {
    /** Real Room DAOs and selection transaction. No phone keystore or inference claim. */
    @Test fun modelSelectionDoesNotOwnTheUserRecord() = runBlocking {
        val c=ApplicationProvider.getApplicationContext<Context>()
        val db=Room.inMemoryDatabaseBuilder(c,UnoOneDatabase::class.java).allowMainThreadQueries().build()
        try {
            val selection=ModelSelectionState<BrainModelSpec>()
            val a=BrainModelRegistry.GEMMA_4_E2B; val b=BrainModelRegistry.GUI_OWL_1_5_4B_INSTRUCT
            selection.resolve{ a }
            val fact="My car needs repairs at the garage"
            assertEquals(LivingMemoryService.Kept.KEPT, LivingMemoryService(db.memoryDao()).keep(fact,1L))
            MemoryModule(db.memoryDao()).storePreference("format","short answers")
            val task=ScheduledTaskEntity("demo","Daily check","latest updates on ISRO",5000L,createdAt=1L)
            db.agentTaskDao().insert(task)
            db.conversationTurnDao().insert(ConversationTurnEntity(sessionId="S",threadId="T",role="user",content="Keep working on this",inputType="text"))
            for (target in listOf(b,a)) {
                var persisted:BrainModelSpec?=null
                selection.replace(target,{}, {}, { OnDeviceRecall.clear() }, { persisted=it })
                assertEquals(target,persisted);assertEquals(target,selection.current()?.spec)
                val answer=LivingMemoryService(db.memoryDao()).handle("what did I tell you about automobile maintenance?")
                assertTrue(answer.orEmpty(),answer?.contains(fact)==true)
                assertEquals("short answers",MemoryModule(db.memoryDao()).getPreference("format"))
                assertEquals(task,db.agentTaskDao().get("demo"))
                assertEquals("Keep working on this",db.conversationTurnDao().recentTurns("T",1).single().content)
            }
            val service=LivingMemoryService(db.memoryDao()); service.handle("forget that $fact")
            assertTrue(LivingMemoryService(db.memoryDao()).facts().isEmpty())
        } finally { db.close() }
    }
    @Test fun previewNeverReopensAfterLeavingHome() {
        val first=Any();val second=Any()
        MailPreview.attach(first);assertTrue(MailPreview.publish("sample"));MailPreview.attach(second)
        assertEquals("",MailPreview.text.value); MailPreview.detach(first)
        assertTrue(MailPreview.publish("next"));MailPreview.detach(second)
        assertEquals("",MailPreview.text.value);assertFalse(MailPreview.publish("late"))
    }
}
