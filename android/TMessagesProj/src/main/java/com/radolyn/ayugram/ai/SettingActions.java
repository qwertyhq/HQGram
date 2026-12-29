package com.radolyn.ayugram.ai;

import android.os.Bundle;
import com.google.gson.*;
import com.radolyn.ayugram.AyuConfig;
import com.radolyn.ayugram.AyuSettingsActivity;
import com.radolyn.ayugram.ghost.AyuTemporaryGhost;
import com.radolyn.ayugram.ui.AyuCallsTabControls;
import org.telegram.messenger.*;
import org.telegram.ui.*;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.INavigationLayout;
import org.telegram.ui.ActionBar.Theme;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import static org.telegram.messenger.LocaleController.getString;

/** A narrow allowlist. Snapshots and undo callbacks stay in memory with the pending card. */
final class SettingActions {
    static final Set<String> SETTINGS=Collections.unmodifiableSet(new LinkedHashSet<>(List.of(
        "night_mode","text_size","chat_list_lines","notify_people","notify_groups","notify_channels",
        "ghost_mode","save_deleted","save_edits","hide_ads","calls_tab")));
    static final Set<String> SCREENS=Set.of("folders","notifications","privacy","devices","data_and_storage",
        "appearance","proxy","language","hqgram","assistant","digests","saved_messages","archive");
    interface Backend {
        boolean current();
        String value(String key);
        String stamp(String key);
        void write(String key,String value);
        void restore(String key,String stamp);
    }
    private final Backend backend;
    private final AtomicBoolean claimed=new AtomicBoolean();
    SettingActions(ChatTools tools) { this(new Native(tools)); }
    SettingActions(Backend backend) { this.backend=Objects.requireNonNull(backend); }

    static boolean accepts(String key,String value) {
        if (!SETTINGS.contains(key) || value==null) return false;
        return switch(key) {
            case "night_mode" -> Set.of("on","off","auto").contains(value);
            case "text_size" -> value.matches("(?:1[2-9]|2[0-9]|30)");
            case "chat_list_lines" -> value.equals("2") || value.equals("3");
            default -> value.equals("on") || value.equals("off");
        };
    }

    String validate(Action x,boolean repeat) {
        if (!backend.current()) return "unavailable";
        if ("open_screen".equals(x.kind)) return SCREENS.contains(x.setting)?null:"unavailable";
        if (!"change_setting".equals(x.kind) || !SETTINGS.contains(x.setting)) return "unavailable";
        if (!accepts(x.setting,x.text)) return "invalid value";
        try {
            String value=backend.value(x.setting), stamp=backend.stamp(x.setting);
            if (value==null || stamp==null) return "unavailable";
            if (repeat && !Objects.equals(x.previousStamp,stamp)) return "changed";
            if (!repeat) { x.previous=value; x.previousStamp=stamp; }
            return null;
        } catch (RuntimeException unavailable) { return "unavailable"; }
    }

    void perform(Action x,Consumer<String> done) {
        if (x.state!=Action.State.RUNNING || !claimed.compareAndSet(false,true)) { done.accept("changed"); return; }
        String error=validate(x,true);
        if (error!=null) { done.accept(error); return; }
        if ("open_screen".equals(x.kind)) { done.accept(null); return; }
        String key=x.setting,before=x.previousStamp,value=x.text;
        try {
            backend.write(key,value);
            if (!Objects.equals(value,backend.value(key))) { done.accept("unavailable"); return; }
            String after=backend.stamp(key);
            AtomicBoolean undone=new AtomicBoolean();
            x.undo=finish->{
                try {
                    if (!undone.compareAndSet(false,true) || !backend.current() || !Objects.equals(after,backend.stamp(key))) {
                        finish.accept("changed"); return;
                    }
                    backend.restore(key,before);
                    finish.accept(null);
                } catch (RuntimeException unavailable) { finish.accept("unavailable"); }
            };
            done.accept(null);
        } catch (RuntimeException unavailable) { done.accept("unavailable"); }
    }

    JsonObject state() {
        JsonObject state=new JsonObject();
        if (!backend.current()) return state;
        for (String key:SETTINGS) try {
            String value=backend.value(key);
            if (value!=null) state.addProperty(key,value);
        } catch (RuntimeException unavailable) { }
        return state;
    }

    static boolean global(String key) { return Set.of("night_mode","text_size","chat_list_lines").contains(key); }

    String title(Action x) {
        int id=switch(x.setting) {
            case "night_mode" -> R.string.HqAiSettingNight;
            case "text_size" -> R.string.HqAiSettingText;
            case "chat_list_lines" -> R.string.HqAiSettingLines;
            case "notify_people" -> R.string.HqAiSettingPeople;
            case "notify_groups" -> R.string.HqAiSettingGroups;
            case "notify_channels" -> R.string.HqAiSettingChannels;
            case "ghost_mode" -> R.string.HqAiSettingGhost;
            case "save_deleted" -> R.string.HqAiSettingDeleted;
            case "save_edits" -> R.string.HqAiSettingEdits;
            case "hide_ads" -> R.string.HqAiSettingAds;
            case "calls_tab" -> R.string.HqAiSettingCalls;
            case "folders" -> R.string.HqAiScreenFolders;
            case "notifications" -> R.string.HqAiScreenNotifications;
            case "privacy" -> R.string.HqAiScreenPrivacy;
            case "devices" -> R.string.HqAiScreenDevices;
            case "data_and_storage" -> R.string.HqAiScreenData;
            case "appearance" -> R.string.HqAiScreenAppearance;
            case "proxy" -> R.string.HqAiScreenProxy;
            case "language" -> R.string.HqAiScreenLanguage;
            case "hqgram" -> R.string.HqAiScreenHqgram;
            case "assistant" -> R.string.HqAiTitle;
            case "digests" -> R.string.HqAiScreenDigests;
            case "saved_messages" -> R.string.SavedMessages;
            case "archive" -> R.string.ArchivedChats;
            default -> R.string.Settings;
        };
        return getString(id);
    }

    String display(Action x,String value) {
        if (value==null) return "";
        return switch(value) {
            case "on" -> getString(R.string.HqAiSettingOn);
            case "off" -> getString(R.string.HqAiSettingOff);
            case "auto" -> getString(R.string.HqAiSettingAuto);
            default -> value;
        };
    }

    /** Called only by the explicit button, after the card has passed validation. */
    void open(BaseFragment host,Action x) {
        if (!backend.current() || !"open_screen".equals(x.kind) || !SCREENS.contains(x.setting)
                || host.getParentActivity()==null) return;
        if (x.setting.equals("digests")) { DigestPicker.show(host); return; }
        BaseFragment page;
        switch(x.setting) {
            case "folders": page=new FiltersSetupActivity();break;
            case "notifications": page=new NotificationsSettingsActivity();break;
            case "privacy": page=new PrivacySettingsActivity();break;
            case "devices": page=new SessionsActivity(0);break;
            case "data_and_storage": page=new DataSettingsActivity();break;
            case "appearance": page=new ThemeActivity(ThemeActivity.THEME_TYPE_BASIC);break;
            case "proxy": page=new ProxyListActivity();break;
            case "language": page=new LanguageSelectActivity();break;
            case "hqgram": page=new AyuSettingsActivity();break;
            case "assistant": page=new AiSettings();break;
            case "saved_messages": {
                Bundle args=new Bundle();args.putLong("user_id",host.getUserConfig().getClientUserId());page=new ChatActivity(args);break;
            }
            case "archive": {
                Bundle args=new Bundle();args.putInt("folderId",1);page=new DialogsActivity(args);break;
            }
            default: return;
        }
        page.setCurrentAccount(host.getCurrentAccount());
        host.presentFragment(new INavigationLayout.NavigationParams(page).forceRightLayout());
    }

    private static final class Native implements Backend {
        final ChatTools tools;
        final int slot;
        final long owner;
        Native(ChatTools tools) { this.tools=tools;slot=tools.account;owner=tools.host.getUserConfig().getClientUserId(); }
        public boolean current() { return owner!=0 && owner==tools.host.getUserConfig().getClientUserId(); }
        private boolean on(String key) {
            return switch(key) {
                case "notify_people","notify_groups","notify_channels" -> NotificationsController.getInstance(slot).isGlobalNotificationsEnabled(type(key));
                case "ghost_mode" -> AyuConfig.enabled(slot);
                case "save_deleted" -> AyuConfig.saveDeleted(slot);
                case "save_edits" -> AyuConfig.saveHistory(slot);
                case "hide_ads" -> AyuConfig.hideSponsored(slot);
                case "calls_tab" -> UserConfig.getInstance(slot).showCallsTab;
                default -> throw new IllegalArgumentException();
            };
        }
        public String value(String key) {
            if (key.equals("ghost_mode") && AyuTemporaryGhost.isActive(owner)) return null;
            return switch(key) {
                case "night_mode" -> Theme.selectedAutoNightType!=Theme.AUTO_NIGHT_TYPE_NONE?"auto":Theme.isCurrentThemeDark()?"on":"off";
                case "text_size" -> Integer.toString(SharedConfig.fontSize);
                case "chat_list_lines" -> SharedConfig.useThreeLinesLayout?"3":"2";
                default -> on(key)?"on":"off";
            };
        }
        public String stamp(String key) {
            JsonObject state=new JsonObject();state.addProperty("value",value(key));
            if (key.equals("night_mode")) {
                Theme.ThemeInfo active=Theme.getActiveTheme();
                state.addProperty("type",Theme.selectedAutoNightType);
                state.addProperty("theme",active.getKey());
                state.addProperty("accent",active.currentAccentId);
                state.addProperty("night",Theme.isCurrentThemeNight());
            } else if (key.equals("ghost_mode")) {
                android.content.SharedPreferences prefs=ApplicationLoader.applicationContext.getSharedPreferences("ayu_"+owner,android.content.Context.MODE_PRIVATE);
                for (String part:List.of("READ","STORIES","ONLINE","TYPING")) {
                    state.addProperty(part,prefs.getBoolean(part,true));
                    state.addProperty("LOCK_"+part,prefs.getBoolean("LOCK_"+part,false));
                    state.addProperty("HIDDEN_"+part,prefs.getBoolean("HIDDEN_"+part,false));
                }
            } else if (key.equals("text_size")) state.addProperty("default",SharedConfig.fontSizeIsDefault);
            else if (key.startsWith("notify_")) state.addProperty("until",tools.host.getAccountInstance().getNotificationsSettings().getInt(NotificationsController.getGlobalNotificationsKey(type(key)),0));
            return state.toString();
        }
        public void write(String key,String value) {
            if (!current() || !accepts(key,value)) throw new IllegalStateException();
            boolean on=value.equals("on");
            switch(key) {
                case "night_mode" -> {
                    Theme.selectedAutoNightType=value.equals("auto")?Theme.AUTO_NIGHT_TYPE_SYSTEM:Theme.AUTO_NIGHT_TYPE_NONE;
                    Theme.saveAutoNightThemeConfig();
                    if (value.equals("auto")) Theme.checkAutoNightThemeConditions(true);
                    else applyTheme(manualTheme(on),on);
                }
                case "text_size" -> font(Integer.parseInt(value),false);
                case "chat_list_lines" -> SharedConfig.setUseThreeLinesLayout(value.equals("3"));
                case "notify_people","notify_groups","notify_channels" -> {
                    NotificationsController.getInstance(slot).setGlobalNotificationsEnabled(type(key),on?0:Integer.MAX_VALUE);
                    NotificationCenter.getInstance(slot).postNotificationName(NotificationCenter.notificationsSettingsUpdated);
                }
                case "ghost_mode" -> AyuConfig.setEnabled(slot,on);
                case "save_deleted" -> AyuConfig.setAssistantOption(slot,"DELETED",on);
                case "save_edits" -> AyuConfig.setAssistantOption(slot,"HISTORY",on);
                case "hide_ads" -> AyuConfig.setAssistantOption(slot,"HIDE_SPONSORED",on);
                case "calls_tab" -> AyuCallsTabControls.setVisible(slot,on);
                default -> throw new IllegalArgumentException();
            }
        }
        public void restore(String key,String stamp) {
            if (!current()) throw new IllegalStateException();
            JsonObject state=JsonParser.parseString(stamp).getAsJsonObject();
            if (key.equals("night_mode")) {
                Theme.ThemeInfo theme=Theme.getTheme(Http.str(state,"theme"));
                if (theme==null || theme.currentAccentId!=state.get("accent").getAsInt()) throw new IllegalStateException();
                Theme.selectedAutoNightType=state.get("type").getAsInt();
                Theme.saveAutoNightThemeConfig();
                applyTheme(theme,state.get("night").getAsBoolean());
                Theme.checkAutoNightThemeConditions(true);
            } else if (key.equals("text_size")) font(Integer.parseInt(Http.str(state,"value")),state.get("default").getAsBoolean());
            else if (key.startsWith("notify_")) {
                NotificationsController.getInstance(slot).setGlobalNotificationsEnabled(type(key),state.get("until").getAsInt());
                NotificationCenter.getInstance(slot).postNotificationName(NotificationCenter.notificationsSettingsUpdated);
            } else write(key,Http.str(state,"value"));
        }
        private static int type(String key) {
            return switch(key) {
                case "notify_people" -> NotificationsController.TYPE_PRIVATE;
                case "notify_groups" -> NotificationsController.TYPE_GROUP;
                case "notify_channels" -> NotificationsController.TYPE_CHANNEL;
                default -> throw new IllegalArgumentException();
            };
        }
        private static Theme.ThemeInfo manualTheme(boolean night) {
            String key=MessagesController.getGlobalMainSettings().getString(night?"lastDarkTheme":"lastDayTheme",night?"Dark Blue":"Blue");
            Theme.ThemeInfo theme=Theme.getTheme(key);
            return theme!=null && theme.isDark()==night?theme:Theme.getTheme(night?"Dark Blue":"Blue");
        }
        private static void applyTheme(Theme.ThemeInfo theme,boolean night) {
            if (theme==null) theme=Theme.getTheme(night?"Dark Blue":"Blue");
            if (theme==null) throw new IllegalStateException();
            Theme.applyTheme(theme,night);
        }
        private static void font(int size,boolean isDefault) {
            SharedConfig.fontSize=size;
            SharedConfig.fontSizeIsDefault=isDefault;
            android.content.SharedPreferences.Editor editor=MessagesController.getGlobalMainSettings().edit();
            if (isDefault) editor.remove("fons_size");else editor.putInt("fons_size",size);
            editor.commit();
            Theme.createCommonMessageResources();
            NotificationCenter.getGlobalInstance().postNotificationName(NotificationCenter.dialogsNeedReload,true);
            LaunchActivity launch=LaunchActivity.instance;
            if (launch!=null) {
                launch.getActionBarLayout().rebuildFragments(INavigationLayout.REBUILD_FLAG_REBUILD_LAST);
                if (launch.getRightActionBarLayout()!=null) launch.getRightActionBarLayout().rebuildFragments(INavigationLayout.REBUILD_FLAG_REBUILD_LAST);
            }
        }
    }
}
