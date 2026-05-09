package com.ysw.emergencyapp

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.BufferedReader
import java.io.InputStreamReader

class MainActivity : Activity() {
    private val IMPORT_REQUEST_CODE = 100
    private val EXPORT_REQUEST_CODE = 101

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // Request Permissions
        val permissions = arrayOf(Manifest.permission.SEND_SMS, Manifest.permission.CALL_PHONE)
        if (checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(permissions, 1)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!powerManager.isIgnoringBatteryOptimizations(packageName)) {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            }
        }

        // Build simple UI dynamically
        val mainLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
            setBackgroundColor (Color.WHITE)
        }

        val usageGuideBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(30, 30, 30, 30)
            // Light grey background to make it look like a "box"
            setBackgroundColor(Color.parseColor("#F0F0F0")) 
        }

        val guideTitle = TextView(this).apply {
            text = "Quick Start & Usage Guide"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.BLACK)
            setPadding(0, 0, 0, 10)
        }

        val guideBody = TextView(this).apply {
            text = """
                This app is designed to provide emergency triggers using the device's physical volume buttons. It should work even when the screen is locked and off.
                
                Setup: 

                1. Grant the requested permissions for SMS and Phone Calls and 'Always run in the background'.

                2. Tap 'Enable Accessibility Service' below and find 'Emergency SOS' in your system settings list. Toggle it to ON to allow the app to detect volume key presses.
                
                3. Import your custom JSON config. Use "Export Config" to see the required format.        

                Remark:

                1. Tap 'Hide Interface' to run in background.

                2. For all international actions, use the E.164 format — a plus sign (+) followed by the country code and phone number without spaces.

                3. For local PDFs, use the absolute file path starting with a forward slash — such as "/storage/emulated/0/Documents/info.pdf".

            """.trimIndent()
            textSize = 14f
            setTextColor(Color.DKGRAY)
            setLineSpacing(0f, 1.2f)
        }

        usageGuideBox.addView(guideTitle)
        usageGuideBox.addView(guideBody)
        mainLayout.addView(usageGuideBox)

        val btnEnableService = Button(this).apply {
            text = "Enable Accessibility Service"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        val btnExport = Button(this).apply {
            text = "Export Config (JSON)"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    putExtra(Intent.EXTRA_TITLE, "emergency_config.json")
                }
                startActivityForResult(intent, EXPORT_REQUEST_CODE)
            }
        }

        val btnImport = Button(this).apply {
            text = "Import Config (JSON)"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                }
                startActivityForResult(intent, IMPORT_REQUEST_CODE)
            }
        }

        val btnHide = Button(this).apply {
            text = "Hide Interface (Run in Background)"
            setOnClickListener {
                Toast.makeText(this@MainActivity, "Running in background...", Toast.LENGTH_SHORT).show()
                finish() // This closes the Activity UI immediately
            }
        }

        mainLayout.addView(btnEnableService)
        mainLayout.addView(btnExport)
        mainLayout.addView(btnImport)
        mainLayout.addView(btnHide)

        val scrollView = ScrollView(this).apply { addView(mainLayout) }
        setContentView(scrollView)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == RESULT_OK && data?.data != null) {
            val uri = data.data!!
            try {
                if (requestCode == EXPORT_REQUEST_CODE) {
                    // Write current config to the selected external file
                    val jsonString = ConfigManager.readConfig(this)
                    contentResolver.openOutputStream(uri)?.use { it.write(jsonString.toByteArray()) }
                    Toast.makeText(this, "Exported Successfully!", Toast.LENGTH_SHORT).show()
                } else if (requestCode == IMPORT_REQUEST_CODE) {
                    // Read from the selected external file and save to internal config
                    val stringBuilder = StringBuilder()
                    contentResolver.openInputStream(uri)?.use { inputStream ->
                        BufferedReader(InputStreamReader(inputStream)).use { reader ->
                            var line: String? = reader.readLine()
                            while (line != null) {
                                stringBuilder.append(line)
                                line = reader.readLine()
                            }
                        }
                    }
                    ConfigManager.writeConfig(this, stringBuilder.toString())
                    Toast.makeText(this, "Imported Successfully!", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                Toast.makeText(this, "File Operation Failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}