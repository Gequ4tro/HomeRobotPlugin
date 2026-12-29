package com.homerobot.plugin

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.*
import android.speech.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ListenerService : Service(), RecognitionListener {
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var awakeUntil = 0L
    private val wake = Regex("(home|rome|hom|roma) ?(robot|robô|robo|roubo)")
    private val listen = Runnable {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "pt-BR")
        recognizer?.startListening(intent)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "STOP") {
            stopSelf()
            return START_NOT_STICKY
        }
        if (recognizer != null) return START_NOT_STICKY

        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(
            "robot", "Home Robot", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0,
            Intent(this, ListenerService::class.java).setAction("STOP"),
            PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, "robot")
            .setContentTitle("Home Robot está ouvindo")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .addAction(Notification.Action.Builder(null, "Parar", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 30) {
            startForeground(1, notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(1, notification)
        }

        tts = TextToSpeech(this) { tts?.language = Locale("pt", "BR") }
        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {}
            override fun onDone(id: String?) = restart(300)
            @Deprecated("Deprecated in Java")
            override fun onError(id: String?) = restart(300)
        })
        recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer?.setRecognitionListener(this)
        restart(0)
        return START_NOT_STICKY
    }

    private fun restart(delay: Long) {
        handler.removeCallbacks(listen)
        handler.postDelayed(listen, delay)
    }

    override fun onResults(results: Bundle?) {
        val heard = results
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()?.lowercase() ?: ""
        val match = wake.find(heard)
        val now = SystemClock.elapsedRealtime()
        val command = when {
            match != null -> heard.substring(match.range.last + 1).trim()
            now < awakeUntil -> heard
            else -> return restart(300)
        }
        awakeUntil = if (command.isEmpty()) now + 8000 else 0L
        speak(answer(command))
    }

    private fun answer(command: String): String {
        val br = Locale("pt", "BR")
        return when {
            command.isEmpty() -> "Estou ouvindo."
            "lanterna" in command ->
                flashlight(!("deslig" in command || "apag" in command))
            "hora" in command -> "Agora são " + SimpleDateFormat("HH:mm", br).format(Date())
            "data" in command || "que dia" in command ->
                "Hoje é " + SimpleDateFormat("d 'de' MMMM", br).format(Date())
            else -> "Ainda não sei fazer isso."
        }
    }

    private fun flashlight(on: Boolean): String {
        return try {
            val camera = getSystemService(CameraManager::class.java)
            val id = camera.cameraIdList.firstOrNull {
                camera.getCameraCharacteristics(it)
                    .get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
            if (id == null) {
                "Este aparelho não tem lanterna."
            } else {
                camera.setTorchMode(id, on)
                if (on) "Lanterna ligada." else "Lanterna desligada."
            }
        } catch (e: Exception) {
            "Não consegui usar a lanterna."
        }
    }

    private fun speak(text: String) {
        val status = tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "resposta")
        if (status != TextToSpeech.SUCCESS) restart(1000)
    }

    override fun onError(error: Int) {
        recognizer?.cancel()
        restart(1000)
    }

    override fun onDestroy() {
        handler.removeCallbacks(listen)
        recognizer?.destroy()
        recognizer = null
        tts?.shutdown()
        super.onDestroy()
    }

    override fun onReadyForSpeech(params: Bundle?) {}
    override fun onBeginningOfSpeech() {}
    override fun onRmsChanged(rmsdB: Float) {}
    override fun onBufferReceived(buffer: ByteArray?) {}
    override fun onEndOfSpeech() {}
    override fun onPartialResults(partialResults: Bundle?) {}
    override fun onEvent(eventType: Int, params: Bundle?) {}
}
