package crm.llamadas.app

import android.content.Intent
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import crm.llamadas.core.Contact
import crm.llamadas.core.ContactSync
import crm.llamadas.core.SyncAction
import crm.llamadas.core.SyncPlan
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * Coteja los contactos del CRM con la agenda del teléfono, enseña los cambios para
 * que el usuario elija cuáles aplicar, hace una copia .vcf y los aplica.
 */
class ContactSyncUi(private val activity: AppCompatActivity, private val crmContacts: () -> List<Contact>) {

    private val repo = PhoneContactsRepo(activity.contentResolver)
    private val pad get() = (16 * activity.resources.displayMetrics.density).toInt()

    private fun toast(s: String) = Toast.makeText(activity, s, Toast.LENGTH_LONG).show()

    private fun busy(msg: String): AlertDialog =
        AlertDialog.Builder(activity).setMessage(msg).setCancelable(false).show()

    fun start() {
        val crm = crmContacts()
        if (crm.isEmpty()) { toast("Importa primero el Excel de contactos del CRM"); return }
        val wait = busy("Leyendo la agenda del teléfono…")
        Thread {
            val result = runCatching {
                val phone = repo.readAll()
                phone.size to ContactSync().plan(crm, phone)
            }
            activity.runOnUiThread {
                wait.dismiss()
                result.onSuccess { (n, plan) -> showPlan(n, plan) }
                    .onFailure { toast("No se pudo leer la agenda: ${it.message}") }
            }
        }.start()
    }

    private fun showPlan(phoneCount: Int, plan: SyncPlan) {
        val summary = "Agenda: $phoneCount contactos. CRM: ${crmContacts().size} contactos.\n" +
            "• ${plan.updates.size} contactos del teléfono con datos distintos al CRM\n" +
            "• ${plan.creates.size} contactos del CRM que no están en el teléfono\n" +
            "• ${plan.unchanged} ya están iguales" +
            (if (plan.ambiguous.isNotEmpty()) "\n• ${plan.ambiguous.size} no se tocan porque su número es de varios contactos del CRM" else "")
        if (plan.updates.isEmpty() && plan.creates.isEmpty()) {
            AlertDialog.Builder(activity).setTitle("La agenda ya coincide con el CRM")
                .setMessage(summary + ambiguousText(plan)).setPositiveButton("Aceptar", null).show()
            return
        }

        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0) }
        list.addView(TextView(activity).apply { text = summary })
        val selected = LinkedHashMap<CheckBox, SyncAction>()

        fun section(title: String, actions: List<SyncAction>, checked: Boolean, label: (SyncAction) -> String) {
            if (actions.isEmpty()) return
            val children = ArrayList<CheckBox>()
            val master = CheckBox(activity).apply {
                text = title
                textSize = 16f
                isChecked = checked
                setPadding(0, pad / 2, 0, 0)
            }
            list.addView(master)
            for (a in actions) {
                val cb = CheckBox(activity).apply { text = label(a); isChecked = checked; setPadding(pad, 0, 0, 0) }
                children.add(cb)
                selected[cb] = a
                list.addView(cb)
            }
            master.setOnCheckedChangeListener { _, on -> children.forEach { it.isChecked = on } }
        }

        section("Actualizar con los datos del CRM (${plan.updates.size})", plan.updates, true) { a ->
            a as SyncAction.Update
            "${a.phone.displayName}: " + a.changes.joinToString("; ") { ContactSync.describe(it) }
        }
        section("Crear contactos nuevos del CRM (${plan.creates.size})", plan.creates, false) { a ->
            listOfNotNull(a.crm.fullName, a.crm.company, a.crm.phones.joinToString(", ")).joinToString(" · ")
        }
        if (plan.ambiguous.isNotEmpty()) list.addView(TextView(activity).apply {
            text = ambiguousText(plan); setPadding(0, pad / 2, 0, pad)
        })

        AlertDialog.Builder(activity)
            .setTitle("Cotejo CRM ↔ agenda")
            .setView(ScrollView(activity).apply { addView(list) })
            .setPositiveButton("Aplicar marcados") { _, _ ->
                confirm(selected.filterKeys { it.isChecked }.values.toList())
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun ambiguousText(plan: SyncPlan): String {
        if (plan.ambiguous.isEmpty()) return ""
        return "\n\nNo se tocan (número compartido, revisar a mano):\n" + plan.ambiguous.joinToString("\n") { a ->
            "• ${a.phone.displayName}: " + (listOf(a.crm) + a.others).joinToString(", ") { it.fullName }
        }
    }

    private fun confirm(actions: List<SyncAction>) {
        if (actions.isEmpty()) { toast("No has marcado ningún cambio"); return }
        val upd = actions.count { it is SyncAction.Update }
        val new = actions.count { it is SyncAction.Create }
        val where = repo.targetAccount.second?.let { "en la cuenta $it" } ?: "en el teléfono"
        AlertDialog.Builder(activity)
            .setTitle("¿Modificar la agenda?")
            .setMessage("Se actualizarán $upd contactos y se crearán $new nuevos ($where).\n\n" +
                "Antes se guarda una copia (.vcf) de los contactos que se van a modificar para poder restaurarlos.")
            .setPositiveButton("Sí, aplicar") { _, _ -> apply(actions) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun apply(actions: List<SyncAction>) {
        val wait = busy("Guardando copia y actualizando la agenda…")
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"))
        val backup = File(activity.getExternalFilesDir(null), "copias/agenda_antes_$stamp.vcf")
        Thread {
            val result = runCatching {
                val toBackup = actions.filterIsInstance<SyncAction.Update>().map { it.phone }
                val saved = repo.backup(toBackup, backup)
                saved to repo.apply(actions)
            }
            activity.runOnUiThread {
                wait.dismiss()
                result.onSuccess { (saved, done) ->
                    val b = AlertDialog.Builder(activity).setTitle("Agenda actualizada")
                        .setMessage("$done cambios aplicados." +
                            if (saved > 0) "\nCopia de $saved contactos guardada en ${backup.name}. Para deshacer, importa ese archivo desde la app Contactos." else "")
                        .setPositiveButton("Aceptar", null)
                    if (saved > 0) b.setNeutralButton("Compartir copia") { _, _ -> share(backup) }
                    b.show()
                }.onFailure {
                    AlertDialog.Builder(activity).setTitle("Error al actualizar la agenda")
                        .setMessage("${it.message}\n\nSi se llegó a modificar algo, la copia está en ${backup.name}.")
                        .setPositiveButton("Aceptar", null).show()
                }
            }
        }.start()
    }

    private fun share(file: File) {
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", file)
        activity.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/x-vcard"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Guardar copia de la agenda"))
    }
}
