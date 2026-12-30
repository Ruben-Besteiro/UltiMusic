package com.untar.ultimusic.appearance

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ImageSpan
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import com.untar.ultimusic.R

/**
 * Bandera de un país a partir de su código ISO 3166-1 alfa-2 (el que guarda
 * [com.untar.ultimusic.data.db.entities.ArtistEntity.country]).
 *
 * Cubre los códigos de país que usa MusicBrainz: los ISO normales (también territorios como "PR"
 * o "GI", que MusicBrainz trata como país propio), Kosovo ("XK") y los países desaparecidos con
 * la bandera de su última época: Unión Soviética ("SU"), Yugoslavia socialista con estrella
 * ("YU"), Alemania del Este con escudo ("XG"), Antillas Neerlandesas de 5 estrellas ("AN") y
 * Checoslovaquia ("XC", la del triángulo, que es la misma que la checa) y Serbia y Montenegro
 * ("CS"). Un código sin entrada devuelve null y no se pinta nada; añadir una bandera es ampliar
 * [FLAGS], sin volver a buscar.
 *
 * Elecciones a sabiendas de que no son del todo correctas (decisión del usuario, para que no se
 * quede ningún país sin bandera): "BQ" (Bonaire, San Eustaquio y Saba, que MusicBrainz agrupa y
 * cada isla tiene la suya) usa la de las Antillas Neerlandesas; Afganistán ("AF") la de los
 * talibanes; Sáhara Occidental ("EH") la de la República Saharaui; San Bartolomé ("BL") y San
 * Martín ("MF") sus banderas locales; la Antártida ("AQ"), que no tiene ninguna oficial, la "True
 * South" (MusicBrainz tiene ~20 artistas ahí, casi todos de broma). Inglaterra, Escocia, Gales e Irlanda del Norte no hacen
 * falta: MusicBrainz da "GB" para sus artistas. `flag_arabia` es la de Arabia Saudí ("SA"); la de
 * la Comunidad de África Oriental es solo para el selector de idioma.
 */
object CountryFlags {

    private val FLAGS: Map<String, Int> = mapOf(
        "AD" to R.drawable.flag_andorra,
        "AE" to R.drawable.flag_united_arab_emirates,
        "AF" to R.drawable.flag_afghanistan,
        "AG" to R.drawable.flag_antigua_and_barbuda,
        "AI" to R.drawable.flag_anguilla,
        "AL" to R.drawable.flag_albania,
        "AM" to R.drawable.flag_armenia,
        "AN" to R.drawable.flag_netherlands_antilles,
        "AO" to R.drawable.flag_angola,
        "AQ" to R.drawable.flag_antarctica,
        "AR" to R.drawable.flag_argentina,
        "AS" to R.drawable.flag_american_samoa,
        "AT" to R.drawable.flag_austria,
        "AU" to R.drawable.flag_australia,
        "AW" to R.drawable.flag_aruba,
        "AX" to R.drawable.flag_aland,
        "AZ" to R.drawable.flag_azerbaijan,
        "BA" to R.drawable.flag_bosnia_and_herzegovina,
        "BB" to R.drawable.flag_barbados,
        "BD" to R.drawable.flag_bangladesh,
        "BE" to R.drawable.flag_belgium,
        "BF" to R.drawable.flag_burkina_faso,
        "BG" to R.drawable.flag_bulgaria,
        "BH" to R.drawable.flag_bahrain,
        "BI" to R.drawable.flag_burundi,
        "BJ" to R.drawable.flag_benin,
        "BL" to R.drawable.flag_saint_barthelemy,
        "BM" to R.drawable.flag_bermuda,
        "BN" to R.drawable.flag_brunei,
        "BO" to R.drawable.flag_bolivia,
        "BQ" to R.drawable.flag_netherlands_antilles,
        "BR" to R.drawable.flag_brazil,
        "BS" to R.drawable.flag_bahamas,
        "BT" to R.drawable.flag_bhutan,
        "BW" to R.drawable.flag_botswana,
        "BY" to R.drawable.flag_belarus,
        "BZ" to R.drawable.flag_belize,
        "CA" to R.drawable.flag_canada,
        "CD" to R.drawable.flag_dr_congo,
        "CF" to R.drawable.flag_central_african_republic,
        "CG" to R.drawable.flag_congo,
        "CH" to R.drawable.flag_switzerland,
        "CI" to R.drawable.flag_ivory_coast,
        "CK" to R.drawable.flag_cook_islands,
        "CL" to R.drawable.flag_chile,
        "CM" to R.drawable.flag_cameroon,
        "CN" to R.drawable.flag_china,
        "CO" to R.drawable.flag_colombia,
        "CR" to R.drawable.flag_costa_rica,
        "CS" to R.drawable.flag_serbia_and_montenegro,
        "CU" to R.drawable.flag_cuba,
        "CV" to R.drawable.flag_cape_verde,
        "CW" to R.drawable.flag_curacao,
        "CX" to R.drawable.flag_christmas_island,
        "CY" to R.drawable.flag_cyprus,
        "CZ" to R.drawable.flag_czechia,
        "DE" to R.drawable.flag_germany,
        "DJ" to R.drawable.flag_djibouti,
        "DK" to R.drawable.flag_denmark,
        "DM" to R.drawable.flag_dominica,
        "DO" to R.drawable.flag_dominican_republic,
        "DZ" to R.drawable.flag_algeria,
        "EC" to R.drawable.flag_ecuador,
        "EE" to R.drawable.flag_estonia,
        "EG" to R.drawable.flag_egypt,
        "EH" to R.drawable.flag_western_sahara,
        "ER" to R.drawable.flag_eritrea,
        "ES" to R.drawable.flag_spain,
        "ET" to R.drawable.flag_ethiopia,
        "FI" to R.drawable.flag_finland,
        "FJ" to R.drawable.flag_fiji,
        "FK" to R.drawable.flag_falkland_islands,
        "FM" to R.drawable.flag_micronesia,
        "FO" to R.drawable.flag_faroe_islands,
        "FR" to R.drawable.flag_france,
        "GA" to R.drawable.flag_gabon,
        "GB" to R.drawable.flag_britain,
        "GD" to R.drawable.flag_grenada,
        "GE" to R.drawable.flag_georgia,
        "GG" to R.drawable.flag_guernsey,
        "GH" to R.drawable.flag_ghana,
        "GI" to R.drawable.flag_gibraltar,
        "GL" to R.drawable.flag_greenland,
        "GM" to R.drawable.flag_gambia,
        "GN" to R.drawable.flag_guinea,
        "GQ" to R.drawable.flag_equatorial_guinea,
        "GR" to R.drawable.flag_greece,
        "GS" to R.drawable.flag_south_georgia,
        "GT" to R.drawable.flag_guatemala,
        "GU" to R.drawable.flag_guam,
        "GW" to R.drawable.flag_guinea_bissau,
        "GY" to R.drawable.flag_guyana,
        "HK" to R.drawable.flag_hong_kong,
        "HN" to R.drawable.flag_honduras,
        "HR" to R.drawable.flag_croatia,
        "HT" to R.drawable.flag_haiti,
        "HU" to R.drawable.flag_hungary,
        "ID" to R.drawable.flag_indonesia,
        "IE" to R.drawable.flag_ireland,
        "IL" to R.drawable.flag_israel,
        "IM" to R.drawable.flag_isle_of_man,
        "IN" to R.drawable.flag_india,
        "IO" to R.drawable.flag_british_indian_ocean_territory,
        "IQ" to R.drawable.flag_iraq,
        "IR" to R.drawable.flag_iran,
        "IS" to R.drawable.flag_iceland,
        "IT" to R.drawable.flag_italy,
        "JE" to R.drawable.flag_jersey,
        "JM" to R.drawable.flag_jamaica,
        "JO" to R.drawable.flag_jordan,
        "JP" to R.drawable.flag_japan,
        "KE" to R.drawable.flag_kenya,
        "KG" to R.drawable.flag_kyrgyzstan,
        "KH" to R.drawable.flag_cambodia,
        "KI" to R.drawable.flag_kiribati,
        "KM" to R.drawable.flag_comoros,
        "KN" to R.drawable.flag_saint_kitts_and_nevis,
        "KP" to R.drawable.flag_north_korea,
        "KR" to R.drawable.flag_korea,
        "KW" to R.drawable.flag_kuwait,
        "KY" to R.drawable.flag_cayman_islands,
        "KZ" to R.drawable.flag_kazakhstan,
        "LA" to R.drawable.flag_laos,
        "LB" to R.drawable.flag_lebanon,
        "LC" to R.drawable.flag_saint_lucia,
        "LI" to R.drawable.flag_liechtenstein,
        "LK" to R.drawable.flag_sri_lanka,
        "LR" to R.drawable.flag_liberia,
        "LS" to R.drawable.flag_lesotho,
        "LT" to R.drawable.flag_lithuania,
        "LU" to R.drawable.flag_luxembourg,
        "LV" to R.drawable.flag_latvia,
        "LY" to R.drawable.flag_libya,
        "MA" to R.drawable.flag_morocco,
        "MC" to R.drawable.flag_monaco,
        "MD" to R.drawable.flag_moldova,
        "ME" to R.drawable.flag_montenegro,
        "MF" to R.drawable.flag_saint_martin,
        "MG" to R.drawable.flag_madagascar,
        "MH" to R.drawable.flag_marshall_islands,
        "MK" to R.drawable.flag_north_macedonia,
        "ML" to R.drawable.flag_mali,
        "MM" to R.drawable.flag_myanmar,
        "MN" to R.drawable.flag_mongolia,
        "MO" to R.drawable.flag_macau,
        "MP" to R.drawable.flag_northern_mariana_islands,
        "MR" to R.drawable.flag_mauritania,
        "MS" to R.drawable.flag_montserrat,
        "MT" to R.drawable.flag_malta,
        "MU" to R.drawable.flag_mauritius,
        "MV" to R.drawable.flag_maldives,
        "MW" to R.drawable.flag_malawi,
        "MX" to R.drawable.flag_mexico,
        "MY" to R.drawable.flag_malaysia,
        "MZ" to R.drawable.flag_mozambique,
        "NA" to R.drawable.flag_namibia,
        "NE" to R.drawable.flag_niger,
        "NF" to R.drawable.flag_norfolk_island,
        "NG" to R.drawable.flag_nigeria,
        "NI" to R.drawable.flag_nicaragua,
        "NL" to R.drawable.flag_netherlands,
        "NO" to R.drawable.flag_norway,
        "NP" to R.drawable.flag_nepal,
        "NR" to R.drawable.flag_nauru,
        "NU" to R.drawable.flag_niue,
        "NZ" to R.drawable.flag_new_zealand,
        "OM" to R.drawable.flag_oman,
        "PA" to R.drawable.flag_panama,
        "PE" to R.drawable.flag_peru,
        "PF" to R.drawable.flag_french_polynesia,
        "PG" to R.drawable.flag_papua_new_guinea,
        "PH" to R.drawable.flag_philippines,
        "PK" to R.drawable.flag_pakistan,
        "PL" to R.drawable.flag_poland,
        "PM" to R.drawable.flag_saint_pierre_and_miquelon,
        "PN" to R.drawable.flag_pitcairn_islands,
        "PR" to R.drawable.flag_puerto_rico,
        "PS" to R.drawable.flag_palestine,
        "PT" to R.drawable.flag_portugal,
        "PW" to R.drawable.flag_palau,
        "PY" to R.drawable.flag_paraguay,
        "QA" to R.drawable.flag_qatar,
        "RO" to R.drawable.flag_romania,
        "RS" to R.drawable.flag_serbia,
        "RU" to R.drawable.flag_russia,
        "RW" to R.drawable.flag_rwanda,
        "SA" to R.drawable.flag_arabia,
        "SB" to R.drawable.flag_solomon_islands,
        "SC" to R.drawable.flag_seychelles,
        "SD" to R.drawable.flag_sudan,
        "SE" to R.drawable.flag_sweden,
        "SG" to R.drawable.flag_singapore,
        "SI" to R.drawable.flag_slovenia,
        "SK" to R.drawable.flag_slovakia,
        "SL" to R.drawable.flag_sierra_leone,
        "SM" to R.drawable.flag_san_marino,
        "SN" to R.drawable.flag_senegal,
        "SO" to R.drawable.flag_somalia,
        "SR" to R.drawable.flag_suriname,
        "SS" to R.drawable.flag_south_sudan,
        "ST" to R.drawable.flag_sao_tome_and_principe,
        "SU" to R.drawable.flag_soviet_union,
        "SV" to R.drawable.flag_el_salvador,
        "SX" to R.drawable.flag_sint_maarten,
        "SY" to R.drawable.flag_syria,
        "SZ" to R.drawable.flag_eswatini,
        "TC" to R.drawable.flag_turks_and_caicos_islands,
        "TD" to R.drawable.flag_chad,
        "TF" to R.drawable.flag_french_southern_lands,
        "TG" to R.drawable.flag_togo,
        "TH" to R.drawable.flag_thailand,
        "TJ" to R.drawable.flag_tajikistan,
        "TK" to R.drawable.flag_tokelau,
        "TL" to R.drawable.flag_east_timor,
        "TM" to R.drawable.flag_turkmenistan,
        "TN" to R.drawable.flag_tunisia,
        "TO" to R.drawable.flag_tonga,
        "TR" to R.drawable.flag_turkey,
        "TT" to R.drawable.flag_trinidad_and_tobago,
        "TV" to R.drawable.flag_tuvalu,
        "TW" to R.drawable.flag_taiwan,
        "TZ" to R.drawable.flag_tanzania,
        "UA" to R.drawable.flag_ukraine,
        "UG" to R.drawable.flag_uganda,
        "US" to R.drawable.flag_united_states,
        "UY" to R.drawable.flag_uruguay,
        "UZ" to R.drawable.flag_uzbekistan,
        "VA" to R.drawable.flag_vatican,
        "VC" to R.drawable.flag_saint_vincent_and_the_grenadines,
        "VE" to R.drawable.flag_venezuela,
        "VG" to R.drawable.flag_british_virgin_islands,
        "VI" to R.drawable.flag_us_virgin_islands,
        "VN" to R.drawable.flag_vietnam,
        "VU" to R.drawable.flag_vanuatu,
        "WF" to R.drawable.flag_wallis_and_futuna,
        "WS" to R.drawable.flag_samoa,
        "XC" to R.drawable.flag_czechia,
        "XG" to R.drawable.flag_east_germany,
        "XK" to R.drawable.flag_kosovo,
        "YE" to R.drawable.flag_yemen,
        "YU" to R.drawable.flag_yugoslavia,
        "ZA" to R.drawable.flag_south_africa,
        "ZM" to R.drawable.flag_zambia,
        "ZW" to R.drawable.flag_zimbabwe
    )

    @DrawableRes
    fun flagFor(country: String?): Int? = country?.uppercase()?.let { FLAGS[it] }

    /** Países desaparecidos: el sistema no garantiza nombre para sus códigos (ya no son ISO o
     *  nunca lo fueron), así que van como strings propios, traducidos como el resto. */
    private val HISTORICAL_NAMES: Map<String, Int> = mapOf(
        "AN" to R.string.country_netherlands_antilles,
        "CS" to R.string.country_serbia_and_montenegro,
        "SU" to R.string.country_soviet_union,
        "XC" to R.string.country_czechoslovakia,
        "XG" to R.string.country_east_germany,
        "YU" to R.string.country_yugoslavia
    )

    /** Nombre del país en el idioma de la app (el de [context]); el propio código si no se sabe. */
    fun displayName(context: Context, country: String): String {
        val code = country.uppercase()
        HISTORICAL_NAMES[code]?.let { return context.getString(it) }
        val appLocale = context.resources.configuration.locales[0]
        return java.util.Locale.Builder().setRegion(code).build().getDisplayCountry(appLocale)
            .takeIf { it.isNotBlank() } ?: code
    }

    /**
     * [name] seguido de un espacio y la bandera de [country] dentro del propio texto, a [heightPx]
     * de alto, para sitios donde no se puede poner una vista aparte (el título de la barra de la
     * ficha). Sin bandera conocida, [name] tal cual.
     */
    fun withFlag(context: Context, name: String, country: String?, heightPx: Int): CharSequence {
        val res = flagFor(country) ?: return name
        val drawable = ContextCompat.getDrawable(context, res) ?: return name
        val width = heightPx * drawable.intrinsicWidth / drawable.intrinsicHeight.coerceAtLeast(1)
        drawable.setBounds(0, 0, width, heightPx)
        return SpannableStringBuilder(name).append("  ").apply {
            setSpan(ImageSpan(drawable, ImageSpan.ALIGN_BASELINE), length - 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}
