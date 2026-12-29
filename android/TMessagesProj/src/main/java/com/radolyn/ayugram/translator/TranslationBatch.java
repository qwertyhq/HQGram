package com.radolyn.ayugram.translator;

import org.telegram.tgnet.TLRPC;
import java.io.IOException;
import java.util.*;
import java.util.function.IntPredicate;

/** Divides messages into requests and keeps one bad message from failing the others. */
public final class TranslationBatch {
    public interface Service { List<String> translate(List<String> texts) throws Exception; }
    /** The service works but did not accept these texts, so a part of them may still be translated. */
    public static final class Rejected extends IOException {}
    private final List<TranslationText> plans;
    private final List<String> texts=new ArrayList<>();
    private final List<Integer> owners=new ArrayList<>();
    private final String[] output;
    private final boolean[] failed;
    public TranslationBatch(List<TranslationText> plans) {
        this.plans=plans;failed=new boolean[plans.size()];
        for(int i=0;i<plans.size();i++)for(String text:plans.get(i).texts()) {texts.add(text);owners.add(i);}
        output=new String[texts.size()];
    }
    /** A failure of the service itself ends the run. What was translated before it is kept. */
    public void run(int maxTexts,int maxChars,IntPredicate live,Service service) throws Exception {
        ArrayDeque<List<Integer>> requests=new ArrayDeque<>();int chars=0;
        for(int i=0;i<texts.size();i++) {
            int size=texts.get(i).length();
            if(requests.isEmpty() || requests.getLast().size()>=maxTexts || chars+size>maxChars) {requests.add(new ArrayList<>());chars=0;}
            requests.getLast().add(i);chars+=size;
        }
        int refused=0;boolean answered=false;
        while(!requests.isEmpty()) {
            List<Integer> request=requests.remove();
            request.removeIf(i->failed[owners.get(i)] || !live.test(owners.get(i)));
            if(request.isEmpty())continue;
            List<String> input=new ArrayList<>(),answer;for(int i:request)input.add(texts.get(i));
            try{answer=service.translate(input);}catch(Rejected rejected){answer=List.of();}
            if(answer.size()==input.size()) {
                answered=true;for(int i=0;i<answer.size();i++)output[request.get(i)]=answer.get(i);continue;
            }
            // Halves find the refused text. A service that accepts nothing is not asked many times.
            boolean stop=++refused>=(answered?16:5);
            if(request.size()==1 || stop)for(int i:request)failed[owners.get(i)]=true;
            else {
                int half=request.size()/2;
                requests.add(new ArrayList<>(request.subList(0,half)));requests.add(new ArrayList<>(request.subList(half,request.size())));
            }
            if(stop) {for(List<Integer> rest:requests)for(int i:rest)failed[owners.get(i)]=true;return;}
        }
    }
    public boolean failed(int message) {return failed[message];}
    /** Null while any part of the message is missing. */
    public List<TLRPC.TL_textWithEntities> result(int message) {
        if(failed[message])return null;
        List<String> values=new ArrayList<>();
        for(int i=0;i<output.length;i++)if(owners.get(i)==message) {if(output[i]==null)return null;values.add(output[i]);}
        try{return plans.get(message).restore(values);}catch(IllegalArgumentException invalid){failed[message]=true;return null;}
    }
    /** Seconds to leave a service alone after so many failures in a row. Its own Retry-After counts within reason. */
    public static int pause(int failures,int retryAfter) {
        int own=Math.min(300,30<<Math.min(4,failures-1));
        return retryAfter>0?Math.max(failures==1?5:own,Math.min(900,retryAfter)):own;
    }
}
