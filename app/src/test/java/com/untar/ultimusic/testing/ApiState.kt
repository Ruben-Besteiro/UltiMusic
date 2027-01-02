package com.untar.ultimusic.testing

import com.untar.ultimusic.helpers.network.RateLimitGuard
import com.untar.ultimusic.services.deezer.DeezerApi
import com.untar.ultimusic.services.genius.GeniusApi
import com.untar.ultimusic.services.googletranslate.GoogleTranslateApi
import com.untar.ultimusic.services.itunes.ItunesApi
import com.untar.ultimusic.services.lrclib.LrcLibApi
import com.untar.ultimusic.services.musicbrainz.MusicBrainzApi
import com.untar.ultimusic.services.youtube.YouTubeStatsApi

private fun field(owner: Any, name: String) = owner.javaClass.getDeclaredField(name).apply { isAccessible = true }

/**
 * Las APIs son `object`: recuerdan de un test a otro que el servidor las limitó, y dejarían de pedir nada
 * durante minutos. Lo llama [FakeInternet] antes de cada test.
 */
fun forgetApiLimits() {
    for (api in listOf(DeezerApi, GeniusApi, GoogleTranslateApi, ItunesApi, LrcLibApi, MusicBrainzApi, YouTubeStatsApi)) {
        (field(api, "rateLimitGuard").get(api) as RateLimitGuard).onSuccess()
    }
}

/**
 * MusicBrainz pide una petición por segundo y la app espera entre una y otra. Llamándola al contestar cada
 * petición, la siguiente sale sin esperar.
 */
fun skipMusicBrainzPause() = field(MusicBrainzApi, "lastRequestAtMs").setLong(MusicBrainzApi, 0L)
