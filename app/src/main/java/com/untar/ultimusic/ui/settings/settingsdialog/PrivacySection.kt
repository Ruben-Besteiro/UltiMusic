package com.untar.ultimusic.ui.settings.settingsdialog

import android.content.res.ColorStateList
import android.view.View
import androidx.fragment.app.Fragment
import com.google.android.material.materialswitch.MaterialSwitch
import com.untar.ultimusic.R
import com.untar.ultimusic.appearance.DynamicColor
import com.untar.ultimusic.data.HermeticModePreferences
import com.untar.ultimusic.services.android.openLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Sección de privacidad: el modo hermético y el enlace a la política de privacidad. */
class PrivacySection(fragment: Fragment) : SettingsSection(fragment) {

    private lateinit var hermeticSwitch: MaterialSwitch
    private var defaultTrackTint: ColorStateList? = null

    override fun bind(view: View) {
        hermeticSwitch = view.findViewById(R.id.hermeticModeSwitch)
        defaultTrackTint = hermeticSwitch.trackTintList
        hermeticSwitch.isChecked = HermeticModePreferences.isOn
        hermeticSwitch.setOnCheckedChangeListener { _, checked -> HermeticModePreferences.set(checked) }
        // Lo abre el navegador, no la app: también con el modo hermético.
        view.findViewById<View>(R.id.btnPrivacyPolicy).setOnClickListener { context.openLink(PRIVACY_POLICY_URL) }
    }

    override fun observe(scope: CoroutineScope) {
        scope.launch { HermeticModePreferences.enabled.collect { hermeticSwitch.isChecked = it } }
    }

    override fun tint(accent: Int) {
        hermeticSwitch.trackTintList = DynamicColor.switchTrackTint(accent, defaultTrackTint)
    }

    private companion object {
        /** `docs/privacy-policy.html` del repositorio, publicado con GitHub Pages. Google Play exige
         *  poder verla desde la propia app. */
        const val PRIVACY_POLICY_URL = "https://ruben-besteiro.github.io/UltiMusic/privacy-policy.html"
    }
}
