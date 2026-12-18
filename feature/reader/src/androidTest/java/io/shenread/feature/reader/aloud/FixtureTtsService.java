package io.shenread.feature.reader.aloud;

import android.media.AudioFormat;
import android.speech.tts.SynthesisCallback;
import android.speech.tts.SynthesisRequest;
import android.speech.tts.TextToSpeech;
import android.speech.tts.TextToSpeechService;
import android.speech.tts.Voice;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Silent PCM with real framework range/completion callbacks, not an audible Chinese voice. */
public class FixtureTtsService extends TextToSpeechService {
    private volatile boolean stopped;

    @Override protected String[] onGetLanguage() { return new String[] {"zho", "CHN", ""}; }
    @Override protected int onIsLanguageAvailable(String language, String country, String variant) {
        return TextToSpeech.LANG_COUNTRY_AVAILABLE;
    }
    @Override protected int onLoadLanguage(String language, String country, String variant) {
        return TextToSpeech.LANG_COUNTRY_AVAILABLE;
    }
    @Override public String onGetDefaultVoiceNameFor(String language, String country, String variant) {
        return "fixture.zh";
    }
    @Override public List<Voice> onGetVoices() {
        return Arrays.asList(
            new Voice("fixture.zh", Locale.CHINA, Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, false, Collections.emptySet()),
            new Voice("fixture.zh", Locale.TAIWAN, Voice.QUALITY_HIGH, Voice.LATENCY_NORMAL, false, Collections.emptySet()),
            new Voice("fixture.en", Locale.US, Voice.QUALITY_NORMAL, Voice.LATENCY_NORMAL, false, Collections.emptySet()));
    }
    @Override public int onIsValidVoiceName(String name) {
        return name.startsWith("fixture.") ? TextToSpeech.SUCCESS : TextToSpeech.ERROR;
    }
    @Override public int onLoadVoice(String name) { return onIsValidVoiceName(name); }
    @Override protected void onStop() { stopped = true; }
    @Override protected void onSynthesizeText(SynthesisRequest request, SynthesisCallback callback) {
        stopped = false;
        callback.start(16000, AudioFormat.ENCODING_PCM_16BIT, 1);
        String text = request.getCharSequenceText().toString();
        int length = text.length();
        byte[] silence = new byte[Math.min(3200, callback.getMaxBufferSize())];
        for (int i = 0; i < length && !stopped; i++) {
            callback.rangeStart(i * 1600, i, i + 1);
            if (callback.audioAvailable(silence, 0, silence.length) != TextToSpeech.SUCCESS) break;
        }
        if (!stopped) callback.done();
    }
}
