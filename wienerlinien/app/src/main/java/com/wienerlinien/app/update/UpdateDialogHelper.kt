package com.wienerlinien.app.update

import android.app.Activity
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.wienerlinien.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

object UpdateDialogHelper {

    fun showUpdateDialog(
        activity: Activity,
        scope: CoroutineScope,
        updateInfo: UpdateInfo,
        updateManager: AppUpdateManager
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_app_update, null)

        val titleView: TextView = view.findViewById(R.id.updateTitle)
        val versionText: TextView = view.findViewById(R.id.updateVersionText)
        val changelogView: TextView = view.findViewById(R.id.updateChangelog)
        val progressBar: LinearProgressIndicator = view.findViewById(R.id.updateProgressBar)
        val statusText: TextView = view.findViewById(R.id.updateStatusText)
        val laterBtn: MaterialButton = view.findViewById(R.id.updateLaterBtn)
        val updateNowBtn: MaterialButton = view.findViewById(R.id.updateNowBtn)

        titleView.text = activity.getString(R.string.update_title)
        versionText.text = activity.getString(R.string.update_ready, updateInfo.versionName)
        changelogView.text = updateInfo.changelog?.takeIf { it.isNotBlank() }
            ?: activity.getString(R.string.update_default_changelog)

        val dialog = MaterialAlertDialogBuilder(activity)
            .setView(view)
            .setCancelable(!updateInfo.isMandatory)
            .create()

        if (updateInfo.isMandatory) {
            laterBtn.visibility = View.GONE
        } else {
            laterBtn.setOnClickListener {
                dialog.dismiss()
            }
        }

        updateNowBtn.setOnClickListener {
            updateNowBtn.isEnabled = false
            updateNowBtn.text = activity.getString(R.string.update_button_downloading)
            laterBtn.isEnabled = false
            progressBar.isIndeterminate = true
            progressBar.visibility = View.VISIBLE
            statusText.visibility = View.VISIBLE
            statusText.text = activity.getString(R.string.update_connecting)

            scope.launch {
                val result = updateManager.downloadApk(updateInfo) { progress ->
                    if (activity.isFinishing || activity.isDestroyed) return@downloadApk
                    if (progressBar.isIndeterminate) {
                        progressBar.isIndeterminate = false
                    }
                    progressBar.progress = progress
                    statusText.text = activity.getString(R.string.update_progress, progress)
                }

                if (activity.isFinishing || activity.isDestroyed) return@launch

                result.onSuccess { apkFile ->
                    statusText.text = activity.getString(R.string.update_complete)
                    if (dialog.isShowing) {
                        dialog.dismiss()
                    }
                    updateManager.installApk(apkFile)
                }

                result.onFailure { error ->
                    progressBar.visibility = View.GONE
                    statusText.text = activity.getString(R.string.update_failed, error.message)
                    updateNowBtn.isEnabled = true
                    updateNowBtn.text = activity.getString(R.string.retry)
                    laterBtn.isEnabled = true
                    Toast.makeText(activity, activity.getString(R.string.update_failed, error.message), Toast.LENGTH_LONG).show()
                }
            }
        }

        dialog.show()
    }
}
