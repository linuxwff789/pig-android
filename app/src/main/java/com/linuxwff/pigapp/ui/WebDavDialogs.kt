package com.linuxwff.pigapp.ui

import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import com.linuxwff.pigapp.AppViewModel
import com.linuxwff.pigapp.WebDavBackup
import com.linuxwff.pigapp.WebDavClient
import com.linuxwff.pigapp.WebDavConfig

/** Periodic WebDAV backup choices, in hours; 0 turns the schedule off. */
private val WEBDAV_INTERVALS = listOf(0, 24)

/**
 * WebDAV settings, manual upload and restore. Scheduling is a WorkManager job
 * ([com.linuxwff.pigapp.WebDavScheduler]); this dialog only stores the config
 * and shows what the background job and the buttons report.
 */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun WebDavDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val initial = remember { vm.webDavConfig() }
    var url by remember { mutableStateOf(initial.url) }
    var user by remember { mutableStateOf(initial.user) }
    var password by remember { mutableStateOf(initial.password) }
    var dir by remember { mutableStateOf(initial.dir) }
    var keep by remember { mutableStateOf(initial.keep.toString()) }
    var hours by remember { mutableStateOf(initial.everyHours) }
    var dailyMinutes by remember { mutableStateOf(initial.dailyMinutes) }
    var insecureTls by remember { mutableStateOf(initial.insecureTls) }
    var allowHttp by remember { mutableStateOf(initial.allowHttp) }
    var showArchives by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val ui = vm.ui
    val config = WebDavConfig(
        url = url,
        user = user,
        password = password,
        dir = dir,
        keep = keep.toIntOrNull()?.coerceIn(1, 60) ?: 7,
        everyHours = hours,
        dailyMinutes = dailyMinutes,
        insecureTls = insecureTls,
        allowHttp = allowHttp,
        signKey = initial.signKey,
    )
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = scheme.primary.copy(alpha = 0.7f),
        unfocusedBorderColor = scheme.outline.copy(alpha = 0.5f),
    )

    PackPageDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = scheme.surface,
        title = { Text(packText("webdav.title", "WebDAV 备份")) },
        text = {
            Column(
                Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it.trim() },
                    singleLine = true,
                    label = { Text(packText("webdav.url", "服务器地址")) },
                    placeholder = { Text("https://dav.example.com/dav") },
                    shape = RoundedCornerShape(12.dp),
                    colors = fieldColors,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = user,
                        onValueChange = { user = it },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        label = { Text(packText("webdav.user", "用户名")) },
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        label = { Text(packText("webdav.password", "密码")) },
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = dir,
                        onValueChange = { dir = it },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        label = { Text(packText("webdav.dir", "远程目录")) },
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                    )
                    OutlinedTextField(
                        value = keep,
                        onValueChange = { keep = it.filter { c -> c.isDigit() }.take(2) },
                        singleLine = true,
                        modifier = Modifier.width(96.dp),
                        label = { Text(packText("webdav.keep", "保留")) },
                        shape = RoundedCornerShape(12.dp),
                        colors = fieldColors,
                    )
                }
                Text(
                    packText("webdav.schedule", "定时备份"),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                WEBDAV_INTERVALS.chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { value ->
                            FilterChip(
                                selected = hours == value,
                                onClick = { hours = value },
                                label = {
                                    Text(
                                        if (value == 0) {
                                            packText("webdav.off", "关闭")
                                        } else {
                                            packText("webdav.daily", "每天")
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                },
                            )
                        }
                    }
                }
                if (hours == 24) {
                    // A daily backup at a fixed wall-clock time: pick the hour,
                    // the job is pinned to it instead of drifting with Doze.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            packText("webdav.dailyAt", "每天几点"),
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.weight(1f),
                        )
                        var timeMenu by remember { mutableStateOf(false) }
                        Box {
                            TextButton(onClick = { timeMenu = true }) {
                                ButtonText("%02d:00".format(dailyMinutes / 60))
                            }
                            DropdownMenu(
                                expanded = timeMenu,
                                onDismissRequest = { timeMenu = false },
                            ) {
                                for (hour in 0..23) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                "%02d:00".format(hour),
                                                style = MaterialTheme.typography.labelMedium,
                                            )
                                        },
                                        onClick = {
                                            dailyMinutes = hour * 60
                                            timeMenu = false
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            packText("webdav.insecure", "忽略证书错误"),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            packText(
                                "webdav.insecureHint",
                                "自签名证书的 NAS 才需要；开启后这个服务器不再校验证书和域名",
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = insecureTls, onCheckedChange = { insecureTls = it })
                }
                if (url.startsWith("http://")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                packText("webdav.allowHttp", "允许明文连接"),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                packText(
                                    "webdav.allowHttpHint",
                                    "账号密码和备份会裸传；只在可信局域网里给 http:// 服务器用",
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.error,
                            )
                        }
                        Switch(checked = allowHttp, onCheckedChange = { allowHttp = it })
                    }
                }
                Text(
                    packText(
                        "webdav.hint",
                        "密码保存在应用私有设置里；备份本身包含密钥，远端请自行加密或加访问控制。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                Text(
                    packText(
                        "webdav.incrementalHint",
                        "增量备份：只上传相比上一份变化的文件，主链满 7 天就新建完整主链，" +
                            "旧链移入 archive/ 文件夹。恢复会自动下载它依赖的整条链。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                // Three actions; English labels are long enough that a plain Row
                // clipped the last one. FlowRow wraps instead of cutting it off.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        enabled = !ui.webdavBusy && config.ready,
                        onClick = { vm.testWebDav(config) },
                    ) { ButtonText(packText("webdav.test", "测试连接")) }
                    TextButton(
                        enabled = !ui.webdavBusy && !ui.maintenanceBusy && config.ready,
                        onClick = {
                            vm.saveWebDav(config)
                            vm.backupNowWebDav(config)
                        },
                    ) { ButtonText(packText("webdav.backupNow", "立即备份")) }
                    // A forced root is what a user wants after changing servers
                    // or when the chain on this one looks wrong; the plain
                    // button keeps the incremental chain going.
                    TextButton(
                        enabled = !ui.webdavBusy && !ui.maintenanceBusy && config.ready,
                        onClick = {
                            vm.saveWebDav(config)
                            vm.backupNowWebDav(config, forceFull = true)
                        },
                    ) { ButtonText(packText("webdav.backupFull", "完整备份")) }
                    TextButton(
                        enabled = !ui.webdavBusy && config.ready,
                        onClick = {
                            vm.saveWebDav(config)
                            showArchives = true
                        },
                    ) { ButtonText(packText("webdav.archiveManage", "存档管理")) }
                }
                if (ui.webdavBackups.isNotEmpty()) {
                    Text(
                        packText("webdav.count", "找到 {n} 个备份")
                            .replace("{n}", ui.webdavBackups.size.toString()),
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                    )
                }
                if (ui.webdavMessage.isNotBlank()) {
                    Text(
                        ui.webdavMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (ui.webdavMessageError) scheme.error else scheme.primary,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    vm.saveWebDav(config)
                    onDismiss()
                },
            ) { ButtonText(packText("webdav.save", "保存")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { ButtonText(packText("dialog.cancel", "取消")) }
        },
    )

    if (showArchives) {
        WebDavArchiveDialog(vm) { showArchives = false }
    }
}

/**
 * Archive management: what is on the server, when it was taken, how big it is,
 * plus restore and delete. Restore is the same path as an imported file: the
 * relay backs up the current `~/.pig`, extracts, then the app reconnects.
 */
@Composable
private fun WebDavArchiveDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val ui = vm.ui
    val config = remember { vm.webDavConfig() }
    var pendingRestore by remember { mutableStateOf<WebDavBackup?>(null) }
    var pendingDelete by remember { mutableStateOf<WebDavBackup?>(null) }
    LaunchedEffect(Unit) { vm.loadWebDavBackups(config) }
    val busy = ui.webdavBusy || ui.maintenanceBusy

    PackPageDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(22.dp),
        containerColor = scheme.surface,
        title = { Text(packText("webdav.archiveTitle", "WebDAV 存档管理")) },
        text = {
            Column(
                Modifier
                    .heightIn(max = 430.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (ui.webdavBackups.isEmpty()) {
                            packText("webdav.none", "远端还没有备份")
                        } else {
                            packText("webdav.count", "找到 {n} 个备份")
                                .replace("{n}", ui.webdavBackups.size.toString())
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = scheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        enabled = !busy,
                        onClick = { vm.loadWebDavBackups(config) },
                    ) { ButtonText(packText("webdav.refresh", "刷新")) }
                    TextButton(
                        enabled = !busy,
                        onClick = { vm.backupNowWebDav(config, notify = true) },
                    ) { ButtonText(packText("webdav.backupNow", "立即备份")) }
                    TextButton(
                        enabled = !busy,
                        onClick = { vm.backupNowWebDav(config, notify = true, forceFull = true) },
                    ) { ButtonText(packText("webdav.backupFull", "完整备份")) }
                }
                if (ui.webdavMessage.isNotBlank()) {
                    Text(
                        ui.webdavMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (ui.webdavMessageError) scheme.error else scheme.primary,
                    )
                }
                Text(
                    packText(
                        "webdav.chainHint",
                        "「完整」是一条链的起点，「增量」只含当次变化的文件；" +
                            "每 7 天新建完整主链，旧链移入 archive/ 文件夹。" +
                            "恢复任意一条都会先下载它依赖的完整链。",
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant,
                )
                ui.webdavBackups.forEach { backup ->
                    HorizontalDivider(color = scheme.outline.copy(alpha = 0.35f))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                webDavStamp(backup.name),
                                style = MaterialTheme.typography.labelMedium,
                            )
                            Text(
                                (if (backup.kind == "inc") {
                                    packText("webdav.kindIncremental", "增量")
                                } else {
                                    packText("webdav.kindFull", "完整")
                                }) +
                                    (if (backup.folder == WebDavClient.ARCHIVE_DIR) {
                                        " · " + packText("webdav.archived", "已归档")
                                    } else {
                                        ""
                                    }) + " · " +
                                    webDavSize(backup.size) +
                                    if (backup.modified.isBlank()) "" else " · ${backup.modified.take(16)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        TextButton(
                            enabled = !busy,
                            onClick = { pendingRestore = backup },
                        ) { ButtonText(packText("webdav.restore", "恢复")) }
                        TextButton(
                            enabled = !busy,
                            onClick = { pendingDelete = backup },
                        ) {
                            ButtonText(
                                packText("webdav.delete", "删除"),
                                color = scheme.error,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { ButtonText(packText("dialog.done", "完成")) }
        },
    )

    pendingRestore?.let { backup ->
        PackAlertDialog(
            onDismissRequest = { pendingRestore = null },
            shape = RoundedCornerShape(22.dp),
            containerColor = scheme.surface,
            title = { Text(packText("webdav.restoreTitle", "从现在这份备份恢复？")) },
            text = {
                Text(
                    packText(
                        "webdav.restoreHint",
                        "{name}\n\n会覆盖 Termux 里的 ~/.pig（恢复前 relay 会自动备份现有数据），之后重连。",
                    ).replace(
                        "{name}",
                        webDavStamp(backup.name) +
                            if (backup.folder == WebDavClient.ARCHIVE_DIR) {
                                "（" + packText("webdav.archived", "已归档") + "）"
                            } else {
                                ""
                            },
                    ),
                    style = MaterialTheme.typography.labelSmall,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.restoreWebDav(config, backup.name, backup.folder)
                        pendingRestore = null
                        onDismiss()
                    },
                ) { ButtonText(packText("webdav.restoreConfirm", "恢复")) }
            },
            dismissButton = {
                TextButton(onClick = { pendingRestore = null }) {
                    ButtonText(packText("dialog.cancel", "取消"))
                }
            },
        )
    }

    pendingDelete?.let { backup ->
        PackAlertDialog(
            onDismissRequest = { pendingDelete = null },
            shape = RoundedCornerShape(22.dp),
            containerColor = scheme.surface,
            title = { Text(packText("webdav.deleteTitle", "删除这份存档？")) },
            text = {
                Text(
                    packText("webdav.deleteHint", "{name}\n\n删除后不可恢复。")
                        .replace("{name}", webDavStamp(backup.name)),
                    style = MaterialTheme.typography.labelSmall,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.deleteWebDav(config, backup.name, backup.folder)
                        pendingDelete = null
                    },
                ) {
                    ButtonText(packText("webdav.deleteConfirm", "删除"), color = scheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    ButtonText(packText("dialog.cancel", "取消"))
                }
            },
        )
    }
}

/** `pig-backup-20261028-221713.tar.gz` -> `2026-10-28 22:17:13`. */
private fun webDavStamp(name: String): String {
    val stem = when {
        name.startsWith(WebDavClient.FULL_PREFIX) -> name.removePrefix(WebDavClient.FULL_PREFIX)
        name.startsWith(WebDavClient.INC_PREFIX) -> name.removePrefix(WebDavClient.INC_PREFIX)
        name.startsWith(WebDavClient.PREFIX) -> name.removePrefix(WebDavClient.PREFIX)
        else -> name
    }
    val raw = stem.removeSuffix(WebDavClient.SUFFIX)
    // `yyyyMMdd-HHmmss` followed by an optional millisecond part.
    val base = raw.take(15)
    if (base.length != 15 || base[8] != '-') return raw
    return base.substring(0, 4) + "-" + base.substring(4, 6) + "-" + base.substring(6, 8) +
        " " + base.substring(9, 11) + ":" + base.substring(11, 13) + ":" + base.substring(13, 15)
}

private fun webDavSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toFloat()).replace(".0 GB", " GB")
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1L shl 20).toFloat()).replace(".0 MB", " MB")
    bytes >= 1024 -> "${bytes / 1024} KB"
    else -> "$bytes B"
}
