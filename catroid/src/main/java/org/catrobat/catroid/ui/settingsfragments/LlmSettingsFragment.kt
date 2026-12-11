package org.catrobat.catroid.ui.settingsfragments

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.preference.EditTextPreference
import android.preference.ListPreference
import android.preference.Preference
import android.preference.PreferenceFragment
import android.preference.PreferenceManager
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import org.catrobat.catroid.R
import org.catrobat.catroid.extensions.ai.AiManager
import org.catrobat.catroid.extensions.ai.AiProviderType
import org.catrobat.catroid.ui.AiScriptEditorActivity

class LlmSettingsFragment : PreferenceFragment() {

    companion object {
        const val TAG = "LlmSettingsFragment"
    }

    private lateinit var providerPref: ListPreference
    private lateinit var baseUrlPref: EditTextPreference
    private lateinit var modelPref: EditTextPreference
    private lateinit var apiKeyPref: EditTextPreference
    private lateinit var helpPref: Preference
    private lateinit var openEditorPref: Preference
    private lateinit var openChatPref: Preference

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        addPreferencesFromResource(R.xml.preference_llm)

        providerPref = findPreference(AiManager.PREF_AI_PROVIDER) as ListPreference
        baseUrlPref = findPreference(AiManager.PREF_AI_BASE_URL) as EditTextPreference
        modelPref = findPreference(AiManager.PREF_AI_MODEL) as EditTextPreference
        apiKeyPref = findPreference(AiManager.PREF_AI_API_KEY) as EditTextPreference
        helpPref = findPreference("pref_ai_help_link")
        openEditorPref = findPreference("pref_ai_open_script_editor")
        openChatPref = findPreference("pref_ai_open_chat")

        setupProviderList()
        updateViewsVisibility()

        providerPref.setOnPreferenceChangeListener { _, newValue ->
            val selectedType = AiProviderType.fromString(newValue.toString())

            baseUrlPref.text = selectedType.defaultBaseUrl
            modelPref.text = selectedType.defaultModel

            val prefs = PreferenceManager.getDefaultSharedPreferences(activity)
            prefs.edit()
                .putString(AiManager.PREF_AI_BASE_URL, selectedType.defaultBaseUrl)
                .putString(AiManager.PREF_AI_MODEL, selectedType.defaultModel)
                .apply()

            updateViewsVisibility(selectedType)
            true
        }

        helpPref.setOnPreferenceClickListener {
            val type = AiProviderType.fromString(providerPref.value)
            if (type.helpUrl.isNotEmpty()) {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(type.helpUrl)))
            }
            true
        }

        openEditorPref.setOnPreferenceClickListener {
            startActivity(Intent(activity, AiScriptEditorActivity::class.java))
            true
        }

        openChatPref.setOnPreferenceClickListener {
            showAiChatDialog()
            true
        }
    }

    private fun showAiChatDialog() {
        val ctx = activity ?: return
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
        }
        val chat = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(ctx).apply { addView(chat) }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        fun addMessage(text: String) {
            val tv = TextView(ctx)
            tv.text = text
            tv.textSize = 16f
            tv.setPadding(0, 16, 0, 16)
            chat.addView(tv)
            scroll.post { scroll.fullScroll(ScrollView.FOCUS_DOWN) }
        }
        addMessage("IA: Ola! Me diga o que voce quer criar. Eu vou ajudar voce.")

        val inputRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val etMessage = EditText(ctx).apply {
            hint = "Digite o que voce quer que a IA faca..."
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnSend = Button(ctx).apply { text = "Enviar" }
        inputRow.addView(etMessage)
        inputRow.addView(btnSend)
        root.addView(inputRow)

        btnSend.setOnClickListener {
            val text = etMessage.text.toString().trim()
            if (text.isNotEmpty()) {
                addMessage("Voce: " + text)
                etMessage.text.clear()
                // TODO: Ligar a chamada real ao Gemini aqui.
                addMessage("IA: Geracao ainda nao implementada. Conecte a API do Gemini nas configuracoes.")
            }
        }

        AlertDialog.Builder(ctx)
            .setTitle("Conversa nova com a IA")
            .setView(root)
            .setNegativeButton("Fechar", null)
            .show()
    }

    private fun setupProviderList() {
        val types = AiProviderType.values()
        providerPref.entries = types.map { it.displayName }.toTypedArray()
        providerPref.entryValues = types.map { it.name }.toTypedArray()

        if (providerPref.value == null) {
            providerPref.value = AiProviderType.POLLINATIONS.name
        }
    }

    private fun updateViewsVisibility(type: AiProviderType = AiProviderType.fromString(providerPref.value)) {
        providerPref.summary = type.displayName
        baseUrlPref.summary = baseUrlPref.text ?: type.defaultBaseUrl
        modelPref.summary = modelPref.text ?: type.defaultModel
        apiKeyPref.summary = if (apiKeyPref.text.isNullOrBlank()) "Не задан" else "••••••••••••"

        val isScript = type == AiProviderType.CUSTOM_SCRIPT

        baseUrlPref.isEnabled = !isScript
        modelPref.isEnabled = !isScript
        apiKeyPref.isEnabled = !isScript
        helpPref.isEnabled = !isScript && type.helpUrl.isNotEmpty()
        openEditorPref.isEnabled = isScript

        openEditorPref.summary = if (isScript) "Нажмите, чтобы открыть палитру кирпичиков" else "Доступно только в режиме кастомного скрипта"
    }
}
