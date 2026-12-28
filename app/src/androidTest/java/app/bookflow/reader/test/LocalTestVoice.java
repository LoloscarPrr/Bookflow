package app.bookflow.reader.test;

import android.media.AudioFormat;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.SynthesisRequest;
import android.speech.tts.TextToSpeech;
import android.speech.tts.TextToSpeechService;
import android.speech.tts.Voice;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Test APK only. Android writes real WAV headers around this deterministic silent PCM. */
public final class LocalTestVoice extends TextToSpeechService {
    private static final String NAME = "es-CL";
    private volatile boolean stopped;

    @Override protected String[] onGetLanguage() { return new String[]{"spa", "CHL", ""}; }
    @Override protected int onIsLanguageAvailable(String lang, String country, String variant) {
        return "spa".equals(lang) ? TextToSpeech.LANG_COUNTRY_AVAILABLE : TextToSpeech.LANG_NOT_SUPPORTED;
    }
    @Override protected int onLoadLanguage(String lang, String country, String variant) {
        return onIsLanguageAvailable(lang, country, variant);
    }
    @Override public List<Voice> onGetVoices() {
        return Collections.singletonList(new Voice(NAME, Locale.forLanguageTag(NAME),
                Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, false, Collections.emptySet()));
    }
    @Override public String onGetDefaultVoiceNameFor(String lang, String country, String variant) {
        return NAME;
    }
    @Override public int onIsValidVoiceName(String name) {
        return NAME.equals(name) ? TextToSpeech.SUCCESS : TextToSpeech.ERROR;
    }
    @Override public int onLoadVoice(String name) { return onIsValidVoiceName(name); }
    @Override protected void onStop() { stopped = true; }
    @Override protected void onSynthesizeText(SynthesisRequest request, SynthesisCallback callback) {
        stopped = false;
        if (callback.start(16000, AudioFormat.ENCODING_PCM_16BIT, 1) != TextToSpeech.SUCCESS) return;
        byte[] pcm = new byte[Math.min(3200, callback.getMaxBufferSize())];
        int remaining = 16000 * 2 * 5;
        while (remaining > 0 && !stopped) {
            int count = Math.min(pcm.length, remaining);
            if (callback.audioAvailable(pcm, 0, count) != TextToSpeech.SUCCESS) return;
            remaining -= count;
        }
        callback.done();
    }
}
