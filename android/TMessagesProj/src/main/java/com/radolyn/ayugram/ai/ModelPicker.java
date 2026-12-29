package com.radolyn.ayugram.ai;
import android.widget.*;
import android.text.*;
import android.view.View;
import java.util.*;
import org.telegram.ui.ActionBar.*;
import org.telegram.messenger.*;
import static org.telegram.messenger.LocaleController.getString;
import static org.telegram.messenger.AndroidUtilities.dp;
import static com.radolyn.ayugram.ai.AiSettings.account;

final class ModelPicker {
    static void show(BaseFragment host,Map<String,String> labels,Runnable refresh) {
        String identity=account.identity();
        if (host.getParentActivity()==null) return;
        LinearLayout box=new LinearLayout(host.getParentActivity());
        box.setOrientation(LinearLayout.VERTICAL);
        List<String> recent=Arrays.asList(account.get("recent").split("\n"));
        List<String> sorted=new ArrayList<>(labels.keySet());
        sorted.sort(Comparator.comparingInt(id->recent.contains(id)?recent.indexOf(id):Integer.MAX_VALUE));
        List<String> ids=new ArrayList<>();
        EditText search=new EditText(box.getContext());
        search.setHint(getString(R.string.HqAiModelSearch));
        search.setSingleLine(true);
        search.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        search.setHintTextColor(Theme.getColor(Theme.key_dialogTextGray));
        search.setSaveEnabled(false);
        if (labels.size()>8) {
            LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
            params.setMargins(dp(20),0,dp(20),0);
            search.setMinHeight(dp(48));
            box.addView(search,params);
        }
        ListView list=new ListView(box.getContext()) {
            @Override protected void onMeasure(int widthSpec,int heightSpec) {
                int limit=Math.min(dp(330),AndroidUtilities.displaySize.y/2);
                if (MeasureSpec.getMode(heightSpec)!=MeasureSpec.UNSPECIFIED) limit=Math.min(limit,MeasureSpec.getSize(heightSpec));
                super.onMeasure(widthSpec,MeasureSpec.makeMeasureSpec(limit,MeasureSpec.AT_MOST));
            }
        };
        list.setDivider(null);
        box.addView(list,new LinearLayout.LayoutParams(-1,-2));
        ArrayAdapter<String> rows=new ArrayAdapter<String>(box.getContext(),android.R.layout.simple_list_item_1){
            @Override public View getView(int pos,View view,android.view.ViewGroup parent) {
                PickerRadioCell cell=view instanceof PickerRadioCell row?row:new PickerRadioCell(parent.getContext(),host.getResourceProvider());
                cell.setText(getItem(pos),ids.get(pos).equals(account.get("model")),false);
                return cell;
            }
        };
        list.setAdapter(rows);
        rows.setNotifyOnChange(false);
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int a,int b,int c) {}
            public void afterTextChanged(Editable s) {}
            public void onTextChanged(CharSequence s,int a,int b,int c) {
                ids.clear();
                rows.clear();
                String q=s.toString().trim().toLowerCase(Locale.ROOT);
                for (String id:sorted) if ((id+" "+labels.get(id)).toLowerCase(Locale.ROOT).contains(q)) {
                    ids.add(id);
                    rows.add(labels.get(id));
                }
                rows.notifyDataSetChanged();
                rows.setNotifyOnChange(false);
            }
        });
        search.setText("");
        AlertDialog dialog=new AlertDialog.Builder(host.getParentActivity()).setTitle(getString(R.string.HqAiModel)).setView(box).create();
        list.setOnItemClickListener((parent,v,pos,index)->{
            dialog.dismiss();
            if (!identity.equals(account.identity()) || !account.enabled()) return;
            try {
                String model=ids.get(pos);
                account.choose(model,null);
                refresh.run();
                AndroidUtilities.runOnUIThread(()->AiSettings.chooseDepth(host,refresh));
            } catch (Http.Failure e) { AiSettings.changed(R.string.HqAiSave); }
        });
        host.showDialog(dialog);
    }
}
