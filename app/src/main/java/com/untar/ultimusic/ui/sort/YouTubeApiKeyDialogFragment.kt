package com.untar.ultimusic.ui.sort

import com.untar.ultimusic.R
import com.untar.ultimusic.data.libraryrepository.LibraryRepository
import com.untar.ultimusic.services.youtube.YouTubeApiKeyStore
import com.untar.ultimusic.services.youtube.YouTubeStatsApi
import com.untar.ultimusic.ui.common.KeySetupDialogFragment

/**
 * El diálogo de "Acción requerida" que sale al elegir "Popularidad" en [SortDialogFragment] cuando
 * todavía no hay clave de la YouTube Data API guardada (ver [YouTubeApiKeyStore] sobre por qué la
 * pone cada usuario). Si se rechaza, se sigue adelante sin ese criterio de orden.
 */
class YouTubeApiKeyDialogFragment : KeySetupDialogFragment() {

    override val setup = Setup(
        layout = R.layout.dialog_youtube_setup,
        status = R.id.youtubeSetupStatus,
        link = R.id.youtubeSetupLink,
        title = R.string.youtube_setup_title,
        exit = R.string.youtube_setup_exit,
        next = R.string.youtube_setup_continue,
        loginUrl = R.string.youtube_setup_login_url,
        nothingCopied = R.string.youtube_setup_no_key,
        checking = R.string.youtube_setup_checking,
        invalid = R.string.youtube_setup_invalid,
        accepted = R.string.youtube_setup_ok
    )

    override val resultKey get() = RESULT_KEY

    override fun looksValid(candidate: String) = YouTubeApiKeyStore.looksLikeKey(candidate)
    override suspend fun validate(candidate: String) = YouTubeStatsApi.validateKey(candidate)
    override fun saveDeclined() = YouTubeApiKeyStore.decline()

    override fun save(key: String) {
        YouTubeApiKeyStore.save(key)
        // force = true: no hace falta esperar al refresco diario. Esto vale tanto para la
        // primera clave como para una reconfiguración (ver el botón "Reconfigurar" de
        // SettingsDialogFragment): si el usuario había metido vídeos sin clave, o con una que
        // dejó de servir, quiere ver sus visitas/suscriptores YA al arreglarlo, no mañana.
        LibraryRepository.get(requireContext()).refreshYouTubeStatsIfDue(force = true)
    }

    companion object {
        const val TAG = "youtube_api_key_setup"

        /** Mismo doble aviso que [com.untar.ultimusic.ui.editor.GeniusTokenDialogFragment.RESULT_KEY]:
         *  sale por las dos salidas porque en ambas hay que seguir adelante con el diálogo de ordenar,
         *  solo que con o sin el criterio de Popularidad disponible. */
        const val RESULT_KEY = "youtube_api_key_result"
        const val RESULT_CONFIGURED = KeySetupDialogFragment.RESULT_CONFIGURED
        const val RESULT_DECLINED = KeySetupDialogFragment.RESULT_DECLINED

        fun newInstance() = YouTubeApiKeyDialogFragment()
    }
}
