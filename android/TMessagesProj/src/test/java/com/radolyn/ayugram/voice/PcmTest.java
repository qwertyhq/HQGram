package com.radolyn.ayugram.voice;

import org.junit.Test;
import java.nio.*;
import static org.junit.Assert.*;

public class PcmTest {
    @Test public void stereoToMonoAcrossBuffers() throws Exception {
        int[] bytes = {0};
        Pcm pcm = new Pcm((data,n) -> {
            for (int i=0;i<n;i+=2) assertEquals(500,data.getShort(i));
            bytes[0]+=n;
        });
        ByteBuffer b = ByteBuffer.allocate(441*4).order(ByteOrder.nativeOrder());
        for (int i=0;i<441;i++) b.putShort((short)2000).putShort((short)-1000);
        for (int i=0;i<100;i++) pcm.accept((ByteBuffer)b.rewind(),44100,2,false);
        pcm.flush();
        assertEquals(96000,bytes[0]);
        assertEquals(48000,pcm.samples);
    }

    @Test(expected=Pcm.TooLong.class) public void exactLimit() throws Exception {
        Pcm pcm = new Pcm((data,n) -> {});
        pcm.samples = 48000*3600-1;
        pcm.accept(ByteBuffer.allocate(2),48000,1,false);
        assertEquals(48000*3600,pcm.samples);
        pcm.accept(ByteBuffer.allocate(2),48000,1,false);
    }
}