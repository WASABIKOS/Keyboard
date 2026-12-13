package com.wasabikos.keyboard

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.ViewOutlineProvider
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.Toast
import java.util.Locale

class KeyboardService : InputMethodService(), KeyboardView.Listener {

    private var view: KeyboardView? = null
    private var recognizer: SpeechRecognizer? = null
    private var lastShiftTap = 0L

    private var emoji: EmojiView? = null

    private fun stylePanel(panel: View) {
        if (!inHub) {
            panel.clipToOutline = false
            panel.outlineProvider = ViewOutlineProvider.BACKGROUND
            panel.background = null
            panel.foreground = null
            return
        }
        val density = resources.displayMetrics.density
        val radius = 26f * density
        panel.setBackgroundColor(HubField.BACKGROUND)
        panel.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                // Extend the outline below the panel so only its top corners are rounded.
                outline.setRoundRect(0, 0, view.width, view.height + radius.toInt() + 1, radius)
            }
        }
        panel.clipToOutline = true
        // Make the curved edge visible even when HUB uses the same background.
        panel.foreground = GradientDrawable().apply {
            cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            setStroke(density.toInt().coerceAtLeast(1), 0x24FFFFFF)
        }
    }

    override fun onCreateInputView(): View {
        val kb = KeyboardView(this).also { it.listener = this; view = it }
        val em = EmojiView(this, emojiListener, kb).also { it.visibility = View.GONE; emoji = it }
        // El teclado (INVISIBLE, no GONE) fija la altura; los emojis lo cubren con la misma altura
        return FrameLayout(this).apply {
            stylePanel(this)
            addView(kb)
            addView(em, FrameLayout.LayoutParams(-1, -2))
        }
    }

    private var inHub = false

    private fun currentTheme(): KeyboardTheme =
        if (inHub) KeyboardTheme.transparentForHub(this) else KeyboardTheme.from(this)

    private fun showEmoji(show: Boolean) {
        emoji?.visibility = if (show) View.VISIBLE else View.GONE
        view?.visibility = if (show) View.INVISIBLE else View.VISIBLE
        if (show) emoji?.applyTheme(currentTheme()) else updateAutoCaps()
    }

    private val emojiListener = object : EmojiView.Listener {
        override fun onEmoji(emoji: String) { currentInputConnection?.commitText(emoji, 1) }
        override fun onEmojiDelete() = onKey(KeyType.DELETE)
        override fun onEmojiClose() = showEmoji(false)
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val v = view ?: return
        inHub = info.packageName == "app.hub.inicio"
        val theme = currentTheme()
        (v.parent as? FrameLayout)?.let { stylePanel(it) }
        v.animatedHubBg = inHub
        v.theme = theme
        window?.window?.let { w ->
            val bg = if (inHub) HubField.BACKGROUND else theme.background
            w.setBackgroundDrawable(ColorDrawable(if (inHub) Color.TRANSPARENT else bg))
            w.navigationBarColor = bg
        }
        v.reloadHeight()
        showEmoji(false)
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        v.rows = if (cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE)
            Layouts.symbols else Layouts.letters
        v.enterLabel = when (info.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_GO -> "Ir"
            EditorInfo.IME_ACTION_SEARCH -> "Buscar"
            EditorInfo.IME_ACTION_SEND -> "Enviar"
            EditorInfo.IME_ACTION_NEXT -> "Sig."
            EditorInfo.IME_ACTION_DONE -> "Listo"
            else -> null
        }
        updateAutoCaps()
    }

    private var hasSelection = false
    private var capsAfterUpdate = false

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
                                   candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        hasSelection = newSelStart != newSelEnd
        // Mayúscula automática tras borrar: se evalúa cuando el editor confirma, no en el toque
        if (capsAfterUpdate) { capsAfterUpdate = false; updateAutoCaps() }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        view?.theme = currentTheme()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        stopListening()
        view?.animatedHubBg = false
        super.onFinishInputView(finishingInput)
    }

    override fun onDestroy() {
        main.removeCallbacks(restartRecognition)
        recognizer?.destroy()
        recognizer = null
        super.onDestroy()
    }

    // --- Entrada de teclas ---

    override fun onText(text: String) {
        val v = view ?: return
        val ic = currentInputConnection ?: return
        ic.commitText(text, 1)
        if (v.shift == KeyboardView.Shift.ON) v.shift = KeyboardView.Shift.OFF
        if (text == "." || text == "?" || text == "!") updateAutoCaps()
    }

    override fun onKey(type: KeyType) {
        val ic = currentInputConnection ?: return
        val v = view ?: return
        when (type) {
            KeyType.DELETE -> {
                if (hasSelection) ic.commitText("", 1)
                else {
                    // Borra un carácter visible completo (emojis compuestos, banderas)
                    val before = ic.getTextBeforeCursor(8, 0)?.toString().orEmpty()
                    val n = if (before.isEmpty()) 1 else {
                        val it = java.text.BreakIterator.getCharacterInstance()
                        it.setText(before)
                        before.length - it.preceding(before.length).coerceAtLeast(0)
                    }
                    ic.deleteSurroundingText(n, 0)
                }
                capsAfterUpdate = true
            }
            KeyType.SPACE -> {
                if (v.listening) stopListening() else { ic.commitText(" ", 1); updateAutoCaps() }
            }
            KeyType.ENTER -> {
                val info = currentInputEditorInfo
                val action = info.imeOptions and EditorInfo.IME_MASK_ACTION
                val noEnterAction = info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0
                if (action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED && !noEnterAction) {
                    ic.performEditorAction(action)
                } else {
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                }
                updateAutoCaps()
            }
            KeyType.SHIFT -> {
                val now = System.currentTimeMillis()
                v.shift = when {
                    v.shift == KeyboardView.Shift.OFF -> KeyboardView.Shift.ON
                    v.shift == KeyboardView.Shift.ON && now - lastShiftTap < 400 -> KeyboardView.Shift.LOCKED
                    else -> KeyboardView.Shift.OFF
                }
                lastShiftTap = now
            }
            KeyType.SYMBOLS -> { v.shift = KeyboardView.Shift.OFF; v.rows = Layouts.symbols }
            KeyType.MORE_SYMBOLS -> v.rows = Layouts.moreSymbols
            KeyType.LETTERS -> { v.rows = Layouts.letters; updateAutoCaps() }
            KeyType.GLOBE -> switchKeyboard()
            KeyType.MIC -> toggleListening()
            KeyType.EMOJI -> showEmoji(true)
            KeyType.CHAR -> Unit
        }
    }

    private fun switchKeyboard() {
        val switched = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) switchToNextInputMethod(false)
        else false
        if (!switched) {
            (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
        }
    }

    private fun updateAutoCaps() {
        val v = view ?: return
        if (v.shift == KeyboardView.Shift.LOCKED || v.rows !== Layouts.letters) return
        val info = currentInputEditorInfo ?: return
        val ic = currentInputConnection ?: return
        val caps = info.inputType != InputType.TYPE_NULL && ic.getCursorCapsMode(info.inputType) != 0
        v.shift = if (caps) KeyboardView.Shift.ON else KeyboardView.Shift.OFF
    }

    // --- Dictado por voz ---

    private companion object {
        /** Descanso entre el final de una frase y el re-escuchar, para no cortar el pico de audio. */
        const val RESTART_DELAY_MS = 320L
        /** Fallos seguidos sin texto (silencio, ruido) antes de dejar de escuchar. */
        const val MAX_SILENT_RUNS = 3
    }

    private val main = Handler(Looper.getMainLooper())
    private var silentRuns = 0
    private val restartRecognition = Runnable {
        if (view?.listening == true) startRecognition()
    }

    private fun toggleListening() {
        if (view?.listening == true) { stopListening(); return }

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Concede el permiso de micrófono", Toast.LENGTH_SHORT).show()
            startActivity(Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(MainActivity.EXTRA_REQUEST_MIC, true))
            return
        }
        if (recognizer == null) {
            recognizer = createRecognizer()?.also { it.setRecognitionListener(recognitionListener) } ?: run {
                Toast.makeText(this, "No hay servicio de voz (STT). Instala o activa Google Speech Services", Toast.LENGTH_LONG).show()
                return
            }
        }
        silentRuns = 0
        startRecognition()
    }

    /** Lanza (o relanza) el reconocedor manteniendo el estado de escucha y la onda. */
    private fun startRecognition() {
        val sr = recognizer ?: return
        val lang = spanishTag()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, lang)
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, true)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        }
        sr.startListening(intent)
        view?.listening = true
        view?.spaceLabel = "Escuchando…"
    }

    /** Continúa escuchando tras una frase: dictado manos libres hasta que el usuario pare. */
    private fun scheduleRestart(delayMs: Long = RESTART_DELAY_MS) {
        if (view?.listening != true) return
        main.removeCallbacks(restartRecognition)
        main.postDelayed(restartRecognition, delayMs)
    }

    /** Detecta el motor STT: el del sistema y, si no hay, el reconocedor local (Android 12+). */
    private fun createRecognizer(): SpeechRecognizer? = when {
        SpeechRecognizer.isRecognitionAvailable(this) -> SpeechRecognizer.createSpeechRecognizer(this)
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(this) ->
            SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
        else -> null
    }

    /** Español siempre: usa la variante regional del sistema si es español, si no es-US (latinoamericano). */
    private fun spanishTag(): String {
        val l = Locale.getDefault()
        return if (l.language == "es" && l.country.isNotEmpty()) l.toLanguageTag() else "es-US"
    }

    /** Parada explícita del usuario: no se reprograma ninguna escucha. */
    private fun stopListening() {
        main.removeCallbacks(restartRecognition)
        silentRuns = 0
        recognizer?.cancel()
        currentInputConnection?.finishComposingText()
        onListeningEnded()
    }

    private fun onListeningEnded() {
        main.removeCallbacks(restartRecognition)
        silentRuns = 0
        view?.listening = false
        view?.spaceLabel = ""
    }

    private fun firstResult(bundle: Bundle?): String? =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

    /** Añade espacio inicial y mayúscula según el texto que precede al cursor. */
    private fun format(text: String): String {
        val before = currentInputConnection?.getTextBeforeCursor(2, 0)?.toString().orEmpty()
        val needsSpace = before.isNotEmpty() && !before.last().isWhitespace()
        val sentenceStart = before.isBlank() || before.trimEnd().lastOrNull() in listOf('.', '!', '?', '\n')
        val body = if (sentenceStart) text.replaceFirstChar { it.titlecase(Locale.getDefault()) } else text
        return (if (needsSpace) " " else "") + body
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onPartialResults(partialResults: Bundle?) {
            val text = firstResult(partialResults) ?: return
            currentInputConnection?.setComposingText(format(text), 1)
        }

        override fun onResults(results: Bundle?) {
            val ic = currentInputConnection
            val text = firstResult(results)
            if (ic != null) {
                if (text != null) {
                    ic.setComposingText("", 1) // descarta el parcial antes de calcular el formato
                    ic.commitText(format(text), 1)
                } else ic.finishComposingText()
            }
            if (view?.listening == true) {
                // Manos libres: continúa escuchando la siguiente frase.
                if (text == null) silentRuns++ else silentRuns = 0
                if (silentRuns >= MAX_SILENT_RUNS) {
                    stopListening()
                    Toast.makeText(this@KeyboardService, "Dictado detenido por falta de voz", Toast.LENGTH_SHORT).show()
                } else scheduleRestart()
            } else onListeningEnded()
        }

        override fun onError(error: Int) {
            currentInputConnection?.finishComposingText()
            val transient = error == SpeechRecognizer.ERROR_NO_MATCH ||
                error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ||
                error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY
            if (view?.listening == true && transient) {
                // Silencio o motor ocupado: reintenta sin molestar, con un límite.
                silentRuns++
                if (silentRuns >= MAX_SILENT_RUNS) {
                    stopListening()
                    Toast.makeText(this@KeyboardService, "Dictado detenido: no se detectó voz", Toast.LENGTH_SHORT).show()
                } else scheduleRestart(600)
                return
            }
            onListeningEnded()
            val msg = when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No se entendió, intenta de nuevo"
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Error de red en el dictado"
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Falta el permiso de micrófono"
                SpeechRecognizer.ERROR_CLIENT -> null
                else -> "Error de dictado ($error)"
            }
            msg?.let { Toast.makeText(this@KeyboardService, it, Toast.LENGTH_SHORT).show() }
        }

        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {
            // SpeechRecognizer suele informar niveles entre -2 dB (silencio) y ~10 dB.
            view?.voiceLevel = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
        }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }
}
