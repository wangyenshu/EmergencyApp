package com.ysw.emergencyapp

import android.content.Context
import java.io.File

object ConfigManager {
    private const val FILE_NAME = "emergency_config.json"

    // The default JSON structure mapping patterns to configurable actions
    fun getDefaultConfig(): String {
        return """
            {
              "configurations": [
                {
                  "pattern": ["UP", "UP", "DOWN"],
                  "action": "SMS",
                  "number": "",
                  "text": "EMERGENCY: I need help."
                },
                {
                  "pattern": ["DOWN", "DOWN", "UP"],
                  "action": "TEXT",
                  "text": "Medical Info:"
                },
                {
                  "pattern": ["UP", "DOWN", "UP", "DOWN"],
                  "action": "CALL",
                  "number": "911"
                },
                {
                  "pattern": ["DOWN", "UP", "DOWN", "UP"],
                  "action": "PDF",
                  "uri": "" 
                }
              ]
            }
        """.trimIndent()
    }

    fun readConfig(context: Context): String {
        val file = File(context.filesDir, FILE_NAME)
        if (!file.exists()) {
            file.writeText(getDefaultConfig())
        }
        return file.readText()
    }

    fun writeConfig(context: Context, jsonString: String) {
        val file = File(context.filesDir, FILE_NAME)
        file.writeText(jsonString)
    }
}