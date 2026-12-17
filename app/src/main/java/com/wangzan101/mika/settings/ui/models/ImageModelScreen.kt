package com.wangzan101.mika.settings.ui.models

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.wangzan101.mika.R
import com.wangzan101.mika.core.model.ImageAspect
import com.wangzan101.mika.core.model.ImageRequest
import com.wangzan101.mika.i18n.tr
import com.wangzan101.mika.settings.ImageChoice
import com.wangzan101.mika.settings.ImageModelSettings
import com.wangzan101.mika.settings.ImageProtocol
import com.wangzan101.mika.settings.Provider
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.canGenerateImages
import com.wangzan101.mika.settings.Ability
import com.wangzan101.mika.settings.Vendors
import com.wangzan101.mika.ui.components.SelectChip
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import com.wangzan101.mika.settings.imageModel
import com.wangzan101.mika.settings.imageProtocol
import com.wangzan101.mika.ui.components.FooterNote
import com.wangzan101.mika.ui.components.GroupCard
import com.wangzan101.mika.ui.components.GroupLabel
import com.wangzan101.mika.ui.components.InputRow
import com.wangzan101.mika.ui.components.ListRow
import com.wangzan101.mika.ui.components.MikaButton
import com.wangzan101.mika.ui.components.RadioRow
import com.wangzan101.mika.ui.components.RowChevron
import com.wangzan101.mika.ui.components.TileTone
import com.wangzan101.mika.ui.theme.MikaIcons
import com.wangzan101.mika.ui.theme.MikaTheme
import kotlinx.coroutines.CancellationException

/**
 * 设置 › 模型 › 图片模型:已接服务商里能出图的,一家一组,模型直接单选;选中的那一行右边「试画」。
 * 以前在这页单独加的图片服务照旧列成一组,能选、能删,不再能新加(中转站在目录的「自定义接口」里接)。
 * 一家能出图的都没接时列「能做、还没接」的几家;最下面总是「添加服务商」。
 * 不在 [com.wangzan101.mika.core.model.ModelRole] 里:图片模型不参与对话、工具调用和上下文。
 */
@Composable
fun ImageModelScreen(store: ProviderStore, onBack: () -> Unit, onAsk: (VendorDirectoryRequest.Ask) -> Unit = {}) {
    val context = LocalContext.current
    val settings = remember { ImageModelSettings.get(context) }
    val state by settings.state.collectAsState()
    val providers by store.providers.collectAsState()
    val scope = rememberCoroutineScope()
    val c = MikaTheme.colors
    val trials = remember(scope) { MediaTrials<ImageChoice>(scope) }
    val tests by trials.states.collectAsState()
    val eligible = providers.filter(Provider::canGenerateImages)
    val choice = state.choice?.takeIf { selected ->
        eligible.any { it.id == selected.providerId } || state.services.any { it.id == selected.providerId }
    }
    val groups = eligible.map { p ->
        val offered = Vendors.of(p)?.imageFor(p)?.models.orEmpty()
        MediaGroup(p.id, ModelsCopy.providerName(p), offered, offered.firstOrNull() ?: "gpt-image-1")
    } + state.services.map { s ->
        MediaGroup(s.id, s.name, emptyList(), "gpt-image-1", onDelete = { settings.removeService(s.id) })
    }

    Page(tr(R.string.role_image), onBack) {
        Text(tr(R.string.image_hint), Modifier.padding(top = 4.dp, bottom = 12.dp), fontSize = 14.5.sp, lineHeight = 22.sp, color = c.ink2)
        GroupCard {
            RadioRow(
                tr(R.string.image_none), selected = choice == null, first = true, subtitle = tr(R.string.image_none_sub),
                onClick = { settings.setChoice(null) },
                modifier = Modifier.testTag("image-none"),
            )
        }
        MediaModelGroups(
            groups, choice?.providerId, choice?.model,
            onPick = { g, m ->
                val protocol = eligible.firstOrNull { it.id == g.id }?.imageProtocol() ?: settings.service(g.id)?.protocol ?: return@MediaModelGroups
                settings.setChoice(ImageChoice(g.id, m, protocol))
            },
            test = choice?.let { tests[it] } ?: MediaTest.Idle,
            onTest = {
                val selected = choice?.takeIf { it == settings.state.value.choice } ?: return@MediaModelGroups
                val caps = settings.capabilities() ?: return@MediaModelGroups
                val port = store.imageModel(selected, caps, settings) ?: return@MediaModelGroups
                trials.start(selected) {
                    try {
                        val response = port.generate(ImageRequest("A small red apple on a white table", ImageAspect.Square, 1))
                        if (response.images.isEmpty()) MediaTest.Failed(tr(R.string.image_test_failed, "no image")) else MediaTest.Ok
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        MediaTest.Failed(tr(R.string.image_test_failed, e.message ?: e.javaClass.simpleName))
                    }
                }
            },
            copy = MediaTryCopy(tr(R.string.image_try), tr(R.string.image_trying), tr(R.string.image_service_delete)),
        )
        MediaAddProvider(Ability.Image, VendorFilter.Image, providers, noneConnected = groups.isEmpty(), onAsk = onAsk)
    }
}
