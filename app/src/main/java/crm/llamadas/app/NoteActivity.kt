package crm.llamadas.app

import android.app.NotificationManager
import android.content.Intent
import android.os.Bundle
import android.provider.CallLog
import android.speech.RecognizerIntent
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Pantalla que aparece al colgar: dictar por voz un resumen de la llamada. */
class NoteActivity : AppCompatActivity() {

    private lateinit var text: EditText
    private var date = 0L

    private val speech = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        val said = res.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull() ?: return@registerForActivityResult
        val cur = text.text.toString().trim()
        text.setText(if (cur.isEmpty()) said.replaceFirstChar { it.uppercase() } else "$cur. $said")
        text.setSelection(text.text.length)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setFinishOnTouchOutside(false)
        date = intent.getLongExtra(EXTRA_DATE, 0L)
        getSystemService(NotificationManager::class.java).cancel(date.toInt())

        val pad = (16 * resources.displayMetrics.density).toInt()
        val kind = when (intent.getIntExtra(EXTRA_TYPE, 0)) {
            CallLog.Calls.OUTGOING_TYPE -> "saliente"
            CallLog.Calls.INCOMING_TYPE -> "entrante"
            CallLog.Calls.MISSED_TYPE -> "perdida"
            else -> ""
        }
        val dur = intent.getLongExtra(EXTRA_DURATION, 0)
        val time = Instant.ofEpochMilli(date).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("dd/MM HH:mm"))

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad, pad, pad) }
        root.addView(TextView(this).apply {
            text = "Resumen de la llamada"
            textSize = 20f
        })
        root.addView(TextView(this).apply {
            text = "${intent.getStringExtra(EXTRA_NAME)} · $kind · $time · ${dur / 60}:${"%02d".format(dur % 60)}"
            setPadding(0, pad / 3, 0, pad / 2)
        })
        text = EditText(this).apply {
            hint = "Pulsa «Dictar» y habla, o escribe aquí"
            minLines = 4
            setText(NotesStore(this@NoteActivity).get(date).orEmpty())
        }
        root.addView(text, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun btn(label: String, onClick: () -> Unit) = Button(this).apply {
            text = label
            setOnClickListener { onClick() }
        }.also { buttons.addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
        btn("🎤 Dictar") { dictate() }
        btn("Guardar") {
            val t = text.text.toString().trim()
            if (t.isNotEmpty()) {
                NotesStore(this).put(date, t)
                Toast.makeText(this, "Resumen guardado. Irá en la Descripción del Excel.", Toast.LENGTH_SHORT).show()
            }
            finish()
        }
        btn("Ahora no") { finish() }
        root.addView(buttons)
        setContentView(root)

        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_DICTATE_NOW, false)) dictate()
    }

    private fun dictate() {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-ES")
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Resumen de la llamada")
        }
        try {
            speech.launch(i)
        } catch (_: Exception) {
            Toast.makeText(this, "No hay reconocimiento de voz instalado. Usa el micrófono del teclado.", Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        const val EXTRA_DATE = "date"
        const val EXTRA_NAME = "name"
        const val EXTRA_NUMBER = "number"
        const val EXTRA_DURATION = "duration"
        const val EXTRA_TYPE = "type"
        const val EXTRA_DICTATE_NOW = "dictateNow"
    }
}
