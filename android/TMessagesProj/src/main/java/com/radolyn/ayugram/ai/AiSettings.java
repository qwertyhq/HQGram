package com.radolyn.ayugram.ai;

import android.graphics.Color;
import android.text.InputFilter;
import android.view.*;
import android.widget.*;
import com.google.gson.*;
import com.radolyn.ayugram.ui.AyuSettingsPage;
import org.telegram.messenger.*;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.*;
import java.util.*;
import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

public final class AiSettings extends AyuSettingsPage {
    static final Account account = new Account(new Vault());
    private static AiSettings visible;
    private static int pending;
    private static String pendingCode="";
    private static final int PROVIDER=11, MASCOT=12, ELSE=13, RETRY_STORAGE=14;
    private static String probeResult="";

    static String destination(String value) {
        Provider p=account.provider();
        return p==null?value:value.replace("ChatGPT","OpenAI").replace("OpenAI",p.recipient());
    }

    static String cost() {
        Provider p=account.provider();
        return p==null?getString(R.string.HqAiCost)+" · "+getString(R.string.HqAiUsage):p.local()?"":LocaleController.formatString(R.string.HqAiBilled,p.name);
    }

    static void providers(org.telegram.ui.ActionBar.BaseFragment host,Runnable changed) {
        ProviderPicker.show(host,()->{
            cancelRequest();
            if (host instanceof AssistantChat chat) chat.detachProvider();
            ChatSession.clear(true);
            DigestManager.restore();
            changed.run();
        });
    }
    private static Http request;
    private static Map<String,String> choices;
    private static final int CANCEL = 1, OTHER = 2, MODEL = 3, TEST = 4, USAGE = 5, RESET = 6, OUT = 7, STYLE = 8, ADD = 9, DEPTH = 10, COMMAND = 100;

    @Override protected CharSequence getTitle() { return getString(R.string.HqAiTitle); }

    @Override public void onResume() {
        super.onResume();
        visible = this;
        refresh();
        learnLevels(()->{ if (visible!=null) visible.refresh(); });
    }

    @Override public void onPause() {
        if (visible == this) visible = null;
        super.onPause();
    }

    static void changed(int message) { changed(message,""); }

    /** The code goes under the text, so that a person can pass it on. */
    static void changed(int message,String code) {
        pending = message;
        pendingCode = code;
        if (visible != null) visible.refresh();
    }

    private void refresh() {
        if (listView == null || listView.adapter == null || getParentActivity() == null) return;
        listView.adapter.update(false);
        if (pending != 0) {
            int message = pending;
            pending = 0;
            String text = getString(message);
            if (!pendingCode.isEmpty()) text += "\n\n" + LocaleController.formatString(R.string.HqAiErrorCode,pendingCode);
            pendingCode = "";
            AlertDialog.Builder dialog = new AlertDialog.Builder(getParentActivity())
                .setMessage(text).setPositiveButton(getString(R.string.OK),null);
            if (refused(message)) dialog.setPositiveButton(getString(R.string.HqAiElse),(d,i) -> AndroidUtilities.runOnUIThread(() -> providers(this,this::refresh)))
                .setNegativeButton(getString(R.string.Close),null);
            if (message == R.string.HqAiLimit) dialog.setPositiveButton(getString(R.string.HqAiUsage),(d,i) -> usage())
                .setNegativeButton(getString(R.string.Close),null);
            showDialog(dialog.create());
        } else if (account.active().isEmpty() && account.enabled() && account.get("intro").isEmpty()) {
            showDialog(new AlertDialog.Builder(getParentActivity()).setTitle(getString(R.string.HqAiIntro))
                .setMessage(getString(R.string.HqAiDetails)).setPositiveButton(getString(R.string.HqAiGot),null).create());
            try { account.set("intro","1"); } catch (Http.Failure ignored) { }
        } else if (!probeResult.isEmpty()) {
            showDialog(new AlertDialog.Builder(getParentActivity()).setTitle(getString(R.string.HqAiTest))
                .setMessage(probeResult).setPositiveButton(getString(R.string.OK),null).create());
            probeResult="";
        } else if (choices != null) {
            Map<String,String> models = choices;
            choices = null;
            ModelPicker.show(this,models,this::refresh);
        }
    }

    private static String depth(String value) {
        return switch(value) {
            case "low" -> getString(R.string.HqAiLow);
            case "medium" -> getString(R.string.HqAiMedium);
            case "high" -> getString(R.string.HqAiHigh);
            case "xhigh" -> getString(R.string.HqAiXhigh);
            case "max" -> getString(R.string.HqAiMax);
            case "minimal" -> getString(R.string.HqAiMinimal);
            case "none" -> getString(R.string.HqAiNoThoughts);
            case "" -> getString(R.string.HqAiAuto);
            default -> value;
        };
    }

    static String level(String model) {
        Set<String> supported=Http.levels.get(account.modelKey(model));
        if (supported==null || supported.isEmpty()) return "";
        String choice=account.effort(model);
        String def=Http.defaults.getOrDefault(account.modelKey(model),"");
        return depth(supported.contains(choice)?choice:def);
    }

    static void chooseDepth(org.telegram.ui.ActionBar.BaseFragment host,Runnable refresh) {
        String model=account.get("model");
        Set<String> supported=Http.levels.get(account.modelKey(model));
        if (supported==null || supported.isEmpty() || host.getParentActivity()==null) return;
        String def=Http.defaults.getOrDefault(account.modelKey(model),"");
        String current=account.effort(model);
        if (!supported.contains(current)) current=def;
        LinearLayout rows=new LinearLayout(host.getParentActivity());
        rows.setOrientation(LinearLayout.VERTICAL);
        AlertDialog.Builder builder=new AlertDialog.Builder(host.getParentActivity()).setTitle(model);
        if (Http.guessed.contains(account.modelKey(model))) builder.setMessage(getString(R.string.HqAiDepthGuessed));
        AlertDialog dialog=builder.setView(rows).create();
        List<String> values=new ArrayList<>(supported);
        if (def.isEmpty()) values.add(0,"");
        for (String value:values) {
            levelRow(rows,value,def,current,()->{
                dialog.dismiss();
                if (!account.enabled() || !model.equals(account.get("model"))) return;
                try { account.choose(model,value.equals(def)?"":value); refresh.run(); }
                catch (Http.Failure e) { changed(R.string.HqAiSave); }
            });
        }
        host.showDialog(dialog);
    }

    private static void levelRow(LinearLayout rows,String value,String def,String current,Runnable select) {
        Provider provider=account.provider();
        boolean local=provider!=null && provider.local();
        int note=switch(value) {
            case "" -> R.string.HqAiHintAuto;
            case "none" -> R.string.HqAiHintInstant;
            case "minimal" -> R.string.HqAiHintMinimal;
            case "low" -> R.string.HqAiHintLow;
            case "high" -> R.string.HqAiHintHigh;
            case "xhigh" -> local?R.string.HqAiHintXhighLocal:R.string.HqAiHintXhigh;
            case "max" -> local?R.string.HqAiHintMaxLocal:R.string.HqAiHintMax;
            default -> R.string.HqAiBalanced;
        };
        org.telegram.ui.Cells.RadioButtonCell cell=new org.telegram.ui.Cells.RadioButtonCell(rows.getContext(),true);
        String description=getString(note);
        if (!value.isEmpty() && value.equals(def)) description=getString(R.string.HqAiHintDefault)+"\n"+description;
        cell.setTextAndValue(depth(value),description,false,value.equals(current));
        cell.setBackground(Theme.getSelectorDrawable(false));
        cell.setOnClickListener(v->select.run());
        rows.addView(cell);
    }

    private static boolean learning;

    /** The levels live in memory only: after a restart they come with the list of models. */
    static void learnLevels(Runnable refresh) {
        String model=account.get("model");
        if (learning || !account.enabled() || model.isEmpty() || Http.levels.containsKey(account.modelKey(model))) return;
        learning=true;
        Http call=account.request();
        new Thread(()->{
            try { call.models(account.token(call)); }
            catch (Exception ignored) { }
            AndroidUtilities.runOnUIThread(()->{
                learning=false;
                if (account.enabled() && account.identity().equals(call.identity)) refresh.run();
            });
        },"Assistant levels").start();
    }

    static void chooseModel(org.telegram.ui.ActionBar.BaseFragment host,Runnable refresh) {
        if (!account.enabled()) return;
        Http call=account.request();
        new Thread(()->{
            try {
                Map<String,String> models=call.models(account.token(call));
                AndroidUtilities.runOnUIThread(()->{
                    if (host.getParentActivity()==null || !account.enabled()) return;
                    if (account.identity().equals(call.identity)) ModelPicker.show(host,models,refresh);
                });
            } catch (Exception e) {
                AndroidUtilities.runOnUIThread(()->Toast.makeText(ApplicationLoader.applicationContext,getString(R.string.HqAiError),Toast.LENGTH_SHORT).show());
            }
        },"Assistant models").start();
    }

    @Override protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        if (account.unreadable()) {
            items.add(UItem.asShadow(getString(R.string.HqAiStorageRead)));
            items.add(UItem.asButton(RETRY_STORAGE,getString(R.string.HqAiRetry)));
            return;
        }
        Provider provider=account.provider();
        items.add(UItem.asButton(PROVIDER,getString(R.string.HqAiProviderTitle),provider==null?"ChatGPT":provider.name));
        items.add(UItem.asShadow(provider==null?getString(R.string.HqAiInfo):destination(getString(R.string.HqAiIntroChat))+" "+cost()));
        if (SignInService.busy()) {
            items.add(UItem.asShadow(getString(R.string.HqAiWait)));
            items.add(UItem.asButton(CANCEL,getString(R.string.Cancel)));
            return;
        }
        if (provider==null && account.signedIn()) items.add(UItem.asHeader(account.get("email")));
        if (!account.enabled()) {
            if (provider==null && account.signedIn()) items.add(UItem.asShadow(getString(R.string.HqAiPermission)));
            FrameLayout box = new FrameLayout(getContext());
            box.setClickable(true); // Keeps the list from clearing a held button.
            TextView button = new TextView(getContext());
            button.setText(getString(R.string.HqAiContinue));
            button.setTextSize(16);
            button.setTextColor(Color.WHITE);
            button.setGravity(Gravity.CENTER);
            button.setPadding(dp(10),dp(14),dp(10),dp(14));
            button.setBackground(Theme.createRoundRectDrawable(dp(12),Color.BLACK));
            button.setOnClickListener(v -> SignInService.start(getParentActivity(),false));
            box.addView(button,LayoutHelper.createFrame(-1,-2,Gravity.CENTER,16,10,16,10));
            items.add(UItem.asCustom(box));
            if (provider==null && account.signedIn()) items.add(UItem.asButton(ELSE,getString(R.string.HqAiElse)));
        } else {
            String model = account.get("model");
            items.add(UItem.asButton(MODEL,getString(R.string.HqAiModel),model.isEmpty()?getString(R.string.HqAiChoose):model));
            if (!level(model).isEmpty()) items.add(UItem.asButton(DEPTH,getString(R.string.HqAiThoughts),level(model)));
            if (provider==null || provider.responses()) items.add(UItem.asShadow(destination(getString(R.string.HqAiSummaryHelp))));
            items.add(UItem.asButton(request == null ? TEST : CANCEL,getString(request == null ? R.string.HqAiTest : R.string.Cancel)));
            if (provider==null) items.add(UItem.asButton(USAGE,getString(R.string.HqAiUsage)));
        }
        if (provider==null && !account.get("client_id").isEmpty()) items.add(UItem.asButton(OTHER,getString(R.string.HqAiOther)));
        if (account.enabled()) {
            items.add(UItem.asButton(STYLE,getString(R.string.HqAiStyle)));
            items.add(UItem.asButton(MASCOT,getString(R.string.HqAiMascot),MascotPicker.name(MascotPicker.current())));
            items.add(UItem.asHeader(getString(R.string.HqAiCommands)));
            List<Command> list=commands();
            for (int i=0;i<list.size();i++) {
                int index=i;
                Command command=list.get(i);
                org.telegram.ui.Cells.TextDetailCell row=new org.telegram.ui.Cells.TextDetailCell(
                    getContext(),21,getResourceProvider(),true,false);
                row.textView.setPadding(dp(6),dp(2),dp(6),0);
                row.valueTextView.setPadding(0,dp(1),0,dp(2));
                row.setTextAndValue(command.title,getString(command.message?R.string.HqAiOnMessage:R.string.HqAiOnChat),false);
                row.setBackground(Theme.getSelectorDrawable(true));
                row.setOnClickListener(v->commandMenu(index));
                items.add(UItem.asCustom(COMMAND+index,row));
            }
            if (list.size()<Command.MAX) items.add(UItem.asButton(ADD,R.drawable.msg_add,getString(R.string.HqAiCommandAdd)));
        }
        if (account.enabled() || provider==null && account.signedIn()) {
            items.add(UItem.asShadow(null));
            if (account.enabled()) items.add(UItem.asButton(RESET,getString(R.string.HqAiReset)).red());
            if (provider==null && account.signedIn()) items.add(UItem.asButton(OUT,getString(R.string.HqAiOut)).red());
        }
    }

    static List<Command> commands() {
        String raw=account.get("commands");
        List<Command> list=Command.decode(raw);
        if (list!=null) return list;
        list=new ArrayList<>();
        if (raw.isEmpty()) {
            list.add(new Command(getString(R.string.HqAiTranslate),getString(R.string.HqAiTranslatePrompt),true));
            list.add(new Command(getString(R.string.HqAiHighlights),getString(R.string.HqAiHighlightsPrompt),false));
        }
        return list;
    }

    private void saveCommands(List<Command> list) {
        try { account.set("commands",Command.encode(list)); refresh(); }
        catch (Http.Failure e) { changed(R.string.HqAiSave); }
    }

    private void commandMenu(int index) {
        List<Command> list=commands();
        if (index>=list.size()) return;
        List<Integer> options=new ArrayList<>();
        options.add(R.string.Edit);
        if (index>0) options.add(R.string.HqAiUp);
        if (index+1<list.size()) options.add(R.string.HqAiDown);
        options.add(R.string.Delete);
        String[] labels=new String[options.size()];
        for (int i=0;i<labels.length;i++) labels[i]=getString(options.get(i));
        AlertDialog menu=new AlertDialog.Builder(getContext(),getResourceProvider()).setTitle(list.get(index).title)
            .setItems(labels,(dialog,i) -> {
                int option=options.get(i);
                if (option==R.string.Edit) { AndroidUtilities.runOnUIThread(() -> editor(false,index)); return; }
                if (option==R.string.Delete) list.remove(index);
                else Collections.swap(list,index,index+(option==R.string.HqAiUp?-1:1));
                saveCommands(list);
            }).create();
        showDialog(menu);
        menu.setItemColor(options.size()-1,Theme.getColor(Theme.key_text_RedBold,getResourceProvider()),
            Theme.getColor(Theme.key_text_RedBold,getResourceProvider()));
    }

    private EditText field(LinearLayout box,int hint,int max,String value) {
        EditTextBoldCursor input=new EditTextBoldCursor(getContext());
        input.setMinHeight(dp(48));
        input.setPadding(0,dp(12),0,dp(12));
        input.setCursorColor(Theme.getColor(Theme.key_dialogTextBlack,getResourceProvider()));
        input.setLineColors(Theme.getColor(Theme.key_dialogInputField,getResourceProvider()),
            Theme.getColor(Theme.key_dialogInputFieldActivated,getResourceProvider()),Theme.getColor(Theme.key_text_RedBold,getResourceProvider()));
        input.setSaveEnabled(false);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setTextSize(16);
        input.setTextColor(Theme.getColor(Theme.key_dialogTextBlack,getResourceProvider()));
        input.setHintTextColor(Theme.getColor(Theme.key_dialogTextGray,getResourceProvider()));
        input.setHint(getString(hint));
        input.setSingleLine(max==Command.TITLE);
        input.setMaxLines(max==Command.TITLE?1:5);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(max)});
        input.setText(value);
        box.addView(input,new LinearLayout.LayoutParams(-1,-2));
        return input;
    }

    private void editor(boolean style,int index) {
        if (getParentActivity()==null) return;
        List<Command> list=commands();
        if (index>=list.size() || !style && index<0 && list.size()>=Command.MAX) return;
        Command old=index<0?null:list.get(index);
        LinearLayout box=new LinearLayout(getContext());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22),0,dp(22),0);
        EditText name=style?null:field(box,R.string.HqAiCommandTitle,Command.TITLE,old==null?"":old.title);
        EditText prompt=field(box,style?R.string.HqAiStyleHint:R.string.HqAiCommandText,style?500:Command.PROMPT,
            style?account.get("style"):old==null?"":old.prompt);
        final boolean[] onMessage={old!=null && old.message};
        LinearLayout scope=new LinearLayout(getContext());
        scope.setOrientation(LinearLayout.VERTICAL);
        ArrayList<org.telegram.ui.Cells.RadioCell> scopes=new ArrayList<>();
        if (!style) {
            for (int label:new int[]{R.string.HqAiOnChat,R.string.HqAiOnMessage}) {
                org.telegram.ui.Cells.RadioCell option=new org.telegram.ui.Cells.RadioCell(getContext(),true,0,getResourceProvider());
                option.setText(getString(label),onMessage[0]==(label==R.string.HqAiOnMessage),false);
                option.setBackground(Theme.createSelectorDrawable(Theme.getColor(Theme.key_listSelector,getResourceProvider()),0));
                option.setOnClickListener(v->{
                    onMessage[0]=label==R.string.HqAiOnMessage;
                    for (int i=0;i<scopes.size();i++) scopes.get(i).setChecked(onMessage[0]==(i==1),true);
                });
                scopes.add(option);
                scope.addView(option);
            }
            box.addView(scope);
        }
        ScrollView scroll=new ScrollView(getContext());
        scroll.setFillViewport(false);
        scroll.setClipToPadding(false);
        scroll.addView(box,new ScrollView.LayoutParams(-1,-2));
        AlertDialog dialog=new AlertDialog.Builder(getContext(),getResourceProvider())
            .setTitle(getString(style?R.string.HqAiStyle:old==null?R.string.HqAiCommandAdd:R.string.Edit))
            .setView(scroll).setNegativeButton(getString(R.string.Cancel),(d,i) -> d.dismiss())
            .setPositiveButton(getString(R.string.Save),(d,i) -> {
                String value=prompt.getText().toString().trim();
                if (style) {
                    try { account.set("style",value); }
                    catch (Http.Failure e) { changed(R.string.HqAiSave); }
                } else {
                    String title=name.getText().toString().trim();
                    if (title.isEmpty() || title.contains("\n") || title.contains("\r") || value.isEmpty()) {
                        (title.isEmpty()?name:prompt).requestFocus();
                        return;
                    }
                    Command c=new Command(title,value,onMessage[0]);
                    if (old==null) list.add(c); else list.set(index,c);
                    saveCommands(list);
                }
                d.dismiss();
            }).create();
        dialog.setDismissDialogByButtons(false);
        showDialog(dialog);
    }

    private void usage() {
        if (!SignInService.browser(getParentActivity(),"https://chatgpt.com/settings/usage")) changed(R.string.HqAiBrowser);
    }

    @Override protected void onClick(UItem item, View view, int position, float x, float y) {
        if (item.id>=COMMAND) { commandMenu(item.id-COMMAND); return; }
        switch (item.id) {
            case RETRY_STORAGE:
                Aside.make(account::retryLoad,loaded->{
                    if (!Boolean.TRUE.equals(loaded)) { changed(R.string.HqAiStorageRead); return; }
                    DigestManager.restore();
                    changed(0);
                });
                break;
            case PROVIDER:
            case ELSE: providers(this,this::refresh); break;
            case STYLE: editor(true,-1); break;
            case MASCOT: MascotPicker.show(this,()->{ if (listView!=null && listView.adapter!=null) listView.adapter.update(false); }); break;
            case ADD: editor(false,-1); break;
            case CANCEL:
                cancelRequest();
                SignInService.cancel();
                changed(0);
                break;
            case OTHER: SignInService.start(getParentActivity(),true); break;
            case USAGE: usage(); break;
            case DEPTH: chooseDepth(this,this::refresh); break;
            case MODEL: chooseModel(this,this::refresh); break;
            case TEST: run(true); break;
            case RESET:
                try { ChatSession.resetPermissions(0); changed(R.string.HqAiResetDone); }
                catch (Http.Failure e) { changed(R.string.HqAiSave); }
                break;
            case OUT:
                cancelRequest();
                try {
                    String[] old = account.logout();
                    ChatSession.clear();
                    DigestManager.restore();
                    changed(0);
                    if (!old[1].isEmpty()) new Thread(() -> {
                        try { new Http().revoke(old[0],old[1]); }
                        catch (Exception e) { AndroidUtilities.runOnUIThread(() -> changed(R.string.HqAiLocal)); }
                    },"HQGram sign-out").start();
                } catch (Http.Failure e) { changed(R.string.HqAiSave); }
                break;
        }
    }

    @Override protected boolean onLongClick(UItem item, View view, int position, float x, float y) { return false; }

    static void cancelRequest() {
        choices = null;
        Http old = request;
        request = null;
        if (old != null) old.cancel();
    }

    public static void reset() {
        account.erase();
        AndroidUtilities.runOnUIThread(() -> {
            ChatSession.clear();
            DigestManager.restore();
            cancelRequest();
            SignInService.cancel();
            changed(0);
        });
    }

    private static void run(boolean test) {
        if (request != null || !account.enabled()) return;
        Http call = request = account.request();
        changed(0);
        new Thread(() -> {
            try {
                String token = account.token(call);
                if (!test) {
                    Map<String,String> models = call.models(token);
                    complete(call,models,0);
                    return;
                }
                String model = account.get("model");
                if (model.isEmpty()) {
                    model = call.models(token).keySet().iterator().next();
                    synchronized (account) {
                        call.check();
                        account.choose(model,null);
                    }
                }
                JsonObject message = new JsonObject();
                message.addProperty("role","user");
                message.addProperty("content","Hello");
                JsonArray input = new JsonArray();
                input.add(message);
                if (call.provider!=null) {
                    ProviderApi api=call.api();
                    Map<String,String> ids=api.models();
                    if (!ids.containsKey(model)) throw new Http.Failure("provider",404);
                    ProviderApi.Ability ability=ProviderApi.abilities.get(call.modelKey(model));
                    StringBuilder text=new StringBuilder();
                    call.respond(token,model,input,"Reply OK.",s->{text.setLength(0);text.append(s);},false,false);
                    if (text.length()==0) throw new Http.Failure("invalid_response");
                    try {
                        List<JsonObject> result=call.respond(token,model,input,"Call find_chats with query null, kinds null, unread_only false, active_since null, limit 1, skip 0.",s->{},true,true);
                        ability.tools=result.size()==1 && "find_chats".equals(Http.str(result.get(0),"name"));
                    } catch (Http.Failure e) {
                        if (e.status!=400 && e.status!=422) throw e;
                        ability.tools=false;
                    }
                    int context=api.context(model);
                    String selected=model;
                    AndroidUtilities.runOnUIThread(()->{
                        if (call!=request || !account.identity().equals(call.identity)) return;
                        request=null;
                        try { account.set("ability:"+selected,new Gson().toJson(ability)); }
                        catch (Http.Failure e) { changed(R.string.HqAiSave); return; }
                        probeResult=getString(R.string.HqAiWorks)+" · "+selected+"\n"+
                            LocaleController.formatString(R.string.HqAiAbility,cap(ability.tools),cap(ability.image),cap(ability.files),cap(ability.reasoning));
                        if (call.provider.local() && context<16000) probeResult+="\n"+LocaleController.formatString(R.string.HqAiContext,context);
                        changed(0);
                    });
                    return;
                }
                List<JsonObject> probe=call.respond(token,model,input,"Call telegram.find_chats once with query null and limit 1. This is a connection test.",ignored -> {},true,true);
                if (probe.size()!=1 || !"find_chats".equals(Http.str(probe.get(0),"name"))) throw new Http.Failure("subscription_sharing_unsupported_capability");
                ReadTools.args(probe.get(0));
                complete(call,null,R.string.HqAiWorks);
            } catch (Exception e) {
                if (e instanceof Http.Failure failure && "save".equals(failure.code)) {
                    AndroidUtilities.runOnUIThread(() -> new Thread(() -> {
                        try { account.flush(); } catch (Http.Failure ignored) { }
                    },"HQGram save").start(),5000);
                }
                int message = e instanceof Http.Failure f ? error(f) : R.string.HqAiError;
                complete(call,null,message,message==R.string.HqAiLimit ? "" : Http.detail(e));
            }
        },"HQGram assistant").start();
    }

    private static void complete(Http call, Map<String,String> models, int result) { complete(call,models,result,""); }
    private static void complete(Http call, Map<String,String> models, int result, String why) {
        AndroidUtilities.runOnUIThread(() -> {
            if (call != request || !account.identity().equals(call.identity)) return;
            request = null;
            choices = models;
            changed(result,why);
        });
    }

    static String cap(Boolean value) { return getString(value==null?R.string.HqAiUnknownCapability:value?R.string.HqAiYes:R.string.HqAiDeny); }

    /** Signing in again will not help here, another service will. */
    static boolean refused(int message) {
        return account.active().isEmpty() && (message==R.string.HqAiNotEligible || message==R.string.HqAiRegion || message==R.string.HqAiNone);
    }

    static int error(Http.Failure failure) {
        if (failure.status!=0 && !account.active().isEmpty()) return switch(failure.status) {
            case 401,403 -> R.string.HqAiProviderAuth;
            case 402 -> R.string.HqAiProviderFunds;
            case 404 -> R.string.HqAiProviderMissing;
            case 429 -> R.string.HqAiProviderWait;
            default -> R.string.HqAiProviderFailed;
        };
        switch (failure.code) {
            case "save": return R.string.HqAiSave;
            case "renew": return R.string.HqAiRenew;
            case "no_models": return R.string.HqAiNone;
            case "subscription_sharing_usage_limit_exceeded": return R.string.HqAiLimit;
            case "subscription_sharing_unsupported_capability":
            case "subscription_sharing_route_not_supported": return R.string.HqAiUnsupported;
            case "response_too_large": return R.string.HqAiLarge;
            case "stream_interrupted": return R.string.HqAiInterrupted;
            case "response_empty":
            case "response_incomplete": return R.string.HqAiIncomplete;
            case "sign_in_required":
            case "subscription_sharing_invalid_user": return R.string.HqAiAgain;
            default:
                int refusal = Account.refusal(failure);
                return refusal != 0 ? refusal : failure.status == 401 ? R.string.HqAiAgain : R.string.HqAiError;
        }
    }
}
