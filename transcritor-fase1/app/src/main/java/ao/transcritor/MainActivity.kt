package ao.transcritor

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.*
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.StorageService
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MainActivity : Activity() {
    private var model: Model? = null
    private var worker: Thread? = null
    @Volatile private var recording = false
    @Volatile private var paused = false
    @Volatile private var full = ""
    private lateinit var status: TextView
    private lateinit var editor: EditText
    private lateinit var record: Button
    private lateinit var pause: Button
    private val saved by lazy { File(filesDir, "ultima.txt") }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 72, 48, 48)
            setBackgroundColor(Color.parseColor("#EEF1F6"))
        }
        status = TextView(this).apply { text = "A preparar o modelo de voz…"; textSize = 18f }
        editor = EditText(this).apply {
            hint = "A tua ideia aparece aqui"
            textSize = 20f
            gravity = Gravity.TOP
            setText(if (saved.exists()) saved.readText() else "")
        }
        record = button("Tocar para falar") { if (recording) stop() else start() }
        record.isEnabled = false
        pause = button("Pausar") {
            paused = !paused
            pause.text = if (paused) "Continuar" else "Pausar"
        }
        pause.isEnabled = false
        val copy = button("Copiar texto") {
            getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("Transcrição", editor.text))
            status.text = "Texto copiado"
        }
        root.addView(status)
        root.addView(editor, LinearLayout.LayoutParams(-1, 0, 1f))
        listOf(record, pause, copy).forEach { root.addView(it, -1, -2) }
        setContentView(root)

        StorageService.unpack(this, "model-pt", "model",
            { m -> model = m; record.isEnabled = true; status.text = "Pronto, funciona sem internet" },
            { e -> status.text = "Falha no modelo: ${e.message}" })
    }

    private fun button(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        setOnClickListener { action() }
    }

    private fun start() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        val m = model ?: return
        full = editor.text.toString()
        recording = true
        paused = false
        editor.isEnabled = false
        pause.isEnabled = true
        record.text = "Terminar"
        status.text = "A ouvir…"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        worker = Thread { listen(m) }.also { it.start() }
    }

    private fun listen(m: Model) {
        try {
            val rate = 16000
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 32000))
            val wav = RandomAccessFile(File(getExternalFilesDir(null), "ideia-${System.currentTimeMillis()}.wav"), "rw")
            val rec = Recognizer(m, rate.toFloat())
            val buffer = ByteArray(6400)
            var bytes = 0
            try {
                wav.write(header(0x7FFFF000))
                mic.startRecording()
                while (recording) {
                    val n = mic.read(buffer, 0, buffer.size)
                    if (n < 0) error("microfone indisponível")
                    if (paused) continue
                    wav.write(buffer, 0, n)
                    bytes += n
                    if (rec.acceptWaveForm(buffer, n)) add(rec.result) else {
                        val partial = JSONObject(rec.partialResult).optString("partial")
                        runOnUiThread { if (recording) editor.setText("$full $partial".trim()) }
                    }
                }
                add(rec.finalResult)
            } finally {
                wav.seek(0)
                wav.write(header(bytes))
                wav.close()
                rec.close()
                mic.release()
            }
        } catch (e: Exception) {
            runOnUiThread { stop(); status.text = "Erro na gravação: ${e.message}" }
        }
    }

    private fun add(json: String) {
        val text = JSONObject(json).optString("text")
        if (text.isBlank()) return
        full = "$full $text".trim()
        saved.writeText(full)
    }

    private fun header(size: Int) = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt(36 + size); put("WAVEfmt ".toByteArray())
        putInt(16); putShort(1); putShort(1); putInt(16000); putInt(32000)
        putShort(2); putShort(16); put("data".toByteArray()); putInt(size)
    }.array()

    private fun stop() {
        if (worker == null) return
        recording = false
        worker?.join()
        worker = null
        editor.setText(full)
        editor.isEnabled = true
        pause.isEnabled = false
        pause.text = "Pausar"
        record.text = "Tocar para falar"
        status.text = "Revê e copia"
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onStop() {
        stop()
        saved.writeText(editor.text.toString())
        super.onStop()
    }

    override fun onDestroy() {
        model?.close()
        super.onDestroy()
    }
}
