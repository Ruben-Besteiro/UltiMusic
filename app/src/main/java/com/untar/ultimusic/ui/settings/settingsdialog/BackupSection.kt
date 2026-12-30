package com.untar.ultimusic.ui.settings.settingsdialog

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import com.untar.ultimusic.R
import com.untar.ultimusic.data.backup.BackupArchive
import com.untar.ultimusic.helpers.dialogs.ConfirmDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Exportar e importar la copia de seguridad (ver [BackupArchive]). */
class BackupSection(fragment: Fragment) : SettingsSection(fragment) {

    override fun bind(view: View) {
        view.findViewById<View>(R.id.btnExportBackup).setOnClickListener {
            if (!backupInProgress) exportBackupLauncher.launch(BackupArchive.suggestedName())
        }
        view.findViewById<View>(R.id.btnImportBackup).setOnClickListener {
            // Algunos gestores de archivos no etiquetan los .zip como application/zip.
            if (!backupInProgress) importBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed"))
        }
    }

    private val exportBackupLauncher =
        fragment.registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            if (uri == null) return@registerForActivityResult
            runBackupTask { app ->
                val ok = BackupArchive.export(app, uri)
                Toast.makeText(
                    app,
                    if (ok) R.string.settings_backup_export_done else R.string.settings_backup_export_failed,
                    Toast.LENGTH_LONG
                ).show()
            }
        }

    private val importBackupLauncher =
        fragment.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@registerForActivityResult
            ConfirmDialog.show(
                context, R.string.settings_backup_import, context.getString(R.string.settings_backup_import_confirm),
                playerViewModel.accentTarget.value
            ) { importBackup(uri) }
        }

    private fun importBackup(uri: Uri) = runBackupTask { app ->
        when (BackupArchive.import(app, uri)) {
            BackupArchive.ImportResult.OK -> {
                // Como al restaurar la antigua copia de la BD: la nueva solo entra al arrancar de
                // cero (ver UltiMusicDatabase.restoreFromBackupIfNeeded), así que se reinicia ya.
                Toast.makeText(app, R.string.settings_backup_import_done, Toast.LENGTH_LONG).show()
                delay(1000)   // que dé tiempo a verse antes de que muera el proceso
                app.packageManager.getLaunchIntentForPackage(app.packageName)?.let {
                    app.startActivity(
                        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    )
                }
                Process.killProcess(Process.myPid())
            }
            BackupArchive.ImportResult.TOO_NEW -> Toast.makeText(app, R.string.settings_backup_import_too_new, Toast.LENGTH_LONG).show()
            BackupArchive.ImportResult.INVALID -> Toast.makeText(app, R.string.settings_backup_import_invalid, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Lanza [block] con un aviso de "trabajando" y sin permitir otra a la vez. Va en [backupScope]
     * (de proceso), no en el del fragmento: si el usuario cierra Ajustes a mitad, la importación
     * tiene que llegar igual al reinicio, y el aviso final salir igual (con el contexto de la app).
     */
    private fun runBackupTask(block: suspend (Context) -> Unit) {
        val app = context.applicationContext
        backupInProgress = true
        Toast.makeText(app, R.string.settings_backup_working, Toast.LENGTH_SHORT).show()
        backupScope.launch {
            try {
                block(app)
            } finally {
                backupInProgress = false
            }
        }
    }

    private companion object {
        /** Ver [runBackupTask]: sobrevive al fragmento. */
        val backupScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

        @Volatile
        var backupInProgress = false
    }
}
