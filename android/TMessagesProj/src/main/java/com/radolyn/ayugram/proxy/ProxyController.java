/*
 * Proxy pinning and naming adapted from exteraGram.
 * Copyright @exteraGram, 2022-2026. GNU GPL v.3 or later.
 * Изменено для HQGram.
 */
package com.radolyn.ayugram.proxy;

import android.content.Context;
import android.net.*;
import com.google.gson.Gson;
import com.radolyn.ayugram.ExtraOptions;
import org.telegram.messenger.*;
import org.telegram.tgnet.ConnectionsManager;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Proxy preferences remain the owner's choice, while VPN affects only the active transport. */
public final class ProxyController {
    private static ProxyPolicy.Metadata metadata;
    private static ConnectivityManager connectivity;
    private static ConnectivityManager.NetworkCallback callback;
    private static volatile Boolean lastEffective;
    private static final Runnable refresh=()->refresh(false);
    private ProxyController() {}

    private static android.content.SharedPreferences prefs() { return MessagesController.getGlobalMainSettings(); }
    private static synchronized ProxyPolicy.Metadata metadata() {
        if (metadata==null) {
            metadata=new ProxyPolicy.Metadata();
            String json=prefs().getString("hq_proxy_metadata","");
            if (json!=null && json.length()<=65536) try {
                ProxyPolicy.Metadata loaded=new Gson().fromJson(json,ProxyPolicy.Metadata.class);
                if (loaded!=null) {
                    if (loaded.pinned!=null) for (String id:loaded.pinned)
                        if (id!=null && id.matches("[0-9a-f]{64}") && !metadata.pinned.contains(id) && metadata.pinned.size()<10) metadata.pinned.add(id);
                    if (loaded.names!=null) for (Map.Entry<String,String> entry:loaded.names.entrySet())
                        if (entry.getKey()!=null && entry.getKey().matches("[0-9a-f]{64}")) metadata.name(entry.getKey(),entry.getValue());
                }
            } catch (RuntimeException ignored) {}
        }
        return metadata;
    }
    private static synchronized void save() { prefs().edit().putString("hq_proxy_metadata",new Gson().toJson(metadata())).apply(); }
    /** Store only a one-way identifier beside user-facing metadata, never a second copy of credentials. */
    private static String id(SharedConfig.ProxyInfo info) {
        try {
            byte[] digest=MessageDigest.getInstance("SHA-256").digest(info.settings.getLink().getBytes(StandardCharsets.UTF_8));
            StringBuilder result=new StringBuilder();
            for(byte b:digest) result.append(String.format(Locale.ROOT,"%02x",b&255));
            return result.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    public static synchronized String name(SharedConfig.ProxyInfo info) { return metadata().names.getOrDefault(id(info),""); }
    public static synchronized void rename(SharedConfig.ProxyInfo info,String name) { metadata().name(id(info),name);save(); }
    public static synchronized boolean pinned(SharedConfig.ProxyInfo info) { return metadata().pinned.contains(id(info)); }
    public static synchronized boolean pin(Collection<SharedConfig.ProxyInfo> selected,boolean value) {
        List<String> keys=new ArrayList<>();
        for (SharedConfig.ProxyInfo info:selected) keys.add(id(info));
        if (!metadata().pin(keys,value)) return false;
        save();return true;
    }
    public static synchronized void remove(SharedConfig.ProxyInfo info) { metadata().remove(id(info));save(); }
    public static synchronized void moved(SharedConfig.ProxyInfo old,SharedConfig.ProxyInfo replacement) {
        String from=id(old),to=id(replacement);
        if (from.equals(to)) return;
        ProxyPolicy.Metadata data=metadata();
        String name=data.names.remove(from);
        if (name!=null) data.names.put(to,name);
        int at=data.pinned.indexOf(from);
        if (at>=0) { data.pinned.remove(at);if(!data.pinned.contains(to))data.pinned.add(at,to); }
        save();
    }
    /** Stable sort keeps Telegram's checking/ping order within the unpinned portion. */
    public static synchronized void sort(List<SharedConfig.ProxyInfo> proxies) {
        List<String> order=metadata().pinned;
        proxies.sort(Comparator.comparingInt(info->{int at=order.indexOf(id(info));return at<0?Integer.MAX_VALUE:at;}));
    }

    private static boolean option() { return ExtraOptions.enabled(UserConfig.selectedAccount,"vpn"); }
    private static ConnectivityManager manager() {
        if (connectivity==null && ApplicationLoader.applicationContext!=null)
            connectivity=(ConnectivityManager)ApplicationLoader.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE);
        return connectivity;
    }
    /** Only the network this app really uses counts: a VPN may be limited to other apps. */
    private static boolean vpn() {
        ConnectivityManager manager=manager();
        if (manager==null) return false;
        try {
            Network network=manager.getActiveNetwork();
            NetworkCapabilities c=network==null?null:manager.getNetworkCapabilities(network);
            return c!=null && c.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
        } catch (RuntimeException denied) { return false; }
    }
    public static boolean effective(boolean chosen) { return chosen && (!option() || ProxyPolicy.effective(true,true,vpn())); }
    public static boolean paused() { return prefs().getBoolean("proxy_enabled",false) && !effective(true); }

    // Manual changes and VPN callbacks must compare against the same applied route.
    public static void onApplied(boolean enabled) { lastEffective=enabled; }
    static boolean needsRefresh(boolean enabled) { return !Boolean.valueOf(enabled).equals(lastEffective); }
    public static void onNetworkChanged() {
        if (option()) refresh(false);
    }

    /** Called once on application startup and whenever the global switch changes. */
    public static void onOptionChanged() {
        AndroidUtilities.runOnUIThread(()->{
            if (option()) init();
            else {
                AndroidUtilities.cancelRunOnUIThread(refresh);
                if (callback!=null) {
                    try { manager().unregisterNetworkCallback(callback); } catch (RuntimeException ignored) { }
                    callback=null;
                }
                refresh(true);
            }
        });
    }
    public static void init() {
        AndroidUtilities.runOnUIThread(()->{
            if (!option()) return;
            if (callback==null && manager()!=null) {
                callback=new ConnectivityManager.NetworkCallback() {
                    @Override public void onAvailable(Network network) { changed(); }
                    @Override public void onLost(Network network) {
                        AndroidUtilities.runOnUIThread(ProxyController::onNetworkChanged);
                        changed();
                    }
                    @Override public void onCapabilitiesChanged(Network network,NetworkCapabilities caps) { changed(); }
                    // The system may have hidden the active network while the app was in the background.
                    @Override public void onBlockedStatusChanged(Network network,boolean blocked) { if (!blocked) changed(); }
                };
                try {
                    NetworkRequest request=new NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        .addTransportType(NetworkCapabilities.TRANSPORT_VPN).build();
                    manager().registerNetworkCallback(request,callback);
                } catch (RuntimeException denied) { callback=null; }
            }
            refresh(false);
        });
    }
    private static void changed() {
        AndroidUtilities.cancelRunOnUIThread(refresh);
        AndroidUtilities.runOnUIThread(refresh,150);
    }
    private static void refresh(boolean force) {
        boolean chosen=prefs().getBoolean("proxy_enabled",false);
        boolean enabled=effective(chosen);
        if (force || needsRefresh(enabled)) {
            ConnectionsManager.setProxySettings(chosen,org.telegram.utils.proxy.ProxySettings.fromSharedPreferences(prefs()));
            NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.proxySettingsChanged);
        }
    }
}
