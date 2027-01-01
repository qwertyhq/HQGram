package com.radolyn.ayugram.export;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.telegram.messenger.*;
import org.telegram.tgnet.TLRPC.*;
import org.telegram.tlgen.*;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.zip.*;
import static com.radolyn.ayugram.export.ExportFormat.*;
import static java.nio.charset.StandardCharsets.UTF_8;

final class ExportPage implements Closeable {
    private final Takeout session;
    private final File cache;
    private final ZipOutputStream zip;
    private final File htmlFile, jsonFile;
    private final Writer html,json;
    private final int mask;
    private final long limit;
    private final SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT);
    int count, missing;

    private static Writer writer(File file) throws IOException {
        return file == null ? null : new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file),UTF_8));
    }

    ExportPage(Takeout session, File cache, ZipOutputStream zip, String title, String type, int format, int mask, long limit) throws IOException {
        this.session = session;
        this.cache = cache;
        this.zip = zip;
        this.mask = mask;
        this.limit = limit;
        htmlFile = (format & 1) != 0 ? new File(cache,"messages.html") : null;
        jsonFile = (format & 2) != 0 ? new File(cache,"result.json") : null;
        html = writer(htmlFile);
        json = writer(jsonFile);
        if (html != null) html.write("<!doctype html><meta charset=utf-8><meta name=viewport content=\"width=device-width\"><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none';style-src 'unsafe-inline';img-src 'self' file:;media-src 'self' file:\"><title>" + escape(title) +
                "</title><style>body{max-width:48rem;margin:auto;padding:2rem;font:16px/1.5 system-ui;overflow-wrap:anywhere}article{padding:1rem 0;border-top:1px solid #bbb}p{white-space:pre-wrap}time{color:#777}img,video{max-width:100%;max-height:30rem}audio{width:100%}</style><h1>"+escape(title)+"</h1>");
        if (json != null) {
            JsonObject root = new JsonObject();
            root.addProperty("name",title);
            root.addProperty("type",type);
            root.addProperty("id",Math.abs(session.dialog));
            String prefix = root.toString();
            json.write(prefix.substring(0,prefix.length()-1)+",\"messages\":[\n");
        }
    }

    private static final String[] types = {"photo","video_file","voice_message","video_message","sticker","animation","file"};

    private String attach(Message msg,JsonObject row) throws Exception {
        MessageMedia media = msg.media;
        if (media == null || media.ttl_seconds != 0) return null;
        int kind,dc;
        long size;
        String raw;
        TLGen_InputFileLocation loc;
        if (media.photo != null && media.photo.sizes != null) {
            Photo p = media.photo;
            PhotoSize full = FileLoader.getClosestPhotoSizeWithSize(p.sizes,Integer.MAX_VALUE / 2);
            if (full == null || full.type == null) return null;
            size = full.size;
            dc = p.dc_id;
            kind = 0;
            raw = "photo.jpg";
            loc = new TLGen_InputFileLocation_inputPhotoFileLocation();
            loc.id = p.id;
            loc.access_hash = p.access_hash;
            loc.file_reference = p.file_reference;
            loc.thumb_size = full.type;
            row.addProperty("width",full.w);
            row.addProperty("height",full.h);
        } else if (media.document != null) {
            Document d = media.document;
            kind = MessageObject.isVoiceDocument(d) ? 2 : MessageObject.isRoundVideoDocument(d) ? 3 :
                MessageObject.isStickerDocument(d) || MessageObject.isAnimatedStickerMessage(msg) ? 4 :
                MessageObject.isGifDocument(d) ? 5 : MessageObject.isVideoDocument(d) ? 1 : 6;
            dc = d.dc_id;
            size = d.size;
            raw = FileLoader.getDocumentFileName(d);
            if (raw == null || raw.isEmpty()) raw = switch (kind) {
                case 1,3,5 -> "video.mp4";
                case 2 -> "voice.ogg";
                case 4 -> "sticker.webp";
                default -> "file";
            };
            loc = new TLGen_InputFileLocation_inputDocumentFileLocation();
            loc.id = d.id;
            loc.access_hash = d.access_hash;
            loc.file_reference = d.file_reference;
            loc.thumb_size = "";
            row.addProperty("file_name",raw);
            row.addProperty("mime_type",d.mime_type);
            if (kind != 6) row.addProperty("media_type",types[kind]);
            double duration = MessageObject.getDocumentDuration(d);
            if (duration > 0) row.addProperty("duration_seconds",(int)duration);
        } else return null;
        String field = kind == 0 ? "photo" : "file";
        row.addProperty(field+"_size",size);
        if ((mask & (1<<kind)) == 0 || size <= 0 || size > limit) {
            row.addProperty(field,"(File not included)");
            return null;
        }
        if (cache.getUsableSpace() < 32L*1024*1024) throw new IOException();
        String path = name(msg.id,raw);
        if (loc.file_reference == null) loc.file_reference = new byte[0];
        boolean given = session.download(loc,() -> reference(session.reload(msg.id),loc.id),dc,size,() -> {
            zip.putNextEntry(new ZipEntry(path));
            return zip;
        });
        if (!given) {
            missing++;
            row.addProperty(field,"(File unavailable, please try again later)");
            return null;
        }
        zip.closeEntry();
        row.addProperty(field,path);
        String link = escape(path);
        return switch (kind) {
            case 0 -> "<a href=\""+link+"\"><img loading=lazy src=\""+link+"\"></a>";
            case 1,3,5 -> "<video controls preload=none src=\""+link+"\"></video><br><a href=\""+link+"\">"+link+"</a>";
            case 2 -> "<audio controls preload=none src=\""+link+"\"></audio>";
            case 4 -> path.endsWith(".webp") ? "<img loading=lazy width=200 src=\""+link+"\">" : "<a download href=\""+link+"\">"+link+"</a>";
            default -> "<a download href=\""+link+"\">"+link+"</a>";
        };
    }

    private static byte[] reference(Message msg,long id) {
        if (msg == null || msg.media == null) return null;
        if (msg.media.photo != null && msg.media.photo.id == id) return msg.media.photo.file_reference;
        return msg.media.document != null && msg.media.document.id == id ? msg.media.document.file_reference : null;
    }

    void write(Message msg, Map<Long,String> names) throws Exception {
        session.check();
        if (cache.getUsableSpace() < 32L*1024*1024) throw new IOException();
        JsonObject row = new JsonObject();
        String stamp = date.format(new Date(msg.date*1000L));
        long sender = msg.from_id != null ? DialogObject.getPeerDialogId(msg.from_id) : msg.out ? session.owner : session.dialog;
        String author = names.getOrDefault(sender,Long.toString(sender));
        String text = msg.message == null ? "" : msg.message;
        boolean service = msg instanceof TL_messageService;
        row.addProperty("id",msg.id);
        row.addProperty("type",service ? "service" : "message");
        row.addProperty("date",stamp);
        row.addProperty("date_unixtime",Integer.toString(msg.date));
        row.addProperty(service ? "actor" : "from",author);
        row.addProperty(service ? "actor_id" : "from_id",peer(sender,msg.from_id instanceof TLGen_Peer_peerChannel || msg.from_id == null && msg.peer_id instanceof TLGen_Peer_peerChannel));
        if (msg.reply_to != null && msg.reply_to.reply_to_msg_id != 0) row.addProperty("reply_to_message_id",msg.reply_to.reply_to_msg_id);
        if (msg.edit_date > 0) {
            row.addProperty("edited",date.format(new Date(msg.edit_date*1000L)));
            row.addProperty("edited_unixtime",Integer.toString(msg.edit_date));
        }
        if (service && msg.action != null) {
            String action = msg.action.getName().replaceFirst("^(?:TL_)?messageAction","")
                .replaceAll("([a-z])([A-Z])","$1_$2").toLowerCase(Locale.ROOT);
            row.addProperty("action",action);
            if (text.isEmpty()) text = action;
        }
        if (msg.fwd_from != null) {
            String source = msg.fwd_from.from_id != null ? names.get(DialogObject.getPeerDialogId(msg.fwd_from.from_id)) : msg.fwd_from.from_name;
            row.addProperty("forwarded_from",source == null ? "" : source);
        }
        String body = addText(row,text,msg.entities);
        String attachment = attach(msg,row);
        if (attachment == null && msg.media != null && !(msg.media instanceof TL_messageMediaEmpty || msg.media instanceof TL_messageMediaWebPage)) {
            String media = msg.media.getClass().getSimpleName().replaceFirst("^TL_messageMedia","").replaceFirst("_.*$","").toLowerCase(Locale.ROOT);
            attachment = "<i>["+escape(media)+"]</i>";
            if (msg.media.photo == null && msg.media.document == null) row.addProperty("media_type",media);
        }
        if (json != null) json.write((count==0 ? "" : ",\n")+row);
        if (html != null) {
            html.write("<article id=\"message"+msg.id+"\"><b>"+escape(author)+"</b> <time>"+stamp.replace('T',' ')+"</time>");
            if (msg.fwd_from != null) html.write("<br><small>↪ "+escape(row.get("forwarded_from").getAsString())+"</small>");
            if (msg.reply_to != null && msg.reply_to.reply_to_msg_id != 0) html.write(" <a href=\"#message"+msg.reply_to.reply_to_msg_id+"\">↩</a>");
            html.write("<p>"+body+"</p>");
            if (attachment != null) html.write(attachment);
            html.write("</article>\n");
        }
        count++;
    }

    /** Adds the text as in Telegram Desktop's result.json. @return the same text for the page, escaped */
    private static String addText(JsonObject row,String text,List<MessageEntity> entities) {
        StringBuilder page = new StringBuilder();
        JsonArray parts = new JsonArray(), formatted = new JsonArray();
        int cursor = 0;
        List<MessageEntity> list = entities == null ? new ArrayList<>() : new ArrayList<>(entities);
        list.sort(Comparator.comparingInt(e -> e.offset));
        for (MessageEntity e : list) {
            if (e.offset < cursor || e.length <= 0 || e.offset > text.length()-e.length) continue;
            String kind = e instanceof TL_messageEntityBold ? "bold" :
                e instanceof TL_messageEntityItalic ? "italic" : e instanceof TL_messageEntityCode ? "code" :
                e instanceof TL_messageEntityTextUrl ? "text_link" : e instanceof TL_messageEntityUrl ? "link" :
                e instanceof TL_messageEntityPre ? "pre" : e instanceof TL_messageEntityMention ? "mention" :
                e instanceof TL_messageEntityBotCommand ? "bot_command" : e instanceof TL_messageEntityEmail ? "email" :
                e instanceof TL_messageEntityHashtag ? "hashtag" : e instanceof TL_messageEntityStrike ? "strikethrough" :
                e instanceof TL_messageEntityUnderline ? "underline" : e instanceof TL_messageEntitySpoiler ? "spoiler" :
                e instanceof TL_messageEntityCustomEmoji ? "custom_emoji" : null;
            if (kind == null) continue;
            String before = text.substring(cursor,e.offset);
            plain(parts,formatted,before);
            page.append(escape(before));
            cursor = e.offset + e.length;
            page.append(styled(kind,text.substring(e.offset,cursor),e.url));
            JsonObject item = new JsonObject();
            item.addProperty("text",text.substring(e.offset,cursor));
            item.addProperty("type",kind);
            if (e.url != null) item.addProperty("href",e.url);
            if (e.language != null) item.addProperty("language",e.language);
            if (e instanceof TL_messageEntityCustomEmoji emoji) item.addProperty("document_id",Long.toString(emoji.document_id));
            formatted.add(item);
            parts.add(item);
        }
        plain(parts,formatted,text.substring(cursor));
        page.append(escape(text.substring(cursor)));
        if (cursor == 0) row.addProperty("text",text);
        else row.add("text",parts);
        row.add("text_entities",formatted);
        return page.toString();
    }

    private static String styled(String kind,String text,String url) {
        String safe = escape(text);
        String link = kind.equals("text_link") ? link(url) : kind.equals("link") ? link(text) : null;
        if (link != null) return "<a rel=noreferrer href=\""+escape(link)+"\">"+safe+"</a>";
        String tag = switch (kind) {
            case "bold" -> "b";
            case "italic" -> "i";
            case "code" -> "code";
            case "pre" -> "pre";
            case "strikethrough" -> "s";
            case "underline" -> "u";
            default -> null;
        };
        return tag == null ? safe : "<"+tag+">"+safe+"</"+tag+">";
    }

    private static void plain(JsonArray parts,JsonArray formatted,String text) {
        if (text.isEmpty()) return;
        parts.add(text);
        JsonObject item = new JsonObject();
        item.addProperty("text",text);
        item.addProperty("type","plain");
        formatted.add(item);
    }

    private void pack(File file) throws Exception {
        if (file == null) return;
        zip.putNextEntry(new ZipEntry(file.getName()));
        try (InputStream input = new FileInputStream(file)) {
            byte[] buf = new byte[65536];
            for (int n; (n=input.read(buf)) >= 0;) { session.check(); zip.write(buf,0,n); }
        }
        zip.closeEntry();
    }

    void finish() throws Exception {
        if (json != null) json.write("\n]}");
        close();
        pack(htmlFile);
        pack(jsonFile);
        zip.finish();
    }

    @Override public void close() throws IOException {
        try { if (html != null) html.close(); }
        finally { if (json != null) json.close(); }
    }
}
