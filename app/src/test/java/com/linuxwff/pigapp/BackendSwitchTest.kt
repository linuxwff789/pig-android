package com.linuxwff.pigapp

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackendSwitchTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    private fun idleUntil(predicate: () -> Boolean) {
        repeat(300) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        assertTrue("condition not reached", predicate())
    }

    private fun sampleBackends(agyAutoApprove: Boolean = false): JSONArray = JSONArray()
        .put(
            JSONObject()
                .put("id", "pig")
                .put("name", "PiG")
                .put("description", "Native PiG coding agent")
                .put("available", true)
                .put("supportsImages", true)
                .put("autoApprove", false)
                .put("protocol", "pig-rpc"),
        )
        .put(
            JSONObject()
                .put("id", "agy")
                .put("name", "AGY")
                .put("description", "Google Antigravity (ACP)")
                .put("available", true)
                .put("supportsImages", true)
                .put("autoApprove", agyAutoApprove)
                .put("protocol", "acp/1"),
        )
        .put(
            JSONObject()
                .put("id", "dsh")
                .put("name", "DSH")
                .put("description", "DeepSeek Harness (ACP)")
                .put("available", true)
                .put("supportsImages", false)
                .put("autoApprove", false)
                .put("protocol", "acp/1"),
        )

    @Test
    fun helloPopulatesBackendsAndSwitchingUpdatesState() {
        val relay = FakeRelay()
        val vm = AppViewModel(app, relay)

        relay.emit(
            JSONObject()
                .put("type", "relay_hello")
                .put("features", JSONArray().put("backends"))
                .put("activeBackend", "pig")
                .put("backends", sampleBackends()),
        )
        idleUntil { vm.ui.supportsBackends && vm.ui.backends.size == 3 }
        assertEquals("pig", vm.ui.activeBackend)
        assertFalse(vm.ui.backends.first { it.id == "agy" }.autoApprove)

        vm.selectBackend("agy")
        val selectFrame = relay.last("relay_backend_select")
        assertNotNull(selectFrame)
        assertEquals("agy", selectFrame!!.optString("backend"))
        assertEquals("agy", vm.ui.activeBackend)

        relay.emit(
            JSONObject()
                .put("type", "relay_backend_selected")
                .put("backend", "agy")
                .put("activeBackend", "agy")
                .put("backends", sampleBackends()),
        )
        idleUntil { vm.ui.status.isEmpty() }
        assertNotNull(relay.last("get_available_models"))

        vm.setBackendAutoApprove("agy", true)
        assertTrue(vm.ui.backends.first { it.id == "agy" }.autoApprove)
        val backendsFrame = relay.last("relay_backends")
        assertNotNull(backendsFrame)
        assertEquals("agy", backendsFrame!!.optString("backend"))
        assertTrue(backendsFrame.optBoolean("autoApprove"))

        vm.setBackendCommand("dsh", "/custom/bin/dsh-termux")
        assertEquals("/custom/bin/dsh-termux", vm.ui.backends.first { it.id == "dsh" }.commandOverride)
        val cmdFrame = relay.last("relay_backends")
        assertNotNull(cmdFrame)
        assertEquals("dsh", cmdFrame!!.optString("backend"))
        assertEquals("/custom/bin/dsh-termux", cmdFrame.optString("command"))

        vm.requestSessions(force = true)
        val forceSessionsFrame = relay.last("relay_sessions")
        assertNotNull(forceSessionsFrame)
        assertTrue(forceSessionsFrame!!.optBoolean("force"))

        vm.newSession()
        val newFrame = relay.last("new_session")
        assertNotNull(newFrame)
        assertEquals("agy", newFrame!!.optString("backend"))
    }

    @Test
    fun sessionsCarryBackendTag() {
        val relay = FakeRelay()
        val vm = AppViewModel(app, relay)

        relay.emit(
            JSONObject()
                .put("type", "relay_sessions")
                .put(
                    "sessions",
                    JSONArray().put(
                        JSONObject()
                            .put("path", "/tmp/sessions/acp-dsh/s1.jsonl")
                            .put("id", "s1")
                            .put("name", "DSH task")
                            .put("backend", "dsh")
                            .put("updated", 1000L)
                            .put("size", 2048L),
                    ),
                ),
        )
        idleUntil { vm.ui.sessions.size == 1 }
        assertEquals("dsh", vm.ui.sessions.first().backend)
    }
}
