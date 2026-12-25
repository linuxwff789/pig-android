package com.linuxwff.pigapp

import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLogFrameSummaryTest {
    @Test
    fun summaryIsBoundedAndDoesNotSerializeNestedValues() {
        val frame = JSONObject()
            .put("type", "tool_execution_update")
            .put("text", "x".repeat(10_000))
            .put("nested", JSONObject().put("blob", "y".repeat(10_000)))
        val summary = frameSummary(frame, 2400)
        assertTrue(summary.length < 1200)
        assertTrue(summary.contains("type=tool_execution_update"))
        assertTrue(summary.contains("nested=<JSONObject>"))
        assertFalse(summary.contains("x".repeat(401)))
    }

    @Test
    fun summaryKeepsShortValues() {
        val frame = JSONObject().put("type", "relay_pong").put("id", "p1")
        val summary = frameSummary(frame, 2400)
        assertTrue(summary.contains("type=relay_pong"))
        assertTrue(summary.contains("id=p1"))
    }
}
