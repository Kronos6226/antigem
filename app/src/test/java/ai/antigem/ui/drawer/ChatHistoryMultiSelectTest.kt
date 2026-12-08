package ai.antigem.ui.drawer

import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatHistoryMultiSelectTest {

    @Test
    fun `toggleChatSelection adds and removes ids cleanly`() {
        val step1 = toggleChatSelection(emptySet(), "chat-1")
        assertEquals(setOf("chat-1"), step1)

        val step2 = toggleChatSelection(step1, "chat-2")
        assertEquals(setOf("chat-1", "chat-2"), step2)

        val step3 = toggleChatSelection(step2, "chat-1")
        assertEquals(setOf("chat-2"), step3)
    }

    @Test
    fun `toggleSelectAllChats completes partial selection and deselects when all visible selected`() {
        val visible = setOf("a", "b", "c")

        val allSelected = toggleSelectAllChats(emptySet(), visible)
        assertEquals(setOf("a", "b", "c"), allSelected)

        val completed = toggleSelectAllChats(setOf("a", "other"), visible)
        assertEquals(setOf("a", "b", "c", "other"), completed)

        val clearedVisible = toggleSelectAllChats(completed, visible)
        assertEquals(setOf("other"), clearedVisible)

        assertEquals(setOf("other"), toggleSelectAllChats(setOf("other"), emptySet()))
    }

    @Test
    fun `isConversationMultiSelectable matches delete availability`() {
        val normal = Conversation(id = "c1", title = "Normal", agent = AgentKind.AGY)
        val runningNormal = Conversation(id = "c2", title = "Running", agent = AgentKind.CLAUDE, isRunning = true)
        val finishedSubagent = Conversation(id = "s1", title = "Subagent", agent = AgentKind.CLAUDE, readOnly = true, isRunning = false)
        val runningSubagent = Conversation(id = "s2", title = "Running Sub", agent = AgentKind.CLAUDE, readOnly = true, isRunning = true)

        assertTrue(isConversationMultiSelectable(normal, depth = 0))
        assertTrue(isConversationMultiSelectable(runningNormal, depth = 0))
        assertTrue(isConversationMultiSelectable(finishedSubagent, depth = 1))
        assertFalse(isConversationMultiSelectable(runningSubagent, depth = 1))
    }
}
