package io.shenread.feature.reader.aloud;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.IBinder;

/** Test APK only: emulate another foreground media app taking temporary/permanent audio focus. */
public class FocusContenderService extends Service {
    private AudioManager audio;
    private AudioFocusRequest request;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        getSystemService(NotificationManager.class).createNotificationChannel(
            new NotificationChannel("focus_test", "听书中断测试", NotificationManager.IMPORTANCE_LOW));
        startForeground(42, new Notification.Builder(this, "focus_test")
            .setSmallIcon(android.R.drawable.ic_media_pause).setContentTitle("听书音频焦点测试").build());
        audio = getSystemService(AudioManager.class);
        if (request != null) audio.abandonAudioFocusRequest(request);
        boolean temporary = intent != null && intent.getBooleanExtra("temporary", true);
        request = new AudioFocusRequest.Builder(temporary ? AudioManager.AUDIOFOCUS_GAIN_TRANSIENT
            : AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener(change -> {}).build();
        audio.requestAudioFocus(request);
        return START_NOT_STICKY;
    }
    @Override public void onDestroy() {
        if (audio != null && request != null) audio.abandonAudioFocusRequest(request);
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
}
