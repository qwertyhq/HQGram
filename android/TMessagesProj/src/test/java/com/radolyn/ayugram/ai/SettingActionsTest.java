package com.radolyn.ayugram.ai;

import com.google.gson.JsonObject;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class SettingActionsTest {
    static class Fake implements SettingActions.Backend {
        final Map<String,String> values=new HashMap<>();
        boolean current=true;
        int writes;
        public boolean current(){return current;}
        public String value(String key){return values.getOrDefault(key,"off");}
        public String stamp(String key){return value(key);}
        public void write(String key,String value){writes++;values.put(key,value);}
        public void restore(String key,String stamp){write(key,stamp);}
    }
    private Action card(String key,String value){
        Action a=new Action();a.kind="change_setting";a.setting=key;a.text=value;return a;
    }
    @Test public void everyValueRoundTripsAndRunsOnlyOnce(){
        for(String key:SettingActions.SETTINGS) for(String value:values(key)){
            Fake f=new Fake();f.values.put(key,values(key).get(0));
            String before=f.value(key);SettingActions actions=new SettingActions(f);Action a=card(key,value);
            assertNull(actions.validate(a,false));assertEquals(before,a.previous);
            a.state=Action.State.RUNNING;List<String> errors=new ArrayList<>();
            actions.perform(a,errors::add);assertEquals(Collections.singletonList(null),errors);
            assertEquals(value,f.value(key));int writes=f.writes;
            actions.perform(a,errors::add);assertEquals(writes,f.writes);
            assertNotNull(a.undo);a.undo.accept(errors::add);assertEquals(before,f.value(key));
            writes=f.writes;a.undo.accept(errors::add);assertEquals(writes,f.writes);
        }
    }
    private List<String> values(String key){
        if(key.equals("night_mode"))return List.of("on","off","auto");
        if(key.equals("chat_list_lines"))return List.of("2","3");
        if(key.equals("text_size")){List<String> r=new ArrayList<>();for(int i=12;i<=30;i++)r.add(""+i);return r;}
        return List.of("on","off");
    }
    @Test public void invalidValuesAndSensitiveSettingsFail(){
        Fake f=new Fake();SettingActions actions=new SettingActions(f);
        for(String key:SettingActions.SETTINGS)for(String bad:List.of("","true","31","11","12.0"," 12","On","privacy"))
            assertEquals(key+" "+bad,"invalid value",actions.validate(card(key,bad),false));
        for(String bad:List.of("password","privacy","devices","provider","assistant","passcode","number",""))
            assertEquals("unavailable",actions.validate(card(bad,"on"),false));
        assertEquals(0,f.writes);
    }
    @Test public void changedOrWrongAccountDoesNotApplyOrUndo(){
        Fake f=new Fake();SettingActions actions=new SettingActions(f);Action a=card("calls_tab","on");
        assertNull(actions.validate(a,false));f.values.put(a.setting,"on");a.state=Action.State.RUNNING;
        List<String> errors=new ArrayList<>();actions.perform(a,errors::add);assertEquals(List.of("changed"),errors);assertEquals(0,f.writes);
        a=card("hide_ads","on");actions=new SettingActions(f);assertNull(actions.validate(a,false));a.state=Action.State.RUNNING;
        actions.perform(a,errors::add);f.values.put(a.setting,"manual");int writes=f.writes;
        a.undo.accept(errors::add);assertEquals(writes,f.writes);assertEquals("changed",errors.get(errors.size()-1));
        f.current=false;assertEquals("unavailable",actions.validate(card("calls_tab","off"),false));
    }
    @Test public void unchangedValueWithNewUnderlyingStateFails() {
        final int[] version={0};
        Fake f=new Fake(){ public String stamp(String key){return value(key)+":"+version[0];} };
        Action a=card("notify_people","on");SettingActions actions=new SettingActions(f);
        assertNull(actions.validate(a,false));version[0]++;
        assertEquals("changed",actions.validate(a,true));
        a.state=Action.State.RUNNING;List<String> errors=new ArrayList<>();actions.perform(a,errors::add);
        assertEquals(List.of("changed"),errors);assertEquals(0,f.writes);
        f=new Fake();a=card("ghost_mode","on");actions=new SettingActions(f);
        assertNull(actions.validate(a,false));actions.perform(a,errors::add);assertEquals(0,f.writes);
    }
    @Test public void openScreensAreAllowlistedAndNeverApply(){
        Fake f=new Fake();SettingActions actions=new SettingActions(f);
        for(String key:SettingActions.SCREENS){Action a=new Action();a.kind="open_screen";a.setting=key;assertNull(actions.validate(a,false));}
        Action a=new Action();a.kind="open_screen";a.setting="payments";assertEquals("unavailable",actions.validate(a,false));
        JsonObject state=actions.state();assertEquals(SettingActions.SETTINGS,state.keySet());assertEquals(0,f.writes);
    }
}
