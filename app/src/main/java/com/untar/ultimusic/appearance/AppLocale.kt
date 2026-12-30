package com.untar.ultimusic.appearance

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Resources
import android.telephony.TelephonyManager
import androidx.annotation.DrawableRes
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.untar.ultimusic.R
import java.util.Locale

/**
 * Idioma de la aplicación: uno de los 30 de [LANGUAGES], elegido a mano desde Ajustes (ver
 * [com.untar.ultimusic.ui.settings.settingsdialog.SettingsDialogFragment]) con la cuadrícula de banderas, o -la
 * primera vez que se abre la aplicación- deducido del idioma del sistema.
 *
 * No hay ningún `SharedPreferences` propio aquí: la elección la guarda `AppCompatDelegate` sola, en
 * cuanto el manifiesto declara `AppLocalesMetadataHolderService` con `autoStoreLocales="true"` (ver
 * `AndroidManifest.xml`). Aplicar un idioma con [select] recrea sola, al vuelo, cualquier
 * `AppCompatActivity` que esté viva en ese momento -así el cambio se ve al instante en toda la
 * aplicación, tal y como pide la regla de la app-, así que tampoco hace falta reaccionar a mano en
 * ningún ViewModel ni fragmento.
 */
object AppLocale {

    /**
     * Un idioma soportado. [tag] es la etiqueta BCP-47 que se le pasa a `AppCompatDelegate` y casa
     * con la carpeta `values-xx` de sus strings; [aliases] son otros códigos ISO que Java/Android
     * pueden devolver para ese mismo idioma (el indonesio sale como "in" en muchas versiones de
     * Android, y el filipino a veces como "tl", tagalo). [nativeName] va como contentDescription de
     * la bandera, en el propio idioma, para que se reconozca aunque la app esté en otro.
     */
    data class Language(
        val tag: String,
        val nativeName: String,
        @DrawableRes val flag: Int,
        val aliases: Set<String> = emptySet(),
    ) {
        fun matches(language: String?): Boolean = language == tag || language in aliases
    }

    /**
     * Un alfabeto de un idioma con varios ([ScriptChoice]). [label] es lo que sale en el
     * desplegable de Ajustes, escrito en ese mismo alfabeto; [tag] y [nativeName] son los del
     * [Language] que ocupa la celda del idioma mientras está elegido este alfabeto.
     */
    data class ScriptOption(val code: String, val label: String, val tag: String, val nativeName: String)

    /**
     * Un idioma de la cuadrícula que se puede escribir en varios alfabetos: una sola celda (y una
     * sola bandera), con un desplegable en Ajustes que solo se ve mientras es el idioma activo.
     * [language] es el código del idioma (el de [Language.matches]); el alfabeto por defecto, hasta
     * que el usuario elija otro, lo decide su país ([defaultFor]).
     */
    class ScriptChoice internal constructor(
        val language: String,
        internal val prefKey: String,
        val options: List<ScriptOption>,
        internal val aliases: Set<String>,
        @DrawableRes internal val flag: Int,
        internal val defaultFor: (region: String) -> String,
    )

    /**
     * País del usuario (ISO 3166, mayúsculas; vacío si no se sabe), fijado por [init] al arrancar.
     * Decide el alfabeto por defecto de los idiomas de [SCRIPT_CHOICES] y las banderas de
     * [REGIONAL_FLAGS].
     */
    private var region: String = ""

    private lateinit var prefs: SharedPreferences

    /**
     * Hay que llamarlo lo primero de todo en `Application.onCreate`, antes de tocar [LANGUAGES]: sin
     * el país, los idiomas con varios alfabetos saldrían siempre con el primero y las banderas de
     * [REGIONAL_FLAGS] no cambiarían nunca. El país se saca, por este
     * orden, de la SIM, de la red móvil y de la región del sistema. NO se usa `Locale.getDefault()`:
     * tras un `setApplicationLocales` previo devuelve el locale de la propia app (sin país) y la
     * detección fallaría a partir del segundo arranque. No necesita ningún permiso.
     */
    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        region = listOf(
            telephony?.simCountryIso,
            telephony?.networkCountryIso,
            Resources.getSystem().configuration.locales.takeUnless { it.isEmpty }?.get(0)?.country,
        ).firstOrNull { !it.isNullOrBlank() }.orEmpty().uppercase(Locale.ROOT)
    }

    private const val PREFS_NAME = "app_locale"

    const val SCRIPT_LATIN = "Latn"
    const val SCRIPT_CYRILLIC = "Cyrl"
    const val SCRIPT_ARABIC = "Arab"
    const val SCRIPT_SIMPLIFIED = "Hans"
    const val SCRIPT_TRADITIONAL = "Hant"

    /**
     * Los idiomas con varios alfabetos. Las variantes que no se traducen sino que genera
     * `tools/translate_strings.py` a partir de otra: el serbocroata cirílico (`values-b+sr+Cyrl`,
     * del latino), el uzbeco cirílico (`values-b+uz+Cyrl`, del latino) y el chino tradicional
     * (`values-b+zh+Hant`, del simplificado con OpenCC). El persa en cirílico es el tayiko ("tg",
     * para que fechas y formatos salgan también en tayiko), traducido aparte porque el persoárabe no
     * escribe las vocales cortas y no se puede transliterar.
     *
     * La bandera es siempre la misma sea cual sea el alfabeto, a propósito: lo que la cambia es el
     * país del usuario ([REGIONAL_FLAGS]). La del serbocroata es la de Yugoslavia y su nombre el
     * neutro: el idioma de la app es una variedad común, no la de un país concreto.
     */
    private val SCRIPT_CHOICES = listOf(
        ScriptChoice(
            language = "sr",
            // La clave de antes de que hubiera más idiomas con alfabetos: así se conserva la elección.
            prefKey = "serbocroatian_script",
            options = listOf(
                ScriptOption(SCRIPT_LATIN, "Latinica", "sr-Latn", "Srpskohrvatski"),
                ScriptOption(SCRIPT_CYRILLIC, "Ћирилица", "sr-Cyrl", "Српскохрватски"),
            ),
            aliases = setOf("sr", "sh", "hr", "bs", "cnr"),
            flag = R.drawable.flag_yugoslavia,
            defaultFor = { if (it == "RS") SCRIPT_CYRILLIC else SCRIPT_LATIN },
        ),
        ScriptChoice(
            language = "fa",
            prefKey = "persian_script",
            options = listOf(
                ScriptOption(SCRIPT_ARABIC, "الفبای فارسی", "fa", "فارسی"),
                ScriptOption(SCRIPT_CYRILLIC, "Алифбои кириллӣ", "tg", "Тоҷикӣ"),
            ),
            aliases = setOf("fa", "prs", "tg"),
            flag = R.drawable.flag_iran,
            defaultFor = { if (it == "TJ") SCRIPT_CYRILLIC else SCRIPT_ARABIC },
        ),
        ScriptChoice(
            language = "uz",
            prefKey = "uzbek_script",
            options = listOf(
                ScriptOption(SCRIPT_LATIN, "Lotin", "uz-Latn", "Oʻzbekcha"),
                ScriptOption(SCRIPT_CYRILLIC, "Кирилл", "uz-Cyrl", "Ўзбекча"),
                ScriptOption(SCRIPT_ARABIC, "عربی", "uz-Arab", "اوزبیکچه"),
            ),
            aliases = setOf("uz"),
            flag = R.drawable.flag_uzbekistan,
            defaultFor = { if (it == "AF" || it == "PK") SCRIPT_ARABIC else SCRIPT_LATIN },
        ),
        ScriptChoice(
            language = "zh",
            prefKey = "chinese_script",
            options = listOf(
                ScriptOption(SCRIPT_SIMPLIFIED, "简体", "zh", "简体中文"),
                ScriptOption(SCRIPT_TRADITIONAL, "繁體", "zh-Hant", "繁體中文"),
            ),
            aliases = setOf("zh"),
            flag = R.drawable.flag_china,
            defaultFor = { if (it in TRADITIONAL_CHINESE_REGIONS) SCRIPT_TRADITIONAL else SCRIPT_SIMPLIFIED },
        ),
    )

    private val TRADITIONAL_CHINESE_REGIONS = setOf("TW", "HK", "MO")

    /**
     * Banderas que cambian según el país del usuario: solo la del idioma que más se habla allí, y
     * solo en estos países. Idioma -> (país -> bandera). Fuera de ellos cada idioma lleva la suya
     * de siempre. Donde se escribe el chino tradicional va la de Taiwán, también en Hong Kong y Macao.
     *
     * Norma: por defecto, la bandera del país donde nació el idioma; un país entra aquí solo si
     * habla una variante con muchos cambios o si a su gente le molestaría ver la otra bandera.
     */
    private val REGIONAL_FLAGS: Map<String, Map<String, Int>> = mapOf(
        "pt" to mapOf("BR" to R.drawable.flag_brazil),
        "en" to mapOf("US" to R.drawable.flag_united_states),
        // En Montenegro, la de Serbia: en el censo de 2023 el serbio superó al montenegrino.
        "sr" to mapOf(
            "RS" to R.drawable.flag_serbia,
            "ME" to R.drawable.flag_serbia,
            "HR" to R.drawable.flag_croatia,
        ),
        "ar" to mapOf("SA" to R.drawable.flag_arabia),
        "sw" to mapOf("TZ" to R.drawable.flag_tanzania),
        "fa" to mapOf(
            "TJ" to R.drawable.flag_tajikistan,
            "UZ" to R.drawable.flag_tajikistan,
            "AF" to R.drawable.flag_afghanistan,
        ),
        "zh" to TRADITIONAL_CHINESE_REGIONS.associateWith { R.drawable.flag_taiwan },
        "ko" to mapOf("KP" to R.drawable.flag_north_korea),
    )

    @DrawableRes
    private fun flagFor(language: String, @DrawableRes default: Int): Int =
        REGIONAL_FLAGS[language]?.get(region) ?: default

    /** El selector de alfabeto de [language], o null si ese idioma solo tiene uno. */
    fun scriptChoice(language: Language): ScriptChoice? =
        SCRIPT_CHOICES.firstOrNull { language.matches(it.language) }

    /**
     * El alfabeto de [choice]: el que el usuario haya elegido en Ajustes y, si todavía no ha
     * elegido, el que le toca por su país.
     */
    fun script(choice: ScriptChoice): String =
        prefs.getString(choice.prefKey, null) ?: choice.defaultFor(region)

    /**
     * Elige el alfabeto de [choice] (uno de los `code` de sus opciones) y lo recuerda. Si ese
     * idioma es el activo, lo vuelve a aplicar con el alfabeto nuevo (eso recrea sola cualquier
     * Activity viva).
     */
    fun setScript(choice: ScriptChoice, script: String) {
        if (script == script(choice)) return
        prefs.edit().putString(choice.prefKey, script).apply()
        languages = null
        if (current().matches(choice.language)) AppCompatDelegate.setApplicationLocales(localesFor(current()))
    }

    private fun scripted(choice: ScriptChoice): Language {
        val selected = script(choice)
        val option = choice.options.firstOrNull { it.code == selected } ?: choice.options.first()
        return Language(option.tag, option.nativeName, flagFor(choice.language, choice.flag), choice.aliases)
    }

    private fun scripted(language: String): Language = scripted(SCRIPT_CHOICES.first { it.language == language })

    private fun language(
        tag: String,
        nativeName: String,
        @DrawableRes flag: Int,
        aliases: Set<String> = emptySet(),
    ) = Language(tag, nativeName, flagFor(tag, flag), aliases)

    /**
     * En este orden se pintan en la cuadrícula de Ajustes (5 columnas x 6 filas). Los idiomas de
     * [SCRIPT_CHOICES] son una sola celda cuya variante depende del alfabeto elegido (ver
     * [scripted]). El hebreo es "he" para BCP-47 pero Java/Android pueden devolver el antiguo "iw".
     */
    val LANGUAGES: List<Language>
        get() = languages ?: buildLanguages().also { languages = it }

    private var languages: List<Language>? = null

    private fun buildLanguages(): List<Language> = listOf(
        language("es", "Español", R.drawable.flag_spain),
        language("pt", "Português", R.drawable.flag_portugal),
        language("fr", "Français", R.drawable.flag_france),
        language("it", "Italiano", R.drawable.flag_italy),
        language("el", "Ελληνικά", R.drawable.flag_greece),
        language("en", "English", R.drawable.flag_britain),
        language("de", "Deutsch", R.drawable.flag_germany),
        language("nl", "Nederlands", R.drawable.flag_netherlands),
        language("sv", "Svenska", R.drawable.flag_sweden),
        language("pl", "Polski", R.drawable.flag_poland),
        scripted("sr"),
        language("uk", "Українська", R.drawable.flag_ukraine),
        language("ru", "Русский", R.drawable.flag_russia),
        language("tr", "Türkçe", R.drawable.flag_turkey),
        scripted("uz"),
        language("sw", "Kiswahili", R.drawable.flag_east_african_community),
        language("he", "עברית", R.drawable.flag_israel, aliases = setOf("iw")),
        language("ar", "العربية", R.drawable.flag_arab_league),
        scripted("fa"),
        language("ur", "اردو", R.drawable.flag_pakistan),
        language("hi", "हिन्दी", R.drawable.flag_india),
        language("bn", "বাংলা", R.drawable.flag_bangladesh),
        scripted("zh"),
        language("ja", "日本語", R.drawable.flag_japan),
        language("ko", "한국어", R.drawable.flag_korea),
        language("vi", "Tiếng Việt", R.drawable.flag_vietnam),
        language("th", "ไทย", R.drawable.flag_thailand),
        language("id", "Bahasa Indonesia", R.drawable.flag_indonesia, aliases = setOf("in")),
        language("ms", "Bahasa Melayu", R.drawable.flag_malaysia),
        language("fil", "Filipino", R.drawable.flag_philippines, aliases = setOf("tl")),
    )

    // Perezoso a propósito: [LANGUAGES] no se puede construir hasta que [init] haya fijado el país.
    private val ENGLISH by lazy { LANGUAGES.first { it.tag == "en" } }

    private fun find(language: String?): Language? = LANGUAGES.firstOrNull { it.matches(language) }

    /**
     * Si el usuario todavía no ha elegido idioma a mano (instalación recién hecha, sin ningún
     * `AppCompatDelegate.setApplicationLocales` previo), fija el del sistema si está soportado, e
     * inglés en cualquier otro caso. Hay que llamarlo lo antes posible
     * -[com.untar.ultimusic.UltiMusicApp.onCreate], antes de que exista ninguna pantalla-, porque en
     * caso contrario el primer arranque con un idioma no soportado se pintaría con el `values/` por
     * defecto, es decir español, no inglés.
     *
     * Si ya hay un idioma elegido -por el usuario o por una llamada anterior de este mismo método-
     * no hace nada: no hay que pisar la elección de vuelta cada vez que arranca la aplicación.
     */
    fun applyDefaultIfUnset() {
        val locales = AppCompatDelegate.getApplicationLocales()
        if (!locales.isEmpty) {
            // Elecciones guardadas antes de forzar las cifras occidentales (ver [localesFor]):
            // se vuelven a aplicar con la extensión para que no sigan mezclando sistemas numéricos.
            // Lo mismo si lo guardado es un idioma de varios alfabetos en otro que el de hoy (elegido
            // antes de que existiera esa variante, o con el país cambiado): se vuelve a aplicar la suya.
            // Se compara también el idioma porque el persa en cirílico es otro código ("tg").
            val stored = locales[0]
            if (stored != null) {
                val language = find(stored.language) ?: ENGLISH
                val staleDigits = stored.getUnicodeLocaleType("nu") != LATIN_DIGITS
                val expected = Locale.forLanguageTag(language.tag)
                val staleScript = scriptChoice(language) != null &&
                    (stored.language != expected.language || stored.script != expected.script)
                if (staleDigits || staleScript) AppCompatDelegate.setApplicationLocales(localesFor(language))
            }
            return
        }
        val target = find(Locale.getDefault().language) ?: ENGLISH
        AppCompatDelegate.setApplicationLocales(localesFor(target))
    }

    private const val LATIN_DIGITS = "latn"

    /**
     * El locale de [language] con las cifras forzadas a las occidentales (0-9) mediante la
     * extensión Unicode `-u-nu-latn`. Sin ella, en árabe, persa, urdu, bengalí... lo que se
     * formatea con el locale (`getString(id, n)`, `"%d".format(n)`) sale con las cifras propias
     * del idioma, mientras que lo que se concatena a pelo (`"$n"`) sale en 0-9, y ambos sistemas
     * acaban entremezclados en la misma pantalla. La extensión no afecta a la elección de la
     * carpeta `values-xx`, que solo mira idioma y región.
     */
    private fun localesFor(language: Language): LocaleListCompat =
        LocaleListCompat.create(
            Locale.Builder()
                .setLanguageTag(language.tag)
                .setUnicodeLocaleKeyword("nu", LATIN_DIGITS)
                .build()
        )

    /** El idioma activo ahora mismo (para marcar qué bandera va seleccionada). */
    fun current(): Language {
        val locales = AppCompatDelegate.getApplicationLocales()
        val language = if (!locales.isEmpty) locales[0]?.language else Locale.getDefault().language
        return find(language) ?: ENGLISH
    }

    /** Cambia el idioma de toda la aplicación. Sin efecto si [language] ya es el idioma activo. */
    fun select(language: Language) {
        if (current() == language) return
        AppCompatDelegate.setApplicationLocales(localesFor(language))
    }
}
