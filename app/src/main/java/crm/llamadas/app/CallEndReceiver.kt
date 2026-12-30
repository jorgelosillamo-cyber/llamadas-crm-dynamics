package crm.llamadas.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.CallLog
import android.provider.Settings
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * Detecta el final de cada llamada. Si el número es de un contacto o cliente del CRM
 * (o si se ha elegido preguntar siempre), abre la pantalla de resumen. Android no deja
 * abrir apps desde segundo plano salvo con el permiso "Mostrar sobre otras apps"; sin
 * él se muestra una notificación que la abre al tocarla.
 */
class CallEndReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val prefs = context.getSharedPreferences("config", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("preguntarTrasLlamada", false)) return
        val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        val previous = prefs.getString("estadoTelefono", TelephonyManager.EXTRA_STATE_IDLE)
        prefs.edit().putString("estadoTelefono", state).apply()
        if (state != TelephonyManager.EXTRA_STATE_IDLE || previous == TelephonyManager.EXTRA_STATE_IDLE) return

        // El registro de llamadas tarda un momento en guardar la llamada recién terminada
        val pending = goAsync()
        Thread {
            try {
                Thread.sleep(2500)
                handleCallEnded(context.applicationContext, prefs.getBoolean("preguntarSiempre", false))
            } catch (_: Exception) {
            } finally {
                pending.finish()
            }
        }.start()
    }

    private fun handleCallEnded(context: Context, askAlways: Boolean) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return
        val cols = arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.DURATION, CallLog.Calls.TYPE)
        val call = context.contentResolver.query(CallLog.Calls.CONTENT_URI, cols, null, null, "${CallLog.Calls.DATE} DESC")?.use { c ->
            if (c.moveToFirst()) arrayOf(c.getString(0).orEmpty(), c.getLong(1), c.getLong(2), c.getInt(3)) else null
        } ?: return
        val number = call[0] as String
        val date = call[1] as Long
        val duration = call[2] as Long
        val type = call[3] as Int
        if (System.currentTimeMillis() - (date + duration * 1000) > 5 * 60_000) return // no es la que acaba de terminar
        if (NotesStore(context).get(date) != null) return
        // Llamadas perdidas, rechazadas o sin hablar: no hay nada que resumir
        if (duration <= 0 || type == CallLog.Calls.MISSED_TYPE || type == CallLog.Calls.REJECTED_TYPE ||
            type == CallLog.Calls.BLOCKED_TYPE || type == CallLog.Calls.VOICEMAIL_TYPE) return

        val who = CrmStore(context).matcher().find(number)
        if (who == null && !askAlways) return
        val name = who?.fullName ?: number

        val open = Intent(context, NoteActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(NoteActivity.EXTRA_DATE, date)
            putExtra(NoteActivity.EXTRA_NAME, name)
            putExtra(NoteActivity.EXTRA_NUMBER, number)
            putExtra(NoteActivity.EXTRA_DURATION, duration)
            putExtra(NoteActivity.EXTRA_TYPE, type)
        }
        if (Settings.canDrawOverlays(context)) {
            context.startActivity(open)
            return
        }
        notify(context, open, name, date)
    }

    private fun notify(context: Context, open: Intent, name: String, date: Long) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Resumen tras la llamada", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(context, date.toInt(), open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val dictate = PendingIntent.getActivity(context, date.toInt() + 1,
            Intent(open).putExtra(NoteActivity.EXTRA_DICTATE_NOW, true),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("¿Anotar resumen de la llamada?")
            .setContentText(name)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .addAction(android.R.drawable.ic_btn_speak_now, "Dictar resumen", dictate)
            .build()
        NotificationManagerCompat.from(context).notify(date.toInt(), n)
    }

    companion object { const val CHANNEL = "resumen" }
}
