package crm.llamadas.app

import android.Manifest
import android.app.DatePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.CallLog
import android.provider.OpenableColumns
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import crm.llamadas.core.ActivityBuilder
import crm.llamadas.core.CallRecord
import crm.llamadas.core.CallType
import crm.llamadas.core.Contact
import crm.llamadas.core.ContactMatcher
import crm.llamadas.core.ContactsParser
import crm.llamadas.core.CsvReader
import crm.llamadas.core.DynamicsPhoneCallSheet
import crm.llamadas.core.PhoneCallActivity
import crm.llamadas.core.WhatsAppChatParser
import crm.llamadas.core.XlsxReader
import crm.llamadas.core.XlsxWriter
import java.io.ByteArrayInputStream
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.zip.ZipInputStream

class MainActivity : AppCompatActivity() {

    private val prefs by lazy { getSharedPreferences("config", MODE_PRIVATE) }
    private val contactsFile by lazy { File(filesDir, "contactos.bin") }
    private val contactsNameFile by lazy { File(filesDir, "contactos.nombre") }

    private var contacts: List<Contact> = emptyList()
    private var matcher = ContactMatcher(emptyList())
    private val whatsAppActivities = mutableListOf<PhoneCallActivity>()
    private var lastGenerated: List<PhoneCallActivity> = emptyList()

    private lateinit var contactsInfo: TextView
    private lateinit var sinceButton: Button
    private lateinit var waInfo: TextView
    private lateinit var output: TextView
    private lateinit var cbIn: CheckBox
    private lateinit var cbOut: CheckBox
    private lateinit var cbMissed: CheckBox
    private lateinit var authorField: EditText

    private var since: LocalDate = LocalDate.now().minusDays(7)
    /** Momento exacto de la última exportación: se usa como inicio mientras no se elija otra fecha. */
    private var sinceExact: Long? = null
    private val dayFmt = DateTimeFormatter.ofPattern("dd/MM/yyyy")

    private val pickContacts = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { importContacts(it) }
    }
    private val pickChat = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { importWhatsAppChat(it) }
    }
    private val requestCallLog = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) generate() else toast("Sin permiso para leer el registro de llamadas")
    }
    private val syncUi by lazy { ContactSyncUi(this) { contacts } }
    private val requestContacts = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.all { it }) syncUi.start() else toast("Sin permiso para leer y modificar los contactos")
    }
    private val saveExcel = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    ) { uri -> uri?.let { saveTo(it) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        prefs.getLong("lastExport", 0L).takeIf { it > 0 }?.let {
            since = Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate()
            sinceExact = it
        }
        updateSince()
        loadSavedContacts()
        handleShareIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    // ---------- Interfaz ----------

    private fun buildUi() {
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun title(t: String) = TextView(this).apply {
            text = t
            textSize = 18f
            setPadding(0, pad, 0, pad / 3)
        }.also { root.addView(it) }
        fun button(t: String, onClick: () -> Unit) = Button(this).apply {
            text = t
            setOnClickListener { onClick() }
        }.also { root.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)) }

        title("1. Contactos de Dynamics")
        contactsInfo = TextView(this).also { root.addView(it) }
        button("Importar Excel de contactos") {
            pickContacts.launch(arrayOf(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                "text/csv", "text/comma-separated-values", "application/vnd.ms-excel", "*/*"
            ))
        }

        title("2. Llamadas")
        sinceButton = button("Desde…") { pickSince() }
        cbOut = CheckBox(this).apply { text = "Salientes"; isChecked = true }.also { root.addView(it) }
        cbIn = CheckBox(this).apply { text = "Entrantes"; isChecked = true }.also { root.addView(it) }
        cbMissed = CheckBox(this).apply { text = "Perdidas y rechazadas"; isChecked = true }.also { root.addView(it) }

        title("3. WhatsApp (opcional)")
        waInfo = TextView(this).apply {
            text = "En WhatsApp: abre el chat › Más › Exportar chat › Sin archivos › compártelo con Llamadas CRM, o guárdalo y elígelo aquí."
        }.also { root.addView(it) }
        button("Añadir chat exportado (.txt o .zip)") { pickChat.launch(arrayOf("text/plain", "application/zip", "*/*")) }

        title("4. Excel para Dynamics")
        authorField = EditText(this).apply {
            hint = "Autor (tu nombre en Dynamics)"
            setText(prefs.getString("autor", ""))
            setSingleLine()
        }.also { root.addView(it) }
        button("Generar Excel de actividades") { generateWithPermission() }
        button("Compartir último Excel") { shareLast() }
        output = TextView(this).apply { setTextIsSelectable(true) }.also { root.addView(it) }

        title("5. Agenda del teléfono")
        TextView(this).apply {
            text = "Compara los contactos del CRM con los del teléfono. Donde no coincidan manda el CRM " +
                "(nombre, empresa, cargo) y se añaden los teléfonos y correos que falten. No se borra nada " +
                "y antes de cambiar se guarda una copia."
        }.also { root.addView(it) }
        button("Comparar con la agenda y actualizar") {
            requestContacts.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS))
        }

        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun pickSince() {
        DatePickerDialog(this, { _, y, m, d ->
            since = LocalDate.of(y, m + 1, d)
            sinceExact = null
            updateSince()
        }, since.year, since.monthValue - 1, since.dayOfMonth).show()
    }

    private fun updateSince() {
        val exact = sinceExact
        sinceButton.text = if (exact != null) {
            val t = LocalDateTime.ofInstant(Instant.ofEpochMilli(exact), ZoneId.systemDefault())
            "Desde la última exportación (${t.format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"))})"
        } else {
            "Desde el ${since.format(dayFmt)} (tocar para cambiar)"
        }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    // ---------- Contactos ----------

    private fun displayName(uri: Uri): String =
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: uri.lastPathSegment.orEmpty()

    private fun importContacts(uri: Uri) {
        val name = displayName(uri)
        val bytes = runCatching { contentResolver.openInputStream(uri)!!.use { it.readBytes() } }.getOrElse {
            toast("No se pudo abrir el archivo: ${it.message}"); return
        }
        if (parseContacts(bytes, name, showResult = true)) {
            contactsFile.writeBytes(bytes)
            contactsNameFile.writeText(name)
        }
    }

    private fun loadSavedContacts() {
        if (contactsFile.exists()) {
            parseContacts(contactsFile.readBytes(), contactsNameFile.takeIf { it.exists() }?.readText() ?: "contactos.xlsx", false)
        } else {
            contactsInfo.text = "Todavía no hay contactos. Exporta la vista de contactos de Dynamics a Excel e impórtala."
        }
    }

    private fun parseContacts(bytes: ByteArray, name: String, showResult: Boolean): Boolean {
        return try {
            val isZip = bytes.size > 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
            val rows = if (isZip) XlsxReader.read(ByteArrayInputStream(bytes)) else CsvReader.read(ByteArrayInputStream(bytes))
            val result = ContactsParser.parse(rows)
            contacts = result.contacts
            matcher = ContactMatcher(contacts)
            contactsInfo.text = "${contacts.size} contactos con teléfono (${matcher.phoneCount} números) de \"$name\".\n" +
                "Columnas de teléfono: ${result.phoneColumns.joinToString(", ")}.\n" +
                "Columna de nombre: ${result.nameColumn ?: "Nombre + Apellidos"}."
            if (showResult) toast("${contacts.size} contactos importados")
            true
        } catch (e: Exception) {
            if (showResult) {
                AlertDialog.Builder(this).setTitle("No se pudo leer el Excel")
                    .setMessage(e.message ?: e.toString()).setPositiveButton("Aceptar", null).show()
            }
            false
        }
    }

    // ---------- WhatsApp ----------

    private fun handleShareIntent(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val uri: Uri? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        if (uri != null) {
            importWhatsAppChat(uri, intent.getStringExtra(Intent.EXTRA_SUBJECT))
        } else {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let {
                importWhatsAppText(it, intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: "")
            }
        }
    }

    private fun importWhatsAppChat(uri: Uri, subject: String? = null) {
        val name = subject ?: displayName(uri)
        val bytes = runCatching { contentResolver.openInputStream(uri)!!.use { it.readBytes() } }.getOrElse {
            toast("No se pudo abrir el chat: ${it.message}"); return
        }
        var text: String? = null
        var innerName = name
        if (bytes.size > 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.name.endsWith(".txt", ignoreCase = true)) {
                        text = zip.readBytes().toString(Charsets.UTF_8)
                        if (!e.name.startsWith("_chat")) innerName = e.name
                        break
                    }
                }
            }
        } else {
            text = bytes.toString(Charsets.UTF_8)
        }
        val t = text ?: run { toast("No encuentro el texto del chat en el archivo"); return }
        importWhatsAppText(t, innerName.ifEmpty { name })
    }

    private fun importWhatsAppText(text: String, fileName: String) {
        if (contacts.isEmpty()) { toast("Importa primero el Excel de contactos"); return }
        val messages = WhatsAppChatParser.parse(text)
        if (messages.isEmpty()) { toast("No he reconocido mensajes en ese chat"); return }
        val chatName = WhatsAppChatParser.nameFromFileName(fileName)
        val senders = messages.map { it.sender }.distinct()
        val candidates = listOfNotNull(chatName) + senders
        val found = WhatsAppChatParser.findContact(candidates, contacts, matcher)
        if (found != null) {
            val sender = senders.firstOrNull { matcher.find(it) == found || it.equals(found.fullName, true) }
                ?: WhatsAppChatParser.guessContactSender(messages, chatName) ?: senders.first()
            addWhatsApp(messages, found, sender)
        } else {
            askContactFor(messages, senders, chatName)
        }
    }

    private fun askContactFor(messages: List<WhatsAppChatParser.Message>, senders: List<String>, chatName: String?) {
        val sorted = contacts.sortedBy { it.fullName.lowercase() }
        AlertDialog.Builder(this)
            .setTitle("¿Qué contacto es \"${chatName ?: senders.joinToString(" / ")}\"?")
            .setItems(sorted.map { it.fullName + (it.company?.let { c -> " · $c" } ?: "") }.toTypedArray()) { _, i ->
                val contact = sorted[i]
                if (senders.size <= 1) {
                    addWhatsApp(messages, contact, senders.firstOrNull() ?: "")
                } else {
                    AlertDialog.Builder(this).setTitle("¿Cuál es ${contact.fullName} en el chat?")
                        .setItems(senders.toTypedArray()) { _, j -> addWhatsApp(messages, contact, senders[j]) }
                        .show()
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun addWhatsApp(messages: List<WhatsAppChatParser.Message>, contact: Contact, sender: String) {
        val sinceTime = sinceExact?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), ZoneId.systemDefault()) }
            ?: since.atStartOfDay()
        val acts = WhatsAppChatParser.toActivities(messages.filter { !it.time.isBefore(sinceTime) }, contact, sender)
        whatsAppActivities.removeAll { it.contact == contact && acts.any { a -> a.start.toLocalDate() == it.start.toLocalDate() } }
        whatsAppActivities.addAll(acts)
        waInfo.text = "Chats de WhatsApp añadidos: ${whatsAppActivities.size} días de conversación " +
            "(${whatsAppActivities.map { it.regarding }.distinct().joinToString(", ")}). Se incluirán en el próximo Excel."
        toast("${acts.size} días de conversación con ${contact.fullName} desde el ${since.format(dayFmt)}")
    }

    // ---------- Registro de llamadas y Excel ----------

    private fun generateWithPermission() {
        if (contacts.isEmpty()) { toast("Importa primero el Excel de contactos"); return }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED) {
            generate()
        } else {
            requestCallLog.launch(Manifest.permission.READ_CALL_LOG)
        }
    }

    private fun readCalls(): List<CallRecord> {
        val zone = ZoneId.systemDefault()
        val from = sinceExact ?: since.atStartOfDay(zone).toInstant().toEpochMilli()
        val cols = arrayOf(
            CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION,
            CallLog.Calls.PHONE_ACCOUNT_COMPONENT_NAME,
        )
        val out = ArrayList<CallRecord>()
        contentResolver.query(
            CallLog.Calls.CONTENT_URI, cols, "${CallLog.Calls.DATE} >= ?", arrayOf(from.toString()),
            "${CallLog.Calls.DATE} ASC"
        )?.use { c ->
            while (c.moveToNext()) {
                val number = c.getString(0) ?: continue
                val type = when (c.getInt(1)) {
                    CallLog.Calls.INCOMING_TYPE, CallLog.Calls.ANSWERED_EXTERNALLY_TYPE -> CallType.INCOMING
                    CallLog.Calls.OUTGOING_TYPE -> CallType.OUTGOING
                    CallLog.Calls.MISSED_TYPE, CallLog.Calls.VOICEMAIL_TYPE -> CallType.MISSED
                    CallLog.Calls.REJECTED_TYPE, CallLog.Calls.BLOCKED_TYPE -> CallType.REJECTED
                    else -> CallType.OTHER
                }
                val start = LocalDateTime.ofInstant(Instant.ofEpochMilli(c.getLong(2)), zone)
                // Desde Android 16.1, WhatsApp puede dejar sus llamadas en el registro del teléfono
                val component = c.getString(4).orEmpty()
                val source = if (component.contains("whatsapp", ignoreCase = true)) "WhatsApp" else "Teléfono"
                out.add(CallRecord(number, type, start, c.getLong(3), source))
            }
        }
        return out.filter {
            when (it.type) {
                CallType.OUTGOING -> cbOut.isChecked
                CallType.INCOMING, CallType.OTHER -> cbIn.isChecked
                CallType.MISSED, CallType.REJECTED -> cbMissed.isChecked
            }
        }
    }

    private fun generate() {
        val calls = try { readCalls() } catch (e: SecurityException) {
            toast("Sin permiso para leer el registro de llamadas"); return
        }
        val callActs = ActivityBuilder.build(calls, matcher)
        lastGenerated = (callActs + whatsAppActivities).sortedBy { it.start }
        if (lastGenerated.isEmpty()) {
            output.text = "Desde el ${since.format(dayFmt)} hay ${calls.size} llamadas, pero ninguna coincide con tus contactos."
            return
        }
        val f = DateTimeFormatter.ofPattern("dd/MM HH:mm")
        output.text = "${calls.size} llamadas revisadas, ${callActs.size} coinciden con contactos" +
            (if (whatsAppActivities.isNotEmpty()) " + ${whatsAppActivities.size} conversaciones de WhatsApp" else "") +
            ".\n\n" + lastGenerated.take(50).joinToString("\n") { "${it.start.format(f)}  ${it.subject}" } +
            (if (lastGenerated.size > 50) "\n…" else "")
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmm"))
        saveExcel.launch("actividades_llamadas_$stamp.xlsx")
    }

    private fun writeXlsx(out: java.io.OutputStream) {
        val author = authorField.text.toString().trim()
        prefs.edit().putString("autor", author).apply()
        XlsxWriter.write(out, "Mis llamadas de teléfono", DynamicsPhoneCallSheet.headers, DynamicsPhoneCallSheet.rows(lastGenerated, author))
    }

    private fun saveTo(uri: Uri) {
        try {
            contentResolver.openOutputStream(uri)!!.use { writeXlsx(it) }
            val now = System.currentTimeMillis()
            prefs.edit().putLong("lastExport", now).apply()
            whatsAppActivities.clear()
            waInfo.text = "Chats incluidos en el Excel guardado."
            AlertDialog.Builder(this)
                .setTitle("Excel guardado")
                .setMessage("${lastGenerated.size} actividades. La próxima vez se exportará desde este momento para no duplicar.")
                .setPositiveButton("Compartir") { _, _ -> shareLast() }
                .setNegativeButton("Cerrar", null)
                .show()
            since = LocalDate.now()
            sinceExact = now
            updateSince()
        } catch (e: Exception) {
            toast("Error al guardar: ${e.message}")
        }
    }

    private fun shareLast() {
        if (lastGenerated.isEmpty()) { toast("Genera primero el Excel"); return }
        val dir = File(cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "actividades_llamadas.xlsx")
        file.outputStream().use { writeXlsx(it) }
        val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Enviar Excel"))
    }
}
