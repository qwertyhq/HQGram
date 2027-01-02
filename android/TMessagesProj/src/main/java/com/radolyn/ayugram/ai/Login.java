package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.io.*;
import java.math.BigInteger;
import java.net.*;
import java.security.*;
import java.security.spec.RSAPublicKeySpec;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

final class Login implements Closeable {
    static final String AUTH = "https://auth.openai.com";
    static final String RESOURCE = "https://api.openai.com/v1";
    static final String DIRECT = "chatgpt.tokens.use.direct";
    private static final String DYNAMIC = "dynamic_agent_client";
    private static final SecureRandom random = new SecureRandom();
    private final ServerSocket server;
    private volatile Socket current;
    final String state = secret(), nonce = secret(), verifier = secret();
    final String redirect, client, subject;
    final Http http;

    Login(String client, String subject) throws IOException {
        this(client,subject,new Http());
    }

    Login(String client, String subject, Http http) throws IOException {
        this.http = http;
        this.client = client;
        this.subject = subject;
        InetAddress local = InetAddress.getByName("127.0.0.1");
        ServerSocket listener;
        try {
            listener = new ServerSocket(1455, 8, local);
        } catch (BindException busy) {
            listener = new ServerSocket(0, 8, local);
        }
        server = listener;
        redirect = "http://" + host() + "/auth/callback";
    }

    private String host() { return "127.0.0.1:" + server.getLocalPort(); }

    private static String secret() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return encode(bytes);
    }

    static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String digest(String value) throws GeneralSecurityException {
        return encode(MessageDigest.getInstance("SHA-256").digest(value.getBytes(UTF_8)));
    }

    static String form(String... pairs) throws IOException {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < pairs.length; i += 2) {
            if (i > 0) result.append('&');
            result.append(pairs[i]).append('=').append(URLEncoder.encode(pairs[i+1], "UTF-8").replace("+", "%20"));
        }
        return result.toString();
    }

    String url(String hostId, boolean consent) throws Exception {
        return AUTH + "/api/accounts/authorize?" + form(
            "response_type", "code", "redirect_uri", redirect, "resource", RESOURCE,
            "ext_agent_host_id", hostId, "state", state, "nonce", nonce,
            "scope", "openid profile email offline_access resource.invoke " + DIRECT,
            "code_challenge", digest(verifier), "code_challenge_method", "S256",
            "client_id", client.isEmpty() ? DYNAMIC : client)
            + (client.isEmpty() ? "&agent_name_hint=HQGram" : consent ? "&prompt=consent" : "");
    }

    /** The browser may go through a VPN while the app does not, so the way is tried before the person signs in. */
    void reach(boolean connected) throws IOException {
        if (!connected) throw new Http.Failure("offline");
        try { http.auth("/.well-known/jwks.json"); }
        catch (Http.Failure e) { if (e.status == 403 || "cancelled".equals(e.code)) throw e; }
        catch (IOException later) { }
        http.check();
    }

    private Map<String,String> parse(String headers) throws Exception {
        String[] lines = headers.split("\r\n");
        String[] request = lines[0].split(" ", -1);
        if (request.length != 3 || !request[0].equals("GET") ||
            !request[1].startsWith("/auth/callback?") || !request[2].matches("HTTP/1\\.[01]")) return null;
        int hosts = 0;
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon < 1 || !lines[i].substring(0, colon).matches("[a-zA-Z0-9!#$%&'*+.^_\u0060|~-]+")) return null;
            if ("host".equalsIgnoreCase(lines[i].substring(0, colon))) {
                if (!host().equals(lines[i].substring(colon+1).trim())) return null;
                hosts++;
            }
        }
        URI target = new URI(request[1]);
        if (hosts != 1 || target.getRawFragment() != null) return null;
        Map<String,String> fields = new HashMap<>();
        for (String pair : target.getRawQuery().split("&")) {
            String[] parts = pair.split("=", 2);
            String key = URLDecoder.decode(parts[0], "UTF-8");
            String value = parts.length == 2 ? URLDecoder.decode(parts[1], "UTF-8") : "";
            if (fields.put(key, value) != null) return null;
        }
        return state.equals(fields.get("state")) ? fields : null;
    }

    Map<String,String> await(String message) throws IOException {
        while (true) {
            try (Socket socket = server.accept()) {
                current = socket;
                if (server.isClosed()) throw new IOException();
                socket.setSoTimeout(2000);
                InputStream in = new BufferedInputStream(socket.getInputStream());
                StringBuilder raw = new StringBuilder();
                Map<String,String> fields = null;
                while (raw.length() < 16384) {
                    int c = in.read();
                    if (c < 0) break;
                    raw.append((char)c);
                    if (c == '\n' && raw.length() >= 4 && raw.substring(raw.length()-4).equals("\r\n\r\n")) {
                        try { fields = parse(raw.toString()); } catch (Exception malformed) { }
                        break;
                    }
                }
                String reply = "HTTP/1.1 " + (fields == null ? "404 Not Found" : "200 OK")
                    + "\r\nConnection: close\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer"
                    + "\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n" + (fields == null ? "Not found" : message);
                try { socket.getOutputStream().write(reply.getBytes(UTF_8)); } catch (IOException gone) { }
                if (fields != null) {
                    server.close();
                    return fields;
                }
            } catch (IOException e) {
                if (server.isClosed()) throw e;
            } finally { current = null; }
        }
    }

    String issued(Map<String,String> fields) throws Http.Failure {
        if (fields.containsKey("error")) throw new Http.Failure("declined").because(fields.get("error"));
        String id = fields.getOrDefault("client_id", client);
        if (id.isEmpty() || DYNAMIC.equals(id) || (!client.isEmpty() && !client.equals(id))
                || fields.getOrDefault("code", "").isEmpty()) throw new Http.Failure("login");
        return id;
    }

    JsonObject identity(String jwt, JsonArray keys, String id) throws Exception {
        String[] parts = jwt.split("\\.", -1);
        if (parts.length != 3) throw new GeneralSecurityException();
        Base64.Decoder decoder = Base64.getUrlDecoder();
        JsonObject header = Http.json(decoder.decode(parts[0]));
        String kid = Http.str(header, "kid");
        if (kid.isEmpty() || !"RS256".equals(Http.str(header,"alg"))) throw new GeneralSecurityException();
        for (JsonElement entry : keys) {
            if (!entry.isJsonObject()) continue;
            JsonObject key = entry.getAsJsonObject();
            if (!kid.equals(Http.str(key,"kid")) || !"RSA".equals(Http.str(key,"kty"))
                    || key.has("use") && !"sig".equals(Http.str(key,"use"))
                    || key.has("alg") && !"RS256".equals(Http.str(key,"alg"))) continue;
            BigInteger n = new BigInteger(1, decoder.decode(Http.str(key,"n")));
            BigInteger e = new BigInteger(1, decoder.decode(Http.str(key,"e")));
            if (n.bitLength() < 2048 || !e.testBit(0) || e.bitLength() < 2) continue;
            Signature sig = Signature.getInstance("SHA256withRSA");
            sig.initVerify(KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n,e)));
            sig.update((parts[0]+"."+parts[1]).getBytes(UTF_8));
            if (!sig.verify(decoder.decode(parts[2]))) continue;
            JsonObject body = Http.json(decoder.decode(parts[1]));
            JsonElement aud = body.get("aud");
            String sub = Http.str(body,"sub");
            if (AUTH.equals(Http.str(body,"iss")) && nonce.equals(Http.str(body,"nonce"))
                    && (id.equals(Http.str(body,"aud")) || aud != null && aud.isJsonArray()
                        && aud.getAsJsonArray().contains(new JsonPrimitive(id)))
                    && (!body.has("azp") || id.equals(Http.str(body,"azp")))
                    && body.getAsJsonPrimitive("exp").isNumber()
                    && body.get("exp").getAsBigDecimal().longValueExact() > System.currentTimeMillis()/1000
                    && !sub.isEmpty()) {
                if (subject.isEmpty() || subject.equals(digest(sub))) return body;
                throw new Http.Failure("other_account");
            }
        }
        throw new GeneralSecurityException();
    }

    @Override public void close() {
        try { server.close(); } catch (IOException ignored) { }
        Socket socket = current;
        if (socket != null) try { socket.close(); } catch (IOException ignored) { }
        http.cancel();
    }
}
