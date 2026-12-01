package com.wangzan101.mika.frontdesk

import android.content.Context
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.agent.FallbackChatModel
import com.wangzan101.mika.core.model.ModelRole
import com.wangzan101.mika.core.model.ModelSession
import com.wangzan101.mika.settings.ModelChoice
import com.wangzan101.mika.settings.ProviderStore
import com.wangzan101.mika.settings.fallbackChain
import com.wangzan101.mika.settings.modelFor
import com.wangzan101.mika.settings.modelForRoleConfig
import com.wangzan101.mika.voice.model.ThinkModel
import com.wangzan101.mika.voice.model.VoiceModelEnvironment
import com.wangzan101.mika.voice.model.VoiceSelections

/**
 * 前台(聊天和通话)用的思考模型:按「通话方式」里选的自定/轻/主模型及其备援链构建。
 * 选了轻模型但没配时退回主模型(并按开关带上主模型备援链)。主模型都没配或自定模型未配时返回 null。
 */
fun deskModel(
    context: Context,
    session: ModelSession = ModelSession.fresh(),
    mainOverride: ModelChoice? = null,
    mainEffort: String? = null,
): ChatModel? {
    val selections = VoiceModelEnvironment.get(context).catalog.state.value.selections
    val store = ProviderStore.get(context)
    return resolveDeskModel(store, selections, session, mainOverride, mainEffort)
}

internal fun resolveDeskModel(
    store: ProviderStore,
    selections: VoiceSelections,
    session: ModelSession = ModelSession.fresh(),
    mainOverride: ModelChoice? = null,
    mainEffort: String? = null,
): ChatModel? {
    val models = resolveDeskModelList(store, selections, session, mainOverride, mainEffort)
    return when {
        models.isEmpty() -> null
        models.size == 1 -> models.first()
        else -> FallbackChatModel(models)
    }
}

internal fun resolveDeskModelList(
    store: ProviderStore,
    selections: VoiceSelections,
    session: ModelSession = ModelSession.fresh(),
    mainOverride: ModelChoice? = null,
    mainEffort: String? = null,
): List<ChatModel> {
    val useChain = selections.thinkUseFallbackChain
    return when (selections.think) {
        ThinkModel.Own -> {
            val primaryId = selections.thinkOwnConfigId ?: return emptyList()
            val primary = store.modelForRoleConfig(ModelRole.Main, primaryId, session) ?: return emptyList()
            if (!useChain) return listOf(primary)
            val backups = selections.thinkOwnFallbacks
                .asSequence()
                .filter { it != primaryId }
                .distinct()
                .mapNotNull { store.modelForRoleConfig(ModelRole.Main, it, session) }
                .toList()
            listOf(primary) + backups
        }
        ThinkModel.Main -> {
            val primary = store.modelFor(ModelRole.Main, session, mainOverride, mainEffort) ?: return emptyList()
            if (!useChain) return listOf(primary)
            listOf(primary) + store.fallbackChain(ModelRole.Main, session, mainOverride, mainEffort).first
        }
        ThinkModel.Light -> {
            val light = store.modelFor(ModelRole.Light, session, mainOverride, mainEffort)
            if (light != null) {
                if (!useChain) return listOf(light)
                listOf(light) + store.fallbackChain(ModelRole.Light, session, mainOverride, mainEffort).first
            } else {
                val main = store.modelFor(ModelRole.Main, session, mainOverride, mainEffort) ?: return emptyList()
                if (!useChain) return listOf(main)
                listOf(main) + store.fallbackChain(ModelRole.Main, session, mainOverride, mainEffort).first
            }
        }
    }
}
