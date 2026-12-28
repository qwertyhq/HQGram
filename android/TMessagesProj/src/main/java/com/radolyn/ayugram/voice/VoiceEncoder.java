package com.radolyn.ayugram.voice;

import android.media.*;
import android.net.Uri;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.utils.recorder.audio.AudioRecorderNative;
import java.io.*;
import java.nio.ByteBuffer;

final class VoiceEncoder {
    interface Progress { void update(int percent); }
    volatile boolean cancelled;
    double duration;
    byte[] waveform;
    private int percent = -1;

    void convert(Uri uri,File file,Progress progress) throws IOException {
        MediaExtractor source = new MediaExtractor();
        try {
            if ("file".equals(uri.getScheme())) source.setDataSource(uri.getPath());
            else if ("content".equals(uri.getScheme())) source.setDataSource(ApplicationLoader.applicationContext,uri,null);
            else throw new IOException();
            for (int i=0;i<source.getTrackCount();i++) {
                MediaFormat format = source.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime == null || !mime.startsWith("audio/")) continue;
                source.selectTrack(i);
                long us = format.containsKey(MediaFormat.KEY_DURATION) ? format.getLong(MediaFormat.KEY_DURATION) : 0;
                if (us > 3600000000L) throw new Pcm.TooLong();
                AudioRecorderNative encoder = AudioRecorderNative.create(file,48000,null,0,0);
                if (encoder == null) throw new IOException();
                try {
                    Pcm pcm = new Pcm((data,n) -> {
                        if (cancelled || encoder.writeFrame(data,n) == 0) throw new IOException();
                    });
                    decode(source,mime,format,pcm,us,progress);
                    pcm.flush();
                    if (cancelled || pcm.samples == 0 || !encoder.finish()) throw new IOException();
                    duration = pcm.samples/48000.0;
                    waveform = AudioRecorderNative.getWaveform(file.getAbsolutePath());
                    if (waveform == null || waveform.length == 0) throw new IOException();
                    return;
                } finally { encoder.recycle(); }
            }
            throw new IOException();
        } finally { source.release(); }
    }

    private void decode(MediaExtractor source,String mime,MediaFormat input,Pcm pcm,long us,Progress progress) throws IOException {
        MediaCodec decoder = MediaCodec.createDecoderByType(mime);
        try {
            decoder.configure(input,null,null,0);
            decoder.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean ended = false;
            long last = android.os.SystemClock.elapsedRealtime();
            while (!cancelled) {
                if (android.os.SystemClock.elapsedRealtime()-last > 30000) throw new IOException();
                int index = ended ? -1 : decoder.dequeueInputBuffer(5000);
                if (index >= 0) {
                    ByteBuffer buf = decoder.getInputBuffer(index);
                    int n = source.readSampleData(buf,0);
                    if (n < 0) {
                        decoder.queueInputBuffer(index,0,0,0,MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        ended = true;
                    } else {
                        decoder.queueInputBuffer(index,0,n,source.getSampleTime(),0);
                        source.advance();
                    }
                }
                int out = decoder.dequeueOutputBuffer(info,5000);
                if (out < 0) continue;
                last = android.os.SystemClock.elapsedRealtime();
                try {
                    if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        MediaFormat format = decoder.getOutputFormat(out);
                        int encoding = format.containsKey("pcm-encoding") ? format.getInteger("pcm-encoding") : AudioFormat.ENCODING_PCM_16BIT;
                        if (encoding != AudioFormat.ENCODING_PCM_16BIT && encoding != AudioFormat.ENCODING_PCM_FLOAT) throw new IOException();
                        ByteBuffer data = decoder.getOutputBuffer(out);
                        data.position(info.offset);
                        data.limit(info.offset+info.size);
                        pcm.accept(data,format.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                            format.getInteger(MediaFormat.KEY_CHANNEL_COUNT),encoding == AudioFormat.ENCODING_PCM_FLOAT);
                        int value = us <= 0 ? -(1+pcm.samples/48000) : (int)Math.min(99,pcm.samples*100000000L/48000/us);
                        if (value != percent) progress.update(percent = value);
                    }
                } finally { decoder.releaseOutputBuffer(out,false); }
                if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return;
            }
            throw new InterruptedIOException();
        } finally { decoder.release(); }
    }
}