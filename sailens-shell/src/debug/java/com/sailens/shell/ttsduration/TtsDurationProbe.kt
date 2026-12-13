package com.sailens.shell.ttsduration

import android.content.Context
import android.content.res.Configuration
import android.media.AudioAttributes
import android.os.Build
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.sailens.guidance.model.scene.SceneEventMessageKeys
import com.sailens.shell.device.GuidanceNotice
import com.sailens.shell.device.GuidanceNoticeText
import com.sailens.shell.device.SceneEventText
import com.sailens.shell.device.SceneEventTextResolver
import com.sailens.shell.device.SceneEventStrings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.random.Random

/**
 * How long each Guidance sentence takes to say: the speaker model's
 * durations and the time budget of every prompt rest on this table.
 *
 * Every Guidance message, with and without the obstacle warning where applicable, plus the status
 * notices, is spoken through an engine of its own -- configured as SpeechManager configures its
 * engine (accessibility usage, speech content, the user's speech rate) -- and timed from the
 * engine's own `onStart` to `onDone`, on the engine's thread. Each sentence is spoken [repetitions]
 * times; the table keeps every duration so the spread is visible.
 *
 * A measuring tool, nothing more: it never touches the shared SpeechManager.
 */
internal class TtsDurationProbe(private val context: Context) {

    data class Sentence(val key: String, val variant: String, val text: String, val minimumSpeechRate: Float? = null) {
        fun rateFor(userRate: Float): Float = minimumSpeechRate?.coerceAtLeast(userRate) ?: userRate
    }

    data class Trial(val round: Int, val order: Int, val requestedAtNs: Long, val startNs: Long?, val endNs: Long?)

    data class Measurement(
        val sentence: Sentence,
        val trials: List<Trial>,
    ) {
        val durationsMs = trials.mapNotNull { t ->
            if (t.endNs != null && t.startNs != null) (t.endNs - t.startNs) / 1e6 else null
        }
        val startLatenciesMs = trials.mapNotNull { t -> t.startNs?.let { (it - t.requestedAtNs) / 1e6 } }
        val failures = trials.size - durationsMs.size
    }

    class Report(
        val locale: Locale,
        val engine: String?,
        val speechRate: Float,
        val measurements: List<Measurement>,
        val problem: String?,
        val voice: String? = null,
        val voiceLocale: String? = null,
    )

    fun sentences(locale: Locale, set: DurationSet): List<Sentence> {
        val localized = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(locale) })
        val resolver = SceneEventTextResolver(localized)
        if (set != DurationSet.GUIDANCE) {
            return ObstacleSpeechComparison.sentences(locale, resolver, quick = set == DurationSet.QUICK)
        }
        val notices = GuidanceNoticeText(localized)
        return buildList {
            for (key in SceneEventMessageKeys.all) {
                add(Sentence(key, "plain", resolver.resolve(SceneEventText(key))))
                if (SceneEventStrings.isObstacle(key)) {
                    val warning = SceneEventText(key, isNear = true)
                    add(Sentence(key, "critical_or_near", resolver.resolve(warning), warning.minimumSpeechRate))
                }
            }
            for (notice in GuidanceNotice.entries) add(Sentence("notice_${notice.name.lowercase()}", "notice", notices.resolve(notice)))
        }
    }

    suspend fun measure(
        locale: Locale,
        set: DurationSet,
        speechRate: Float,
        repetitions: Int,
        onProgress: (done: Int, total: Int) -> Unit,
    ): Report {
        val sentences = sentences(locale, set)
        val starts = ConcurrentHashMap<String, Long>()
        val ends = ConcurrentHashMap<String, CompletableDeferred<Long?>>()
        val listener = object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String) {
                starts[utteranceId] = SystemClock.elapsedRealtimeNanos()
            }

            override fun onDone(utteranceId: String) {
                ends[utteranceId]?.complete(SystemClock.elapsedRealtimeNanos())
            }

            override fun onStop(utteranceId: String, interrupted: Boolean) {
                ends[utteranceId]?.complete(null)
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String) {
                ends[utteranceId]?.complete(null)
            }

            override fun onError(utteranceId: String, errorCode: Int) {
                ends[utteranceId]?.complete(null)
            }
        }
        val engine = start() ?: return Report(locale, null, speechRate, emptyList(), "the TTS engine did not start")
        try {
            if (engine.setLanguage(locale) < TextToSpeech.LANG_AVAILABLE) {
                return Report(locale, engine.defaultEngine, speechRate, emptyList(), "the engine has no voice for ${locale.toLanguageTag()}")
            }
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            if (engine.setSpeechRate(speechRate) == TextToSpeech.ERROR) {
                return Report(locale, engine.defaultEngine, speechRate, emptyList(), "could not set the speech rate")
            }
            val voice = engine.voice
            engine.setOnUtteranceProgressListener(listener)

            val total = sentences.size * repetitions
            var done = 0
            val results = List(sentences.size) { mutableListOf<Trial>() }
            repeat(repetitions) { rep ->
                val order = sentences.indices.shuffled(Random(rep))
                for ((position, index) in order.withIndex()) {
                    val sentence = sentences[index]
                    if (engine.setSpeechRate(sentence.rateFor(speechRate)) == TextToSpeech.ERROR) {
                        return Report(locale, engine.defaultEngine, speechRate, emptyList(), "could not set the sentence rate")
                    }
                    val id = "tts_duration_${index}_$rep"
                    val end = CompletableDeferred<Long?>().also { ends[id] = it }
                    val requestedAt = SystemClock.elapsedRealtimeNanos()
                    val endAt = if (engine.speak(sentence.text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.ERROR) {
                        null
                    } else {
                        withTimeoutOrNull(SENTENCE_TIMEOUT_MS) { end.await() }
                    }
                    ends.remove(id)
                    results[index].add(Trial(rep + 1, position + 1, requestedAt, starts.remove(id), endAt))
                    onProgress(++done, total)
                }
            }
            val measurements = sentences.mapIndexed { index, sentence -> Measurement(sentence, results[index]) }
            return Report(locale, engine.defaultEngine, speechRate, measurements, null, voice?.name, voice?.locale?.toLanguageTag())
        } finally {
            engine.stop()
            engine.shutdown()
        }
    }

    private suspend fun start(): TextToSpeech? = suspendCancellableCoroutine { continuation ->
        var engine: TextToSpeech? = null
        engine = TextToSpeech(context.applicationContext) { status ->
            if (continuation.isActive) continuation.resume(engine.takeIf { status == TextToSpeech.SUCCESS })
        }
        continuation.invokeOnCancellation { engine.shutdown() }
    }

    companion object {
        const val SENTENCE_TIMEOUT_MS: Long = 15_000

        /** Engine callbacks only. Compare by locale, voice, rate and actual sentence, not the key alone. */
        fun markdown(report: Report, wallTime: String, includeTrials: Boolean = true): String = buildString {
            appendLine("## TTS durations, ${report.locale.toLanguageTag()}")
            appendLine()
            appendLine("- measured $wallTime on ${Build.MANUFACTURER} ${Build.MODEL} (SDK ${Build.VERSION.SDK_INT})")
            appendLine("- engine `${report.engine ?: "?"}`, speech rate ${String.format(Locale.ROOT, "%.2f", report.speechRate)}")
            appendLine("- voice `${report.voice ?: "?"}`, voice locale ${report.voiceLocale ?: "?"}")
            if (report.measurements.any { it.sentence.variant.startsWith("C") }) {
                appendLine("- obstacle variants: C = current (常 = plain, 警 = critical or near), O = control (原 = plain, 近 = near)")
                appendLine("- identical controls share the current sentence ID")
            }
            appendLine("- duration = engine `onStart` to `onDone`, on the engine thread; latency = `speak()` to `onStart`")
            report.problem?.let { appendLine("- **not measured: $it**") }
            appendLine()
            appendLine("| key | variant | text | duration ms (each) | median | latency ms (each) | median | failed | rate |")
            appendLine("|---|---|---|---|---|---|---|---|---|")
            for (m in report.measurements) {
                appendLine(
                    "| `${m.sentence.key}` | ${m.sentence.variant} | ${m.sentence.text} | ${each(m.durationsMs)} | " +
                        "${median(m.durationsMs)} | ${each(m.startLatenciesMs)} | ${median(m.startLatenciesMs)} | ${m.failures} | ${m.sentence.rateFor(report.speechRate)} |",
                )
            }
            if (!includeTrials) return@buildString
            appendLine()
            appendLine("Elapsed realtime (ns). Missing callbacks are marked with a dash.")
            appendLine()
            appendLine("| round | order | key | variant | requested | start | done |")
            appendLine("|---|---|---|---|---|---|---|")
            for (m in report.measurements) for (t in m.trials) {
                appendLine(
                    "| ${t.round} | ${t.order} | ${m.sentence.key} | ${m.sentence.variant} | " +
                        "${t.requestedAtNs} | ${t.startNs ?: "-"} | ${t.endNs ?: "-"} |",
                )
            }
        }

        private fun each(values: List<Double>): String =
            values.joinToString(" / ") { String.format(Locale.ROOT, "%.1f", it) }

        private fun median(values: List<Double>): String {
            if (values.isEmpty()) return "-"
            val sorted = values.sorted()
            return String.format(Locale.ROOT, "%.1f", (sorted[(sorted.size - 1) / 2] + sorted[sorted.size / 2]) / 2)
        }
    }
}
