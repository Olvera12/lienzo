package mx.lienzo.app.input;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.Log;

import java.util.ArrayList;
import java.util.Locale;

/**
 * Controlador de dictado por voz nativo Android 14/15 (API 34–35, sin AndroidX ni permiso INTERNET).
 *
 * Estrategia Offline-First segura:
 * 1. Prioriza SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx) cuando está disponible en el dispositivo.
 * 2. Si no existe motor en dispositivo pero el sistema expone un RecognitionService válido, usa respaldo
 *    controlado con EXTRA_PREFER_OFFLINE = true.
 * 3. Sincroniza el idioma de dictado (es-MX / en-US) con el idioma activo de la app (LocaleManager).
 * 4. Si falla o no hay motor ASR disponible, notifica al editor para conservar cualquier texto parcial
 *    y continuar editando con el teclado nativo sin pérdida de trabajo.
 */
public final class VoiceDictationController {

    public interface Listener {
        void onListeningStateChanged(boolean listening, String languageTag);
        void onPartialTranscript(String partial);
        void onFinalTranscript(String finalText);
        void onUnavailableOrError(int errorCode, boolean noService);
    }

    private static final String TAG = "LienzoSpeech";

    private final Context appContext;
    private final Listener listener;
    private SpeechRecognizer recognizer;
    private boolean listening = false;
    private String activeLangTag = "es-MX";

    public VoiceDictationController(Context context, Listener listener) {
        this.appContext = context.getApplicationContext();
        this.listener = listener;
    }

    public boolean isListening() {
        return listening;
    }

    /** Resuelve etiqueta BCP-47 coherente con el idioma activo de la app (ES o EN). */
    public String resolveActiveLanguageTag(Context uiContext) {
        Locale loc = uiContext.getResources().getConfiguration().getLocales().get(0);
        if (loc != null && "en".equalsIgnoreCase(loc.getLanguage())) {
            return "en-US";
        }
        return "es-MX";
    }

    /** Inicia dictado offline-first; devuelve false si no existe ningún motor ASR disponible. */
    public boolean startListening(Context uiContext) {
        stopListening();
        this.activeLangTag = resolveActiveLanguageTag(uiContext);

        boolean onDevice = SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext);
        boolean standard = SpeechRecognizer.isRecognitionAvailable(appContext);
        if (!onDevice && !standard) {
            Log.w(TAG, "Sin motor SpeechRecognizer disponible (onDevice=false, standard=false).");
            if (listener != null) {
                listener.onUnavailableOrError(-1, true);
            }
            return false;
        }

        try {
            recognizer = onDevice
                    ? SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
                    : SpeechRecognizer.createSpeechRecognizer(appContext);
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override
                public void onReadyForSpeech(Bundle params) {
                    listening = true;
                    if (listener != null) listener.onListeningStateChanged(true, activeLangTag);
                }

                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float rmsdB) {}
                @Override public void onBufferReceived(byte[] buffer) {}

                @Override
                public void onEndOfSpeech() {
                    listening = false;
                    if (listener != null) listener.onListeningStateChanged(false, activeLangTag);
                }

                @Override
                public void onError(int error) {
                    Log.w(TAG, "SpeechRecognizer onError code=" + error + " onDevice=" + onDevice + " lang=" + activeLangTag);
                    listening = false;
                    if (listener != null) {
                        listener.onListeningStateChanged(false, activeLangTag);
                        listener.onUnavailableOrError(error, false);
                    }
                }

                @Override
                public void onResults(Bundle results) {
                    listening = false;
                    if (listener != null) {
                        listener.onListeningStateChanged(false, activeLangTag);
                        String text = extractTopText(results);
                        if (!text.isEmpty()) {
                            listener.onFinalTranscript(text);
                        }
                    }
                }

                @Override
                public void onPartialResults(Bundle partialResults) {
                    if (listener != null) {
                        String text = extractTopText(partialResults);
                        if (!text.isEmpty()) {
                            listener.onPartialTranscript(text);
                        }
                    }
                }

                @Override public void onEvent(int eventType, Bundle params) {}
            });

            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, activeLangTag);
            intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            intent.putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true);
            intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);

            listening = true;
            if (listener != null) listener.onListeningStateChanged(true, activeLangTag);
            recognizer.startListening(intent);
            return true;
        } catch (RuntimeException e) {
            Log.e(TAG, "Fallo al iniciar SpeechRecognizer", e);
            destroy();
            if (listener != null) listener.onUnavailableOrError(-2, true);
            return false;
        }
    }

    public void stopListening() {
        listening = false;
        if (recognizer != null) {
            try {
                recognizer.stopListening();
            } catch (RuntimeException ignored) {
            }
        }
        if (listener != null) {
            listener.onListeningStateChanged(false, activeLangTag);
        }
    }

    /** Liberación determinista obligatoria en hilo principal (onPause / onStop / onDestroy). */
    public void destroy() {
        listening = false;
        if (recognizer != null) {
            try {
                recognizer.cancel();
                recognizer.destroy();
            } catch (RuntimeException ignored) {
            }
            recognizer = null;
        }
    }

    private static String extractTopText(Bundle bundle) {
        if (bundle == null) return "";
        ArrayList<String> list = bundle.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (list != null && !list.isEmpty() && list.get(0) != null) {
            return list.get(0).trim();
        }
        return "";
    }
}
