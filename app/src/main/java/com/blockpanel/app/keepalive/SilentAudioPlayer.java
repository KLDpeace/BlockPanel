package com.blockpanel.app.keepalive;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;

/**
 * 无声音乐保活模块（KeepAlivePerfect 核心机制之一）：
 * 使用纯零 PCM 静态循环播放且不申请 AudioFocus，不打断用户音乐/视频播放，
 * 显著提升国产 ROM (MIUI/HyperOS/ColorOS/OriginOS/EMUI) 后台进程优先级。
 */
public final class SilentAudioPlayer {

    private AudioTrack audioTrack;
    private volatile boolean running = false;

    public synchronized void start() {
        if (running) return;
        try {
            final int sampleRate = 8000;
            final int frameCount = sampleRate; // 1 秒静音循环
            final byte[] silence = new byte[frameCount * 2]; // 16-bit PCM 全 0

            AudioTrack track;
            if (Build.VERSION.SDK_INT >= 21) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build();
                AudioFormat format = new AudioFormat.Builder()
                        .setSampleRate(sampleRate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build();
                track = new AudioTrack(
                        attrs,
                        format,
                        silence.length,
                        AudioTrack.MODE_STATIC,
                        AudioManager.AUDIO_SESSION_ID_GENERATE
                );
            } else {
                @SuppressWarnings("deprecation")
                AudioTrack legacy = new AudioTrack(
                        AudioManager.STREAM_MUSIC,
                        sampleRate,
                        AudioFormat.CHANNEL_OUT_MONO,
                        AudioFormat.ENCODING_PCM_16BIT,
                        silence.length,
                        AudioTrack.MODE_STATIC
                );
                track = legacy;
            }

            if (track.getState() != AudioTrack.STATE_INITIALIZED) {
                track.release();
                return;
            }
            track.write(silence, 0, silence.length);
            track.setLoopPoints(0, frameCount, -1);
            if (Build.VERSION.SDK_INT >= 21) {
                track.setVolume(0.0f);
            } else {
                @SuppressWarnings("deprecation")
                int ignored = track.setStereoVolume(0.0f, 0.0f);
            }
            track.play();
            this.audioTrack = track;
            this.running = true;
        } catch (Throwable ignored) {
            stop();
        }
    }

    public synchronized void stop() {
        running = false;
        AudioTrack track = this.audioTrack;
        this.audioTrack = null;
        if (track != null) {
            try {
                if (track.getPlayState() == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause();
                    track.flush();
                    track.stop();
                }
            } catch (Throwable ignored) {}
            try {
                track.release();
            } catch (Throwable ignored) {}
        }
    }

    public boolean isRunning() {
        return running;
    }
}
