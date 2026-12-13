package com.sailens.shell.device

import android.content.Context
import com.sailens.guidance.model.common.DirectionBias
import com.sailens.guidance.model.common.EventPriority
import com.sailens.guidance.model.scene.SceneEvent
import com.sailens.shell.R
import java.util.IllegalFormatException

/**
 * 把 [com.sailens.guidance.model.scene.SceneEvent] 渲染成一句要播报的话。
 *
 * 自带语音、读屏、状态卡片和重播共用正文。只有自带语音对紧急或近距障碍物加速。
 * 示警不指明哪个目标近。同一区域选出的主目标不一定是最近的那个。
 */
class SceneEventTextResolver internal constructor(
    private val string: (Int, Array<out Any>) -> String,
) {
    constructor(context: Context) : this({ id, args ->
        if (args.isEmpty()) context.getString(id) else context.getString(id, *args)
    })

    fun resolve(event: SceneEventText): String {
        val base = resolveBaseMessage(event.messageKey, event.messageParams, event.isObstacleWarning)
        return event.directionHint?.let { bias ->
            string(bias.templateResId(), arrayOf(base))
        } ?: base
    }

    private fun resolveBaseMessage(
        messageKey: String,
        messageParams: Map<String, String>,
        warning: Boolean,
    ): String {
        // 编译期映射，而不是按名字 getIdentifier：后者对 release 的资源压缩不可见，文案会被
        // 整批剥掉（见 SceneEventStrings）。
        // 兜底成 key 本身而不是空串：真出现缺失文案时，用户至少听得出"有个提示没翻译"，
        // 而不是静默丢掉一条可能关乎安全的提示。SceneEventStringsTest 保证这条兜底走不到。
        val resId = SceneEventStrings.resourceFor(messageKey, warning) ?: return messageKey
        if (messageParams.isEmpty()) return string(resId, emptyArray())

        val args = messageParams.toSortedMap().values.toTypedArray()
        return try {
            string(resId, args)
        } catch (_: IllegalFormatException) {
            string(resId, emptyArray())
        }
    }

    private fun DirectionBias.templateResId(): Int = when (this) {
        DirectionBias.LEFT -> R.string.event_modifier_bias_left
        DirectionBias.RIGHT -> R.string.event_modifier_bias_right
    }
}

/**
 * [SceneEventTextResolver] 需要的最小输入。
 *
 * 不直接吃 `SceneEvent` 是为了让 UI 侧也能复用同一套拼装逻辑渲染"最新提示"卡片，
 * 而不必在没有真实事件时伪造一个。
 */
data class SceneEventText(
    val messageKey: String,
    val messageParams: Map<String, String> = emptyMap(),
    val isNear: Boolean = false,
    val directionHint: DirectionBias? = null,
    val priority: EventPriority? = null,
) {
    internal val minimumSpeechRate: Float?
        get() = if (isObstacleWarning) 1.65f else null

    internal val isObstacleWarning: Boolean
        get() = (isNear || priority == EventPriority.CRITICAL) && SceneEventStrings.isObstacle(messageKey)
}

fun SceneEvent.toSceneEventText(): SceneEventText = SceneEventText(
    messageKey = messageKey,
    messageParams = messageParams,
    isNear = isNear,
    directionHint = directionHint,
    priority = priority,
)
