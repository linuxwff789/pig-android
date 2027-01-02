package com.linuxwff.pigapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolViewTest {
    @Test
    fun dshEditSynthesizesDiffAndHeadlineFromSnakeCaseArgs() {
        val view = toolPresentation(
            name = "edit",
            argsJson = """{"file_path":"src/main.go","old_string":"a := 1","new_string":"a := 2"}""",
            result = "ok",
            detailsJson = "",
            isError = false,
            running = false,
        )
        assertEquals("src/main.go", view.headline)
        assertTrue("expected unified diff, got: ${view.diff}", view.diff.contains("-a := 1") && view.diff.contains("+a := 2"))
        assertTrue(view.expanded.contains("+a := 2"))
    }

    @Test
    fun agyEditFileSupportsSingleAndMultiPascalCaseArgs() {
        val single = toolPresentation(
            name = "edit_file",
            argsJson = """{"Path":"/repo/Foo.kt","Target":"val x = 1","Replacement":"val x = 2"}""",
            result = "",
            detailsJson = "",
            isError = false,
            running = false,
        )
        assertEquals("/repo/Foo.kt", single.headline)
        assertTrue(single.diff.contains("-val x = 1") && single.diff.contains("+val x = 2"))
        assertTrue(single.expanded.isNotBlank())

        val multi = toolPresentation(
            name = "edit",
            argsJson = """{"Path":"/repo/Bar.kt","Edits":[{"Target":"old1","Replacement":"new1"},{"Target":"old2","Replacement":"new2"}]}""",
            result = "",
            detailsJson = "",
            isError = false,
            running = false,
        )
        assertEquals("/repo/Bar.kt", multi.headline)
        assertTrue(multi.diff.contains("+new1") && multi.diff.contains("+new2"))
        assertTrue(multi.metrics.contains("+2"))
    }

    @Test
    fun dshApplyPatchExtractsPathAndRendersDiff() {
        val patch = "*** Begin Patch\n*** Update File: relay/acp.go\n@@\n-oldLine\n+newLine\n*** End Patch"
        val view = toolPresentation(
            name = "apply_patch",
            argsJson = """{"input":${org.json.JSONObject.quote(patch)}}""",
            result = "Patch applied",
            detailsJson = "",
            isError = false,
            running = false,
        )
        assertEquals("relay/acp.go", view.headline)
        assertTrue(view.diff.contains("-oldLine") && view.diff.contains("+newLine"))
        assertTrue(view.expanded.contains("*** Update File: relay/acp.go"))
    }

    @Test
    fun agyWriteReadAndExecuteUsePascalCaseArgs() {
        val write = toolPresentation(
            name = "write_file",
            argsJson = """{"Path":"/repo/New.kt","Content":"line1\nline2"}""",
            result = "",
            detailsJson = "",
            isError = false,
            running = false,
        )
        assertEquals("/repo/New.kt", write.headline)
        assertEquals("line1\nline2", write.expanded)

        val read = toolPresentation(
            name = "read_file",
            argsJson = """{"Path":"/repo/App.kt","StartLine":10,"EndLine":40}""",
            result = "",
            detailsJson = "",
            isError = false,
            running = false,
        )
        assertEquals("/repo/App.kt:10-40", read.headline)
        assertTrue("fallback to args when result empty", read.expanded.contains("/repo/App.kt"))

        val exec = toolPresentation(
            name = "execute",
            argsJson = """{"CommandLine":"go test ./..."}""",
            result = "ok pig-relay",
            detailsJson = """{"structured":{"exit_code":0}}""",
            isError = false,
            running = false,
        )
        assertEquals("go test ./...", exec.headline)
        assertTrue(exec.expanded.contains("$ go test ./...") && exec.expanded.contains("ok pig-relay"))
    }

    @Test
    fun runningCardStillPreviewsArgsInsteadOfBlank() {
        val view = toolPresentation(
            name = "run_command",
            argsJson = """{"CommandLine":"ls -la"}""",
            result = "",
            detailsJson = "",
            isError = false,
            running = true,
        )
        assertEquals("ls -la", view.headline)
        assertEquals("$ ls -la", view.expanded)
    }
}
