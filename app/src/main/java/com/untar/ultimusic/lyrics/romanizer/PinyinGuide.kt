package com.untar.ultimusic.lyrics.romanizer

import java.text.Normalizer

/** Pinyin -> guía fonética "a la inglesa" (el paso [LyricsRomanizer.Target.PHONETIC]). */
object PinyinGuide {

    /** Todas las sílabas del pinyin (sin tono), para partir palabras como "zhongguo" en sílabas. */
    private val PINYIN_SYLLABLES: Set<String> = """
        a ai an ang ao
        ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu
        pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu
        ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu
        fa fan fang fei fen feng fo fou fu
        da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan dui dun duo
        ta tai tan tang tao te teng ti tian tiao tie ting tong tou tu tuan tui tun tuo
        na nai nan nang nao ne nei nen neng ni nian niang niao nie nin ning niu nong nou nu nuan nun nuo nü nüe
        la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lun luo lü lüe
        ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo
        ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo
        ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo
        ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun
        qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun
        xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun
        zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo
        cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo
        sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo
        ra ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo
        za zai zan zang zao ze zei zen zeng zi zong zou zu zuan zui zun zuo
        ca cai can cang cao ce cen ceng ci cong cou cu cuan cui cun cuo
        sa sai san sang sao se sen seng si song sou su suan sui sun suo
        ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun
        wa wai wan wang wei wen weng wo wu
        e ei en eng er o ou
    """.split(Regex("""\s+""")).filter { it.isNotEmpty() }.toSet()

    private const val MAX_SYLLABLE = 6 // zhuang, chuang, shuang

    /** Iniciales del pinyin, los dígrafos primero. */
    private val INITIALS = listOf(
        "zh", "ch", "sh", "b", "p", "m", "f", "d", "t", "n", "l", "g", "k", "h", "j", "q", "x", "r", "z", "c", "s", "y", "w"
    )
    private val INITIAL_GUIDE = mapOf(
        "b" to "p", "g" to "k", "d" to "t", "x" to "sh", "z" to "ts", "c" to "ts", "q" to "ch", "j" to "ch", "zh" to "ch"
    )
    /** Iniciales tras las que la "i" es la vocal "vacía" (zi, shi, ri...), que no suena a i. */
    private val EMPTY_I_INITIALS = setOf("z", "c", "s", "zh", "ch", "sh", "r")

    /** Marcas de tono combinantes, por tono (1-4). */
    private const val TONE_MARKS = "̄́̌̀"

    private val PINYIN_WORD = Regex("""[\p{L}\p{M}']+""")
    private val LATIN_WORD = Regex("""[\p{IsLatin}\p{M}']+""")

    /**
     * Pasa la línea en pinyin [pinyin] (de Google o de ICU) a una guía de pronunciación para quien
     * lee "a la inglesa", conservando los tonos:
     *  - iniciales: b→p, g→k, d→t, x→sh, z/c→ts, j/q/zh→ch (se pierde la aspiración, asumido);
     *  - la "u" que es ü tras j/q/x/y se escribe ü (jù→chǜ, para no confundirse con chù);
     *  - la "i" vacía tras z/c/s/zh/ch/sh/r se escribe ɨ (shì→shɨ̀, sì→sɨ̀);
     *  - la "e" sola de la sílaba se escribe ə (de→tə, hē→hə̄); en ie/üe/ei/en/eng/er no se toca;
     *  - finales abreviadas expandidas: iu→iou, ui→uei, un→uen, ian→ien (y yan→yen).
     * Las palabras latinas que ya estaban en la letra original ([original]) se dejan tal cual, y
     * cualquier palabra que no se pueda partir en sílabas de pinyin, también.
     */
    fun fromPinyin(original: String, pinyin: String): String {
        val keep = LATIN_WORD.findAll(original).map { it.value.lowercase() }.toSet()
        return PINYIN_WORD.replace(pinyin) { m ->
            if (m.value.lowercase() in keep) m.value else wordToGuide(m.value) ?: m.value
        }
    }

    private fun wordToGuide(word: String): String? {
        // Letras base en minúscula (ü como 'ü') y el tono de cada una (0 = sin marca).
        val base = StringBuilder()
        val tones = mutableListOf<Int>()
        for (ch in Normalizer.normalize(word, Normalizer.Form.NFD)) {
            val tone = TONE_MARKS.indexOf(ch) + 1
            when {
                ch == '̈' -> {
                    if (base.isEmpty() || base.last() != 'u') return null
                    base.setCharAt(base.length - 1, 'ü')
                }
                tone > 0 -> {
                    if (tones.isEmpty()) return null
                    tones[tones.size - 1] = tone
                }
                ch == '\'' || ch.isLetter() -> {
                    base.append(ch.lowercaseChar())
                    tones.add(0)
                }
                else -> return null
            }
        }
        val s = base.toString()
        val out = StringBuilder()
        var from = 0
        // El apóstrofo (xī'ān) es un corte de sílaba seguro: se conserva y se parte cada trozo.
        while (from <= s.length) {
            val to = s.indexOf('\'', from).let { if (it < 0) s.length else it }
            val ends = segmentPinyin(s, from, to) ?: return null
            var a = from
            for (b in ends) {
                val tone = (a until b).map { tones[it] }.firstOrNull { it > 0 } ?: 0
                out.append(applyTone(syllableToGuide(s.substring(a, b)), tone))
                a = b
            }
            if (to < s.length) out.append('\'')
            from = to + 1
        }
        if (out.isEmpty()) return null
        if (word.first().isUpperCase()) out.setCharAt(0, out[0].uppercaseChar())
        return out.toString()
    }

    /** Fines de cada sílaba de s[from, to) (la más larga primero, retrocediendo si el resto no
     *  encaja), o null si no es pinyin. */
    private fun segmentPinyin(s: String, from: Int, to: Int): List<Int>? {
        if (from == to) return emptyList()
        for (len in minOf(MAX_SYLLABLE, to - from) downTo 1) {
            if (s.substring(from, from + len) in PINYIN_SYLLABLES) {
                segmentPinyin(s, from + len, to)?.let { return listOf(from + len) + it }
            }
        }
        return null
    }

    private fun syllableToGuide(syllable: String): String {
        val initial = INITIALS.firstOrNull { syllable.startsWith(it) && syllable.length > it.length }.orEmpty()
        var final = syllable.substring(initial.length)
        if (initial in setOf("j", "q", "x", "y") && final.startsWith("u")) final = "ü" + final.substring(1)
        final = when {
            initial in EMPTY_I_INITIALS && final == "i" -> "ɨ"
            final == "e" && initial != "y" -> "ə"
            final == "iu" -> "iou"
            final == "ui" -> "uei"
            final == "un" -> "uen"
            final == "ian" -> "ien"
            initial == "y" && final == "an" -> "en"
            else -> final
        }
        return (INITIAL_GUIDE[initial] ?: initial) + final
    }

    /** Pone el tono en la vocal que toca según la norma del pinyin: a, si no e/ə, si no o, si no
     *  la última vocal (así iou lo lleva en la o, uei en la e...). */
    private fun applyTone(syllable: String, tone: Int): String {
        if (tone == 0) return syllable
        val idx = listOf("a", "eə", "o").firstNotNullOfOrNull { set ->
            syllable.indexOfFirst { it in set }.takeIf { it >= 0 }
        } ?: syllable.indexOfLast { it in "iuüɨ" }
        if (idx < 0) return syllable
        val marked = syllable.substring(0, idx + 1) + TONE_MARKS[tone - 1] + syllable.substring(idx + 1)
        return Normalizer.normalize(marked, Normalizer.Form.NFC)
    }
}
