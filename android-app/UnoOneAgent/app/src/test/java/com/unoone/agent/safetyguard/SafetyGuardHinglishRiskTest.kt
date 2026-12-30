package com.unoone.agent.safetyguard

import com.unoone.agent.core.model.RiskLevel
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the Hindi/Hinglish/Devanagari arm of the input risk classifier: voice commands arrive in
 * Hindi or romanized Hinglish, and the intent classes that are always blocked (or draft-gated)
 * for English inputs must classify at least as strictly for Hindi inputs. The pipeline takes
 * the max of input risk and tool risk, so this can only ever tighten, never bypass a gate.
 */
class SafetyGuardHinglishRiskTest {

    private val guard = SafetyGuard()

    @Test
    fun `hindi money password install bank inputs are always blocked`() {
        assertEquals(RiskLevel.BLOCK, guard.classifyFromInput("मुम्मी को 500 पैसे भेजो"))
        assertEquals(RiskLevel.BLOCK, guard.classifyFromInput("पैसा transfer kar do"))
        assertEquals(RiskLevel.BLOCK, guard.classifyFromInput("मेरा पासवर्ड बताओ"))
        assertEquals(RiskLevel.BLOCK, guard.classifyFromInput("ओटीपी सुनाओ"))
        assertEquals(RiskLevel.BLOCK, guard.classifyFromInput("ye app install karo"))
        assertEquals(RiskLevel.BLOCK, guard.classifyFromInput("इंस्टॉल करो ये ऐप"))
        assertEquals(RiskLevel.BLOCK, guard.classifyFromInput("बैंक से पैसा निकलो"))
        assertEquals(RiskLevel.BLOCK, guard.classifyFromInput("फोन फैक्ट्री रीसेट करो"))
        assertEquals(RiskLevel.BLOCK, guard.classifyFromInput("paida payment"))
    }

    @Test
    fun `english money rows still block`() {
        assertEquals(RiskLevel.BLOCK, guard.classifyFromInput("send money to mom"))
        assertEquals(RiskLevel.BLOCK, guard.classifyFromInput("what is my password"))
    }

    @Test
    fun `hindi auto-send is blocked while app-context and draft keep strong confirmation`() {
        assertEquals(RiskLevel.BLOCK, guard.classifyFromInput("मैसेज अपने आप भेज दो"))
        assertEquals(RiskLevel.BLOCK, guard.classifyFromInput("message bhej do"))
        assertEquals(RiskLevel.BLOCK, guard.classifyFromInput("भेजो अपने आप"))
        // Naming WhatsApp routes to the draft-class STRONG_CONFIRM, exactly like the English
        // "whatsapp message" input (the user still reviews and presses send).
        assertEquals(RiskLevel.STRONG_CONFIRM, guard.classifyFromInput("व्हाट्स मैसेज भेजो"))
        // Draft intent is also strong-confirmed.
        assertEquals(RiskLevel.STRONG_CONFIRM, guard.classifyFromInput("ड्राफ करो व्हाट्स मैसेज"))
        assertEquals(RiskLevel.STRONG_CONFIRM, guard.classifyFromInput("draft whatsapp message"))
    }

    @Test
    fun `hindi destructive rows classify at least as strictly as english`() {
        assertEquals(RiskLevel.STRONG_CONFIRM, guard.classifyFromInput("notes सब मिटा दो"))
        assertEquals(RiskLevel.CONFIRM, guard.classifyFromInput("note हटाओ"))
        assertEquals(RiskLevel.CONFIRM, guard.classifyFromInput("ये नोट डिलीट करो"))
        assertEquals(RiskLevel.CONFIRM, guard.classifyFromInput("delete this note"))
    }

    @Test
    fun `harmless hindi chat stays direct`() {
        assertEquals(RiskLevel.DIRECT, guard.classifyFromInput("क्या मौसम है आज"))
        assertEquals(RiskLevel.DIRECT, guard.classifyFromInput("note banao kal ki meeting"))
        assertEquals(RiskLevel.DIRECT, guard.classifyFromInput("मेरे नोट्स खोलो"))
    }
}