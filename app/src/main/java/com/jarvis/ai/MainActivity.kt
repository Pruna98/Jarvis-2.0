package com.jarvis.ai

import android.app.Activity
import android.os.Bundle
import android.graphics.Typeface
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var conversation: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 32, 24, 20)
            setBackgroundColor(0xFF10141D.toInt())
        }

        val title = TextView(this).apply {
            text = "ДЖАРВИС"
            textSize = 25f
            setTextColor(0xFFEAF0FF.toInt())
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        root.addView(title, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val status = TextView(this).apply {
            text = "Локальное ядро: подготовка\nМодель: ещё не подключена"
            textSize = 13f
            setTextColor(0xFF9EABC2.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 10, 0, 20)
        }
        root.addView(status)

        val scroll = ScrollView(this)
        conversation = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        scroll.addView(conversation)
        root.addView(scroll, LinearLayout.LayoutParams(0, 0, 1f))

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val input = EditText(this).apply {
            hint = "Напиши команду Джарвису"
            setHintTextColor(0xFF7F8BA1.toInt())
            setTextColor(0xFFFFFFFF.toInt())
            setSingleLine(false)
            minLines = 1
            maxLines = 4
            setBackgroundColor(0xFF202938.toInt())
            setPadding(14, 10, 14, 10)
        }
        inputRow.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val send = Button(this).apply {
            text = "Отправить"
            setOnClickListener {
                val message = input.text.toString().trim()
                if (message.isNotEmpty()) {
                    addMessage("Ты: $message")
                    addMessage("Джарвис: локальная языковая модель пока не подключена.")
                    input.text.clear()
                }
            }
        }
        inputRow.addView(send)
        root.addView(inputRow)
        setContentView(root)

        addMessage("Джарвис 2.0 запущен. Это базовая оболочка; подключение модели и памяти будет следующим этапом.")
    }

    private fun addMessage(text: String) {
        val item = TextView(this).apply {
            this.text = text
            textSize = 16f
            setTextColor(0xFFEAF0FF.toInt())
            setPadding(12, 12, 12, 12)
        }
        conversation.addView(item)
    }
}
