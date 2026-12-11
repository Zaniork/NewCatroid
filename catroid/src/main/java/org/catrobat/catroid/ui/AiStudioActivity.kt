package org.catrobat.catroid.ui

import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import org.catrobat.catroid.R
import org.catrobat.catroid.content.GeminiManager
import org.catrobat.catroid.content.bricks.Brick

class AiStudioActivity : AppCompatActivity() {

    private lateinit var etPrompt: EditText
    private lateinit var btnGenerate: Button
    private lateinit var llResults: LinearLayout
    private lateinit var tvStatus: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_ai_studio)

        etPrompt = findViewById(R.id.et_ai_prompt)
        btnGenerate = findViewById(R.id.btn_generate)
        llResults = findViewById(R.id.ll_results)
        tvStatus = findViewById(R.id.tv_status)

        btnGenerate.setOnClickListener {
            val prompt = etPrompt.text.toString().trim()
            if (prompt.isEmpty()) {
                Toast.makeText(this, "Digite um pedido.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (GeminiManager.api_key.isNullOrBlank()) {
                Toast.makeText(this, "Nenhuma chave de API do Gemini encontrada.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            tvStatus.text = "Gerando..."
            generateGameBricks(prompt)
        }
    }

    private fun generateGameBricks(prompt: String) {
        // TODO: Ligar a chamada real ao Gemini aqui.
        tvStatus.text = "Geracao ainda nao implementada."
        Toast.makeText(this, "AI Studio: geracao ainda nao implementada.", Toast.LENGTH_LONG).show()
    }

    private fun createBrickView(brick: Brick): TextView {
        val tv = TextView(this)
        tv.text = brick.toString()
        tv.setBackgroundResource(android.R.drawable.dialog_holo_light_frame)
        tv.setPadding(16, 16, 16, 16)
        return tv
    }
}
