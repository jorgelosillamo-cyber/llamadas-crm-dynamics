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
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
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
import crm.llamadas.core.DynamicsConversationSheet
import crm.llamadas.core.DynamicsPhoneCallSheet
import crm.llamadas.core.PhoneCallActivity
import crm.llamadas.core.WhatsAppChatParser
import crm.llamadas.core.XlsxReader
import crm.llamadas.core.TemplateXlsx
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

    companion object { const val MAX_CHATS = 30 }

    private val prefs by lazy { getSharedPreferences("config", MODE_PRIVATE) }
    private val store by lazy { CrmStore(this) }
    private val notes by lazy { NotesStore(this) }

    private var contacts: List<Contact> = emptyList()
    /** Contactos y clientes (empresas) juntos. */
    private var allCrm: List<Contact> = emptyList()
    private var matcher = ContactMatcher(emptyList())
    private val whatsAppActivities = mutableListOf<PhoneCallActivity>()
    private var lastGenerated: List<PhoneCallActivity> = emptyList()
    private var lastChats: List<PhoneCallActivity> = emptyList()

    private lateinit var contactsInfo: TextView
    private lateinit var companiesInfo: TextView
    private lateinit var afterCallSwitch: android.widget.CompoundButton
    private lateinit var askAlwaysCb: android.widget.CompoundButton
    private lateinit var afterCallInfo: TextView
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
        uri?.let { importCrm(CrmStore.Kind.CONTACTS, it) }
    }
    private val pickCompanies = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { importCrm(CrmStore.Kind.COMPANIES, it) }
    }
    private val requestAfterCall = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res[Manifest.permission.READ_PHONE_STATE] == true && res[Manifest.permission.READ_CALL_LOG] == true) {
            prefs.edit().putBoolean("preguntarTrasLlamada", true).apply()
            offerOverlay()
        } else {
            afterCallSwitch.isChecked = false
            toast("Sin permiso para saber cuándo termina una llamada")
        }
        updateAfterCallInfo()
    }
    private val pickChat = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) importChats(uris.map { it to null })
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
    ) { uri -> if (uri != null) saveTo(uri) else if (lastChats.isNotEmpty()) askSaveChats() }
    private val saveChatsExcel = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    ) { uri -> if (uri != null) saveChatsTo(uri) else if (lastGenerated.isNotEmpty()) finishExport() }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Logo en pantalla un momento al abrir la app
        val openedAt = System.currentTimeMillis()
        installSplashScreen().setKeepOnScreenCondition { System.currentTimeMillis() - openedAt < 700 }
        enableEdgeToEdge()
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

    override fun onResume() {
        super.onResume()
        if (::afterCallInfo.isInitialized) updateAfterCallInfo()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShareIntent(intent)
    }

    // ---------- Interfaz ----------

    private fun buildUi() {
        val ui = UiKit(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val header = ui.header()
        root.addView(header)
        fun checkbox(parent: LinearLayout, label: String) =
            com.google.android.material.checkbox.MaterialCheckBox(this).apply {
                text = label
                textSize = 15f
                isChecked = true
            }.also { parent.addView(it) }

        val excelTypes = arrayOf(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "text/csv", "text/comma-separated-values", "application/vnd.ms-excel", "*/*"
        )

        // 1. Contactos y clientes
        val s1 = ui.section(root, R.drawable.ic_people, "Paso 1", "Contactos y Clientes")
        contactsInfo = ui.text(s1)
        ui.button(s1, "Importar Contactos (personas)", R.drawable.ic_upload) { pickContacts.launch(excelTypes) }
        companiesInfo = ui.text(s1, topDp = 16)
        ui.button(s1, "Importar Clientes (empresas)", R.drawable.ic_upload, primary = false) { pickCompanies.launch(excelTypes) }

        // 2. Llamadas
        val s2 = ui.section(root, R.drawable.ic_call, "Paso 2", "Llamadas a incluir")
        sinceButton = ui.button(s2, "Desde…", R.drawable.ic_event, primary = false) { pickSince() }
        cbOut = checkbox(s2, "Salientes")
        cbIn = checkbox(s2, "Entrantes")
        cbMissed = checkbox(s2, "Perdidas y rechazadas")

        // 3. WhatsApp
        val s3 = ui.section(root, R.drawable.ic_chat, "Paso 3 · opcional", "Chats de WhatsApp", R.color.brand_teal)
        waInfo = ui.text(s3, "En WhatsApp: abre el chat › Más › Exportar chat › Sin archivos, y compártelo con " +
            "NexCRM Bridge. También puedes elegir varios a la vez (hasta $MAX_CHATS).")
        ui.button(s3, "Añadir chats exportados", R.drawable.ic_chat, primary = false) {
            pickChat.launch(arrayOf("text/plain", "application/zip", "*/*"))
        }

        // 4. Excel
        val s4 = ui.section(root, R.drawable.ic_table, "Paso 4", "Excel para Dynamics")
        val authorLayout = com.google.android.material.textfield.TextInputLayout(
            this, null, com.google.android.material.R.attr.textInputOutlinedStyle
        ).apply {
            hint = "Autor (tu nombre en Dynamics)"
            setBoxCornerRadii(ui.dp(12).toFloat(), ui.dp(12).toFloat(), ui.dp(12).toFloat(), ui.dp(12).toFloat())
        }
        authorField = com.google.android.material.textfield.TextInputEditText(authorLayout.context).apply {
            setText(prefs.getString("autor", ""))
            setSingleLine()
        }
        authorLayout.addView(authorField)
        s4.addView(authorLayout, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = ui.dp(14) })
        ui.button(s4, "Generar Excel para Dynamics", R.drawable.ic_table) { generateWithPermission() }
        ui.button(s4, "Compartir último Excel", R.drawable.ic_share, primary = false) { shareLast() }
        output = ui.resultBox(s4).apply { setTextIsSelectable(true) }

        // 5. Agenda
        val s5 = ui.section(root, R.drawable.ic_sync, "Agenda", "Actualizar contactos del móvil", R.color.brand_teal)
        ui.text(s5, "Compara el CRM con tu agenda. Donde no coincidan manda el CRM (nombre, empresa, cargo) " +
            "y se añaden los teléfonos y correos que falten. No se borra nada y antes se guarda una copia.")
        ui.button(s5, "Comparar con la agenda", R.drawable.ic_sync, primary = false) {
            requestContacts.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS))
        }

        // 6. Resumen por voz
        val s6 = ui.section(root, R.drawable.ic_mic, "Al colgar", "Resumen por voz")
        afterCallSwitch = ui.switch(s6, "Preguntar al terminar cada llamada", prefs.getBoolean("preguntarTrasLlamada", false)).apply {
            setOnCheckedChangeListener { _, on ->
                if (on) {
                    val perms = mutableListOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG)
                    if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
                    requestAfterCall.launch(perms.toTypedArray())
                } else {
                    prefs.edit().putBoolean("preguntarTrasLlamada", false).apply()
                    updateAfterCallInfo()
                }
            }
        }
        askAlwaysCb = ui.switch(s6, "También con números que no están en el CRM", prefs.getBoolean("preguntarSiempre", false)).apply {
            setOnCheckedChangeListener { _, on -> prefs.edit().putBoolean("preguntarSiempre", on).apply() }
        }
        afterCallInfo = ui.text(s6)
        ui.button(s6, "Permitir que se abra sola al colgar", primary = false) { openOverlaySettings() }

        // Espacio final
        root.addView(android.view.View(this), LinearLayout.LayoutParams(1, ui.dp(24)))

        val scroll = ScrollView(this).apply {
            addView(root)
            clipToPadding = false
            isFillViewport = true
        }
        // Franja fija bajo la barra de estado para que el contenido no se vea detrás al desplazarse
        val scrim = android.view.View(this).apply {
            setBackgroundColor(androidx.core.content.ContextCompat.getColor(this@MainActivity, R.color.brand_navy))
        }
        val frame = android.widget.FrameLayout(this).apply {
            addView(scroll)
            addView(scrim, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0))
        }
        setContentView(frame)

        // La app se dibuja de borde a borde: la cabecera queda bajo la barra de estado
        // y se deja hueco abajo para los botones de Android.
        val headerTop = header.paddingTop
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())
            header.setPadding(header.paddingLeft, headerTop + bars.top, header.paddingRight, header.paddingBottom)
            scrim.layoutParams = scrim.layoutParams.apply { height = bars.top }
            v.setPadding(bars.left, 0, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }
        androidx.core.view.WindowCompat.getInsetsController(window, scroll).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = true
        }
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

    private fun importCrm(kind: CrmStore.Kind, uri: Uri) {
        val name = displayName(uri)
        try {
            val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
            val loaded = store.import(kind, bytes, name)
            toast("${loaded.list.size} ${kind.label} importados")
            loadSavedContacts()
        } catch (e: Exception) {
            AlertDialog.Builder(this).setTitle("No se pudo leer el Excel")
                .setMessage(e.message ?: e.toString()).setPositiveButton("Aceptar", null).show()
        }
    }

    private fun describe(l: CrmStore.Loaded, kind: CrmStore.Kind, empty: String): String {
        val r = l.result ?: return empty
        return "${l.list.size} ${kind.label} con teléfono de \"${l.fileName}\".\n" +
            "Columnas de teléfono: ${r.phoneColumns.joinToString(", ")}. Nombre: ${r.nameColumn ?: "Nombre + Apellidos"}."
    }

    private fun loadSavedContacts() {
        val c = store.load(CrmStore.Kind.CONTACTS)
        val e = store.load(CrmStore.Kind.COMPANIES)
        contacts = c.list
        allCrm = c.list + e.list
        matcher = ContactMatcher(allCrm)
        contactsInfo.text = describe(c, CrmStore.Kind.CONTACTS,
            "Sin contactos. En Dynamics: Contactos › Exportar a Excel, e impórtalo aquí.")
        companiesInfo.text = describe(e, CrmStore.Kind.COMPANIES,
            "Opcional: para reconocer los teléfonos de las empresas, exporta también la vista de Clientes.")
    }

    // ---------- Resumen al colgar ----------

    private fun overlayAllowed() = android.provider.Settings.canDrawOverlays(this)

    private fun openOverlaySettings() {
        startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }

    private fun offerOverlay() {
        if (overlayAllowed()) return
        AlertDialog.Builder(this)
            .setTitle("¿Abrir la app sola al colgar?")
            .setMessage("Android solo deja que una app se abra sola si tiene el permiso «Mostrar sobre otras apps». " +
                "Si no lo das, al colgar te aparecerá una notificación con el botón «Dictar resumen».")
            .setPositiveButton("Dar permiso") { _, _ -> openOverlaySettings() }
            .setNegativeButton("Usar notificación", null)
            .show()
    }

    private fun updateAfterCallInfo() {
        afterCallInfo.text = when {
            !prefs.getBoolean("preguntarTrasLlamada", false) -> "Desactivado."
            overlayAllowed() -> "Activado: al colgar se abrirá la pantalla para dictar el resumen."
            else -> "Activado con notificación: al colgar te llegará un aviso para dictar el resumen."
        } + (if (notes.count() > 0) " Resúmenes guardados: ${notes.count()}." else "")
    }

    // ---------- WhatsApp ----------

    private fun handleShareIntent(intent: Intent?) {
        when (intent?.action) {
            Intent.ACTION_SEND -> {
                val uri: Uri? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT)
                if (uri != null) {
                    importChats(listOf(uri to subject))
                } else {
                    intent.getStringExtra(Intent.EXTRA_TEXT)?.let { importChatTexts(listOf(it to (subject ?: ""))) }
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val uris: List<Uri> = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }.orEmpty()
                if (uris.isNotEmpty()) importChats(uris.map { it to null })
            }
        }
        // Para que al girar la pantalla no se vuelva a importar
        intent?.action = Intent.ACTION_MAIN
    }

    /** Lee el texto de un chat exportado (.txt o el .zip que genera WhatsApp). */
    private fun readChat(uri: Uri, subject: String?): Pair<String, String>? {
        val name = subject ?: displayName(uri)
        val bytes = runCatching { contentResolver.openInputStream(uri)!!.use { it.readBytes() } }.getOrNull() ?: return null
        if (bytes.size > 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.name.endsWith(".txt", ignoreCase = true)) {
                        val inner = if (!e.name.startsWith("_chat")) e.name else name
                        return zip.readBytes().toString(Charsets.UTF_8) to inner.ifEmpty { name }
                    }
                }
            }
            return null
        }
        return bytes.toString(Charsets.UTF_8) to name
    }

    private fun importChats(items: List<Pair<Uri, String?>>) {
        if (items.size > MAX_CHATS) toast("Se cargan los primeros $MAX_CHATS chats de ${items.size}")
        val texts = ArrayList<Pair<String, String>>()
        var unreadable = 0
        for ((uri, subject) in items.take(MAX_CHATS)) {
            readChat(uri, subject)?.let { texts.add(it) } ?: unreadable++
        }
        importChatTexts(texts, unreadable)
    }

    private class PendingChat(val messages: List<WhatsAppChatParser.Message>, val senders: List<String>, val chatName: String?)

    private fun importChatTexts(texts: List<Pair<String, String>>, unreadable: Int = 0) {
        if (allCrm.isEmpty()) { toast("Importa primero el Excel de contactos o de clientes"); return }
        var failed = unreadable
        val added = ArrayList<String>()
        var days = 0
        val pending = ArrayList<PendingChat>()
        for ((text, fileName) in texts) {
            val messages = WhatsAppChatParser.parse(text)
            if (messages.isEmpty()) { failed++; continue }
            val chatName = WhatsAppChatParser.nameFromFileName(fileName)
            val senders = messages.map { it.sender }.distinct()
            val found = WhatsAppChatParser.findContact(listOfNotNull(chatName) + senders, allCrm, matcher)
            if (found != null) {
                val sender = senders.firstOrNull { matcher.find(it) == found || it.equals(found.fullName, true) }
                    ?: WhatsAppChatParser.guessContactSender(messages, chatName) ?: senders.first()
                days += addWhatsApp(messages, found, sender)
                added.add(found.fullName)
            } else {
                pending.add(PendingChat(messages, senders, chatName))
            }
        }
        val summary = buildString {
            if (added.isNotEmpty()) append("${added.size} chats reconocidos ($days días de conversación desde el ${since.format(dayFmt)}): ${added.joinToString(", ")}.")
            if (pending.isNotEmpty()) append("\n\n${pending.size} chats sin contacto reconocido: te preguntaré uno a uno.")
            if (failed > 0) append("\n\n$failed archivos no parecen chats exportados de WhatsApp.")
        }.trim()
        if (texts.size + unreadable <= 1 && pending.size == 1) { askNext(pending); return }
        if (texts.size + unreadable <= 1 && added.size == 1) { toast(summary); return }
        AlertDialog.Builder(this).setTitle("Chats de WhatsApp")
            .setMessage(summary.ifEmpty { "No se ha cargado ningún chat." })
            .setPositiveButton("Aceptar") { _, _ -> askNext(pending) }
            .setCancelable(false)
            .show()
    }

    /** Pregunta el contacto de los chats no reconocidos, de uno en uno. */
    private fun askNext(queue: MutableList<PendingChat>) {
        val chat = queue.removeFirstOrNull() ?: return
        val sorted = allCrm.sortedBy { it.fullName.lowercase() }
        val left = if (queue.isNotEmpty()) " (quedan ${queue.size})" else ""
        AlertDialog.Builder(this)
            .setTitle("¿Qué contacto es \"${chat.chatName ?: chat.senders.joinToString(" / ")}\"?$left")
            .setItems(sorted.map { c ->
                if (c.isCompany) "${c.fullName} (empresa)" else c.fullName + (c.company?.let { " · $it" } ?: "")
            }.toTypedArray()) { _, i ->
                val contact = sorted[i]
                if (chat.senders.size <= 1) {
                    addWhatsApp(chat.messages, contact, chat.senders.firstOrNull() ?: "")
                    askNext(queue)
                } else {
                    AlertDialog.Builder(this).setTitle("¿Cuál es ${contact.fullName} en el chat?")
                        .setItems(chat.senders.toTypedArray()) { _, j ->
                            addWhatsApp(chat.messages, contact, chat.senders[j]); askNext(queue)
                        }
                        .setCancelable(false)
                        .show()
                }
            }
            .setNegativeButton("Saltar este chat") { _, _ -> askNext(queue) }
            .setCancelable(false)
            .show()
    }

    /** Añade las conversaciones del chat y devuelve cuántos días se han añadido. */
    private fun addWhatsApp(messages: List<WhatsAppChatParser.Message>, contact: Contact, sender: String): Int {
        val sinceTime = sinceExact?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), ZoneId.systemDefault()) }
            ?: since.atStartOfDay()
        val acts = WhatsAppChatParser.toActivities(messages.filter { !it.time.isBefore(sinceTime) }, contact, sender)
        whatsAppActivities.removeAll { it.contact == contact && acts.any { a -> a.start.toLocalDate() == it.start.toLocalDate() } }
        whatsAppActivities.addAll(acts)
        waInfo.text = "Chats de WhatsApp añadidos: ${whatsAppActivities.size} días de conversación " +
            "(${whatsAppActivities.map { it.regarding }.distinct().joinToString(", ")}). Se incluirán en el próximo Excel."
        return acts.size
    }

    // ---------- Registro de llamadas y Excel ----------

    private fun generateWithPermission() {
        if (allCrm.isEmpty()) { toast("Importa primero el Excel de contactos o de clientes"); return }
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
                out.add(CallRecord(number, type, start, c.getLong(3), source, notes.get(c.getLong(2))))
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

    private fun stamp() = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmm"))

    private fun generate() {
        val calls = try { readCalls() } catch (e: SecurityException) {
            toast("Sin permiso para leer el registro de llamadas"); return
        }
        lastGenerated = ActivityBuilder.build(calls, matcher)
        lastChats = whatsAppActivities.sortedBy { it.start }
        output.visibility = android.view.View.VISIBLE
        if (lastGenerated.isEmpty() && lastChats.isEmpty()) {
            output.text = "${sinceButton.text.toString().substringBefore(" (tocar")}: ${calls.size} llamadas, pero ninguna coincide con tus contactos ni clientes."
            return
        }
        val f = DateTimeFormatter.ofPattern("dd/MM HH:mm")
        output.text = "${calls.size} llamadas revisadas, ${lastGenerated.size} coinciden con el CRM" +
            (if (lastChats.isNotEmpty()) ".\n${lastChats.size} conversaciones de WhatsApp (en un segundo Excel)" else "") +
            ".\n\n" + (lastGenerated + lastChats).sortedBy { it.start }.take(50)
                .joinToString("\n") { "${it.start.format(f)}  ${it.subject}" } +
            (if (lastGenerated.size + lastChats.size > 50) "\n…" else "")
        if (lastGenerated.isNotEmpty()) saveExcel.launch("llamadas_${stamp()}.xlsx") else askSaveChats()
    }

    private fun author(): String {
        val a = authorField.text.toString().trim()
        prefs.edit().putString("autor", a).apply()
        return a
    }

    /** Llamadas: plantilla "Mis llamadas de teléfono". */
    private fun writeXlsx(out: java.io.OutputStream) {
        // Se rellena la plantilla exportada de Dynamics (con su hoja oculta) para que la acepte "Importar desde Excel"
        val tpl = assets.open("plantillas/llamadas.xlsx").use { it.readBytes() }
        out.write(TemplateXlsx.fill(tpl, TemplateXlsx.toMaps(DynamicsPhoneCallSheet.headers, DynamicsPhoneCallSheet.rows(lastGenerated, author()))))
    }

    /** Conversaciones de WhatsApp: plantilla "Mis actividades", tipo Conversación. */
    private fun writeChatsXlsx(out: java.io.OutputStream) {
        val tpl = assets.open("plantillas/conversaciones.xlsx").use { it.readBytes() }
        out.write(TemplateXlsx.fill(tpl, TemplateXlsx.toMaps(DynamicsConversationSheet.headers, DynamicsConversationSheet.rows(lastChats, author()))))
    }

    private fun askSaveChats() {
        AlertDialog.Builder(this)
            .setTitle("Excel de conversaciones")
            .setMessage("Dynamics importa cada tipo de actividad por separado. Guarda ahora el Excel con las ${lastChats.size} conversaciones de WhatsApp.")
            .setPositiveButton("Guardar") { _, _ -> saveChatsExcel.launch("conversaciones_whatsapp_${stamp()}.xlsx") }
            .setNegativeButton("Ahora no") { _, _ -> if (lastGenerated.isNotEmpty()) finishExport() }
            .show()
    }

    private fun saveChatsTo(uri: Uri) {
        if (lastChats.isEmpty()) { toast("Vuelve a pulsar «Generar Excel»"); return }
        try {
            contentResolver.openOutputStream(uri)!!.use { writeChatsXlsx(it) }
        } catch (e: Exception) {
            toast("Error al guardar: ${e.message}"); return
        }
        whatsAppActivities.clear()
        waInfo.text = "Chats incluidos en el Excel de conversaciones guardado."
        finishExport()
    }

    private fun saveTo(uri: Uri) {
        if (lastGenerated.isEmpty()) { toast("Vuelve a pulsar «Generar Excel»"); return }
        try {
            contentResolver.openOutputStream(uri)!!.use { writeXlsx(it) }
        } catch (e: Exception) {
            toast("Error al guardar: ${e.message}"); return
        }
        if (lastChats.isNotEmpty()) askSaveChats() else finishExport()
    }

    private fun finishExport() {
        val now = System.currentTimeMillis()
        prefs.edit().putLong("lastExport", now).apply()
        val parts = listOfNotNull(
            if (lastGenerated.isNotEmpty()) "${lastGenerated.size} llamadas" else null,
            if (lastChats.isNotEmpty()) "${lastChats.size} conversaciones de WhatsApp" else null,
        ).joinToString(" y ")
        AlertDialog.Builder(this)
            .setTitle("Excel guardado")
            .setMessage("$parts. La próxima vez se exportará desde este momento para no duplicar.")
            .setPositiveButton("Compartir") { _, _ -> shareLast() }
            .setNegativeButton("Cerrar", null)
            .show()
        since = LocalDate.now()
        sinceExact = now
        updateSince()
    }

    private fun shareLast() {
        if (lastGenerated.isEmpty() && lastChats.isEmpty()) { toast("Genera primero el Excel"); return }
        val dir = File(cacheDir, "exports").apply { mkdirs() }
        val uris = ArrayList<Uri>()
        if (lastGenerated.isNotEmpty()) {
            val f = File(dir, "llamadas.xlsx").also { file -> file.outputStream().use { writeXlsx(it) } }
            uris.add(FileProvider.getUriForFile(this, "$packageName.files", f))
        }
        if (lastChats.isNotEmpty()) {
            val f = File(dir, "conversaciones_whatsapp.xlsx").also { file -> file.outputStream().use { writeChatsXlsx(it) } }
            uris.add(FileProvider.getUriForFile(this, "$packageName.files", f))
        }
        val send = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
            else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        send.type = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, "Enviar Excel"))
    }
}
