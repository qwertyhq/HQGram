package com.radolyn.ayugram.ai;

import javax.net.ssl.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** A direct, single-attempt connection pinned to one validated provider origin and resolved address. */
class ProviderTransport {
    static final int TRAFFIC=8*1024*1024;
    private static final int HEADERS=32768,REQUEST=32*1024*1024;
    private final URI base;
    private final String scheme,host;
    private final int port;
    private final boolean local;
    Http.BeforeSend beforeSend;
    private volatile Socket active;
    private volatile boolean cancelled;
    private boolean running;

    interface Reader<T> {
        /** The stream is valid only during this callback. Non-success statuses are returned without retry. */
        T read(int status,int retryAfter,InputStream body) throws IOException;
    }

    static final class Failure extends IOException {
        final String code;
        final int status,retryAfter;
        Failure(String code) { this(code,0,0); }
        Failure(String code,int status,int retryAfter) {
            super(code);
            this.code=code;
            this.status=status;
            this.retryAfter=retryAfter;
        }
    }

    ProviderTransport(String endpoint,boolean local) throws Failure {
        try {
            URI uri=new URI(endpoint);
            String protocol=uri.getScheme(),name=uri.getHost();
            if (!("https".equalsIgnoreCase(protocol) || "http".equalsIgnoreCase(protocol))
                    || name==null || name.isEmpty() || uri.getRawUserInfo()!=null || uri.getRawQuery()!=null
                    || uri.getRawFragment()!=null || uri.getPort()==0 || uri.getPort()>65535
                    || endpoint.indexOf('\\')>=0 || containsControls(endpoint)) throw new IllegalArgumentException();
            scheme=protocol.toLowerCase(Locale.ROOT);
            host=unbracket(name).toLowerCase(Locale.ROOT);
            if (host.indexOf('%')>=0) throw new IllegalArgumentException();
            port=uri.getPort()<0?("https".equals(scheme)?443:80):uri.getPort();
            this.local=local;
            String path=uri.getRawPath();
            if (path==null || path.isEmpty()) path="/";
            if (!path.endsWith("/")) path+="/";
            String authority=(host.indexOf(':')>=0?"["+host+"]":host)+":"+port;
            base=new URI(scheme+"://"+authority+path);
            // Reject literal public addresses before asking the network for anything.
            if ("http".equals(scheme) && literal(host) && !privateAddress(InetAddress.getByName(host)))
                throw new IllegalArgumentException();
        } catch (Exception invalid) { throw new Failure("endpoint_rejected"); }
    }

    int readTimeoutMillis() { return local?300000:180000; }

    InetAddress[] resolve(String name) throws UnknownHostException { return InetAddress.getAllByName(name); }

    private static String unbracket(String value) {
        return value.startsWith("[") && value.endsWith("]")?value.substring(1,value.length()-1):value;
    }

    private static boolean literal(String value) {
        return value.indexOf(':')>=0 || value.matches("[0-9.]+");
    }

    static boolean privateAddress(InetAddress address) {
        byte[] bytes=address.getAddress();
        if (bytes.length==4) {
            int a=bytes[0]&255,b=bytes[1]&255;
            return a==127 || a==10 || a==172 && b>=16 && b<=31 || a==192 && b==168
                || a==100 && b>=64 && b<=127 || a==169 && b==254;
        }
        if (bytes.length!=16) return false;
        boolean loopback=bytes[15]==1;
        for (int i=0;i<15;i++) loopback&=bytes[i]==0;
        if (loopback) return true;
        boolean mapped=true;
        for (int i=0;i<10;i++) mapped&=bytes[i]==0;
        mapped&=(bytes[10]&255)==255 && (bytes[11]&255)==255;
        if (mapped) {
            try { return privateAddress(InetAddress.getByAddress(Arrays.copyOfRange(bytes,12,16))); }
            catch (UnknownHostException impossible) { return false; }
        }
        int a=bytes[0]&255,b=bytes[1]&255;
        return (a&254)==252 || a==254 && (b&192)==128;
    }

    void cancel() {
        cancelled=true;
        Socket socket=active;
        if (socket!=null) try { socket.close(); } catch (IOException ignored) { }
    }

    private void check() throws Failure {
        if (cancelled || Thread.currentThread().isInterrupted()) throw new Failure("cancelled");
    }

    private synchronized void begin() throws Failure {
        check();
        if (running) throw new Failure("busy");
        running=true;
    }

    private synchronized void finish() {
        active=null;
        running=false;
    }

    private URI endpoint(String path) throws Failure {
        try {
            if (path==null || path.isEmpty() || path.indexOf('\\')>=0 || containsControls(path))
                throw new IllegalArgumentException();
            URI relative=new URI(path);
            if (relative.isAbsolute() || relative.getRawAuthority()!=null || relative.getRawFragment()!=null)
                throw new IllegalArgumentException();
            URI next=base.resolve(relative).normalize();
            int nextPort=next.getPort()<0?("https".equalsIgnoreCase(next.getScheme())?443:80):next.getPort();
            if (!scheme.equalsIgnoreCase(next.getScheme()) || !host.equalsIgnoreCase(unbracket(next.getHost()))
                    || nextPort!=port || next.getRawUserInfo()!=null) throw new IllegalArgumentException();
            return new URI(next.toASCIIString());
        } catch (Exception invalid) { throw new Failure("endpoint_rejected"); }
    }

    private static boolean containsControls(String value) {
        for (int i=0;i<value.length();i++) if (value.charAt(i)<=32 || value.charAt(i)==127) return true;
        return false;
    }

    <T> T execute(String method,String path,String body,String token,Reader<T> reader) throws IOException {
        return execute(method,path,body,token,"application/json",reader);
    }

    <T> T execute(String method,String path,String body,String token,String contentType,Reader<T> reader) throws IOException {
        if (!Set.of("application/json","application/x-www-form-urlencoded").contains(contentType)) throw new Failure("request_rejected");
        URI destination=endpoint(path);
        if (!("GET".equals(method) || "POST".equals(method)) || "GET".equals(method) && body!=null
                || token!=null && (!StandardCharsets.US_ASCII.newEncoder().canEncode(token) || containsControls(token)))
            throw new Failure("request_rejected");
        byte[] payload=body==null?null:body.getBytes(StandardCharsets.UTF_8);
        if (payload!=null && payload.length>REQUEST) throw new Failure("request_too_large");
        begin();
        Socket socket=null;
        boolean reading=false;
        try {
            InetAddress[] addresses=resolve(host);
            check();
            if (addresses==null || addresses.length==0) throw new Failure("network_error");
            if ("http".equals(scheme)) for (InetAddress address:addresses)
                if (address==null || !privateAddress(address)) throw new Failure("endpoint_rejected");
            InetAddress chosen=null;
            for (int i=0;i<Math.min(4,addresses.length);i++) {
                chosen=addresses[i];
                if (chosen==null) continue;
                socket=new Socket(Proxy.NO_PROXY);
                active=socket;
                check();
                try {
                    socket.connect(new InetSocketAddress(chosen,port),10000);
                    break;
                } catch (IOException unavailable) {
                    try { socket.close(); } catch (IOException ignored) {}
                    socket=null;
                    check();
                }
            }
            if (socket==null) throw new Failure("network_error");
            socket.setSoTimeout(readTimeoutMillis());
            // The socket never performs a second DNS lookup, and a proxy cannot alter the destination.
            if (!chosen.equals(socket.getInetAddress()) || "http".equals(scheme) && !privateAddress(socket.getInetAddress()))
                throw new Failure("endpoint_rejected");
            if ("https".equals(scheme)) {
                SSLSocket secure=(SSLSocket)((SSLSocketFactory)SSLSocketFactory.getDefault()).createSocket(socket,host,port,true);
                socket=secure;
                active=secure;
                check();
                secure.setSoTimeout(readTimeoutMillis());
                if (android.os.Build.VERSION.SDK_INT>=24) configureTls(secure,host);
                secure.startHandshake();
                // Marshmallow must verify the peer before any headers or body leave the device.
                if (android.os.Build.VERSION.SDK_INT<24 && !HttpsURLConnection.getDefaultHostnameVerifier().verify(host,secure.getSession()))
                    throw new Failure("tls_error");
            }
            check();
            String target=destination.getRawPath();
            if (target==null || target.isEmpty()) target="/";
            if (destination.getRawQuery()!=null) target+="?"+destination.getRawQuery();
            String authority=host.indexOf(':')>=0?"["+host+"]":host;
            if (port!=("https".equals(scheme)?443:80)) authority+=":"+port;
            StringBuilder headers=new StringBuilder(method+" "+target+" HTTP/1.1\r\nHost: "+authority
                +"\r\nConnection: close\r\nAccept: application/json, text/event-stream\r\nAccept-Encoding: identity\r\n");
            if (token!=null && !token.isEmpty()) headers.append("Authorization: Bearer ").append(token).append("\r\n");
            if (payload!=null) headers.append("Content-Type: ").append(contentType).append("\r\nContent-Length: ").append(payload.length).append("\r\n");
            headers.append("\r\n");
            OutputStream output=socket.getOutputStream();
            if (payload!=null && beforeSend!=null) beforeSend.verify();
            output.write(headers.toString().getBytes(StandardCharsets.US_ASCII));
            if (payload!=null) output.write(payload);
            output.flush();
            InputStream raw=new Traffic(socket.getInputStream());
            InputStream input=new BufferedInputStream(raw,8192);
            Head head=null;
            for (int i=0;i<5;i++) {
                head=head(input);
                if (head.status>=200 || head.status==101) break;
            }
            if (head==null || head.status<200 || head.status==101) throw new Failure("invalid_response");
            int retry=retryAfter(head.headers.get("retry-after"),System.currentTimeMillis());
            if (head.status>=300 && head.status<400) throw new Failure("redirect_rejected",head.status,retry);
            String encoding=head.headers.get("content-encoding");
            if (encoding!=null && !encoding.equalsIgnoreCase("identity")) throw new Failure("invalid_response",head.status,retry);
            InputStream content;
            if (head.status==204 || head.status==304) content=new ByteArrayInputStream(new byte[0]);
            else if (head.headers.containsKey("transfer-encoding")) {
                if (head.headers.containsKey("content-length") || !"chunked".equalsIgnoreCase(head.headers.get("transfer-encoding")))
                    throw new Failure("invalid_response",head.status,retry);
                content=new Chunked(input);
            } else if (head.headers.containsKey("content-length")) {
                long count;
                try {
                    String value=head.headers.get("content-length");
                    if (!value.matches("[0-9]+")) throw new NumberFormatException();
                    count=Long.parseLong(value);
                } catch (NumberFormatException invalid) { throw new Failure("invalid_response",head.status,retry); }
                if (count>TRAFFIC) throw new Failure("response_too_large",head.status,retry);
                content=new Fixed(input,count);
            } else content=input;
            reading=true;
            return reader.read(head.status,retry,content);
        } catch (IOException failure) {
            check();
            if (failure instanceof Failure || reading) throw failure;
            throw new Failure(failure instanceof SSLException?"tls_error":"network_error");
        } finally {
            if (socket!=null) try { socket.close(); } catch (IOException ignored) { }
            finish();
        }
    }

    @android.annotation.TargetApi(24)
    private static void configureTls(SSLSocket secure,String host) {
        SSLParameters parameters=secure.getSSLParameters();
        parameters.setEndpointIdentificationAlgorithm("HTTPS");
        if (!literal(host)) parameters.setServerNames(Collections.singletonList(new SNIHostName(host)));
        secure.setSSLParameters(parameters);
    }

    static int retryAfter(String value,long now) {
        if (value==null) return 0;
        try {
            long seconds;
            if (value.matches("[0-9]+")) seconds=Long.parseLong(value);
            else seconds=Math.max(0,(ZonedDateTime.parse(value,DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()-now+999)/1000);
            return (int)Math.min(Integer.MAX_VALUE,seconds);
        } catch (RuntimeException invalid) { return 0; }
    }

    private static final class Head {
        final int status;
        final Map<String,String> headers;
        Head(int status,Map<String,String> headers) { this.status=status;this.headers=headers; }
    }

    private static Head head(InputStream input) throws IOException {
        int[] budget={HEADERS};
        String status=line(input,budget);
        if (!status.matches("HTTP/1\\.[01] [0-9]{3}( .*)?")) throw new Failure("invalid_response");
        int code=Integer.parseInt(status.substring(9,12));
        Map<String,String> headers=new HashMap<>();
        for (int count=0;count<=100;count++) {
            String row=line(input,budget);
            if (row.isEmpty()) return new Head(code,headers);
            int colon=row.indexOf(':');
            if (count==100 || colon<=0 || !row.substring(0,colon).matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+"))
                throw new Failure("invalid_response");
            String key=row.substring(0,colon).toLowerCase(Locale.ROOT),value=row.substring(colon+1).trim();
            if (headers.containsKey(key) && (key.equals("content-length") || key.equals("transfer-encoding")))
                throw new Failure("invalid_response");
            headers.put(key,value);
        }
        throw new Failure("invalid_response");
    }

    private static String line(InputStream input,int[] budget) throws IOException {
        ByteArrayOutputStream data=new ByteArrayOutputStream();
        boolean cr=false;
        while (--budget[0]>=0) {
            int b=input.read();
            if (b<0) throw new Failure("stream_interrupted");
            if (cr) {
                if (b!='\n') throw new Failure("invalid_response");
                return data.toString("US-ASCII");
            }
            if (b=='\r') cr=true;
            else if (b=='\n' || b==0 || b<32 && b!='\t' || b>126) throw new Failure("invalid_response");
            else data.write(b);
        }
        throw new Failure("response_too_large");
    }

    private final class Traffic extends FilterInputStream {
        private int used;
        Traffic(InputStream source) { super(source); }
        @Override public int read() throws IOException {
            check();
            try {
                int next=in.read();
                if (next>=0 && ++used>TRAFFIC) throw new Failure("response_too_large");
                return next;
            } catch (IOException e) { check();if(e instanceof Failure)throw e;throw new Failure("stream_interrupted"); }
        }
        @Override public int read(byte[] bytes,int offset,int size) throws IOException {
            if (size==0) return 0;
            check();
            try {
                int count=in.read(bytes,offset,Math.min(size,TRAFFIC-used+1));
                if (count>0 && (used+=count)>TRAFFIC) throw new Failure("response_too_large");
                return count;
            } catch (IOException e) { check();if(e instanceof Failure)throw e;throw new Failure("stream_interrupted"); }
        }
    }

    private static final class Fixed extends InputStream {
        private final InputStream source;
        private long left;
        Fixed(InputStream source,long length) { this.source=source;left=length; }
        @Override public int read() throws IOException {
            if (left==0) return -1;
            int next=source.read();
            if (next<0) throw new Failure("stream_interrupted");
            left--;
            return next;
        }
        @Override public int read(byte[] bytes,int offset,int size) throws IOException {
            if (size==0) return 0;
            if (left==0) return -1;
            int count=source.read(bytes,offset,(int)Math.min(size,left));
            if (count<0) throw new Failure("stream_interrupted");
            left-=count;
            return count;
        }
    }

    private static final class Chunked extends InputStream {
        private final InputStream source;
        private long left;
        private boolean ending,finished;
        Chunked(InputStream source) { this.source=source; }
        private boolean ready() throws IOException {
            if (finished) return false;
            if (left>0) return true;
            if (ending && (source.read()!='\r' || source.read()!='\n')) throw new Failure("stream_interrupted");
            String line=line(source,new int[]{1024});
            int extra=line.indexOf(';');
            String size=extra<0?line:line.substring(0,extra);
            try {
                if (!size.matches("[0-9a-fA-F]{1,8}")) throw new NumberFormatException();
                left=Long.parseLong(size,16);
            } catch (NumberFormatException invalid) { throw new Failure("invalid_response"); }
            if (left>TRAFFIC) throw new Failure("response_too_large");
            if (left==0) {
                int[] trailers={HEADERS};
                while (!line(source,trailers).isEmpty()) { }
                finished=true;
                return false;
            }
            ending=true;
            return true;
        }
        @Override public int read() throws IOException {
            if (!ready()) return -1;
            int next=source.read();
            if (next<0) throw new Failure("stream_interrupted");
            left--;
            return next;
        }
        @Override public int read(byte[] bytes,int offset,int size) throws IOException {
            if (size==0) return 0;
            if (!ready()) return -1;
            int count=source.read(bytes,offset,(int)Math.min(size,left));
            if (count<0) throw new Failure("stream_interrupted");
            left-=count;
            return count;
        }
    }
}
