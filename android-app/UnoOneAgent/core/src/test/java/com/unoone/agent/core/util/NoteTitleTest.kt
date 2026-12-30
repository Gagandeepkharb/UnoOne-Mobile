package com.unoone.agent.core.util

import org.junit.Assert.assertEquals
import org.junit.Test

class NoteTitleTest {
    @Test fun `instruction word is stripped once`() {
        assertEquals("shopping list with milk and bread", NoteTitle.clean("titled shopping list with milk and bread"))
        assertEquals("plan", NoteTitle.clean("  Titled plan "))
        assertEquals("plan", NoteTitle.clean("called \"plan\""))
        assertEquals("plan", NoteTitle.clean("named 'plan'"))
    }

    @Test fun `normal titles are untouched`() {
        assertEquals("Titles for the essay", NoteTitle.clean("Titles for the essay"))
        assertEquals("Shopping list", NoteTitle.clean("Shopping list"))
    }

    @Test fun `blank becomes a safe default`() {
        assertEquals("Note", NoteTitle.clean("   "))
        assertEquals("Note", NoteTitle.clean(null))
        assertEquals("Note", NoteTitle.clean("titled "))
    }
}
