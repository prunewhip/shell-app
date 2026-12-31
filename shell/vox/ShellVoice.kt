package scouterkit.ssh

import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig

// Shell's natural voice (Supertonic 3), for Mouth.java, which finds these by name: the speech engine came with Vox.
object ShellVoice {
    private var tts: OfflineTts? = null

    // How many samples a second it makes. Throws when the files are not right.
    @JvmStatic
    @Synchronized
    fun load(dir: String, threads: Int): Int {
        val t = tts ?: OfflineTts(null, OfflineTtsConfig(model = OfflineTtsModelConfig(
            supertonic = OfflineTtsSupertonicModelConfig(durationPredictor = "$dir/duration_predictor.int8.onnx",
                textEncoder = "$dir/text_encoder.int8.onnx", vectorEstimator = "$dir/vector_estimator.int8.onnx",
                vocoder = "$dir/vocoder.int8.onnx", ttsJson = "$dir/tts.json", unicodeIndexer = "$dir/unicode_indexer.bin",
                voiceStyle = "$dir/voice.bin"),
            numThreads = threads, provider = "cpu"))).also { tts = it }
        return t.sampleRate()
    }

    @JvmStatic
    @Synchronized
    fun say(text: String, voice: Int, speed: Float, steps: Int): FloatArray =
        tts?.generateWithConfig(text, GenerationConfig(sid = voice, speed = speed, numSteps = steps, silenceScale = 0.2f,
            extra = mapOf("lang" to "en")))?.samples ?: FloatArray(0)

    @JvmStatic
    @Synchronized
    fun free() {
        tts?.release()
        tts = null
    }
}
