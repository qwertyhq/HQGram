package com.radolyn.ayugram.ai;

import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import com.google.gson.JsonObject;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import java.util.List;
import java.util.function.Consumer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collection;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Content lives in memory. Gson writes just the name, original size and kind. */
final class Attachment {
    static final int MAX_COUNT=5,MAX_FILE=10*1024*1024,MAX_TOTAL=20*1024*1024;
    String name,mime,kind;
    boolean acceptedBy(Provider provider) {
        return provider==null || !"Anthropic".equals(provider.kind) || !"application/pdf".equals(mime);
    }
    long size;
    transient byte[] bytes;

    static final class Failure extends IOException {
        final String reason;
        Failure(String reason) { super(reason); this.reason=reason; }
    }

    private static final Map<String,String> TYPES=new HashMap<>();
    private static final Set<String> TEXT=Set.of("txt","text","md","markdown","csv","tsv","json","jsonl","xml","yaml","yml","log","ini","cfg","conf","toml","html","htm","css","scss","sass","less","js","jsx","ts","tsx","java","kt","kts","c","h","cc","cpp","cxx","hpp","cs","m","mm","swift","py","pyw","rb","rs","go","php","phtml","pl","pm","lua","sh","bash","zsh","fish","ps1","sql","r","dart","vue","svelte","tex","rst","adoc","diff","patch","ipynb","graphql","gql","proto","gradle","properties","dockerfile","makefile","readme","license","authors","changelog","notice","gitignore","gitattributes","editorconfig","env");
    static {
        TYPES.put("pdf","application/pdf");
        TYPES.put("doc","application/msword");
        TYPES.put("docx","application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        TYPES.put("xls","application/vnd.ms-excel");
        TYPES.put("xlsx","application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        TYPES.put("ppt","application/vnd.ms-powerpoint");
        TYPES.put("pptx","application/vnd.openxmlformats-officedocument.presentationml.presentation");
        TYPES.put("odt","application/vnd.oasis.opendocument.text");
        TYPES.put("ods","application/vnd.oasis.opendocument.spreadsheet");
        TYPES.put("odp","application/vnd.oasis.opendocument.presentation");
        TYPES.put("rtf","application/rtf");
        for(String extension:TEXT) TYPES.put(extension,"text/plain");
        TYPES.put("csv","text/csv");
        TYPES.put("tsv","text/tab-separated-values");
        TYPES.put("json","application/json");
        TYPES.put("jsonl","application/jsonl");
        TYPES.put("xml","application/xml");
        TYPES.put("html","text/html");
        TYPES.put("htm","text/html");
    }

    /** Run on a worker thread. Neither provider paths nor content are written to disk. */
    static Attachment load(Context context,Uri uri,boolean photo,Collection<Attachment> current) throws Failure {
        if(uri==null || !"content".equalsIgnoreCase(uri.getScheme()) || org.telegram.messenger.AndroidUtilities.isInternalUri(uri))
            throw new Failure("unreadable");
        String name=null,mime=null;
        long declared=-1;
        try {
            mime=context.getContentResolver().getType(uri);
            try(Cursor c=context.getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE},null,null,null)) {
                if(c!=null && c.moveToFirst()) {
                    int n=c.getColumnIndex(OpenableColumns.DISPLAY_NAME),s=c.getColumnIndex(OpenableColumns.SIZE);
                    if(n>=0 && !c.isNull(n)) name=c.getString(n);
                    if(s>=0 && !c.isNull(s)) declared=c.getLong(s);
                }
            }
        } catch(RuntimeException ignored) {
            // Some document providers do not implement metadata queries.
        }
        if(name==null || name.isEmpty()) name=uri.getLastPathSegment();
        if(current!=null && current.stream().filter(Attachment::attached).count()>=MAX_COUNT) throw new Failure("too_many");
        if(declared>MAX_FILE) throw new Failure("too_large");
        try(InputStream in=context.getContentResolver().openInputStream(uri)) {
            if(in==null) throw new Failure("unreadable");
            Attachment result=from(name,mime,read(in,declared),photo);
            check(current,result);
            return result;
        } catch(Failure error) { throw error; }
        catch(IOException | RuntimeException error) { throw new Failure("unreadable"); }
    }

    static byte[] read(InputStream input,long declared) throws IOException {
        if(declared>MAX_FILE) throw new Failure("too_large");
        ByteArrayOutputStream out=new ByteArrayOutputStream((int)Math.min(Math.max(0,declared),32768));
        byte[] buffer=new byte[16384];
        int n;
        while((n=input.read(buffer))!=-1) {
            if(Thread.currentThread().isInterrupted()) throw new Failure("cancelled");
            if(out.size()>MAX_FILE-n) throw new Failure("too_large");
            out.write(buffer,0,n);
        }
        return out.toByteArray();
    }

    static Attachment from(String name,String mime,byte[] content,boolean photo) throws Failure {
        if(content==null) throw new Failure("unreadable");
        if(content.length>MAX_FILE) throw new Failure("too_large");
        Attachment result=new Attachment();
        result.name=clean(name);
        result.size=content.length;
        result.kind=photo?"photo":"file";
        if(photo) {
            try { result.bytes=PhotoInput.jpeg(content); }
            catch(IOException | RuntimeException error) { throw new Failure("unsupported"); }
            result.mime="image/jpeg";
        } else {
            String extension=extension(result.name);
            result.mime=TYPES.get(extension);
            String declared=mime==null?"":mime.toLowerCase(Locale.ROOT).split(";",2)[0].trim();
            if(result.mime==null || declared.startsWith("audio/") || declared.startsWith("video/") || declared.startsWith("image/")
                    || Set.of("application/x-executable","application/x-msdownload","application/vnd.android.package-archive","application/java-archive","application/x-sharedlib","application/wasm").contains(declared)
                    || executable(content))
                throw new Failure("unsupported");
            if(archive(content) && !office(content,extension))
                throw new Failure("unsupported");
            result.bytes=content;
        }
        return result;
    }

    static void check(Collection<Attachment> current,Attachment added) throws Failure {
        long total=added.size;
        int count=1;
        if(current!=null) for(Attachment a:current) if(a!=null && a.attached()) { total+=a.size; count++; }
        if(count>MAX_COUNT) throw new Failure("too_many");
        if(total>MAX_TOTAL || added.size>MAX_FILE) throw new Failure("too_large");
    }

    boolean attached() { return bytes!=null; }
    boolean textual() { return !"photo".equals(kind) && TEXT.contains(extension(name)); }
    void detach() { bytes=null; }

    JsonObject content(boolean textFallback) throws Failure {
        JsonObject out=new JsonObject();
        if(!attached()) {
            out.addProperty("type","input_text");
            out.addProperty("text","[file \""+clean(name)+"\" is no longer attached]");
        } else if("photo".equals(kind)) {
            out.addProperty("type","input_image");
            out.addProperty("image_url","data:image/jpeg;base64,"+Base64.getEncoder().encodeToString(bytes));
        } else if(textFallback) {
            if(!textual()) throw new Failure("model_unsupported");
            out.addProperty("type","input_text");
            out.addProperty("text","[file \""+clean(name)+"\"]\n"+plain());
        } else {
            out.addProperty("type","input_file");
            out.addProperty("filename",clean(name));
            out.addProperty("file_data","data:"+mime+";base64,"+Base64.getEncoder().encodeToString(bytes));
        }
        return out;
    }

    // Build binary content only in the network thread. The transcript never owns a base64 copy.
    static List<JsonObject> respond(Http http,String token,String model,JsonArray input,String rules,
            Map<JsonObject,List<Attachment>> uploads,Consumer<String> snapshot) throws IOException {
        boolean plain=http.provider!=null && !http.provider.responses() && !Boolean.TRUE.equals(ProviderApi.abilities.getOrDefault(http.modelKey(model),new ProviderApi.Ability()).files);
        while (true) {
            JsonArray data=new JsonArray();
            boolean files=false;
            for (JsonElement element:input) {
                JsonObject row=element.getAsJsonObject();
                List<Attachment> list=uploads.get(row);
                if (list==null || list.isEmpty()) { data.add(row); continue; }
                JsonObject copy=row.deepCopy();
                JsonArray content=new JsonArray();
                JsonObject prompt=new JsonObject();
                prompt.addProperty("type","input_text");
                prompt.addProperty("text",Http.str(row,"content"));
                content.add(prompt);
                for (Attachment file:list) {
                    http.check();
                    files|=file.attached() && !"photo".equals(file.kind);
                    content.add(file.content(plain));
                }
                copy.add("content",content);
                data.add(copy);
            }
            try { return http.respond(token,model,data,rules,snapshot,!http.noTools,false); }
            catch (Http.Failure e) {
                if (e.status!=400 || !files) throw e;
                if (plain) throw new Failure("model_unsupported");
                plain=true;
            }
        }
    }

    private String plain() throws Failure {
        Charset encoding=StandardCharsets.UTF_8;
        int start=0;
        if(bytes.length>=2 && bytes[0]==(byte)255 && bytes[1]==(byte)254) { encoding=StandardCharsets.UTF_16LE; start=2; }
        else if(bytes.length>=2 && bytes[0]==(byte)254 && bytes[1]==(byte)255) { encoding=StandardCharsets.UTF_16BE; start=2; }
        else if(bytes.length>=3 && bytes[0]==(byte)239 && bytes[1]==(byte)187 && bytes[2]==(byte)191) start=3;
        try {
            String text=encoding.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes,start,bytes.length-start)).toString();
            if(text.indexOf('\0')>=0) throw new Failure("model_unsupported");
            return text;
        } catch(CharacterCodingException error) { throw new Failure("model_unsupported"); }
    }

    static String clean(String value) {
        if(value==null) return "file";
        value=value.replace('\\','/');
        value=value.substring(value.lastIndexOf('/')+1).replaceAll("[\\p{Cf}\\p{Cc}]","").trim();
        if(value.isEmpty() || value.equals(".") || value.equals("..")) return "file";
        if(value.length()>200) {
            int end=200;
            if(Character.isHighSurrogate(value.charAt(end-1))) end--;
            value=value.substring(0,end);
        }
        return value;
    }

    private static String extension(String name) {
        if(name==null) return "";
        String lower=name.toLowerCase(Locale.ROOT);
        return lower.substring(lower.lastIndexOf('.')+1);
    }

    private static boolean archive(byte[] b) {
        return b.length>=4 && ((b[0]=='P' && b[1]=='K' && (b[2]==3 || b[2]==5 || b[2]==7))
            || (b[0]=='R' && b[1]=='a' && b[2]=='r' && b[3]=='!')
            || (b[0]==55 && b[1]==122 && b[2]==(byte)188 && b[3]==(byte)175)
            || (b[0]==31 && b[1]==(byte)139)
            || (b[0]=='B' && b[1]=='Z' && b[2]=='h')
            || (b[0]==(byte)253 && b[1]=='7' && b[2]=='z' && b[3]=='X')
            || (b.length>=262 && b[257]=='u' && b[258]=='s' && b[259]=='t' && b[260]=='a' && b[261]=='r'));
    }

    /** Inspect ZIP names without expanding document contents or writing a temporary file. */
    private static boolean office(byte[] b,String extension) {
        String required=switch(extension) {
            case "docx" -> "word/document.xml";
            case "xlsx" -> "xl/workbook.xml";
            case "pptx" -> "ppt/presentation.xml";
            case "odt","ods","odp" -> "content.xml";
            default -> "";
        };
        if(required.isEmpty() || b.length<22 || b[0]!='P' || b[1]!='K') return false;
        for(int end=b.length-22;end>=Math.max(0,b.length-65557);end--) {
            if(word(b,end,4)!=0x06054b50L || end+22+word(b,end+20,2)!=b.length) continue;
            long start=word(b,end+16,4),length=word(b,end+12,4),count=word(b,end+10,2);
            if(start<0 || length<0 || start+length>end || count>4096) return false;
            boolean document=false,manifest=false;
            int at=(int)start;
            for(int i=0;i<count;i++) {
                if(at<0 || at>end-46 || word(b,at,4)!=0x02014b50L) return false;
                int name=(int)word(b,at+28,2),extra=(int)word(b,at+30,2),comment=(int)word(b,at+32,2);
                if(at+46+name+extra+comment>end) return false;
                String path=new String(b,at+46,name,StandardCharsets.UTF_8);
                document|=path.equals(required);
                manifest|=path.equals("[Content_Types].xml") || path.equals("mimetype");
                at+=46+name+extra+comment;
            }
            return document && manifest;
        }
        return false;
    }

    private static long word(byte[] b,int at,int length) {
        if(at<0 || at>b.length-length) return -1;
        long value=0;
        for(int i=0;i<length;i++) value|=(b[at+i]&255L)<<(8*i);
        return value;
    }

    private static boolean executable(byte[] b) {
        if(b.length<4) return b.length>=2 && b[0]=='M' && b[1]=='Z';
        return b[0]=='M' && b[1]=='Z' || b[0]==127 && b[1]=='E' && b[2]=='L' && b[3]=='F'
            || b[0]==0 && b[1]=='a' && b[2]=='s' && b[3]=='m'
            || b[0]=='d' && b[1]=='e' && b[2]=='x' && b[3]=='\n'
            || (b[0]==(byte)254 && b[1]==(byte)237 && b[2]==(byte)250 && (b[3]==(byte)206 || b[3]==(byte)207))
            || ((b[0]==(byte)206 || b[0]==(byte)207) && b[1]==(byte)250 && b[2]==(byte)237 && b[3]==(byte)254)
            || b[0]==(byte)202 && b[1]==(byte)254 && b[2]==(byte)186 && b[3]==(byte)190;
    }
}
