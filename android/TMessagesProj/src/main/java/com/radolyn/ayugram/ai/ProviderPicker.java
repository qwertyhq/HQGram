package com.radolyn.ayugram.ai;

import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.os.Build;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.LocaleController;
import org.telegram.messenger.R;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Cells.RadioCell;
import org.telegram.ui.Cells.TextInfoPrivacyCell;
import org.telegram.ui.Cells.TextCell;
import org.telegram.ui.Cells.TextCheckCell;
import org.telegram.ui.Components.EditTextBoldCursor;
import org.telegram.ui.Components.LayoutHelper;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import static org.telegram.messenger.AndroidUtilities.dp;
import static org.telegram.messenger.LocaleController.getString;

/** Provider selection and consent. Network checks are performed by the settings screen. */
final class ProviderPicker {
    private final BaseFragment host;
    private final Runnable changed;

    private ProviderPicker(BaseFragment host,Runnable changed) {
        this.host=host;
        this.changed=changed;
    }

    static void show(BaseFragment host,Runnable changed) {
        if (host.getParentActivity()!=null) new ProviderPicker(host,changed).list();
    }

    private Context context() { return host.getParentActivity(); }
    private int color(int key) { return Theme.getColor(key,host.getResourceProvider()); }
    private boolean visible() { return host.getParentActivity()!=null && !host.isRemovingFromStack(); }

    private LinearLayout rows() {
        LinearLayout rows=new LinearLayout(context());
        rows.setOrientation(LinearLayout.VERTICAL);
        rows.setPadding(0,dp(4),0,dp(8));
        return rows;
    }

    private ScrollView scroll(LinearLayout rows) {
        ScrollView scroll=new ScrollView(context());
        scroll.setFillViewport(false);
        scroll.setClipToPadding(false);
        scroll.setSaveEnabled(false);
        scroll.addView(rows,new ScrollView.LayoutParams(-1,-2));
        return scroll;
    }

    private AlertDialog.Builder builder(int title) {
        return new AlertDialog.Builder(context(),host.getResourceProvider()).setTitle(getString(title));
    }

    /** Keep each dialog inside its owning pane when the Fold layout changes. */
    private void display(AlertDialog dialog,Runnable cleanup) {
        View pane=host.getFragmentView();
        View.OnLayoutChangeListener resize=(v,l,t,r,b,ol,ot,or,ob)->fit(dialog,pane);
        Dialog shown=host.showDialog(dialog,d->{
            if (pane!=null) pane.removeOnLayoutChangeListener(resize);
            if (cleanup!=null) cleanup.run();
        });
        if (shown==null) {
            if (cleanup!=null) cleanup.run();
            return;
        }
        if (pane!=null) {
            pane.addOnLayoutChangeListener(resize);
            pane.post(()->fit(dialog,pane));
            // AlertDialog also adjusts its width after a display-size change.
            dialog.getWindow().getDecorView().addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
                if (r-l!=or-ol) pane.post(()->fit(dialog,pane));
            });
        }
    }

    private void fit(AlertDialog dialog,View pane) {
        Window window=dialog.getWindow();
        if (window==null || !dialog.isShowing() || pane==null || pane.getWidth()<=0) return;
        int width=Math.min(dp(560),Math.max(dp(120),pane.getWidth()-dp(32)));
        int[] location=new int[2];
        pane.getLocationOnScreen(location);
        WindowManager.LayoutParams params=window.getAttributes();
        params.width=width;
        params.gravity=Gravity.LEFT|Gravity.CENTER_VERTICAL;
        params.x=location[0]+(pane.getWidth()-width)/2;
        params.y=0;
        window.setAttributes(params);
    }

    private View text(LinearLayout rows,CharSequence value,boolean action,boolean red) {
        if (!action) {
            TextInfoPrivacyCell info=new TextInfoPrivacyCell(context(),21,host.getResourceProvider());
            info.setTextColorByKey(Theme.key_windowBackgroundWhiteGrayText4);
            info.setText(value);
            rows.addView(info,new LinearLayout.LayoutParams(-1,-2));
            return info.getTextView();
        }
        TextCell cell=new TextCell(context(),21,true,false,host.getResourceProvider());
        cell.setText(value,false);
        cell.setTextColor(color(red?Theme.key_text_RedBold:Theme.key_dialogTextBlack));
        cell.setBackground(Theme.createSelectorDrawable(color(Theme.key_listSelector),0));
        rows.addView(cell,new LinearLayout.LayoutParams(-1,-2));
        return cell;
    }

    private void error(int resource) {
        if (visible()) Toast.makeText(context(),getString(resource),Toast.LENGTH_SHORT).show();
    }

    private void list() {
        if (!visible()) return;
        LinearLayout rows=rows();
        AlertDialog dialog=builder(R.string.HqAiProviderTitle).setView(scroll(rows))
            .setNegativeButton(getString(R.string.Close),null).create();
        option(rows,getString(R.string.HqAiProviderChatGPT),getString(R.string.HqAiProviderSubscription),
            AiSettings.account.active().isEmpty(),()->select(dialog,null),null);
        for (Provider provider:AiSettings.account.providers()) {
            String detail=provider.local()?provider.base:provider.masked();
            option(rows,provider.name,detail,provider.id.equals(AiSettings.account.active()),
                ()->select(dialog,provider),()->{
                    dialog.dismiss();
                    manage(provider);
                });
        }
        text(rows,getString(R.string.HqAiProviderByKey),true,false).setOnClickListener(v->{ dialog.dismiss(); presets(); });
        text(rows,getString(R.string.HqAiProviderLocal),true,false).setOnClickListener(v->{ dialog.dismiss(); form("local"); });
        display(dialog,null);
    }

    private void option(LinearLayout rows,String title,String detail,boolean checked,Runnable select,Runnable manage) {
        FrameLayout row=new FrameLayout(context());
        LinearLayout option=new LinearLayout(context());
        option.setOrientation(LinearLayout.VERTICAL);
        RadioCell cell=new PickerRadioCell(context(),host.getResourceProvider());
        cell.setText(title,checked,false);
        cell.setBackground(Theme.createSelectorDrawable(color(Theme.key_listSelector),0));
        cell.setOnClickListener(v->select.run());
        option.addView(cell,new LinearLayout.LayoutParams(-1,-2));
        if (!detail.isEmpty()) {
            TextInfoPrivacyCell info=new TextInfoPrivacyCell(context(),21,host.getResourceProvider());
            info.setTopPadding(0);
            info.setTextColorByKey(Theme.key_windowBackgroundWhiteGrayText4);
            info.setText(detail);
            info.setOnClickListener(v->select.run());
            option.addView(info,new LinearLayout.LayoutParams(-1,-2));
        }
        row.addView(option,LayoutHelper.createFrame(-1,-2,Gravity.TOP,LocaleController.isRTL && manage!=null?48:0,0,!LocaleController.isRTL && manage!=null?48:0,0));
        if (manage!=null) {
            ImageView settings=new ImageView(context());
            settings.setImageResource(R.drawable.msg_settings);
            settings.setScaleType(ImageView.ScaleType.CENTER);
            settings.setColorFilter(color(Theme.key_dialogTextGray));
            settings.setContentDescription(LocaleController.formatString(R.string.HqAiProviderManage,title));
            settings.setBackground(Theme.createSelectorDrawable(color(Theme.key_listSelector),1));
            settings.setOnClickListener(v->manage.run());
            row.addView(settings,LayoutHelper.createFrame(48,48,(LocaleController.isRTL?Gravity.LEFT:Gravity.RIGHT)|Gravity.TOP));
        }
        rows.addView(row,new LinearLayout.LayoutParams(-1,-2));
    }

    private void select(AlertDialog dialog,Provider provider) {
        if (!visible()) return;
        try {
            AiSettings.account.selectProvider(provider);
            dialog.dismiss();
            changed.run();
        } catch (Http.Failure failure) { error(R.string.HqAiSave); }
    }

    private void presets() {
        if (!visible()) return;
        List<String> kinds=new ArrayList<>(Provider.PRESETS.keySet());
        List<String> titles=new ArrayList<>(kinds);
        kinds.add("custom");
        titles.add(getString(R.string.HqAiProviderOther));
        AlertDialog dialog=builder(R.string.HqAiProviderByKey)
            .setItems(titles.toArray(new String[0]),(d,which)->AndroidUtilities.runOnUIThread(()->form(kinds.get(which))))
            .setNegativeButton(getString(R.string.Cancel),null).create();
        display(dialog,null);
    }

    private EditTextBoldCursor field(LinearLayout rows,int hint,boolean secret,int maximum) {
        EditTextBoldCursor field=new EditTextBoldCursor(context());
        field.setTextSize(17);
        field.setHint(getString(hint));
        field.setTextColor(color(Theme.key_dialogTextBlack));
        field.setHintColor(color(Theme.key_dialogTextHint));
        field.setCursorColor(color(Theme.key_dialogTextBlack));
        field.setLineColors(color(Theme.key_dialogInputField),color(Theme.key_dialogInputFieldActivated),color(Theme.key_text_RedBold));
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS|
            (secret?InputType.TYPE_TEXT_VARIATION_PASSWORD:InputType.TYPE_TEXT_VARIATION_URI));
        field.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING|EditorInfo.IME_ACTION_DONE);
        field.setSaveEnabled(false);
        field.setSaveFromParentEnabled(false);
        if (Build.VERSION.SDK_INT>=Build.VERSION_CODES.O)
            field.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maximum)});
        rows.addView(field,LayoutHelper.createLinear(-1,48,22,6,22,8));
        return field;
    }

    private void form(String kind) {
        if (!visible()) return;
        boolean local="local".equals(kind),custom="custom".equals(kind);
        LinearLayout rows=rows();
        EditTextBoldCursor name=custom?field(rows,R.string.HqAiProviderName,false,80):null;
        EditTextBoldCursor base=custom||local?field(rows,R.string.HqAiProviderAddress,false,512):null;
        if (base!=null && local) base.setHint("http://192.168.1.10:11434");
        EditTextBoldCursor key=local?null:field(rows,R.string.HqAiProviderKey,true,4096);
        text(rows,getString(local?R.string.HqAiProviderLocalHelp:R.string.HqAiProviderKeyHelp),false,false);
        TextCheckCell privacy="OpenRouter".equals(kind)?privacy(rows,true):null;
        String title=local?getString(R.string.HqAiProviderLocal):custom?getString(R.string.HqAiProviderOther):kind;
        AlertDialog dialog=new AlertDialog.Builder(context(),host.getResourceProvider()).setTitle(title).setView(scroll(rows))
            .setPositiveButton(getString(R.string.HqAiProviderContinue),null)
            .setNegativeButton(getString(R.string.Cancel),null).create();
        if (key!=null && dialog.getWindow()!=null) dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setDismissDialogByButtons(false);
        display(dialog,()->{
            if (key!=null) key.getText().clear();
            if (key!=null) AndroidUtilities.hideKeyboard(key);
        });
        View cancel=dialog.getButton(DialogInterface.BUTTON_NEGATIVE);
        if (cancel!=null) cancel.setOnClickListener(v->dialog.dismiss());
        View submit=dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        if (submit!=null) submit.setOnClickListener(v->{
            if (!visible()) return;
            if (key!=null && key.length()==0) { key.setError(getString(R.string.HqAiProviderNeedKey)); key.requestFocus(); return; }
            if (name!=null && name.getText().toString().trim().isEmpty()) { name.setError(getString(R.string.HqAiProviderNeedName)); name.requestFocus(); return; }
            if (base!=null && base.getText().toString().trim().isEmpty()) { base.setError(getString(R.string.HqAiProviderBadAddress)); base.requestFocus(); return; }
            try {
                Provider provider=Provider.create(kind,local?getString(R.string.HqAiProviderLocal):custom?name.getText().toString().trim():kind,
                    base==null?Provider.PRESETS.get(kind):base.getText().toString().trim(),key==null?"":key.getText().toString().trim());
                provider.deny=privacy==null||privacy.isChecked();
                if (key!=null) key.getText().clear();
                dialog.dismiss();
                AndroidUtilities.runOnUIThread(()->consent(provider));
            } catch (IOException|RuntimeException invalid) {
                error(R.string.HqAiProviderBadAddress);
            }
        });
    }

    private TextCheckCell checkCell() {
        return new TextCheckCell(context(),21,true,host.getResourceProvider()) {
            @Override protected void onMeasure(int widthSpec,int heightSpec) {
                super.onMeasure(widthSpec,heightSpec);
                for (int i=0;i<getChildCount();i++) if (getChildAt(i) instanceof TextView text && text.getVisibility()==View.VISIBLE) {
                    if (text.getMaxLines()!=Integer.MAX_VALUE) {
                        text.setSingleLine(false);
                        text.setMaxLines(Integer.MAX_VALUE);
                        text.setEllipsize(null);
                        text.setPadding(0,dp(12),0,dp(12));
                    }
                    FrameLayout.LayoutParams params=(FrameLayout.LayoutParams)text.getLayoutParams();
                    text.measure(View.MeasureSpec.makeMeasureSpec(Math.max(0,View.MeasureSpec.getSize(widthSpec)-params.leftMargin-params.rightMargin),View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));
                    setMeasuredDimension(View.MeasureSpec.getSize(widthSpec),Math.max(dp(50),text.getMeasuredHeight()));
                }
            }
        };
    }

    private TextCheckCell privacy(LinearLayout rows,boolean deny) {
        TextCheckCell cell=checkCell();
        cell.setTextAndCheck(getString(R.string.HqAiProviderPrivacy),deny,false);
        cell.setOnClickListener(v->cell.setChecked(!cell.isChecked()));
        rows.addView(cell,new LinearLayout.LayoutParams(-1,-2));
        text(rows,getString(R.string.HqAiProviderPrivacyNote),false,false);
        return cell;
    }

    private void consent(Provider provider) {
        if (!visible()) { provider.key=""; return; }
        LinearLayout rows=rows();
        String destination=provider.recipient();
        if (provider.local()) {
            try { destination=URI.create(provider.base).getHost(); }
            catch (RuntimeException ignored) { destination=provider.name; }
        }
        text(rows,LocaleController.formatString(provider.local()?R.string.HqAiProviderLocalConsent:R.string.HqAiProviderConsent,destination),false,false);
        if (!provider.local()) text(rows,LocaleController.formatString(R.string.HqAiProviderCost,provider.name),false,false);
        text(rows,getString(R.string.HqAiProviderConsentNote),false,false);
        boolean[] saved={false};
        AlertDialog dialog=new AlertDialog.Builder(context(),host.getResourceProvider()).setTitle(provider.name).setView(scroll(rows))
            .setPositiveButton(getString(R.string.HqAiProviderConnect),null)
            .setNegativeButton(getString(R.string.Cancel),null).create();
        dialog.setDismissDialogByButtons(false);
        display(dialog,()->{ if (!saved[0]) provider.key=""; });
        View cancel=dialog.getButton(DialogInterface.BUTTON_NEGATIVE);
        if (cancel!=null) cancel.setOnClickListener(v->dialog.dismiss());
        View connect=dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        if (connect!=null) connect.setOnClickListener(v->{
            if (!visible()) return;
            try {
                AiSettings.account.selectProvider(provider);
                saved[0]=true;
                dialog.dismiss();
                changed.run();
            } catch (Http.Failure failure) { error(R.string.HqAiSave); }
        });
    }

    private void manage(Provider provider) {
        if (!visible()) return;
        LinearLayout rows=rows();
        text(rows,provider.base,false,false);
        if (!provider.local()) text(rows,provider.masked(),false,false);
        TextCheckCell privacy="OpenRouter".equals(provider.kind)?privacy(rows,provider.deny):null;
        text(rows,getString(R.string.HqAiProviderDisconnect),true,true).setOnClickListener(v->disconnect(provider));
        AlertDialog dialog=new AlertDialog.Builder(context(),host.getResourceProvider()).setTitle(provider.name).setView(scroll(rows))
            .setPositiveButton(getString(R.string.HqAiProviderUse),null)
            .setNegativeButton(getString(R.string.Cancel),null).create();
        dialog.setDismissDialogByButtons(false);
        display(dialog,null);
        View cancel=dialog.getButton(DialogInterface.BUTTON_NEGATIVE);
        if (cancel!=null) cancel.setOnClickListener(v->dialog.dismiss());
        View use=dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        if (use!=null) use.setOnClickListener(v->{
            boolean old=provider.deny;
            provider.deny=privacy==null||privacy.isChecked();
            try {
                AiSettings.account.selectProvider(provider);
                dialog.dismiss();
                changed.run();
            } catch (Http.Failure failure) { provider.deny=old; error(R.string.HqAiSave); }
        });
    }

    private void disconnect(Provider provider) {
        if (!visible()) return;
        LinearLayout rows=rows();
        text(rows,getString(R.string.HqAiProviderDisconnectNote),false,false);
        TextCheckCell erase=checkCell();
        erase.setTextAndCheck(getString(R.string.HqAiProviderErase),false,false);
        erase.setOnClickListener(v->erase.setChecked(!erase.isChecked()));
        rows.addView(erase,new LinearLayout.LayoutParams(-1,-2));
        AlertDialog dialog=new AlertDialog.Builder(context(),host.getResourceProvider()).setTitle(provider.name).setView(scroll(rows))
            .setPositiveButton(getString(R.string.HqAiProviderDisconnect),null)
            .setNegativeButton(getString(R.string.Cancel),null).create();
        dialog.setDismissDialogByButtons(false);
        display(dialog,null);
        View cancel=dialog.getButton(DialogInterface.BUTTON_NEGATIVE);
        if (cancel!=null) cancel.setOnClickListener(v->dialog.dismiss());
        View remove=dialog.getButton(DialogInterface.BUTTON_POSITIVE);
        if (remove!=null) {
            ((TextView)remove).setTextColor(color(Theme.key_text_RedBold));
            remove.setOnClickListener(v->{
                if (!visible()) return;
                try {
                    AiSettings.account.removeProvider(provider,erase.isChecked());
                    dialog.dismiss();
                    changed.run();
                    AndroidUtilities.runOnUIThread(this::list);
                } catch (Http.Failure failure) { error(R.string.HqAiSave); }
            });
        }
    }
}
