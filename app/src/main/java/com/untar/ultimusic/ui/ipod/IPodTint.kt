package com.untar.ultimusic.ui.ipod

import android.content.res.ColorStateList
import android.view.View
import android.widget.SeekBar
import com.untar.ultimusic.R
import com.untar.ultimusic.appearance.DynamicColor
import com.untar.ultimusic.data.ThemePreferences
import com.untar.ultimusic.helpers.views.AccentTint
import com.untar.ultimusic.ui.common.GradientStrokeDrawable
import com.untar.ultimusic.ui.common.ValueRuler

/**
 * El color dinámico en el cuerpo del iPod: botones, barra de progreso, regla, contornos y relleno.
 *
 * Es el sitio donde se ve mejor la regla de los dos amarillos (ver [AccentTint]): todo lo que en el XML
 * era `um_gold` lleva el acento tal cual, y lo que era `um_gold_dark` (solo el relleno del cuerpo) lo
 * lleva atenuado ([DynamicColor.dark]).
 */
class IPodTint(private val view: View) {

    private class Stroke(val id: Int, val width: Int, val oval: Boolean, val radiusDp: Float, val fill: Int? = null)

    private val surface = view.context.getColor(R.color.um_surface_variant)

    // Aquí es donde se define qué tendrá el gradiente. Si no está aquí, no lo tiene. Sin fill, el
    // relleno es el acento atenuado.
    private val strokes = listOf(
        Stroke(R.id.ipodBody, R.dimen.ipod_stroke_body, false, 28f),
        Stroke(R.id.topBox, R.dimen.ipod_stroke_display, false, 12f, view.context.getColor(R.color.um_cover_placeholder))
    ) + listOf(R.id.infoBox, R.id.lyricsBox, R.id.videoOffsetBox).map {
        Stroke(it, R.dimen.ipod_stroke_info_box, false, 10f, surface)
    } + Stroke(R.id.buttonRow, R.dimen.ipod_stroke_info_box, false, 100f, surface) +
        BUTTONS.map { Stroke(it, R.dimen.ipod_stroke_button_ring, true, 0f, surface) }

    fun apply(accent: Int) {
        AccentTint.icons(view, accent, *BUTTONS)
        view.findViewById<SeekBar>(R.id.ipodProgress).progressTintList = ColorStateList.valueOf(accent)
        view.findViewById<ValueRuler>(R.id.ipodOffsetRuler).accentColor = accent

        // Oscuro: claro arriba -> acento abajo. Claro: al revés, acento arriba -> oscuro abajo (en el
        // tema claro DynamicColor.light ya devuelve el tono oscuro, ver DynamicColor.themed).
        val tone = DynamicColor.light(accent)
        val isLight = ThemePreferences.isLight()
        val start = if (isLight) accent else tone
        val end = if (isLight) tone else accent
        for (stroke in strokes) {
            val target = view.findViewById<View>(stroke.id) ?: continue
            val fill = stroke.fill ?: DynamicColor.dark(accent)
            // Un `<stroke>` de XML no admite degradado, así que estos fondos se crean aquí la primera
            // vez; las siguientes (cada paso del fundido) solo cambian los colores. El relleno y la
            // geometría replican los drawable/ipod_*.xml, que son el fondo hasta este primer paso.
            val existing = target.background as? GradientStrokeDrawable
            if (existing != null) {
                existing.fillColor = fill
                existing.setStrokeColors(start, end)
            } else {
                target.background = GradientStrokeDrawable(
                    oval = stroke.oval,
                    cornerRadiusPx = stroke.radiusDp * view.resources.displayMetrics.density,
                    strokeWidthPx = view.resources.getDimension(stroke.width),
                    fillColor = fill,
                    strokeStart = start,
                    strokeEnd = end
                )
            }
        }
    }

    private companion object {
        val BUTTONS = intArrayOf(R.id.btnMenu, R.id.btnPrev, R.id.btnNext, R.id.btnPlayPauseBig, R.id.btnSongMenu)
    }
}
