package com.radolyn.ayugram.downloads;

import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class FileTransferLifecycleTest {
    @Test public void cancellationWithNoRequestsCompletesOnce() {
        AtomicInteger done=new AtomicInteger();
        FileTransferLifecycle.Cancellations group=new FileTransferLifecycle.Cancellations(done::incrementAndGet);
        assertEquals(0,done.get());
        group.seal();group.seal();
        assertEquals(1,done.get());
    }

    @Test public void callbacksDuringRegistrationAndDuplicatesAreSafe() {
        AtomicInteger done=new AtomicInteger();
        FileTransferLifecycle.Cancellations group=new FileTransferLifecycle.Cancellations(done::incrementAndGet);
        Runnable first=group.add();first.run();first.run();
        assertEquals(0,done.get());
        Runnable second=group.add(),third=group.add();
        group.seal();second.run();assertEquals(0,done.get());
        third.run();third.run();group.seal();assertEquals(1,done.get());
        assertThrows(IllegalStateException.class,group::add);
    }

    @Test public void streamDistinguishesCancelledFromWaitingAndFinished() {
        assertEquals(0,FileTransferLifecycle.streamStatus(false,false));
        assertEquals(-1,FileTransferLifecycle.streamStatus(false,true));
        assertEquals(1,FileTransferLifecycle.streamStatus(true,false));
    }

    @Test public void onlyOwnMediaAndVideoQualityVariantsMatch() {
        List<long[]> variants=Arrays.asList(new long[]{11,1},new long[]{12,0},null);
        assertTrue(FileTransferLifecycle.ownsDocument(10,10L,variants,x->x[0],x->x[1]==1));
        assertTrue(FileTransferLifecycle.ownsDocument(11,10L,variants,x->x[0],x->x[1]==1));
        assertFalse(FileTransferLifecycle.ownsDocument(12,10L,variants,x->x[0],x->x[1]==1));
        assertFalse(FileTransferLifecycle.ownsDocument(13,null,variants,x->x[0],x->x[1]==1));
        assertTrue(FileTransferLifecycle.droppedRunning(0xcd78e586));
        assertFalse(FileTransferLifecycle.droppedRunning(0x997275b5));
    }

    @Test public void referenceIndicesDoNotMixParentsOrOwners() {
        FileTransferLifecycle.References<Object> a=new FileTransferLifecycle.References<>(),b=new FileTransferLifecycle.References<>();
        Object parent=new Object(),other=new Object();
        int one=a.put(parent),two=a.put(other);
        assertNotEquals(one,two);
        assertSame(parent,a.get(one));assertSame(other,a.get(two));assertNull(b.get(one));
        // A live operation is its parent's strong owner, independently of this lookup table.
        java.lang.ref.WeakReference<Object> owner=new java.lang.ref.WeakReference<>(parent);
        assertSame(owner.get(),a.get(one));
    }
}
