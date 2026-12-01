package com.wangzan101.mika.mcp.ui

import androidx.activity.compose.BackHandler
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.wangzan101.mika.R
import com.wangzan101.mika.core.remote.RemoteTaskLog
import com.wangzan101.mika.core.remote.RemoteTaskLogEntry
import com.wangzan101.mika.core.remote.RemoteTransport
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaDialog
import com.wangzan101.mika.ui.components.PageScaffold
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 「远程任务记录」:电脑在这台手机上开过的任务,新的在前。点一条看详情;有运行记录的可以打开运行过程。
 * [runIdFor] 按任务编号找运行编号(在 IO 上调)。
 */
@Composable
internal fun McpTaskLogScreen(log: RemoteTaskLog, runIdFor: (String) -> String?, onOpenRun: ((String) -> Unit)?, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    var entries by remember { mutableStateOf<List<RemoteTaskLogEntry>>(emptyList()) }
    var reload by remember { mutableStateOf(0) }
    var open by remember { mutableStateOf<RemoteTaskLogEntry?>(null) }
    var openRunId by remember { mutableStateOf<String?>(null) }
    var pendingClear by remember { mutableStateOf(false) }
    LaunchedEffect(reload) { entries = withContext(Dispatchers.IO) { log.list() } }
    LaunchedEffect(open) { openRunId = open?.let { e -> withContext(Dispatchers.IO) { runIdFor(e.taskId) } } }

    PageScaffold(stringResource(R.string.mcp_task_log_title), onBack) {
        GroupCard(Modifier.testTag("remote-task-log")) {
            if (entries.isEmpty()) ListRow(MikaIcons.Clock, stringResource(R.string.mcp_task_log_empty), first = true)
            entries.forEachIndexed { i, e ->
                ListRow(MikaIcons.Desktop, e.summary, origin(e), first = i == 0, onClick = { open = e }, titleMaxLines = 2)
            }
        }
        FooterNote(stringResource(R.string.mcp_task_log_foot, RemoteTaskLog.MAX))
        if (entries.isNotEmpty()) GroupCard {
            ListRow(MikaIcons.Trash, stringResource(R.string.mcp_task_log_clear), first = true,
                titleColor = MikaTheme.colors.bad, tone = TileTone.Bad, onClick = { pendingClear = true },
                modifier = Modifier.testTag("remote-task-log-clear"))
        }
    }

    open?.let { e ->
        MikaDialog(
            onDismissRequest = { open = null },
            title = { Text(origin(e)) },
            text = { Text(e.summary) },
            confirmButton = {
                val run = openRunId
                if (run != null && onOpenRun != null) TextButton({ open = null; onOpenRun(run) }) { Text(stringResource(R.string.mcp_task_log_open_run)) }
            },
            dismissButton = { TextButton({ open = null }) { Text(stringResource(R.string.mcp_task_log_close)) } },
        )
    }
    if (pendingClear) MikaDialog(
        onDismissRequest = { pendingClear = false },
        title = { Text(stringResource(R.string.mcp_task_log_clear)) },
        text = { Text(stringResource(R.string.mcp_task_log_clear_confirm)) },
        confirmButton = {
            TextButton({ pendingClear = false; log.clear(); reload++ }) {
                Text(stringResource(R.string.mcp_task_log_clear), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton({ pendingClear = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun origin(e: RemoteTaskLogEntry): String {
    val via = stringResource(when (e.transport) {
        RemoteTransport.Usb -> R.string.mcp_task_log_via_usb
        RemoteTransport.Network -> R.string.mcp_task_log_via_network
        RemoteTransport.Relay -> R.string.mcp_task_log_via_relay
    })
    val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").format(Instant.ofEpochMilli(e.atMs).atZone(ZoneId.systemDefault()))
    return listOf(time, via, e.source).filter { it.isNotBlank() }.joinToString(" · ")
}
