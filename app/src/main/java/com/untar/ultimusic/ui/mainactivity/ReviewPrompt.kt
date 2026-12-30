package com.untar.ultimusic.ui.mainactivity

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import com.google.android.play.core.review.ReviewManagerFactory
import com.untar.ultimusic.data.db.UltiMusicDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Pide la valoración en la Play Store con el diálogo NATIVO de Play In-App Review, y solo a quien ya
 * ha usado la app de verdad:
 *
 * - Han pasado al menos [MIN_AGE_MS] (24 h) desde la PRIMERA APERTURA, no desde la instalación:
 *   quien instala hoy y abre mañana no ha usado la app hasta mañana. La mayoría de quienes
 *   desinstalan lo hacen el mismo día, así que a esos no se les pide nada. La marca la pone
 *   [recordFirstOpen] en cada arranque (solo escribe la primera vez). Los usuarios que YA tenían la
 *   app al llegar esta versión no tienen marca: si ya hay escuchas es que la abrieron antes, y para
 *   ellos vale `firstInstallTime`, para no hacerles esperar otras 24 h. Reinstalar borra estas
 *   prefs y la cuenta vuelve a empezar, que es lo correcto.
 * - Hay al menos [MIN_PLAYS] escuchas que cuente el Recount (mismas reglas, ver
 *   LibraryDao.countPlayEvents). Abrir la app al día siguiente sin haber oído nada (por ejemplo,
 *   sin música en el móvil) no es usarla.
 *
 * Cuándo se ENSEÑA de verdad lo decide Google: tiene una cuota por usuario, no lo enseña a quien ya
 * valoró, y la API no dice si el diálogo salió ni qué se votó. Por eso se reintenta, con al menos
 * [RETRY_INTERVAL_MS] (una semana) entre intentos, hasta que haya salido [MAX_SHOWN] veces.
 *
 * Para saber si salió se usa un truco NO documentado: cuando Google decide no enseñarlo, el flujo
 * termina casi al instante; si salió, el usuario tarda en tocar algo. Un flujo que dura menos de
 * [SHOWN_THRESHOLD_MS] se da por no enseñado y no cuenta para [MAX_SHOWN]. Como el truco puede
 * fallar (y a quien ya valoró Google nunca se lo enseña, así que siempre parecería "no enseñado"),
 * hay además un tope absoluto de [MAX_ATTEMPTS] intentos. Si el proceso muere con el diálogo
 * abierto, ese intento cuenta como no enseñado: lo cubre el mismo tope.
 *
 * Por política de Google no se pone delante ningún diálogo propio del tipo "¿te gusta la app?": se
 * lanza el nativo directamente.
 *
 * Solo funciona con la app instalada desde Play; instalada por adb, el flujo termina sin enseñar
 * nada (para probarlo está la pista de prueba interna o FakeReviewManager).
 */
object ReviewPrompt {

    private const val PREFS_NAME = "review_prompt"
    /** De la versión que lo pedía una sola vez: `true` si ya se había lanzado el flujo. */
    private const val KEY_REQUESTED_LEGACY = "requested"
    private const val KEY_FIRST_OPEN = "first_open_at"
    private const val KEY_ATTEMPTS = "attempts"
    private const val KEY_SHOWN = "shown"
    private const val KEY_LAST_ATTEMPT = "last_attempt_at"
    private const val MIN_AGE_MS = 24L * 60 * 60 * 1000
    private const val MIN_PLAYS = 3
    private const val RETRY_INTERVAL_MS = 7L * 24 * 60 * 60 * 1000
    private const val MAX_SHOWN = 3
    private const val MAX_ATTEMPTS = 10
    private const val SHOWN_THRESHOLD_MS = 750L

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private suspend fun countPlays(context: Context): Int = withContext(Dispatchers.IO) {
        UltiMusicDatabase.get(context).libraryDao().countPlayEvents()
    }

    /** Apunta la primera apertura si aún no está. Hay que llamarla en CADA arranque y antes que
     *  cualquier aviso, para que se apunte aunque ese día salga otro diálogo en vez de este. */
    suspend fun recordFirstOpen(context: Context) {
        val p = prefs(context)
        if (p.contains(KEY_FIRST_OPEN)) return
        val now = System.currentTimeMillis()
        // Con escuchas ya guardadas, esta no es la primera apertura: es un usuario de antes de
        // que existiera esta marca. Su primera apertura fue, como pronto, al instalar.
        val firstOpen = if (countPlays(context) > 0) {
            try {
                context.packageManager.getPackageInfo(context.packageName, 0).firstInstallTime
            } catch (_: Exception) {
                now
            }
        } else {
            now
        }
        p.edit().putLong(KEY_FIRST_OPEN, firstOpen).apply()
    }

    suspend fun isDue(context: Context): Boolean {
        val p = prefs(context)
        val now = System.currentTimeMillis()
        // Quien ya lo pidió con la versión de un solo intento: ese intento cuenta como uno
        // enseñado (no se puede saber) y el siguiente espera una semana desde hoy.
        if (p.getBoolean(KEY_REQUESTED_LEGACY, false) && !p.contains(KEY_ATTEMPTS)) {
            p.edit()
                .remove(KEY_REQUESTED_LEGACY)
                .putInt(KEY_ATTEMPTS, 1)
                .putInt(KEY_SHOWN, 1)
                .putLong(KEY_LAST_ATTEMPT, now)
                .apply()
        }
        if (p.getInt(KEY_SHOWN, 0) >= MAX_SHOWN) return false
        if (p.getInt(KEY_ATTEMPTS, 0) >= MAX_ATTEMPTS) return false
        if (now - p.getLong(KEY_LAST_ATTEMPT, 0L) < RETRY_INTERVAL_MS) return false
        val firstOpen = p.getLong(KEY_FIRST_OPEN, -1L)
        if (firstOpen < 0) return false
        if (now - firstOpen < MIN_AGE_MS) return false
        return countPlays(context) >= MIN_PLAYS
    }

    /**
     * Pide el flujo a la Play Store y lo lanza. Sin Play o sin red, `requestReviewFlow` falla, no
     * pasa nada y no cuenta como intento (se reintentará en el siguiente arranque).
     */
    fun launch(activity: Activity) {
        val manager = ReviewManagerFactory.create(activity)
        manager.requestReviewFlow().addOnSuccessListener { info ->
            if (activity.isFinishing || activity.isDestroyed) return@addOnSuccessListener
            val p = prefs(activity)
            p.edit()
                .putInt(KEY_ATTEMPTS, p.getInt(KEY_ATTEMPTS, 0) + 1)
                .putLong(KEY_LAST_ATTEMPT, System.currentTimeMillis())
                .apply()
            val start = SystemClock.elapsedRealtime()
            manager.launchReviewFlow(activity, info).addOnCompleteListener {
                if (SystemClock.elapsedRealtime() - start >= SHOWN_THRESHOLD_MS) {
                    p.edit().putInt(KEY_SHOWN, p.getInt(KEY_SHOWN, 0) + 1).apply()
                }
            }
        }
    }
}
