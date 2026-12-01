package com.wangzan101.mika.settings.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.wangzan101.mika.MikaApp
import com.wangzan101.mika.R
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.RowValue
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.components.ValueTone
import com.wangzan101.mika.ui.theme.MikaIcons
import kotlinx.coroutines.launch

/** 手机数据(短信、通话记录、联系人…)的权限:一键经内置助手全部授好;授不上的组照旧走 App 界面。 */
@Composable
fun PhoneDataSection() {
    val phoneData = (LocalContext.current.applicationContext as MikaApp).phoneData
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(phoneData.status()) }
    var busy by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { status = phoneData.status() }
    val ready = status.count { it.value }
    val missing = status.filterValues { !it }.keys
    GroupLabel(stringResource(R.string.phone_data_group))
    GroupCard {
        ListRow(
            MikaIcons.Shield,
            stringResource(R.string.phone_data_grant),
            subtitle = if (missing.isEmpty()) null else stringResource(R.string.phone_data_grant_missing, missing.joinToString(", ")),
            first = true,
            tone = if (missing.isEmpty()) TileTone.Ok else TileTone.Warn,
            onClick = if (busy) null else ({
                busy = true
                scope.launch {
                    runCatching { phoneData.grantAll() }
                    status = phoneData.status()
                    busy = false
                }
            }),
            modifier = Modifier.testTag("phone-data-grant"),
        ) {
            RowValue(
                if (missing.isEmpty()) stringResource(R.string.phone_data_grant_done)
                else stringResource(R.string.phone_data_grant_sub, ready, status.size),
                tone = if (missing.isEmpty()) ValueTone.Ok else ValueTone.Warn,
            )
        }
    }
    FooterNote(stringResource(R.string.phone_data_footer))
}
