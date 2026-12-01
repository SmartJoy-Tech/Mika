package com.wangzan101.mika.assist

import android.service.voice.VoiceInteractionService

/**
 * 让 Mika 能被选成安卓的默认数字助理(系统设置 › 默认应用 › 数字助理)。选上以后系统一直绑着它;用户长按电源键 / 主屏幕键、
 * 从底角上滑时,系统按 `res/xml/voice_interaction.xml` 开一次会话([MikaVoiceSessionService]),这里没有别的事要做。
 * 清单里登记的全名不能改(系统设置里存着它)。
 */
class MikaVoiceInteractionService : VoiceInteractionService()
