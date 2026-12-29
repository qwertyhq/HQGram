package com.radolyn.ayugram.ai;

import org.junit.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class ProviderTransportTest {
    private ServerSocket server;
    private final ExecutorService pool=Executors.newCachedThreadPool();
    private final AtomicInteger hits=new AtomicInteger();
    private volatile String request="",headers="",payload="";
    private volatile String reply="HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nOK";
    private volatile boolean stall;
    private final CountDownLatch accepted=new CountDownLatch(1);

    @Before public void start() throws Exception {
        server=new ServerSocket(0,8,InetAddress.getByName("127.0.0.1"));
        pool.execute(()->{
            while(!server.isClosed()) try(Socket socket=server.accept()) {
                socket.setSoTimeout(2000);
                BufferedReader in=new BufferedReader(new InputStreamReader(socket.getInputStream(),UTF_8));
                request=in.readLine();
                if(request==null) continue;
                hits.incrementAndGet();
                StringBuilder h=new StringBuilder();
                int size=0;
                for(String line;(line=in.readLine())!=null&&!line.isEmpty();) {
                    h.append(line).append('\n');
                    if(line.toLowerCase(Locale.ROOT).startsWith("content-length:")) size=Integer.parseInt(line.substring(15).trim());
                }
                headers=h.toString();
                char[] body=new char[size];
                int used=0;
                while(used<body.length) {
                    int n=in.read(body,used,body.length-used);
                    if(n<0)break;
                    used+=n;
                }
                payload=new String(body,0,used);
                accepted.countDown();
                if(stall) { while(!server.isClosed()&&in.read()!=-1) {} }
                else socket.getOutputStream().write(reply.getBytes(UTF_8));
            } catch(IOException ignored) {}
        });
    }

    @After public void close() throws Exception { server.close();pool.shutdownNow(); }
    private String base() { return "http://127.0.0.1:"+server.getLocalPort()+"/v1"; }
    private static String text(InputStream body)throws IOException { return new String(body.readAllBytes(),UTF_8); }
    private ProviderTransport client()throws IOException { return new ProviderTransport(base(),true); }

    @Test public void fallbackAfterUnreachableFirstAddress() throws Exception {
        ProviderTransport c=new ProviderTransport(base(),true) {
            @Override InetAddress[] resolve(String name) throws UnknownHostException {
                return new InetAddress[]{InetAddress.getByName("::1"),InetAddress.getByName("127.0.0.1")};
            }
        };
        assertEquals("OK",c.execute("GET","models",null,"",(s,w,b)->text(b)));
    }

    @Test public void formBodyUsesWhitelistedTypeAndNeverUrl() throws Exception {
        ProviderTransport c=client();
        assertEquals("OK",c.execute("POST","translate","q=hello+world",null,"application/x-www-form-urlencoded",(s,w,b)->text(b)));
        assertEquals("POST /v1/translate HTTP/1.1",request);
        assertEquals("q=hello+world",payload);
        assertTrue(headers.contains("Content-Type: application/x-www-form-urlencoded"));
        assertEquals("request_rejected",assertThrows(ProviderTransport.Failure.class,()->
            c.execute("POST","translate","q=x",null,"text/plain\r\nCookie: secret",(s,w,b)->text(b))).code);
    }

    @Test public void exactOriginAndRelativePaths()throws Exception {
        ProviderTransport c=client();
        assertEquals("OK",c.execute("POST","responses","{}","fake-secret",(status,wait,body)->{assertEquals(200,status);return text(body);}));
        assertEquals("POST /v1/responses HTTP/1.1",request);
        assertTrue(headers.contains("Authorization: Bearer fake-secret"));
        assertTrue(headers.contains("Host: 127.0.0.1:"+server.getLocalPort()));
        assertFalse(headers.toLowerCase(Locale.ROOT).contains("cookie"));
        assertFalse(headers.toLowerCase(Locale.ROOT).contains("user-agent"));
        assertEquals("{}",payload);
        assertEquals("OK",c.execute("GET","/api/ps",null,"",(status,wait,body)->text(body)));
        assertEquals("GET /api/ps HTTP/1.1",request);
        for(String path:List.of("https://other.invalid/responses","//other.invalid/path","http://127.0.0.1:1/path","/bad\r\nAuthorization: x","a#part","\\other.invalid/x")) {
            ProviderTransport.Failure e=assertThrows(ProviderTransport.Failure.class,()->c.execute("GET",path,null,"fake-secret",(s,w,b)->null));
            assertEquals("endpoint_rejected",e.code);
            assertFalse(e.toString().contains("fake-secret"));
        }
        assertEquals(2,hits.get());
    }

    @Test public void redirectDoesNotSendKeyElsewhere()throws Exception {
        try(ServerSocket other=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))) {
            other.setSoTimeout(200);
            reply="HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:"+other.getLocalPort()+"/steal\r\nContent-Length: 0\r\n\r\n";
            ProviderTransport.Failure error=assertThrows(ProviderTransport.Failure.class,()->client().execute("GET","models",null,"fake-secret",(s,w,b)->null));
            assertEquals(302,error.status);
            assertEquals("redirect_rejected",error.code);
            assertEquals(1,hits.get());
            assertThrows(SocketTimeoutException.class,other::accept);
        }
    }

    @Test public void allPrivateRangesAndPublicBoundaries()throws Exception {
        for(String address:List.of("127.0.0.1","127.255.255.254","10.0.0.1","172.16.0.1","172.31.255.254","192.168.0.1","100.64.0.1","100.127.255.254","169.254.1.1","::1","fc00::1","fdff::1","fe80::1","febf::1","::ffff:127.0.0.1"))
            assertTrue(address,ProviderTransport.privateAddress(InetAddress.getByName(address)));
        for(String address:List.of("0.0.0.0","8.8.8.8","172.15.255.254","172.32.0.1","100.63.255.254","100.128.0.1","192.0.0.1","169.253.255.254","224.0.0.1","::","fec0::1","2001:4860:4860::8888","ff02::1","::ffff:8.8.8.8"))
            assertFalse(address,ProviderTransport.privateAddress(InetAddress.getByName(address)));
    }

    @Test public void dnsIsResolvedOnceAndPinnedToValidatedAddress()throws Exception {
        AtomicInteger resolves=new AtomicInteger();
        ProviderTransport c=new ProviderTransport("http://provider.invalid:"+server.getLocalPort()+"/v1",true) {
            @Override InetAddress[] resolve(String name)throws UnknownHostException {
                resolves.incrementAndGet();
                return new InetAddress[]{InetAddress.getByName(resolves.get()==1?"127.0.0.1":"8.8.8.8")};
            }
        };
        assertEquals("OK",c.execute("GET","models",null,"fake-secret",(s,w,b)->text(b)));
        assertEquals(1,resolves.get());
        assertTrue(headers.contains("Host: provider.invalid:"+server.getLocalPort()));
        assertThrows(ProviderTransport.Failure.class,()->c.execute("GET","models",null,"fake-secret",(s,w,b)->null));
        assertEquals(1,hits.get());
        ProviderTransport mixed=new ProviderTransport("http://provider.invalid:"+server.getLocalPort(),true) {
            @Override InetAddress[] resolve(String name)throws UnknownHostException {
                return new InetAddress[]{InetAddress.getByName("127.0.0.1"),InetAddress.getByName("8.8.8.8")};
            }
        };
        assertThrows(ProviderTransport.Failure.class,()->mixed.execute("GET","models",null,"fake-secret",(s,w,b)->null));
        assertEquals(1,hits.get());
    }

    @Test public void errorsExposeStatusAndWaitWithoutRetry()throws Exception {
        for(int code:new int[]{401,402,404,429}) {
            reply="HTTP/1.1 "+code+" Test\r\nRetry-After: 7\r\nContent-Length: 2\r\n\r\n{}";
            int[] meta=new int[2];
            assertEquals("{}",client().execute("POST","chat/completions","{}","fake-secret",(s,w,b)->{meta[0]=s;meta[1]=w;return text(b);}));
            assertEquals(code,meta[0]);assertEquals(7,meta[1]);
        }
        assertEquals(4,hits.get());
    }

    @Test public void chunkedResponsesAndTruncation()throws Exception {
        reply="HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n3;foo=bar\r\nabc\r\n2\r\nde\r\n0\r\nTrailer: ignored\r\n\r\n";
        assertEquals("abcde",client().execute("GET","models",null,"",(s,w,b)->text(b)));
        reply="HTTP/1.1 200 OK\r\nContent-Length: 9\r\n\r\nshort";
        assertEquals("stream_interrupted",assertThrows(ProviderTransport.Failure.class,()->client().execute("GET","models",null,"",(s,w,b)->text(b))).code);
        reply="HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n4\r\na";
        assertEquals("stream_interrupted",assertThrows(ProviderTransport.Failure.class,()->client().execute("GET","models",null,"",(s,w,b)->text(b))).code);
        reply="HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\nContent-Length: 2\r\n\r\n0\r\n\r\n";
        assertThrows(ProviderTransport.Failure.class,()->client().execute("GET","models",null,"",(s,w,b)->text(b)));
    }

    @Test public void cancellationClosesSocketAndCannotRestart()throws Exception {
        stall=true;
        ProviderTransport c=client();
        Future<?> future=pool.submit(()->{
            try { c.execute("GET","models",null,"fake-secret",(s,w,b)->text(b));fail("not cancelled"); }
            catch(IOException e) { assertTrue(e instanceof ProviderTransport.Failure);assertEquals("cancelled",((ProviderTransport.Failure)e).code); }
        });
        assertTrue(accepted.await(3,TimeUnit.SECONDS));
        c.cancel();
        future.get(3,TimeUnit.SECONDS);
        assertEquals("cancelled",assertThrows(ProviderTransport.Failure.class,()->c.execute("GET","models",null,"",(s,w,b)->null)).code);
    }

    @Test public void tlsVerifiesBeforeSendingCredentials()throws Exception {
        try(ServerSocket plain=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))) {
            Future<byte[]> hello=pool.submit(()->{
                try(Socket peer=plain.accept()) {
                    peer.setSoTimeout(2000);
                    byte[] data=new byte[4096];
                    int n=peer.getInputStream().read(data);
                    return Arrays.copyOf(data,Math.max(0,n));
                }
            });
            ProviderTransport secure=new ProviderTransport("https://127.0.0.1:"+plain.getLocalPort(),true);
            ProviderTransport.Failure e=assertThrows(ProviderTransport.Failure.class,()->secure.execute("GET","models",null,"fake-secret",(status,wait,body)->null));
            assertEquals("tls_error",e.code);
            assertFalse(new String(hello.get(3,TimeUnit.SECONDS),UTF_8).contains("fake-secret"));
        }
    }

    @Test public void ignoresProcessCookieJar()throws Exception {
        CookieHandler previous=CookieHandler.getDefault();
        CookieManager cookies=new CookieManager(null,CookiePolicy.ACCEPT_ALL);
        cookies.getCookieStore().add(new URI(base()),new HttpCookie("session","private-cookie"));
        CookieHandler.setDefault(cookies);
        try {
            client().execute("GET","models",null,"fake-secret",(s,w,b)->text(b));
            assertFalse(headers.toLowerCase(Locale.ROOT).contains("cookie"));
        } finally { CookieHandler.setDefault(previous); }
    }

    @Test public void headersAndResponseLimit()throws Exception {
        assertThrows(ProviderTransport.Failure.class,()->client().execute("GET","models",null,"key\r\nHost: other",(s,w,b)->null));
        assertEquals(0,hits.get());
        reply="HTTP/1.1 200 OK\r\nContent-Length: 9000000\r\n\r\n";
        assertEquals("response_too_large",assertThrows(ProviderTransport.Failure.class,()->client().execute("GET","models",null,"",(s,w,b)->text(b))).code);
        for(String url:List.of("https://user:pass@provider.invalid/v1","http://8.8.8.8/v1","ftp://provider.invalid","https://provider.invalid/#x","https://provider.invalid/?x","https://provider.invalid:0/"))
            assertThrows(url,ProviderTransport.Failure.class,()->new ProviderTransport(url,true));
        assertEquals(300000,client().readTimeoutMillis());
        assertEquals(180000,new ProviderTransport("https://provider.invalid",false).readTimeoutMillis());
    }
}
