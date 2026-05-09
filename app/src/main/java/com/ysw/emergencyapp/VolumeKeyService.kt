package com.ysw.emergencyapp

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.telephony.SmsManager
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import org.json.JSONArray
import org.json.JSONObject

class VolumeKeyService : AccessibilityService() {
    private val currentPattern = mutableListOf<String>()
    
    // Performance Cache
    private var cachedConfigs: JSONArray? = null
    private var lastCacheTime = 0L

    // TIMER: Handler for debouncing key presses
    private val handler = Handler(Looper.getMainLooper())
    private var evaluationRunnable: Runnable? = null
    private var lastKeyLogTime = 0L // Prevents double-counting inputs

    // SCREEN-OFF HACK VARIABLES
    private var audioTrack: AudioTrack? = null
    private var mediaSession: MediaSession? = null
    private var screenStateReceiver: BroadcastReceiver? = null

    private var screenOffWakeLock: PowerManager.WakeLock? = null
    private var audioManager: AudioManager? = null
    private var focusRequest: Any? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        registerScreenReceiver()
    }

    // --- STANDARD SCREEN-ON KEY INTERCEPTION ---
    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> recordKeyPress("UP")
                KeyEvent.KEYCODE_VOLUME_DOWN -> recordKeyPress("DOWN")
            }
        } 
        
        // Returning super passes the key event down to the OS, allowing normal volume adjustment!
        return super.onKeyEvent(event)
    }

    private fun recordKeyPress(key: String) {
        val currentTime = System.currentTimeMillis()
        
        // Ignore signals that come within 100ms of each other to prevent 
        // overlap between AccessibilityService and MediaSession triggering twice
        if (currentTime - lastKeyLogTime < 100) return 
        lastKeyLogTime = currentTime

        currentPattern.add(key)
        
        if (currentPattern.size > 15) {
            currentPattern.clear()
            return
        }

        evaluationRunnable?.let { handler.removeCallbacks(it) }

        evaluationRunnable = Runnable {
            evaluateFinalPattern()
        }
        handler.postDelayed(evaluationRunnable!!, 1000)
    }

    private fun evaluateFinalPattern() {
        val configs = getConfigurations()

        for (i in 0 until configs.length()) {
            val config = configs.getJSONObject(i)
            val jsonPattern = config.optJSONArray("pattern") ?: continue
            
            val targetPattern = mutableListOf<String>()
            for (j in 0 until jsonPattern.length()) {
                targetPattern.add(jsonPattern.getString(j))
            }

            if (currentPattern == targetPattern) {
                executeActionWithWakeLock(config)
                break 
            }
        }
        currentPattern.clear()
    }

    // --- DYNAMIC SCREEN STATE LISTENER ---
    private fun registerScreenReceiver() {
        screenStateReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> startScreenOffBypass()
                    Intent.ACTION_SCREEN_ON -> stopScreenOffBypass()
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(screenStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenStateReceiver, filter)
        }
    }

    private fun startScreenOffBypass() {
        try {
            // SEIZE CONTINUOUS WAKELOCK
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            screenOffWakeLock = powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "EmergencyApp::ContinuousScreenOff"
            )
            screenOffWakeLock?.acquire() 

            // CREATE MEDIA SESSION FIRST
            mediaSession = MediaSession(this, "EmergencyMediaSession").apply {
                // Attach an empty callback to legitimize the session in the OS Kernel
                setCallback(object : MediaSession.Callback() {})

                val state = PlaybackState.Builder()
                    .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)
                    .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1.0f)
                    .build()
                setPlaybackState(state)

                setPlaybackToRemote(object : VolumeProvider(VOLUME_CONTROL_ABSOLUTE, 100, 50) {
                    override fun onAdjustVolume(direction: Int) {
                        Log.i("VolumeKeyService", "Hardware Volume Intercepted (Adjust): $direction")
                        when (direction) {
                            1 -> recordKeyPress("UP")
                            -1 -> recordKeyPress("DOWN")
                        }
                        setCurrentVolume(50) // Instantly force the internal slider back to center
                    }

                    override fun onSetVolumeTo(volume: Int) {
                        Log.i("VolumeKeyService", "Hardware Volume Intercepted (Set): $volume")
                        if (volume > 50) recordKeyPress("UP")
                        else if (volume < 50) recordKeyPress("DOWN")
                        setCurrentVolume(50) // Instantly force the internal slider back to center
                    }
                })
                isActive = true
            }

            // SEIZE AUDIO FOCUS SECOND (Now it binds directly to the active session)
            audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest = android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(
                        android.media.AudioAttributes.Builder()
                            .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .build()
                audioManager?.requestAudioFocus(focusRequest as android.media.AudioFocusRequest)
            } else {
                @Suppress("DEPRECATION")
                audioManager?.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            }

            // START AUDIO THREAD THIRD (Dirty Silence using Modern Builder for Android 12+)
            val sampleRate = 8000
            val bufferSize = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_8BIT)
            
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                audioTrack = AudioTrack.Builder()
                    .setAudioAttributes(android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                    .setAudioFormat(AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_8BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build())
                    .setBufferSizeInBytes(bufferSize)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } else {
                @Suppress("DEPRECATION")
                audioTrack = AudioTrack(
                    AudioManager.STREAM_MUSIC, sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_8BIT, bufferSize, AudioTrack.MODE_STREAM
                )
            }
            audioTrack?.play()

            Thread {
                // Populate the array with 1s instead of default 0s. 
                // This creates an imperceptible micro-hum that forces the audio hardware to stay fully awake.
                val dirtySilence = ByteArray(bufferSize) { 1 } 
                while (audioTrack?.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    audioTrack?.write(dirtySilence, 0, dirtySilence.size)
                }
            }.start()

            Log.i("VolumeKeyService", "Screen Off Bypass Armed (Ghost Session Defeated)")
        } catch (e: Exception) {
            Log.e("VolumeKeyService", "Failed to start Screen Off bypass", e)
        }
    }

    private fun stopScreenOffBypass() {
        try {
            audioTrack?.stop()
            audioTrack?.release()
            audioTrack = null

            mediaSession?.isActive = false
            mediaSession?.release()
            mediaSession = null

            // RELEASE AUDIO FOCUS
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { 
                    audioManager?.abandonAudioFocusRequest(it as android.media.AudioFocusRequest) 
                }
                focusRequest = null
            } else {
                @Suppress("DEPRECATION")
                audioManager?.abandonAudioFocus(null)
            }

            // RELEASE WAKELOCK
            if (screenOffWakeLock?.isHeld == true) {
                screenOffWakeLock?.release()
            }
            
            Log.i("VolumeKeyService", "Screen Off Bypass Disarmed")
        } catch (e: Exception) {
            Log.e("VolumeKeyService", "Failed to stop Screen Off bypass", e)
        }
    }

    override fun onDestroy() {
        screenStateReceiver?.let { unregisterReceiver(it) }
        stopScreenOffBypass()
        super.onDestroy()
    }
    
    // --- UTILITIES & EXECUTION ---
    private fun getConfigurations(): JSONArray {
        val now = System.currentTimeMillis()
        if (cachedConfigs == null || now - lastCacheTime > 10000) {
            try {
                val jsonString = ConfigManager.readConfig(this)
                cachedConfigs = JSONObject(jsonString).getJSONArray("configurations")
                lastCacheTime = now
            } catch (e: Exception) {
                cachedConfigs = JSONArray()
            }
        }
        return cachedConfigs!!
    }

    private fun provideHapticFeedback() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vibratorManager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                val vibrator = vibratorManager.defaultVibrator
                vibrator.vibrate(VibrationEffect.createOneShot(400, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createOneShot(400, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(400)
                }
            }
        } catch (e: Exception) {
            Log.e("VolumeKeyService", "Vibration failed", e)
        }
    }

    private fun executeActionWithWakeLock(config: JSONObject) {
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        val wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "EmergencyApp::ActionWakeLock"
        )
        wakeLock.acquire(5000)
        
        try {
            executeAction(config)
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    private fun executeAction(config: JSONObject) {
        val actionType = config.optString("action", "")
        when (actionType) {
            "SMS" -> {
                val number = config.optString("number")
                val text = config.optString("text")
                if (number.isNotEmpty() && text.isNotEmpty()) {
                    try {
                        val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            getSystemService(SmsManager::class.java)
                        } else {
                            @Suppress("DEPRECATION")
                            SmsManager.getDefault()
                        }
                        smsManager.sendTextMessage(number, null, text, null, null)
                    } catch (e: Exception) {}
                }
            }
            "TEXT" -> {
                val text = config.optString("text")
                val intent = Intent(this, InfoActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    putExtra("DISPLAY_TEXT", text)
                }
                startActivity(intent)
            }
            "CALL" -> {
                val number = config.optString("number")
                if (number.isNotEmpty()) {
                    val intent = Intent(Intent.ACTION_CALL).apply {
                        data = Uri.parse("tel:$number")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    try { startActivity(intent) } catch (e: SecurityException) {}
                }
            }
            "PDF" -> {
                val uriString = config.optString("uri")
                if (uriString.isNotEmpty()) {
                    try {
                        val uri = if (uriString.startsWith("/")) Uri.parse("file://$uriString") else Uri.parse(uriString)
                        android.os.StrictMode.setVmPolicy(android.os.StrictMode.VmPolicy.Builder().build())
                        val intent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, "application/pdf")
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(intent)
                    } catch (e: Exception) {}
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
}