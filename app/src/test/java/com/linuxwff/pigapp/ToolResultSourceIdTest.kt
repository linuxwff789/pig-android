package com.linuxwff.pigapp

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A search hit inside a tool output carries the session id of the toolResult
 * row. The card merges that row into the call's row, so it must remember both
 * ids or the hit can never be located.
 */
class ToolResultSourceIdTest {
    @Test
    fun mergedCardCarriesTheResultRowId() {
        val call = ChatMsg("t1", Role.TOOL, toolName = "read", toolArgs = "{}", sourceId = "a1")
        val merged = attachToolResult(call, "Signature mismatch", 12, false, "r9")
        assertEquals("a1", merged.sourceId)
        assertEquals("r9", merged.resultSourceId)
        assertEquals("Signature mismatch", merged.toolResult)
    }

    @Test
    fun aResultOnlyToolStillHasOnlyItsOwnId() {
        // A result with no matching call becomes its own row; its sourceId is
        // the result row and there is nothing else to remember.
        val row = ChatMsg("t2", Role.TOOL, toolName = "sh", toolResult = "x", sourceId = "r1")
        assertEquals("", row.resultSourceId)
    }
}
