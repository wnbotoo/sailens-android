package com.sailens.shell.guidance.screen

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class TouchGuardStringsTest {
    @Test
    fun bothLocalesUseTheCompleteInstructions() {
        for ((path, column) in listOf("values" to 1, "values-zh" to 2)) {
            val document = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(File("src/main/res/$path/strings.xml"))
            val entries = document.getElementsByTagName("string")
            val strings = (0 until entries.length).associate {
                val node = entries.item(it)
                node.attributes.getNamedItem("name").nodeValue to node.textContent
            }
            for (row in wording.trimIndent().lines()) {
                val fields = row.split('|')
                assertEquals("$path / ${fields.first()}", fields[column], strings[fields.first()])
            }
        }
    }

    private val wording = """
        guard_name|Touch guard|触控保护
        guard_description|Reduces accidental touches while holding your phone. The screen stays on and system gestures still work.|减少持机时的误触。屏幕仍亮着，系统手势仍可用。
        guard_limits|Guidance stops analyzing new images when the screen turns off or the app goes into the background. No cue does not mean the way ahead is safe.|熄屏或切到后台后，辅助不会继续分析新画面。没有提示不代表前方安全。
        guard_listen|Hear touch guard instructions|试听触控保护操作说明
        guard_instructions|While guidance is running, tap the top area to turn on touch guard. Then hold the bottom area to stop guidance, or hold the top area to turn off touch guard. Back also turns it off.|辅助运行时，轻点上方开启触控保护。开启后，按住下方停止辅助，按住上方解除触控保护。返回也能解除。
        guard_enter|Turn on touch guard|开启触控保护
        guard_on|Touch guard is on|触控保护已开启
        guard_still_on|Touch guard is still on|触控保护仍开启
        guard_awake|Screen stays on|屏幕仍亮着
        guard_hold_stop|Hold to stop guidance|按住停止辅助
        guard_hold_unlock|Hold to turn off touch guard|按住解除触控保护
        guard_back|Back also turns off touch guard without stopping guidance.|返回也可解除触控保护，辅助不会因此停止。
        btn_stop_guidance|Stop guidance|停止辅助
        guard_unlock|Turn off touch guard|解除触控保护
        guard_reader|Activate Stop guidance to stop now. Activate Turn off touch guard to return to the guidance screen.|选择“停止辅助”可直接停止。选择“解除触控保护”可回到辅助页。
        guard_off|Touch guard is off|触控保护已解除
        guard_stopped|Guidance stopped|辅助已停止
        guard_restart|Guidance stopped. To start again, use Start guidance in the middle of the screen.|辅助已停止。要重新开启，请使用屏幕中间的“开启辅助”。
        guard_practice|Practice touch guard|练习触控保护
        guard_practice_note|Practice gestures and haptics here. Guidance won’t start.|这里只练习手势和触感，不会启动辅助。
        guard_pair|Try both effects. Touch guard on feels stronger toward the end. Touch guard off fades out.|试试开启和解除的手感。开启时逐渐变强，解除时逐渐变弱。
        guard_confirm|Try the feedback for stopping guidance.|试试辅助停止后的确认触感。
        guard_no_feedback|An action may succeed without vibration. Stop moving and check the current state.|没有震动也可能已经完成操作。请先停下，确认当前状态。
        guard_unavailable|Haptic confirmation is currently unavailable on this device.|此设备当前无法提供操作确认触感。
        guard_checking|Checking the view. Prompts are still paused.|正在确认画面，提示仍暂停。
        guard_ground|Ground not recognized. Path prompts are paused. Obstacle alerts may still occur.|识别不到地面。路径提示已暂停，仍可能有障碍物提示。
        guard_voice|Voice unavailable. Check the system speech settings.|语音不可用。请检查系统语音设置。
        guard_revoked|Guidance stopped. Allow camera access, then start guidance again.|辅助已停止。请允许使用相机，再手动开启辅助。
        guard_failed|Analysis failed. Guidance stopped. Touch guard is off.|分析出错，辅助已停止。触控保护已解除。
        guard_camera_settings|Open app settings|打开应用权限设置
        guard_camera_settings_help|In system settings, open this app’s permissions and allow camera access.|请在系统设置中打开本应用的权限管理，允许使用相机。
        guard_practice_only|These vibrations are for practice. Touch guard feedback is off during guidance.|这里的触感仅供练习。辅助运行时，触控保护的操作回执已关闭。
        guard_practice_gesture_only|You can still practice these actions without vibration.|没有触感也可以练习这些操作。
        guard_practice_success|Practice actions recognized: %1${'$'}d|已识别练习操作 %1${'$'}d 次
        guard_idle_only|Practice is available only when guidance is idle.|仅在辅助待机时可练习。
    """
}
