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

    @Test
    fun modesAndForkAndGenericToolDiffWork() {
        val relay = FakeRelay()
        val vm = AppViewModel(app, relay)

        relay.emit(
            JSONObject()
                .put("type", "response")
                .put("command", "get_state")
                .put("success", true)
                .put(
                    "data",
                    JSONObject()
                        .put("backend", "agy")
                        .put("mode", "default")
                        .put(
                            "availableModes",
                            JSONArray()
                                .put(JSONObject().put("id", "default").put("name", "Default"))
                                .put(JSONObject().put("id", "plan").put("name", "Plan")),
                        ),
                ),
        )
        idleUntil { vm.ui.availableModes.size == 2 && vm.ui.agentMode == "default" }

        vm.setAgentMode("plan")
        val modeReq = relay.last("set_mode")
        assertNotNull(modeReq)
        assertEquals("plan", modeReq!!.optString("modeId"))

        relay.emit(JSONObject().put("type", "mode_changed").put("mode", "plan"))
        idleUntil { vm.ui.agentMode == "plan" }

        val agySession = SessionInfo(
            path = "/tmp/sessions/acp-agy/s1.jsonl",
            id = "s1",
            cwd = "/tmp",
            name = "AGY",
            preview = "hi",
            updated = 1000L,
            size = 1024L,
            backend = "agy",
        )
        vm.forkSession(agySession)
        val forkReq = relay.last("relay_session_fork")
        assertNotNull(forkReq)
        assertEquals(agySession.path, forkReq!!.optString("path"))

        val diffMeta = JSONObject().put("details", JSONObject().put("diff", "--- a/foo.go\n+++ b/foo.go\n@@ -1,1 +1,1 @@\n-old\n+new")).toString()
        val pres = toolPresentation(
            name = "edit_file",
            argsJson = """{"path":"foo.go"}""",
            result = "",
            detailsJson = diffMeta,
            isError = false,
            running = false,
        )
        assertTrue(pres.diff.contains("+new"))
        assertTrue(pres.metrics.contains("+1"))
    }

    @Test
    fun defaultModelIsScopedPerBackendAndNeverBleedsFromPigIntoAgy() {
        val relay = FakeRelay()
        val vm = AppViewModel(app, relay)

        relay.emit(
            JSONObject()
                .put("type", "relay_hello")
                .put("features", JSONArray().put("backends"))
                .put("activeBackend", "pig")
                .put("backends", sampleBackends()),
        )
        idleUntil { vm.ui.activeBackend == "pig" }

        // Pin a PiG default model.
        vm.toggleDefaultModel(ModelInfo("eu", "deepseek-v4", "DeepSeek V4", 128000, 8192, true, false))
        assertEquals("eu/deepseek-v4", vm.ui.defaultModel)

        // Switch to AGY and start a new session: PiG's default model must NOT be sent to AGY.
        vm.selectBackend("agy")
        relay.emit(
            JSONObject()
                .put("type", "relay_backend_selected")
                .put("backend", "agy")
                .put("activeBackend", "agy")
                .put("backends", sampleBackends()),
        )
        idleUntil { vm.ui.activeBackend == "agy" && vm.ui.status.isEmpty() }
        assertEquals("", vm.ui.defaultModel)

        relay.sent.clear()
        vm.newSession()
        relay.emit(
            JSONObject()
                .put("type", "response")
                .put("command", "new_session")
                .put("success", true)
                .put("data", JSONObject().put("backend", "agy")),
        )
        idleUntil { !vm.awaitingNewSession || relay.sent.any { it.optString("type") == "get_state" } }
        assertTrue(
            "expected no PiG set_model sent on AGY new_session, got: ${relay.sent}",
            relay.sent.none { it.optString("type") == "set_model" && it.optString("provider") == "eu" },
        )

        // Pin an AGY default model; switching back to PiG preserves both independently.
        vm.toggleDefaultModel(ModelInfo("agy", "gemini-4-neon", "Gemini Neon", 1048576, 65536, true, true))
        assertEquals("agy/gemini-4-neon", vm.ui.defaultModel)

        vm.selectBackend("pig")
        assertEquals("eu/deepseek-v4", vm.ui.defaultModel)

        vm.selectBackend("agy")
        assertEquals("agy/gemini-4-neon", vm.ui.defaultModel)
    }

    @Test
    fun requestAgyUsageAndEventUpdateSettingsState() {
        val relay = FakeRelay()
        val vm = AppViewModel(app, relay)

        vm.requestAgyUsage(force = true)
        assertTrue(vm.ui.agyUsageLoading)
        val req = relay.last("relay_backend_usage")
        assertNotNull(req)
        assertEquals("agy", req!!.optString("backend"))
        assertTrue(req.optBoolean("force"))

        relay.emit(
            JSONObject()
                .put("type", "relay_backend_usage")
                .put("id", req.optString("id"))
                .put("backend", "agy")
                .put(
                    "usage",
                    JSONObject()
                        .put("fetchedAt", 1798863500000L)
                        .put(
                            "groups",
                            JSONArray().put(
                                JSONObject()
                                    .put("name", "Gemini Models")
                                    .put("description", "Models within this group: Gemini Neon")
                                    .put(
                                        "buckets",
                                        JSONArray().put(
                                            JSONObject()
                                                .put("id", "gemini-5h")
                                                .put("name", "Five Hour Limit Remaining")
                                                .put("window", "5h")
                                                .put("remainingFraction", 0.78)
                                                .put("resetTime", "2027-01-02T09:42:56Z"),
                                        ),
                                    ),
                            ),
                        ),
                ),
        )
        idleUntil { !vm.ui.agyUsageLoading && vm.ui.agyUsage != null }
        assertEquals(1, vm.ui.agyUsage!!.groups.size)
        assertEquals("Gemini Models", vm.ui.agyUsage!!.groups[0].name)
        assertEquals(0.78, vm.ui.agyUsage!!.groups[0].buckets[0].remainingFraction, 0.001)
    }

    @Test
    fun reconnectPreservesReplayedWidgetsThinkingAndRunningTool() {
        val relay = FakeRelay()
        val vm = AppViewModel(app, relay)

        // Relay replays live progress right after relay_hello before get_state/get_messages arrive.
        relay.emit(
            JSONObject()
                .put("type", "extension_ui_request")
                .put("method", "setWidget")
                .put("widgetKey", "plan")
                .put("widgetPlacement", "aboveEditor")
                .put("widgetLines", JSONArray().put("""{"plan":{"title":"执行计划","steps":[{"text":"步骤1","done":false,"status":"in_progress"}]}}""")),
        )
        relay.emit(
            JSONObject()
                .put("type", "relay_resume")
                .put("text", "正在输出")
                .put("thinking", "深度思考内容")
                .put("status", "tool:run_command")
                .put("startedAt", 1798863000000L)
                .put("busy", true),
        )
        relay.emit(
            JSONObject()
                .put("type", "relay_tool")
                .put("toolCallId", "call-live-1")
                .put("toolName", "run_command")
                .put("args", JSONObject().put("CommandLine", "go test ./..."))
                .put("partialResult", JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "running...")))),
        )
        idleUntil { vm.ui.busy && vm.ui.widgets.any { it.key == "plan" } }

        assertEquals(1798863000000L, vm.ui.turnStartedAt)
        assertTrue(vm.messages.any { it.role == Role.ASSISTANT && it.thinking == "深度思考内容" && it.text == "正在输出" })
        assertTrue(vm.messages.any { it.role == Role.TOOL && it.running && it.toolName == "run_command" })

        // Subsequent get_state on cold reconnect must NOT wipe the freshly replayed plan widget.
        relay.emit(
            JSONObject()
                .put("type", "response")
                .put("command", "get_state")
                .put("success", true)
                .put(
                    "data",
                    JSONObject()
                        .put("sessionFile", "/tmp/sessions/acp-agy/live.jsonl")
                        .put("sessionId", "live-1")
                        .put("backend", "agy")
                        .put("isStreaming", true),
                ),
        )
        idleUntil { vm.ui.sessionFile == "/tmp/sessions/acp-agy/live.jsonl" }
        assertTrue("replayed plan widget must survive get_state", vm.ui.widgets.any { it.key == "plan" })
    }

    @Test
    fun agyInitRequestAndResponseUpdateSettingsState() {
        val relay = FakeRelay()
        val vm = AppViewModel(app, relay)

        vm.runAgyInit()
        assertTrue(vm.ui.agyInitBusy)
        val req = relay.last("relay_backend_init")
        assertNotNull(req)
        assertEquals("agy", req!!.optString("backend"))
        assertEquals("init", req.optString("action"))

        relay.emit(
            JSONObject()
                .put("type", "relay_backend_init")
                .put("id", req.optString("id"))
                .put("backend", "agy")
                .put("action", "init")
                .put(
                    "status",
                    JSONObject()
                        .put("installed", true)
                        .put("version", "1.6.7")
                        .put("signedIn", true)
                        .put("account", "tester@example.com")
                        .put("workspaceTrusted", true)
                        .put("chineseRuleReady", true)
                        .put("metadataReady", true)
                        .put("modelCount", 8)
                        .put("steps", JSONArray().put("✓ 初始化完成")),
                ),
        )
        idleUntil { !vm.ui.agyInitBusy && vm.ui.agyInit != null }
        val st = vm.ui.agyInit!!
        assertTrue(st.installed && st.signedIn && st.workspaceTrusted && st.chineseRuleReady && st.metadataReady)
        assertEquals("1.6.7", st.version)
        assertEquals("tester@example.com", st.account)
        assertEquals(8, st.modelCount)
    }

    @Test
    fun agentStartClearsStaleStatusAndBgSessionDoneNotifies() {
        val relay = FakeRelay()
        val vm = AppViewModel(app, relay)
        vm.onForeground()

        // Simulate stale completed plan & previous turn TPS in StatusBar.
        relay.emit(
            JSONObject()
                .put("type", "extension_ui_request")
                .put("method", "setStatus")
                .put("statusKey", "plan")
                .put("statusText", "📋 5/5 · 已完成"),
        )
        relay.emit(
            JSONObject()
                .put("type", "extension_ui_request")
                .put("method", "setStatus")
                .put("statusKey", "model-speed")
                .put("statusText", "⏱ 70.5 tok/s · 9341 tok"),
        )
        idleUntil { vm.ui.extensionStatuses.containsKey("model-speed") }

        // Starting a new turn must clear stale TPS and completed plan immediately.
        relay.emit(JSONObject().put("type", "agent_start"))
        idleUntil { vm.ui.busy && vm.ui.status == "thinking" }
        assertTrue(!vm.ui.extensionStatuses.containsKey("model-speed"))
        assertTrue(!vm.ui.extensionStatuses.containsKey("plan"))

        // Background agent finishing while user is in foreground on another session triggers a toast.
        relay.emit(
            JSONObject()
                .put("type", "relay_session_done")
                .put("backend", "agy")
                .put("sessionPath", "/tmp/other-agy.jsonl")
                .put("preview", "任务全部完成")
                .put("busyBackends", JSONArray()),
        )
        idleUntil { vm.ui.toast?.contains("任务全部完成") == true }
        assertTrue(vm.ui.busyBackends.isEmpty())
        assertEquals(
            SessionNotifications.ChannelSlot.DONE,
            SessionNotifications.Kind.DONE.channelSlot,
        )

        // Benign glog Android timezone startup notice must never trigger a relay error toast.
        vm.consumeToast()
        relay.emit(
            JSONObject()
                .put("type", "relay_log")
                .put("source", "agy")
                .put("level", "error")
                .put(
                    "message",
                    "ERROR: logging before google.Init: I0102 16:24:10.641872 1 server_zerog.go:64] Initialized Android local timezone to Asia/Shanghai",
                ),
        )
        idleUntil { true }
        assertEquals(null, vm.ui.toast)

        // StatusBar only displays mode, model-speed, and other custom keys (excludes plan & tasks).
        val items = com.linuxwff.pigapp.ui.visibleStatusBarItems(
            mapOf(
                "mode" to "Plan",
                "plan" to "📋 2/5 · Build",
                "tasks" to "⚙ 1 后台任务",
                "model-speed" to "⏱ 62.5 tok/s · 210 tok",
                "custom" to "GPU",
            ),
        )
        assertEquals(listOf("Plan", "⏱ 62.5 tok/s · 210 tok", "GPU"), items)
    }

    @Test
    fun dshConfigRequestAndResponseUpdateUiState() {
        val relay = FakeRelay()
        val vm = AppViewModel(app, relay)

        vm.syncDshFromWeb()
        assertTrue(vm.ui.dshConfigBusy)
        val req = relay.last("relay_dsh_config")
        assertNotNull(req)
        assertEquals("sync_from_web", req!!.optString("action"))

        relay.emit(
            JSONObject()
                .put("type", "relay_dsh_config")
                .put("id", req.optString("id"))
                .put("action", "sync_from_web")
                .put("ok", true)
                .put("message", "已同步")
                .put(
                    "config",
                    JSONObject()
                        .put("installed", true)
                        .put("version", "0.3.0-rc.4")
                        .put("webProviderCount", 1)
                        .put("acpProviderCount", 1)
                        .put("profilesInSync", true)
                        .put("defaultProvider", "eu")
                        .put("defaultModel", "wb2api/cn:deepseek-v4.1-flash")
                        .put("defaultReasoning", "high")
                        .put(
                            "providers",
                            JSONArray().put(
                                JSONObject()
                                    .put("id", "eu")
                                    .put("displayName", "eu")
                                    .put("api", "openai-completions")
                                    .put("baseUrl", "https://linuxwff.eu.cc/gproxy/v1")
                                    .put("apiKeyEnv", "EU_API_KEY")
                                    .put("hasApiKey", true)
                                    .put("models", JSONArray().put("wb2api/cn:deepseek-v4.1-flash")),
                            ),
                        )
                        .put(
                            "plugins",
                            JSONArray().put(
                                JSONObject()
                                    .put("name", "dsh-infinite-gen-n")
                                    .put("source", "local")
                                    .put("enabledInAcp", true)
                                    .put("enabledInWeb", true),
                            ),
                        )
                        .put(
                            "mcpServers",
                            JSONArray().put(
                                JSONObject()
                                    .put("name", "docs")
                                    .put("transport", "streamable-http")
                                    .put("url", "https://docs.example/mcp")
                                    .put("enabled", true),
                            ),
                        )
                        .put(
                            "engineParams",
                            JSONObject()
                                .put("subagentMaxDepth", 3)
                                .put("maxParallelToolCalls", 10)
                                .put("shellTimeoutMs", 90000),
                        )
                        .put("agentsMd", "# DSH rules"),
                ),
        )
        idleUntil { !vm.ui.dshConfigBusy && vm.ui.dshConfig != null }
        val cfg = vm.ui.dshConfig!!
        assertEquals("0.3.0-rc.4", cfg.version)
        assertTrue(cfg.profilesInSync)
        assertEquals(1, cfg.providers.size)
        assertEquals("eu", cfg.providers.first().id)
        assertEquals(1, cfg.plugins.size)
        assertTrue(cfg.plugins.first().enabledInAcp)
        assertEquals(1, cfg.mcpServers.size)
        assertEquals(3, cfg.engineParams.subagentMaxDepth)
        assertEquals("# DSH rules", cfg.agentsMd)

        vm.installDsh()
        val installReq = relay.last("relay_dsh_config")
        assertEquals("install", installReq?.optString("action"))
        relay.emit(
            JSONObject()
                .put("type", "relay_dsh_config")
                .put("id", installReq!!.optString("id"))
                .put("action", "install")
                .put("ok", true)
                .put("message", "DSH 安装与初始化完成")
                .put(
                    "config",
                    JSONObject()
                        .put("installed", true)
                        .put("version", "0.4.0-rc.2")
                        .put("nodeVersion", "v24.24.0")
                        .put("initSteps", JSONArray().put("使用 Node.js v24.24.0").put("ACP 握手通过")),
                ),
        )
        idleUntil { !vm.ui.dshConfigBusy && vm.ui.dshConfig?.initSteps?.size == 2 }
        assertEquals("v24.24.0", vm.ui.dshConfig?.nodeVersion)
        assertEquals("0.4.0-rc.2", vm.ui.dshConfig?.version)

        // Clean ACP exit (code=0 err=<nil>) must not trigger an error toast.
        vm.consumeToast()
        relay.emit(
            JSONObject()
                .put("type", "relay_log")
                .put("source", "dsh")
                .put("level", "error")
                .put("message", "dsh acp client exited: code=0 err=<nil>"),
        )
        idleUntil { true }
        assertEquals(null, vm.ui.toast)
    }
}
