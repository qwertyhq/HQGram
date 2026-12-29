package com.radolyn.ayugram.media;

import org.junit.Test;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

public class AyuImageLoadingTest {
    @Test public void cancelAndAddCannotLoseANewLoad() throws Exception {
        ArrayList<Runnable> operations=new ArrayList<>();
        Runnable first=()->{}, second=()->{};
        AyuImageLoading.add(operations,first);
        CountDownLatch cancelling=new CountDownLatch(1),release=new CountDownLatch(1),adding=new CountDownLatch(1);
        List<Runnable> cancelled=new ArrayList<>();
        AtomicReference<Throwable> failure=new AtomicReference<>();
        Thread cancel=new Thread(()->{
            try {
                AyuImageLoading.cancel(operations,task->{
                    assertTrue(Thread.holdsLock(operations));
                    cancelled.add(task);
                    cancelling.countDown();
                    try { assertTrue(release.await(3,TimeUnit.SECONDS)); }
                    catch(InterruptedException e) { throw new AssertionError(e); }
                });
            } catch(Throwable t) { failure.set(t); }
        });
        Thread add=new Thread(()->{
            adding.countDown();
            AyuImageLoading.add(operations,second);
        });
        cancel.start();
        try {
            assertTrue(cancelling.await(3,TimeUnit.SECONDS));
            add.start();
            assertTrue(adding.await(3,TimeUnit.SECONDS));
        } finally {
            release.countDown();
            cancel.join(3000);
            add.join(3000);
        }
        assertFalse(cancel.isAlive());assertFalse(add.isAlive());
        assertNull(failure.get());
        assertEquals(List.of(first),cancelled);
        assertEquals(List.of(second),operations);
        AyuImageLoading.cancel(operations,cancelled::add);
        assertEquals(List.of(first,second),cancelled);
        assertTrue(operations.isEmpty());
    }

    @Test public void nullCancellationMarkerDoesNotBecomeAQueuedTask() {
        ArrayList<Runnable> operations=new ArrayList<>();
        AyuImageLoading.add(operations,null);
        AyuImageLoading.cancel(operations,task->fail("null marker is not a task"));
        assertTrue(operations.isEmpty());
    }

    @Test public void reusedDecodeBufferAndFiftyMebibyteRetentionLimit() {
        ThreadLocal<byte[]> local=new ThreadLocal<>();
        byte[] first=AyuImageLoading.buffer(local,16);
        assertSame(first,local.get());
        assertSame(first,AyuImageLoading.buffer(local,8));
        byte[] larger=AyuImageLoading.buffer(local,32);
        assertNotSame(first,larger);
        assertSame(larger,local.get());
        assertTrue(AyuImageLoading.retain(50L*1024*1024-1));
        assertFalse(AyuImageLoading.retain(50L*1024*1024));
        assertFalse(AyuImageLoading.retain(Long.MAX_VALUE));
        assertFalse(AyuImageLoading.retain(-1));
        assertThrows(IllegalArgumentException.class,()->AyuImageLoading.buffer(local,-1));
        local.remove();
    }

    @Test public void decodeBuffersStayIndependentBetweenThreads() throws Exception {
        ThreadLocal<byte[]> local=new ThreadLocal<>();
        byte[] main=AyuImageLoading.buffer(local,4);
        AtomicReference<byte[]> other=new AtomicReference<>();
        Thread thread=new Thread(()->other.set(AyuImageLoading.buffer(local,4)));
        thread.start();thread.join(3000);
        assertFalse(thread.isAlive());
        assertNotSame(main,other.get());
        assertSame(main,local.get());
        local.remove();
    }
}
