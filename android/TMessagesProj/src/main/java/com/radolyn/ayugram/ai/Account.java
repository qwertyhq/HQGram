package com.radolyn.ayugram.ai;

import com.google.gson.*;
import java.io.IOException;
import java.util.*;
import static com.radolyn.ayugram.ai.Http.str;

final class Account {
    interface Store {
        /** Empty for a new vault, null when an existing one cannot be read. */
        JsonObject load();
        void save(JsonObject record) throws Exception;
        void erase();
    }

    private final Store store;
    /** Replaced as a whole and never changed in place: the interface reads it while another thread encrypts a new one. */
    private volatile JsonObject record;
    private volatile boolean unreadable;
    private boolean dirty;
    private String retry = "";
    private Http refresh;
    private int generation;
    private Login attempt;

    Account(Store store) {
        this.store = store;
        record = store.load();
        if (record==null) {
            record=new JsonObject();
            unreadable=true;
        }
    }

    boolean unreadable() { return unreadable; }

    synchronized boolean retryLoad() {
        if (!unreadable) return true;
        JsonObject saved=store.load();
        if (saved==null) return false;
        record=saved;
        unreadable=false;
        return true;
    }

    String modelKey(String model) { String id=active(); return id.isEmpty()?model:id+":"+model; }
    String active() { return str(record,"active"); }
    String identity() { return identity(record); }
    private static String identity(JsonObject from) {
        String id=str(from,"active");
        return id.isEmpty()?str(from,"subject"):"provider:"+id;
    }

    private String scoped(String key) { return scoped(record,key); }
    private static String scoped(JsonObject from,String key) {
        String id=str(from,"active");
        if (id.isEmpty()) return key;
        if (key.startsWith("chat_") || key.startsWith("auto_") || key.startsWith("channels_") || key.startsWith("news_") ||
            key.startsWith("effort") || key.startsWith("ability:") ||
            Arrays.asList("model","permissions","chatIntro","recent","intro").contains(key)) return "scope:"+id+":"+key;
        return key;
    }

    String get(String key) { return get(record,key); }
    private static String get(JsonObject from,String key) { return str(from,scoped(from,key)); }
    List<Provider> providers() {
        JsonObject from=record;
        List<Provider> list=new ArrayList<>();
        for (String key:from.keySet()) if (key.startsWith("provider:")) list.add(new Gson().fromJson(from.get(key),Provider.class));
        return list;
    }
    Provider provider() { return provider(record); }
    private static Provider provider(JsonObject from) {
        String id=str(from,"active");
        return id.isEmpty()?null:new Gson().fromJson(from.get("provider:"+id),Provider.class);
    }
    ProviderApi.Ability ability(String model) {
        String saved=get("ability:"+model);
        if (!saved.isEmpty()) return new Gson().fromJson(saved,ProviderApi.Ability.class);
        return ProviderApi.abilities.getOrDefault(modelKey(model),new ProviderApi.Ability());
    }
    Http request() {
        JsonObject from=record;
        Http call=new Http();
        call.provider=provider(from);
        call.identity=identity(from);
        return call;
    }
    private static void clearFullAccess(JsonObject data) {
        data.keySet().removeIf(key->key.startsWith("allChats:"));
    }

    boolean fullAccess(long owner) {
        JsonObject from=record;
        String identity=identity(from);
        return owner!=0 && enabled(from) && !identity.isEmpty() && identity.equals(get(from,"allChats:"+owner));
    }

    synchronized void fullAccess(long owner,boolean allow) throws Http.Failure {
        if (owner!=0 && enabled()) set("allChats:"+owner,allow?identity():null);
    }

    synchronized void resetPermissions(long owner) throws Http.Failure {
        JsonObject data=record.deepCopy();
        if (owner==0) {
            clearFullAccess(data);
            data.keySet().removeIf(key->key.startsWith(scoped("news_")) || key.startsWith(scoped("channels_"))
                || key.startsWith(scoped("auto_")));
            data.remove(scoped("permissions"));
        } else {
            data.remove("allChats:"+owner);
            data.remove(scoped("news_"+owner));
            data.remove(scoped("news_closed_"+owner));
            data.remove(scoped("channels_"+owner));
            data.keySet().removeIf(key->key.startsWith(scoped("auto_"+owner+"_")));
            data.addProperty(scoped("permissions"),get("permissions").replaceAll("\\|"+owner+"/s?-?\\d+\\|",""));
        }
        // A conversation can outlive the session that granted access.
        String prefix=scoped("chat_");
        for (String key:data.keySet()) if (owner==0?key.startsWith(prefix):key.equals(prefix+owner)) {
            String saved=str(data,key);
            if (saved.isEmpty()) continue;
            try {
                Gson gson=new Gson();
                Conversation[] history=gson.fromJson(saved,Conversation[].class);
                for (Conversation chat:history) chat.resetPermissions();
                data.addProperty(key,gson.toJson(history));
            } catch (RuntimeException invalid) { throw new Http.Failure("save"); }
        }
        save(data);
    }

    synchronized void selectProvider(Provider p) throws Http.Failure {
        JsonObject data=record.deepCopy();
        String id=p==null?"":p.id;
        if (p!=null) {
            String name="provider:"+id;
            if (data.has(name)) {
                Provider old=new Gson().fromJson(data.get(name),Provider.class);
                if (!p.base.equals(old.base) || !p.kind.equals(old.kind)) throw new Http.Failure("invalid_address");
            }
            data.add(name,new Gson().toJsonTree(p));
        }
        data.addProperty("active",id);
        if (!id.equals(active())) {
            clearFullAccess(data);
            data.addProperty("new:"+id,"yes");
        }
        save(data);
    }
    synchronized void removeProvider(Provider p,boolean erase) throws Http.Failure {
        JsonObject data=record.deepCopy();
        data.remove("provider:"+p.id);
        if (active().equals(p.id)) { clearFullAccess(data); data.remove("active"); data.addProperty("new:","yes"); }
        String prefix="scope:"+p.id+":";
        for (String key:new ArrayList<>(data.keySet())) {
            if (key.startsWith(prefix) && (erase || !key.startsWith(prefix+"chat_"))) data.remove(key);
        }
        save(data);
    }
    synchronized void fresh(long owner,List<Conversation> history) throws Http.Failure {
        String key="new:"+active();
        if (!"yes".equals(get(key))) return;
        if (!history.get(0).turns.isEmpty() || !history.get(0).attached.isEmpty()) Conversation.select(history,new Conversation());
        set(key,null);
    }
    /** Why OpenAI does not answer this account at all, 0 when the trouble is another one. */
    static int refusal(Http.Failure failure) {
        return switch (failure.code) {
            case "subscription_sharing_user_not_eligible", "chatpass_v2_scope_not_authorized",
                "chatpass_v2_invalid_authorization_context" -> org.telegram.messenger.R.string.HqAiNotEligible;
            default -> failure.status == 403 ? org.telegram.messenger.R.string.HqAiRegion : 0;
        };
    }

    boolean subscription() { return subscription(record); }
    private static boolean subscription(JsonObject from) {
        return !get(from,"access_token").isEmpty() && Arrays.asList(get(from,"scope").split(" ")).contains(Login.DIRECT);
    }
    boolean signedIn() { return !get("access_token").isEmpty(); }
    boolean enabled() { return enabled(record); }
    private static boolean enabled(JsonObject from) {
        String id=str(from,"active");
        return id.isEmpty()?subscription(from):from.has("provider:"+id);
    }

    private void save(JsonObject data) throws Http.Failure {
        if (unreadable) throw new Http.Failure("save");
        try { store.save(data); }
        catch (Exception failed) { throw new Http.Failure("save"); }
        record = data;
        dirty = false;
    }

    synchronized void set(String key, String value) throws Http.Failure {
        JsonObject data = record.deepCopy();
        key=scoped(key);
        if (value == null) data.remove(key);
        else data.addProperty(key,value);
        save(data);
    }

    String effort(String model) {
        JsonObject from=record;
        String selected=get(from,"effort:"+model);
        if (!selected.isEmpty() || !model.equals(get(from,"model"))) return selected;
        return get(from,"effort");
    }

    synchronized void choose(String model,String value) throws Http.Failure {
        JsonObject data=record.deepCopy();
        String previous=get("model");
        if (!get("effort").isEmpty() && !previous.isEmpty()) data.addProperty(scoped("effort:"+previous),get("effort"));
        data.remove(scoped("effort"));
        LinkedHashSet<String> recent=new LinkedHashSet<>();
        recent.add(model);
        recent.addAll(Arrays.asList(get("recent").split("\n")));
        recent.remove("");
        data.addProperty(scoped("recent"),String.join("\n",new ArrayList<>(recent).subList(0,Math.min(8,recent.size()))));
        data.addProperty(scoped("model"),model);
        if (value!=null) data.addProperty(scoped("effort:"+model),value);
        save(data);
    }

    synchronized Login begin(boolean different) throws IOException {
        if (refresh != null) throw new Http.Failure("login");
        if (dirty) save(record);
        if (get("host").isEmpty()) set("host","urn:uuid:"+UUID.randomUUID());
        if (different) retry = "";
        return attempt = new Login(different ? "" : retry.isEmpty() ? get("client_id") : retry,
            different || !retry.isEmpty() ? "" : get("subject"));
    }

    private static void apply(JsonObject data, JsonObject tokens) throws Http.Failure {
        long seconds;
        try { seconds = tokens.get("expires_in").getAsBigDecimal().longValueExact(); }
        catch (RuntimeException invalid) { throw new Http.Failure("login"); }
        if (seconds <= 0 || seconds > Integer.MAX_VALUE || str(tokens,"access_token").isEmpty())
            throw new Http.Failure("login");
        for (String key : new String[]{"access_token","refresh_token","scope"}) {
            if (tokens.has(key)) data.addProperty(key,str(tokens,key));
        }
        data.addProperty("expires",System.currentTimeMillis()/1000 + seconds);
    }

    void exchange(Login login, Map<String,String> fields) throws Exception {
        String client = login.issued(fields);
        JsonObject tokens = null;
        try {
            // The phone often changes its network on the way back from the browser.
            for (int i = 0; tokens == null; i++) try {
                tokens = login.http.grant(client,"grant_type","authorization_code",
                    "code",fields.get("code"),"code_verifier",login.verifier,"redirect_uri",login.redirect);
            } catch (Http.Failure answered) {
                throw answered;
            } catch (IOException lost) {
                login.http.check();
                if (i == 2) throw lost;
                Thread.sleep(1000);
            }
        } catch (Http.Failure failure) {
            synchronized (this) {
                login.http.check();
                if (login.subject.isEmpty() && "invalid_grant".equals(failure.code)) retry = client;
            }
            throw new Http.Failure("login",failure.status).because(failure.code);
        }
        JsonObject jwks = login.http.auth("/.well-known/jwks.json");
        JsonObject identity = login.identity(str(tokens,"id_token"),jwks.getAsJsonArray("keys"),client);
        synchronized (this) {
            login.http.check();
            String subject=Login.digest(str(identity,"sub"));
            JsonObject data=subject.equals(get("subject")) && active().isEmpty()?withoutTokens():registration();
            data.addProperty("client_id",client);
            data.addProperty("subject",subject);
            data.addProperty("email",str(identity,"email"));
            apply(data,tokens);
            save(data);
            retry = "";
            generation++;
        }
    }

    // A revoked refresh token requires a new sign-in, not a new conversation history.
    private JsonObject withoutTokens() {
        JsonObject data=record.deepCopy();
        for (String key:new String[]{"access_token","refresh_token","expires","scope","email"}) data.remove(key);
        return data;
    }

    private JsonObject registration() {
        JsonObject data = new JsonObject();
        for (String key:record.keySet()) if (key.startsWith("scope:") || key.startsWith("provider:"))
            data.add(key,record.get(key).deepCopy());
        for (String key : new String[]{"host","subject","client_id","intro","commands","style","likeMe"}) data.addProperty(key,get(key));
        return data;
    }

    synchronized String[] logout() throws Http.Failure {
        String[] result = {get("client_id"),get("refresh_token")};
        save(registration());
        invalidate();
        return result;
    }

    synchronized void erase() {
        invalidate();
        record = new JsonObject();
        dirty = false;
        unreadable=false;
        store.erase();
    }

    private void invalidate() {
        generation++;
        if (attempt != null) attempt.close();
        attempt = null;
        retry = "";
        if (refresh != null) refresh.cancel();
    }

    synchronized void flush() throws Http.Failure {
        if (dirty) save(record);
    }

    // Only the worker doing the refresh touches the network. Never hold the account lock during I/O.
    String token(Http request) throws IOException {
        Http pending;
        String client, previous;
        int version;
        synchronized (this) {
            if (request.identity!=null && !request.identity.equals(identity())) throw new Http.Failure("cancelled");
            if (request.provider!=null) {
                if (!request.provider.id.equals(active())) throw new Http.Failure("cancelled");
                return request.provider.key;
            }
            if (!active().isEmpty()) throw new Http.Failure("cancelled");
            version = generation;
            while (refresh != null) {
                try { wait(250); } catch (InterruptedException stopped) { throw new Http.Failure("cancelled"); }
                request.check();
            }
            request.check();
            if (version != generation || !enabled()) throw new Http.Failure("sign_in_required");
            flush();
            if (record.get("expires").getAsLong() > System.currentTimeMillis()/1000 + 120) return get("access_token");
            client = get("client_id");
            previous = get("refresh_token");
            // The server spends the old refresh token at once: a closed window must not lose the new one.
            pending = refresh = request.detached();
        }
        try {
            JsonObject tokens;
            try {
                if (previous.isEmpty()) throw new Http.Failure("invalid_refresh_token",400);
                tokens = pending.grant(client,"grant_type","refresh_token","refresh_token",previous);
            } catch (IOException e) {
                synchronized (this) {
                    if (generation != version) throw new Http.Failure("cancelled");
                    if (e instanceof Http.Failure f) {
                        if (f.status >= 400 && f.status < 500 && Arrays.asList("invalid_grant","invalid_refresh_token",
                                "token_expired","refresh_token_expired","refresh_token_invalidated","refresh_token_reused").contains(f.code)) {
                            record = withoutTokens();
                            dirty = true;
                            generation++;
                            flush();
                            throw new Http.Failure("sign_in_required");
                        }
                        if ("invalid_client".equals(f.code)) throw new Http.Failure("sign_in_required");
                    }
                    throw new Http.Failure("renew");
                }
            }
            synchronized (this) {
                if (generation != version) throw new Http.Failure("cancelled");
                JsonObject data = record.deepCopy();
                apply(data,tokens);
                record = data;
                dirty = true;
                flush();
                if (!enabled()) throw new Http.Failure("sign_in_required");
                request.check();
                return get("access_token");
            }
        } finally {
            synchronized (this) {
                refresh = null;
                notifyAll();
            }
        }
    }
}
