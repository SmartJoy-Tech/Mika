package com.wangzan101.mika.settings.ui.models

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.settings.Ability
import com.wangzan101.mika.settings.Provider
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.InputRow
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.RadioRow
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme

/**
 * 图片、视频模型页共用的列表:已接服务商里能做这件事的,一家一组,组里的模型直接单选,
 * 最后一行手填列表外的模型名;选中的那一行右边是「试画 / 试生成」,结果写在这个按钮上,失败原因写在那一行下面。
 */
internal class MediaGroup(
    val id: String,
    val name: String,
    /** 直接列出来的模型;选着的模型不在里面时由调用方补进来。 */
    val models: List<String>,
    /** 手填一行的示例。 */
    val example: String,
    /** 以前在图片 / 视频页单独加的服务:组底下留一行删除。 */
    val onDelete: (() -> Unit)? = null,
)

/** 按钮上的字:没试时的、正在试时的。 */
internal class MediaTryCopy(val idle: String, val running: String, val deleteService: String)

@Composable
internal fun MediaModelGroups(
    groups: List<MediaGroup>,
    selectedGroup: String?,
    selectedModel: String?,
    onPick: (MediaGroup, String) -> Unit,
    test: MediaTest,
    onTest: () -> Unit,
    copy: MediaTryCopy,
    /** 没试过时写在选中那一行下面的一句(视频:会计费、要几分钟)。 */
    idleNote: String? = null,
) {
    groups.forEach { g ->
        GroupLabel(g.name)
        GroupCard {
            val shown = g.models + listOfNotNull(selectedModel?.takeIf { g.id == selectedGroup && it.isNotBlank() && it !in g.models })
            shown.forEachIndexed { i, m ->
                val on = g.id == selectedGroup && m == selectedModel
                val below = when {
                    !on -> null
                    test is MediaTest.Failed -> test.reason to true
                    test == MediaTest.Idle && idleNote != null -> idleNote to false
                    else -> null
                }
                RadioRow(
                    m, selected = on, first = i == 0, onClick = { onPick(g, m) },
                    below = below?.let { (text, bad) ->
                        { Text(text, fontSize = 13.sp, lineHeight = 18.sp, color = if (bad) MikaTheme.colors.bad else MikaTheme.colors.ink3) }
                    },
                    modifier = Modifier.testTag("media-model-$m"),
                ) { if (on) MediaTryPill(test, copy.idle, copy.running, onTest) }
            }
            var name by rememberSaveable(g.id) { mutableStateOf("") }
            InputRow(ModelsCopy.MODEL_NAME, name, { name = it }, g.example, first = shown.isEmpty(),
                modifier = Modifier.testTag("media-manual-${g.id}")) {
                Text(
                    ModelsCopy.USE,
                    Modifier.clickable(enabled = name.isNotBlank()) { onPick(g, name.trim()); name = "" }.testTag("media-manual-use-${g.id}"),
                    color = if (name.isNotBlank()) MikaTheme.colors.accent else MikaTheme.colors.ink3, fontSize = 15.sp,
                )
            }
            g.onDelete?.let { delete ->
                ListRow(MikaIcons.Trash, copy.deleteService, titleColor = MikaTheme.colors.bad, tone = TileTone.Bad, onClick = delete)
            }
        }
    }
}

/** 选中那一行右边的「试一下」:结果写在按钮上。[stoppable] 时试着的时候还能点(停下)。 */
@Composable
internal fun MediaTryPill(test: MediaTest, idle: String, running: String, onTest: () -> Unit, stoppable: Boolean = false, tag: String = "media-try") {
    val c = MikaTheme.colors
    val (bg, fg) = when (test) {
        MediaTest.Ok -> c.ok.copy(alpha = 0.12f) to c.ok
        is MediaTest.Failed -> c.bad.copy(alpha = 0.12f) to c.bad
        else -> c.fill to c.ink
    }
    Row(
        Modifier.clip(RoundedCornerShape(15.dp)).background(bg)
            .clickable(enabled = stoppable || test != MediaTest.Running, onClick = onTest)
            .padding(horizontal = 12.dp, vertical = 6.dp).testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (test == MediaTest.Running) CircularProgressIndicator(Modifier.size(12.dp), color = c.ink2, strokeWidth = 1.5.dp)
        Text(
            when (test) {
                MediaTest.Idle -> idle
                MediaTest.Running -> running
                MediaTest.Ok -> tr(R.string.media_test_ok)
                is MediaTest.Failed -> tr(R.string.media_test_failed)
            },
            fontSize = 13.5.sp, color = fg, maxLines = 1,
        )
    }
}

/**
 * 页面底部:一家能做的都没接时先列「能做、还没接」的几家,最后总是一行「添加服务商」(打开目录、按这件事筛好)。
 */
@Composable
internal fun MediaAddProvider(
    ability: Ability, filter: VendorFilter, providers: List<Provider>, noneConnected: Boolean, onAsk: (VendorDirectoryRequest.Ask) -> Unit,
    ownKeyPage: (com.wangzan101.mika.settings.Vendor) -> Boolean = { false },
) {
    if (noneConnected) {
        FooterNote(tr(if (ability == Ability.Image) R.string.image_none_connected else R.string.video_none_connected), Modifier.padding(top = 8.dp))
        UnconnectedVendors(ability, providers, onAsk, ownKeyPage)
    }
    GroupCard(Modifier.padding(top = 12.dp)) {
        ListRow(
            MikaIcons.Plus, tr(R.string.models_add_provider), subtitle = tr(R.string.media_add_provider_sub, filterName(filter)), first = true,
            onClick = { onAsk(VendorDirectoryRequest.Ask(ability)) }, modifier = Modifier.testTag("media-add-provider"),
        ) { RowChevron() }
    }
}
