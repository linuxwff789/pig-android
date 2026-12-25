package com.linuxwff.pigapp.ui

import com.linuxwff.pigapp.ExtensionRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginGroupsTest {
    private fun row(kind: String, name: String, source: String, path: String, enabled: Boolean = true) =
        ExtensionRow(
            kind = kind,
            name = name,
            path = path,
            source = source,
            enabled = enabled,
            deletable = false,
        )

    @Test
    fun foldsPackageResourcesIntoOneEntry() {
        val pkg = "/home/u/dev/pig-extensions/packages/pig-infinite-gen-n-go"
        val rows = listOf(
            row("extensions", "infinite-gen-n", pkg, "$pkg/extensions/infinite-gen-n"),
            row("skills", "genn-android-adb", pkg, "$pkg/skills/genn-android-adb"),
            row("skills", "genn-exam", pkg, "$pkg/skills/genn-exam"),
            row("skills", "genn-exec", pkg, "$pkg/skills/genn-exec"),
            row("skills", "genn-security", pkg, "$pkg/skills/genn-security"),
            row("skills", "genn-writing", pkg, "$pkg/skills/genn-writing"),
        )
        val groups = pluginGroups(rows)
        assertEquals(1, groups.size)
        val group = groups[0]
        assertTrue(group.isPackage)
        assertEquals("infinite-gen-n", group.title)
        assertEquals(6, group.rows.size)
        assertEquals(1, group.extensionCount)
        assertEquals(5, group.skillCount)
        assertEquals("infinite-gen-n", group.primary.name)
        assertEquals(6, group.children.size)
    }

    @Test
    fun keepsAmbientResourcesSeparate() {
        val rows = listOf(
            row("extensions", "subagent", "auto", "/a/extensions/subagent"),
            row("extensions", "infinite-gen-n", "/pkg", "/pkg/extensions/infinite-gen-n"),
            row("skills", "android-automation", "auto", "/a/skills/android-automation"),
        )
        val groups = pluginGroups(rows)
        assertEquals(3, groups.size)
        assertEquals("subagent", groups[0].title)
        assertFalse(groups[0].isPackage)
        assertEquals("infinite-gen-n", groups[1].title)
        assertTrue(groups[1].isPackage)
        assertEquals("android-automation", groups[2].title)
        assertFalse(groups[2].isPackage)
    }

    @Test
    fun packagesWithoutExtensionUseSourceDirectoryName() {
        val rows = listOf(
            row("skills", "a", "/pkg/my-skills", "/pkg/my-skills/skills/a"),
            row("skills", "b", "/pkg/my-skills", "/pkg/my-skills/skills/b"),
        )
        val groups = pluginGroups(rows)
        assertEquals(1, groups.size)
        assertEquals("my-skills", groups[0].title)
        assertEquals(2, groups[0].skillCount)
        assertEquals(0, groups[0].extensionCount)
    }
}
