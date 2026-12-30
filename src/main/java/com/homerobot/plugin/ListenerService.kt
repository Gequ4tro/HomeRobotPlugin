package com.homerobot.plugin

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.speech.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ListenerService : Service(), RecognitionListener {
    private val handler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    @Volatile private var speaking = false
    private var awakeUntil = 0L
    private var offlineOnly = false
    private var lastText = ""
    private val wakePhrase = Regex("ligar (o )?(robô|robo|robot|roubo) pessoal")
    private val namePrefix = Regex(
        "^.*(?:chamar|chame|chama|chamo|nome é|nome vai ser|nome será|eu sou|pode ser)(?: de| o| a)?(?: |$)")
    private val question = Regex(
        "^(?:quem (?:é|foi|era)|o que (?:é|foi|são|significa)|onde fica|me fale sobre|fale sobre|você sabe o que é)(?: o| a| os| as| um| uma)? ")
    private val unknown = listOf(
        "Essa eu não sei.",
        "Ainda não aprendi isso.",
        "Boa pergunta. Não faço ideia.",
        "Não encontrei essa resposta.",
        "Isso eu fico devendo.",
        "Não sei dizer.")
    private val prefs by lazy { getSharedPreferences("names", MODE_PRIVATE) }
    private val voicePrefs by lazy { getSharedPreferences("voice", MODE_PRIVATE) }
    private val listen = Runnable {
        if (speaking) return@Runnable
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
        if (recognizer != null) {
            if (ttsReady) greet()
            return START_NOT_STICKY
        }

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

        recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        recognizer?.setRecognitionListener(this)
        tts = TextToSpeech(this) {
            handler.post {
                tts?.language = Locale("pt", "BR")
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {}
                    override fun onDone(id: String?) = finishedSpeaking()
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) = failedSpeaking()
                })
                ttsReady = true
                greet()
            }
        }
        return START_NOT_STICKY
    }

    private fun greet() {
        when {
            prefs.getString("robot", null) == null -> speak(
                "Olá, eu sou o seu robô pessoal. Primeiramente, como gostaria de me chamar?")
            prefs.getString("owner", null) == null -> speak("E como devo chamar você?")
            !Settings.canDrawOverlays(this) -> {
                speak("Ative a permissão para eu aparecer quando você chamar.")
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (e: Exception) {
                }
            }
            else -> restart(0)
        }
    }

    private fun saveName(heard: String) {
        val name = heard.replace(namePrefix, "").trim()
            .split(" ").take(3)
            .joinToString(" ") { word -> word.replaceFirstChar { it.uppercase() } }
        if (name.isEmpty()) return speak("Não entendi o nome. Pode repetir?")

        if (prefs.getString("robot", null) == null) {
            prefs.edit().putString("robot", name).apply()
            speak("Gostei! Agora eu me chamo $name. E como devo chamar você?")
        } else {
            prefs.edit().putString("owner", name).apply()
            val robot = prefs.getString("robot", "")
            speak("Muito prazer, $name. Quando precisar, é só dizer $robot.")
        }
    }

    // abre a tela azul do robô
    private fun showRobot() {
        try {
            File(filesDir, "wake").writeText("1")
            val app = packageManager.getLaunchIntentForPackage(packageName) ?: return
            startActivity(app.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
        }
    }

    private fun beep() {
        val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
        tone.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
        handler.postDelayed({ tone.release() }, 300)
    }

    private fun restart(delay: Long) {
        handler.removeCallbacks(listen)
        handler.postDelayed(listen, delay)
    }

    private fun finishedSpeaking() {
        speaking = false
        restart(300)
    }

    private fun failedSpeaking() {
        handler.post {
            if (offlineOnly) {
                finishedSpeaking()
            } else {
                offlineOnly = true
                speak(lastText)
            }
        }
    }

    override fun onResults(results: Bundle?) {
        if (speaking) return
        val heard = results
            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull()?.lowercase() ?: ""
        if (heard.isBlank()) return restart(300)
        val robot = prefs.getString("robot", null)
        if (robot == null || prefs.getString("owner", null) == null) return saveName(heard)

        val now = SystemClock.elapsedRealtime()
        val byName = Regex("(?<!\\p{L})" + Regex.escape(robot.lowercase()) + "(?!\\p{L})")
        val phrase = wakePhrase.find(heard)
        val match = phrase ?: byName.find(heard)
        if (phrase != null) showRobot()
        val command = when {
            match != null -> heard.removeRange(match.range).trim(' ', ',', '.')
            now < awakeUntil -> heard
            else -> return restart(300)
        }
        if (command.isEmpty()) {
            awakeUntil = now + 8000
            beep()
            return restart(500)
        }
        awakeUntil = 0L
        speak(answer(command))
    }

    // resposta vazia significa fazer em silêncio
    private fun answer(command: String): String {
        val br = Locale("pt", "BR")
        return when {
            "mudar nome" in command || "trocar nome" in command ||
                "mudar os nomes" in command || "trocar os nomes" in command -> {
                prefs.edit().clear().apply()
                "Tudo bem. Como gostaria de me chamar?"
            }
            "vozes" in command -> "Tenho as vozes Home, Lix, Luffy e Ony."
            "voz" in command -> changeVoice(command)
            "seu nome" in command -> "Meu nome é " + prefs.getString("robot", "") + "."
            "meu nome" in command -> "Você é " + prefs.getString("owner", "") + "."
            "está fazendo" in command -> "Estou esperando um pedido."
            "lanterna" in command ->
                flashlight(!("deslig" in command || "apag" in command))
            "que horas" in command -> "Agora são " + SimpleDateFormat("HH:mm", br).format(Date())
            "que dia" in command || "qual a data" in command ->
                "Hoje é " + SimpleDateFormat("d 'de' MMMM", br).format(Date())
            question.containsMatchIn(command) -> {
                search(command.replace(question, ""))
                ""
            }
            else -> unknown.random()
        }
    }

    private fun search(topic: String) {
        speaking = true
        Thread {
            val text = try {
                val url = URL("https://pt.wikipedia.org/w/api.php?action=query&format=json" +
                    "&generator=search&gsrlimit=1&prop=extracts&exintro=1&explaintext=1" +
                    "&exsentences=2&gsrsearch=" + Uri.encode(topic))
                val connection = url.openConnection() as HttpURLConnection
                connection.connectTimeout = 5000
                connection.readTimeout = 5000
                connection.setRequestProperty("User-Agent", "HomeRobot/1.0")
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val pages = JSONObject(body).getJSONObject("query").getJSONObject("pages")
                pages.getJSONObject(pages.keys().next()).getString("extract")
                    .replace(Regex("\\([^)]*\\)"), "")
            } catch (e: Exception) {
                ""
            }
            handler.post {
                if (recognizer != null) speak(text.ifBlank { unknown.random() })
            }
        }.start()
    }

    private fun readAppVoice() {
        val file = File(filesDir, "config.cfg")
        if (!file.exists()) return
        val text = file.readText()
        val name = Regex("voice_name=\"(\\w+)\"").find(text)?.groupValues?.get(1) ?: return
        val time = Regex("voice_time=(\\d+)").find(text)?.groupValues?.get(1) ?: return
        if (time != voicePrefs.getString("time", null)) {
            voicePrefs.edit().putString("name", name).putString("time", time).apply()
        }
    }

    private fun deviceVoices(): List<Voice> = tts?.voices.orEmpty()
        .filter { it.locale.language == "pt" && it.locale.country == "BR" &&
            "notInstalled" !in it.features &&
            !(offlineOnly && it.isNetworkConnectionRequired) }
        .sortedWith(compareByDescending<Voice> { it.quality }.thenBy { it.name })
        .distinctBy { it.name.substringBeforeLast("-") }
        .sortedBy { it.name }

    private fun currentName() = voicePrefs.getString("name", "Home") ?: "Home"

    private fun currentIndex(voices: List<Voice>): Int {
        val name = currentName()
        val saved = voicePrefs.getString("voice_$name", null)
        val found = voices.indexOfFirst { it.name == saved }
        if (found >= 0) return found
        val first = listOf("Home", "Lix", "Luffy", "Ony").indexOf(name).coerceAtLeast(0)
        return first % voices.size
    }

    private fun applyVoice() {
        readAppVoice()
        val voices = deviceVoices()
        if (voices.isNotEmpty()) tts?.voice = voices[currentIndex(voices)]
        tts?.setPitch(1.0f)
        tts?.setSpeechRate(if (currentName() == "Luffy") 1.2f else 1.15f)
    }

    private fun changeVoice(command: String): String {
        awakeUntil = SystemClock.elapsedRealtime() + 15000
        if ("próxima" in command || "outra" in command) {
            val voices = deviceVoices()
            if (voices.isEmpty()) return "Não encontrei outras vozes."
            val next = (currentIndex(voices) + 1) % voices.size
            voicePrefs.edit().putString("voice_" + currentName(), voices[next].name).apply()
            return "Opção ${next + 1} de ${voices.size}."
        }
        val name = when {
            Regex("home|rome|padrão").containsMatchIn(command) -> "Home"
            Regex("lix|lics|liks|liz").containsMatchIn(command) -> "Lix"
            Regex("luff|lufi|lufy|rufy").containsMatchIn(command) -> "Luffy"
            Regex("ony|oni|onny").containsMatchIn(command) -> "Ony"
            else -> return "Qual voz? Home, Lix, Luffy ou Ony?"
        }
        voicePrefs.edit().putString("name", name).apply()
        return "Agora estou usando a voz $name."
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
                ""
            }
        } catch (e: Exception) {
            "Não consegui usar a lanterna."
        }
    }

    private fun speak(text: String) {
        if (text.isEmpty()) {
            if (!speaking) restart(300)
            return
        }
        speaking = true
        lastText = text
        applyVoice()
        handler.removeCallbacks(listen)
        recognizer?.cancel()
        val spoken = text.replace(Regex(",(?= )"), "")
        val status = tts?.speak(spoken, TextToSpeech.QUEUE_FLUSH, null, "resposta")
        if (status != TextToSpeech.SUCCESS) finishedSpeaking()
    }

    override fun onError(error: Int) {
        if (speaking) return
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
