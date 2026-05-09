package com.ysw.emergencyapp

import android.app.Activity
import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView

class InfoActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // Retrieve dynamic text from Intent
        val textToDisplay = intent.getStringExtra("DISPLAY_TEXT") ?: "No information provided."

        val scrollView = ScrollView(this)
        val textView = TextView(this).apply {
            text = textToDisplay
            textSize = 20f
            setPadding(60, 60, 60, 60)
        }
        
        scrollView.addView(textView)
        setContentView(scrollView)
    }
}