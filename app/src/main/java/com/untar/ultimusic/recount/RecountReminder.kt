package com.untar.ultimusic.recount

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.untar.ultimusic.R
import com.untar.ultimusic.data.db.UltiMusicDatabase
import com.untar.ultimusic.ui.MainActivity
import java.util.Calendar

/**
 * El aviso anual de UltiMusic Recount: durante todo diciembre la app lo ofrece sola, con una
 * notificación y un diálogo al arrancar (ver [RecountReminderWorker] y
 * [com.untar.ultimusic.ui.MainActivity]).
 *
 * Las dos vías comparten un único interruptor, [markSeen], y por eso desaparecen a la vez: en cuanto
 * el usuario ENTRA al Recount -da igual por cuál de las dos, o incluso desde Ajustes-, ni la
 * notificación ni el diálogo vuelven a aparecer ese año. Descartar el diálogo con "Ahora no" no
 * marca nada: vuelve a salir en el siguiente arranque hasta que se entre o hasta que se acabe el
 * año. Es un aviso de un mes, no una campaña indefinida.
 *
 * Se guarda un único entero, el último año ya visto, en vez de un booleano: así el aviso vuelve solo
 * cada diciembre sin que nadie tenga que acordarse de rearmarlo el 1 de enero.
 *
 * Sigue el patrón de los demás `*Store` del proyecto (ver
 * [com.untar.ultimusic.data.SortPreferences]): `object` con doble comprobación bajo `synchronized`,
 * `applicationContext`, todo con llamada segura sobre [prefs], e [init] registrado en
 * [com.untar.ultimusic.UltiMusicApp].
 */
object RecountReminder {

    private const val PREFS_NAME = "recount_reminder"
    private const val KEY_SEEN_YEAR = "seen_year"

    /** El primer día de diciembre en que se empieza a avisar: diciembre entero, del 1 al 31, para
     *  coincidir más o menos con el Wrapped de Spotify. */
    private const val FIRST_REMINDER_DAY = 1

    /** Canal e id propios: el canal `playback` y el id 1 son de la notificación de reproducción (ver
     *  [com.untar.ultimusic.playback.UltiMusicNotificationProvider]) y no se pueden reutilizar. */
    private const val CHANNEL_ID = "recount"
    const val NOTIFICATION_ID = 2

    /** Extra con el que la notificación le pide a [MainActivity] que abra el Recount al arrancar. */
    const val EXTRA_OPEN_RECOUNT = "com.untar.ultimusic.OPEN_RECOUNT"

    @Volatile
    private var prefs: SharedPreferences? = null

    /**
     * Cuándo se instaló la app por primera vez (`PackageInfo.firstInstallTime`, que sobrevive a las
     * actualizaciones). 0 si no se pudo leer, y entonces no se salta nada.
     */
    @Volatile
    private var firstInstallTime: Long = 0L

    /** La llama [com.untar.ultimusic.UltiMusicApp], igual que al resto de *Store. */
    fun init(context: Context) {
        if (prefs != null) return
        synchronized(this) {
            if (prefs != null) return
            firstInstallTime = runCatching {
                context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime
            }.getOrDefault(0L)
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
    }

    /**
     * `true` si [now] cae en diciembre (a partir de [FIRST_REMINDER_DAY]), la ventana en la que el
     * Recount se ofrece. Es independiente de si el usuario ya entró este año: el aviso se apaga al
     * entrar ([shouldRemind]), pero el acceso desde Ajustes sigue disponible todo el mes.
     *
     * Si la app se instaló por primera vez en el mismo diciembre, el Recount de ese año se salta
     * entero (ni aviso ni entrada en Ajustes): no hay historial que resumir.
     */
    fun isInRecountWindow(now: Long = System.currentTimeMillis()): Boolean {
        val calendar = Calendar.getInstance().apply { timeInMillis = now }
        val inDecember = calendar.get(Calendar.MONTH) == Calendar.DECEMBER &&
            calendar.get(Calendar.DAY_OF_MONTH) >= FIRST_REMINDER_DAY
        return inDecember && !installedThisDecember(calendar.get(Calendar.YEAR))
    }

    /** `true` si la primera instalación cayó en diciembre de [year]. */
    private fun installedThisDecember(year: Int): Boolean {
        if (firstInstallTime <= 0L) return false
        val installed = Calendar.getInstance().apply { timeInMillis = firstInstallTime }
        return installed.get(Calendar.YEAR) == year &&
            installed.get(Calendar.MONTH) == Calendar.DECEMBER
    }

    /**
     * `true` si el Recount de este año existe: estamos en su ventana ([isInRecountWindow]) y hay
     * alguna escucha que resumir. Con el historial del año vacío se salta entero, igual que si se
     * hubiera instalado en diciembre: ni aviso ni entrada en Ajustes.
     */
    suspend fun isAvailable(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        if (!isInRecountWindow(now)) return false
        val year = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.YEAR)
        return UltiMusicDatabase.get(context).libraryDao().hasPlayEvents(year)
    }

    /**
     * `true` si toca ofrecer el Recount ahora mismo: está disponible ([isAvailable]) y el usuario
     * todavía no ha entrado este año.
     *
     * [now] entra por parámetro (y no se lee aquí dentro) para que el worker y la actividad puedan
     * hacerse la misma pregunta con el mismo instante, y para poder probarlo sin tocar el reloj.
     */
    suspend fun shouldRemind(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val year = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.YEAR)
        if (prefs?.getInt(KEY_SEEN_YEAR, 0) == year) return false
        return isAvailable(context, now)
    }

    /**
     * El usuario ya ha entrado al Recount: se apaga el aviso de este año y se retira la notificación
     * si estaba puesta. Lo llama [MainActivity] al abrir la pantalla por cualquier vía, y Ajustes
     * cuando se entra desde allí (solo posible en la ventana de [isInRecountWindow]).
     *
     * Es idempotente y barata.
     */
    fun markSeen(context: Context, now: Long = System.currentTimeMillis()) {
        val year = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.YEAR)
        prefs?.edit()?.putInt(KEY_SEEN_YEAR, year)?.apply()
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
    }

    /**
     * Publica la notificación. La llama [RecountReminderWorker]; si el usuario denegó
     * `POST_NOTIFICATIONS` no hace nada y el aviso le llega igualmente por el diálogo de arranque,
     * que no necesita ningún permiso.
     */
    fun notify(context: Context, year: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ensureChannel(context)

        val intent = Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_OPEN_RECOUNT, true)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        val pendingIntent = PendingIntent.getActivity(context, NOTIFICATION_ID, intent, flags)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            // Mismo criterio que la notificación de reproducción (ver UltiMusicNotificationProvider):
            // un vector monocromo, no el logotipo. Android pinta el icono pequeño como silueta, así
            // que un dibujo a color se vería como una mancha blanca sin forma.
            .setSmallIcon(R.drawable.ic_music_note)
            .setContentTitle(context.getString(R.string.recount_reminder_title, year))
            .setContentText(context.getString(R.string.recount_reminder_text))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()

        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification)
    }

    /**
     * Crea el canal si hace falta, igual de perezosamente que hace la notificación de reproducción
     * (ver [com.untar.ultimusic.playback.UltiMusicNotificationProvider]). `IMPORTANCE_DEFAULT` y no
     * `LOW` como aquella: esta sí quiere que se oiga, es lo único que avisa una vez al año.
     */
    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notification_channel_recount),
                NotificationManager.IMPORTANCE_DEFAULT
            )
        )
    }
}
