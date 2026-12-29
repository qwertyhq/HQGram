package com.radolyn.ayugram.ai;

import java.io.IOException;
import java.net.URI;
import java.util.*;

final class Provider {
    static final Map<String,String> PRESETS;
    static {
        Map<String,String> urls=new LinkedHashMap<>();
        urls.put("OpenAI","https://api.openai.com/v1/");
        urls.put("OpenRouter","https://openrouter.ai/api/v1/");
        urls.put("Google Gemini","https://generativelanguage.googleapis.com/v1beta/openai/");
        urls.put("Anthropic","https://api.anthropic.com/v1/");
        urls.put("DeepSeek","https://api.deepseek.com/v1/");
        urls.put("Mistral","https://api.mistral.ai/v1/");
        urls.put("Groq","https://api.groq.com/openai/v1/");
        urls.put("xAI","https://api.x.ai/v1/");
        PRESETS=Collections.unmodifiableMap(urls);
    }
    String id,kind,name,base,key;
    boolean deny=true;

    boolean local() { return "local".equals(kind); }
    boolean responses() { return "OpenAI".equals(kind); }
    /** What the documentation of each service names, their model lists stay silent about it. */
    List<String> efforts(String model) {
        String id=model.toLowerCase(Locale.ROOT);
        List<String> three=List.of("low","medium","high"),four=List.of("low","medium","high","xhigh");
        switch (kind) {
            case "DeepSeek": return List.of("low","high","max"); // The other names mean one of these.
            case "Google Gemini":
                if (id.contains("gemini-helium")) return List.of("minimal","low","medium","high","xhigh");
                if (id.contains("gemini-4-neon") || id.contains("gemini-4-hydrogen")) return four;
                return id.contains("gemini-3") && id.contains("flash")?List.of("minimal","low","medium","high"):three;
            case "Mistral":
                if (id.contains("mistral-small") || id.contains("mistral-medium")) return List.of("none","high");
                if (id.contains("mistral-large")) return three;
                if (id.contains("glm")) return List.of("low","high","max");
                break;
            case "Groq":
                if (id.contains("qwen")) return List.of("none","low","medium","high");
                if (id.contains("gpt-oss")) return three;
                if (id.contains("muse-spark")) return four;
                break;
            case "xAI":
                if (id.contains("grok-4.3")) return List.of("none","low","medium");
                return id.contains("grok-4.5")?three:four;
        }
        return List.of("low","medium","high","xhigh","max");
    }
    String masked() { return key.length()<8?"…":key.substring(0,3)+"…"+key.substring(key.length()-4); }
    String recipient() { return local()?URI.create(base).getHost():"custom".equals(kind)?name+" ("+URI.create(base).getHost()+")":name; }

    static Provider create(String kind,String name,String base,String key) throws IOException {
        Provider p=new Provider();
        p.id=UUID.randomUUID().toString();
        p.kind=kind;
        p.name=PRESETS.containsKey(kind)?kind:Conversation.text(name==null?"":name).replace("\n"," ");
        p.key=p.local()?"":key==null?"":key.trim();
        if (!p.local() && !p.key.matches("[!-~]{1,8192}")) throw new IOException("invalid_key");
        try {
            URI uri=URI.create(PRESETS.getOrDefault(kind,base==null?"":base.trim()));
            if (uri.getHost()==null || uri.getRawUserInfo()!=null || uri.getRawQuery()!=null || uri.getFragment()!=null
                    || !("http".equals(uri.getScheme()) || "https".equals(uri.getScheme())) || uri.getPort()>65535 || uri.getPort()==0
                    || !uri.getRawPath().matches("[a-zA-Z0-9_./~-]*") || uri.getPath().contains("..")) throw new IllegalArgumentException();
            p.base=uri.toASCIIString();
            if (!p.base.endsWith("/")) p.base+="/";
            if (p.local() && uri.getPath().length()<=1) p.base+="v1/";
            if (p.local()) p.name=uri.getHost();
            if (p.name.isEmpty() || p.name.length()>128) throw new IllegalArgumentException();
            new ProviderTransport(p.base,p.local());
            return p;
        } catch (IllegalArgumentException invalid) { throw new IOException("invalid_address"); }
    }
}
