package com.radolyn.ayugram.voice;

import java.io.IOException;
import java.nio.*;

final class Pcm {
    interface Sink { void write(ByteBuffer data,int bytes) throws IOException; }
    static final class TooLong extends IOException {}
    private final ByteBuffer frame = ByteBuffer.allocateDirect(960*2).order(ByteOrder.nativeOrder());
    private final Sink sink;
    private int phase, previous;
    int samples;

    Pcm(Sink sink) { this.sink = sink; }

    void accept(ByteBuffer input,int rate,int channels,boolean floats) throws IOException {
        if (rate < 1000 || rate > 768000 || channels < 1 || channels > 32) throw new IOException();
        input.order(ByteOrder.nativeOrder());
        while (input.remaining() >= (floats ? 4 : 2)*channels) {
            int sum = 0;
            for (int c=0;c<channels;c++) {
                sum += floats ? Math.round(32767*Math.max(-1f,Math.min(1f,input.getFloat()))) : input.getShort();
            }
            int value = sum/channels;
            if (phase == 0 && samples == 0) previous = value;
            phase += 48000;
            while (phase >= rate) {
                phase -= rate;
                if (samples >= 48000*3600) throw new TooLong();
                frame.putShort((short)(value+(previous-value)*(long)phase/48000));
                samples++;
                if (!frame.hasRemaining()) flush();
            }
            previous = value;
        }
    }

    void flush() throws IOException {
        int length = frame.position();
        frame.rewind();
        if (length != 0) sink.write(frame,length);
        frame.clear();
    }
}