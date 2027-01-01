package dev.tinyasr.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import android.speech.RecognizerIntent
import android.text.Html
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File

/** Clean modal dialogs extracted from MainActivity. */
object MainDialogs {

    /**
     * Per-file model manager. Strictly one-by-one deletion with confirmation
     * for each installed file (no bulk delete action).
     */
    fun showManageModels(
        activity: Activity,
        prefs: Prefs,
        onPackDeleted: (File) -> Unit
    ) {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_manage_models, null)
        val subtitle = view.findViewById<TextView>(R.id.manageSubtitle)
        val emptyView = view.findViewById<TextView>(R.id.manageEmpty)
        val listContainer = view.findViewById<LinearLayout>(R.id.manageList)

        val dialog = AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.manage_packs_title, Formatters.size(ModelStore.totalBytes(activity))))
            .setView(view)
            .setNegativeButton(R.string.close, null)
            .create()

        fun populate() {
            val files = ModelStore.installedFiles(activity)
            dialog.setTitle(activity.getString(R.string.manage_packs_title, Formatters.size(ModelStore.totalBytes(activity))))
            listContainer.removeAllViews()
            if (files.isEmpty()) {
                subtitle.visibility = View.GONE
                emptyView.visibility = View.VISIBLE
                return
            }
            subtitle.visibility = View.VISIBLE
            emptyView.visibility = View.GONE
            val inflater = LayoutInflater.from(activity)
            for (file in files) {
                val row = inflater.inflate(R.layout.item_installed_model, listContainer, false)
                row.findViewById<TextView>(R.id.modelName).text = file.name
                row.findViewById<TextView>(R.id.modelMeta).text = Formatters.describeModelFile(activity, prefs, file)
                val deleteBtn = row.findViewById<ImageButton>(R.id.modelDeleteBtn)
                UiMotion.attachPressScale(deleteBtn, pressedScale = 0.90f)
                deleteBtn.setOnClickListener {
                    UiMotion.haptic(it)
                    confirmDeleteSingleFile(activity, prefs, file) {
                        row.animate()
                            .alpha(0f)
                            .translationX(-row.width * 0.12f)
                            .setDuration(180L)
                            .withEndAction {
                                onPackDeleted(file)
                                populate()
                            }
                            .start()
                    }
                }
                listContainer.addView(row)
            }
        }

        populate()
        dialog.show()
    }

    private fun confirmDeleteSingleFile(
        activity: Activity,
        prefs: Prefs,
        file: File,
        onDeleted: () -> Unit
    ) {
        val fileSize = Formatters.size(file.length())
        AlertDialog.Builder(activity)
            .setTitle(activity.getString(R.string.delete_pack_confirm, file.name))
            .setMessage(activity.getString(R.string.delete_pack_message, file.name, fileSize))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.remove) { _, _ ->
                Engine.get().unload()
                if (ModelStore.deleteFile(activity, file)) {
                    prefs.clearPack(file.name)
                    Toast.makeText(
                        activity,
                        activity.getString(R.string.pack_deleted, file.name),
                        Toast.LENGTH_SHORT
                    ).show()
                    onDeleted()
                }
            }
            .show()
    }

    fun showVoiceInput(
        activity: Activity,
        selectedLang: String,
        speechRequestCode: Int,
        onError: (String) -> Unit
    ) {
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_voice_input, null)
        val statusText = view.findViewById<TextView>(R.id.voiceCurrentStatus)
        val testPickerBtn = view.findViewById<Button>(R.id.voiceTestPickerBtn)
        val openSettingsBtn = view.findViewById<Button>(R.id.voiceOpenSettingsBtn)

        val currentService = try {
            Settings.Secure.getString(activity.contentResolver, "voice_recognition_service")
        } catch (_: Throwable) {
            null
        }
        statusText.text = when {
            currentService.isNullOrBlank() -> activity.getString(R.string.voice_status_unknown)
            currentService.startsWith(activity.packageName) -> activity.getString(R.string.voice_status_active)
            else -> activity.getString(R.string.voice_status_other, currentService.substringAfterLast('/'))
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.voice_dialog_title)
            .setView(view)
            .setNegativeButton(R.string.close, null)
            .create()

        UiMotion.attachPressScale(testPickerBtn)
        UiMotion.attachPressScale(openSettingsBtn)

        testPickerBtn.setOnClickListener {
            UiMotion.haptic(it)
            dialog.dismiss()
            try {
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, selectedLang)
                    putExtra(RecognizerIntent.EXTRA_PROMPT, activity.getString(R.string.sr_default_prompt))
                }
                activity.startActivityForResult(intent, speechRequestCode)
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(activity, R.string.voice_picker_unavailable, Toast.LENGTH_SHORT).show()
            } catch (t: Throwable) {
                onError(t.message ?: t::class.java.simpleName)
            }
        }

        openSettingsBtn.setOnClickListener {
            UiMotion.haptic(it)
            dialog.dismiss()
            try {
                activity.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
                Toast.makeText(activity, R.string.stt_hint, Toast.LENGTH_SHORT).show()
            } catch (_: ActivityNotFoundException) {
                try {
                    activity.startActivity(Intent(Settings.ACTION_SETTINGS))
                    Toast.makeText(activity, R.string.stt_hint, Toast.LENGTH_SHORT).show()
                } catch (_: Throwable) {
                    onError(activity.getString(R.string.stt_manual))
                }
            }
        }

        dialog.show()
    }

    fun showAbout(activity: Activity) {
        val body = Html.fromHtml(activity.getString(R.string.about_text), Html.FROM_HTML_MODE_COMPACT)
        AlertDialog.Builder(activity)
            .setTitle(R.string.how_it_works)
            .setMessage(body)
            .setPositiveButton(R.string.close, null)
            .show()
    }
}
