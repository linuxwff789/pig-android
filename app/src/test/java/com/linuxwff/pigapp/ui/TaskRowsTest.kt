package com.linuxwff.pigapp.ui

import com.linuxwff.pigapp.ChatMsg
import com.linuxwff.pigapp.Role
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskRowsTest {
    private fun toolMsg(
        name: String,
        result: String = "ok",
        args: String = """{"path":"a.kt"}""",
        running: Boolean = false,
        isError: Boolean = false,
    ) = ChatMsg(
        id = name + result,
        role = Role.TOOL,
        toolName = name,
        toolArgs = args,
        toolResult = result,
        running = running,
        isError = isError,
    )

    @Test
    fun toolRowsReflectState() {
        val rows = taskRowsFrom(
            listOf(
                ChatMsg(id = "u1", role = Role.USER, text = "go"),
                toolMsg("read", running = false),
                toolMsg("bash", running = true),
                toolMsg("write", isError = true),
            ),
        )
        assertEquals(3, rows.size)
        assertEquals("done", rows[0].state)
        assertEquals("running", rows[1].state)
        assertEquals("failed", rows[2].state)
        assertTrue(rows[1].progress > 0f)
        assertTrue(rows[0].title.startsWith("read"))
    }

    @Test
    fun onlyTheLastTurnCounts() {
        val rows = taskRowsFrom(
            listOf(
                ChatMsg(id = "u1", role = Role.USER, text = "one"),
                toolMsg("read"),
                ChatMsg(id = "u2", role = Role.USER, text = "two"),
                toolMsg("bash"),
            ),
        )
        assertEquals(1, rows.size)
        assertTrue(rows[0].title.startsWith("bash"))
    }

    @Test
    fun noToolsMeansNoRows() {
        assertTrue(taskRowsFrom(listOf(ChatMsg(id = "u1", role = Role.USER, text = "hi"))).isEmpty())
    }

    @Test
    fun planStepsMapToTaskRows() {
        val spec = PlanSpec(
            title = "Ship",
            steps = listOf(PlanStep("read", true), PlanStep("edit", false), PlanStep("test", false)),
        )
        val idle = spec.toTaskRows(streaming = false)
        assertEquals(listOf("done", "todo", "todo"), idle.map { it.state })
        val busy = spec.toTaskRows(streaming = true)
        assertEquals(listOf("done", "running", "todo"), busy.map { it.state })
    }

    @Test
    fun rowsAreCapped() {
        val msgs = ArrayList<ChatMsg>()
        msgs.add(ChatMsg(id = "u", role = Role.USER, text = "go"))
        repeat(10) { msgs.add(toolMsg("read", result = "r$it")) }
        assertEquals(6, taskRowsFrom(msgs).size)
    }
}
