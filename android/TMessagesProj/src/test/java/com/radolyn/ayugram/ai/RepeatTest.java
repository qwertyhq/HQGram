package com.radolyn.ayugram.ai;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.net.SocketException;
import java.util.concurrent.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class RepeatTest {
    private static Http.Failure failure(String code,int status,int after) {
        Http.Failure f=new Http.Failure(code,status);
        f.retryAfter=after;
        return f;
    }

    @Test public void temporaryFailuresGoAgainTwice() {
        for (Exception e:new Exception[]{new SocketException("reset"),new IOException(),failure("stream_interrupted",0,0),failure("cancelled",0,0),
                failure("server_error",0,0),failure("request_rejected",500,0),failure("request_rejected",503,0),failure("rate_limit_exceeded",429,0)}) {
            assertEquals(1000,Http.pause(e,0));
            assertEquals(4000,Http.pause(e,1));
            assertEquals(-1,Http.pause(e,2));
        }
    }

    @Test public void serverSaysHowLongToWait() {
        assertEquals(7000,Http.pause(failure("rate_limit_exceeded",429,7),0));
        assertEquals(-1,Http.pause(failure("rate_limit_exceeded",429,60),0));
    }

    @Test public void lastingFailuresAreShownAtOnce() {
        for (Exception e:new Exception[]{failure("subscription_sharing_usage_limit_exceeded",429,0),failure("insufficient_quota",429,0),
                failure("sign_in_required",0,0),failure("request_rejected",401,0),failure("request_rejected",403,0),failure("request_rejected",400,0),
                failure("response_incomplete",0,0),failure("response_too_large",0,0),new Attachment.Failure("type"),new IllegalStateException()})
            assertEquals(e.toString(),-1,Http.pause(e,0));
    }

    @Test public void ownServerFailuresKeepTheirCode() {
        assertEquals(1000,Http.pause(new ProviderTransport.Failure("network_error"),0));
        assertEquals(1000,Http.pause(new ProviderTransport.Failure("stream_interrupted"),0));
        assertEquals(6000,Http.pause(new ProviderTransport.Failure("invalid_response",503,6),0));
        for (String code:new String[]{"tls_error","endpoint_rejected","redirect_rejected","request_too_large"})
            assertEquals(code,-1,Http.pause(new ProviderTransport.Failure(code),0));
        assertEquals("tls_error",Http.detail(new ProviderTransport.Failure("tls_error")));
        assertEquals("invalid_response, 503",Http.detail(new ProviderTransport.Failure("invalid_response",503,6)));
    }

    @Test public void detailHoldsOnlyACode() {
        assertEquals("server_error, 500",Http.detail(failure("server_error",500,0)));
        assertEquals("stream_interrupted",Http.detail(failure("stream_interrupted",0,0)));
        assertEquals("unknown, 400",Http.detail(failure("text of the owner",400,0)));
        assertEquals("unknown, 401",Http.detail(failure("login",401,0).because("sk-secret.0123")));
        assertEquals("unknown",Http.detail(failure("secret012345",0,0)));
        assertEquals("SocketException",Http.detail(new SocketException("private.example.test")));
    }

    @Test(timeout=10000) public void readingDoesNotWaitForASave() throws Exception {
        CountDownLatch saving=new CountDownLatch(1),go=new CountDownLatch(1);
        boolean[] slow={false};
        Account account=new Account(new Account.Store() {
            @Override public JsonObject load() { return new JsonObject(); }
            @Override public void save(JsonObject record) throws Exception { if (slow[0]) { saving.countDown(); go.await(); } }
            @Override public void erase() {}
        });
        account.set("subject","me");
        account.set("model","one");
        slow[0]=true;
        ExecutorService disk=Executors.newSingleThreadExecutor();
        Future<?> save=disk.submit(()->{ account.set("model","two"); return null; });
        saving.await();
        assertEquals("one",account.get("model"));
        assertEquals("me",account.identity());
        assertFalse(account.enabled());
        assertFalse(account.fullAccess(44));
        assertNull(account.provider());
        go.countDown();
        save.get();
        disk.shutdown();
        assertEquals("two",account.get("model"));
    }
}
