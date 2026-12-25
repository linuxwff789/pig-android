package com.linuxwff.pigapp.ui

import com.linuxwff.pigapp.ExtensionRow

/**
 * One entry of the plugin screen. Resources that come from the same package
 * (same [ExtensionRow.source], not the ambient "auto" source) are folded into
 * one group, so a package with an extension and five skills shows once instead
 * of six times.
 *
 * `pig status --json` lists every resource separately; toggling any of them
 * edits the same package entry in settings.json, so one row per package is the
 * honest display: one title, one switch, and its resources listed underneath.
 */
data class PluginGroup(
    val key: String,
    val isPackage: Boolean,
    val title: String,
    val rows: List<ExtensionRow>,
) {
    /** The row that carries the package's own metadata and toggle target. */
    val primary: ExtensionRow
        get() = rows.firstOrNull { it.kind == "extensions" } ?: rows.first()

    val extensionCount: Int get() = rows.count { it.kind == "extensions" }
    val skillCount: Int get() = rows.count { it.kind != "extensions" }

    /** A package is on when its extension (or first resource) is on. */
    val enabled: Boolean get() = primary.enabled

    /** Resources when several are folded into this one plugin entry. */
    val children: List<ExtensionRow> get() = if (rows.size > 1) rows else emptyList()
}

/** Folds plugin resources into one entry per package, keeping first-seen order. */
fun pluginGroups(rows: List<ExtensionRow>): List<PluginGroup> {
    val out = ArrayList<PluginGroup>()
    val packageIndex = HashMap<String, Int>()
    for (row in rows) {
        val source = row.source.trim()
        if (source.isNotEmpty() && source != "auto") {
            val existing = packageIndex[source]
            if (existing != null) {
                out[existing] = out[existing].copy(rows = out[existing].rows + row)
            } else {
                packageIndex[source] = out.size
                out.add(
                    PluginGroup(
                        key = "pkg:$source",
                        isPackage = true,
                        title = packageTitle(listOf(row)),
                        rows = listOf(row),
                    ),
                )
            }
        } else {
            // Ambient resources (top-level extensions and skills under the
            // agent directory) are independent; each stays its own entry.
            out.add(
                PluginGroup(
                    key = "auto:${row.kind}:${row.path}",
                    isPackage = false,
                    title = row.name.ifBlank { row.path.trimEnd('/').substringAfterLast('/') },
                    rows = listOf(row),
                ),
            )
        }
    }
    return out.map { group ->
        if (group.isPackage && group.rows.size > 1) {
            group.copy(title = packageTitle(group.rows))
        } else {
            group
        }
    }
}

private fun packageTitle(rows: List<ExtensionRow>): String {
    val extension = rows.firstOrNull { it.kind == "extensions" && it.name.isNotBlank() }
    if (extension != null) return extension.name
    val first = rows.first()
    val base = first.source.trimEnd('/').substringAfterLast('/')
    return base.ifBlank { first.name }
}
