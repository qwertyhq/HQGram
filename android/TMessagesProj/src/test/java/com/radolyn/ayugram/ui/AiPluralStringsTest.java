package com.radolyn.ayugram.ui;

import java.io.File;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Test;
import org.w3c.dom.Element;
import static org.junit.Assert.*;

public class AiPluralStringsTest {
    private static Map<String, String> strings(String folder) throws Exception {
        var file = new File("src/main/res/" + folder + "/ayu_ai.xml");
        var nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string");
        Map<String, String> result = new HashMap<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            Element node = (Element) nodes.item(i);
            result.put(node.getAttribute("name"), node.getTextContent());
        }
        return result;
    }

    @Test public void allCounterFormsAcceptTheArgumentsUsedByTheScreens() throws Exception {
        for (String folder : new String[]{"values", "values-ru"}) {
            var strings = strings(folder);
            String[] forms = folder.equals("values") ? new String[]{"one", "other"} : new String[]{"one", "few", "many", "other"};
            for (String form : forms) {
                for (String key : new String[]{"Reading", "ReadDetails", "PreviewAsk", "DigestFolderCount", "Sorted",
                        "Chats", "Messages", "Topics", "CardMore", "DigestNotIncluded", "DigestChatsLimit",
                        "SortAsk", "DigestMessageLimit", "IncludedLast"}) {
                    String name = "HqAi" + key + "_" + form;
                    String pattern = strings.get(name);
                    assertNotNull(folder + "/" + name, pattern);
                    String text = switch (key) {
                        case "Reading", "ReadDetails", "PreviewAsk", "DigestFolderCount" -> String.format(Locale.ROOT, pattern, 21, "label");
                        case "Sorted" -> String.format(Locale.ROOT, pattern, 21, 3);
                        case "Chats", "Messages" -> String.format(Locale.ROOT, pattern, 121, 3000000021L);
                        default -> String.format(Locale.ROOT, pattern, 21);
                    };
                    assertTrue(name, text.contains(key.equals("Chats") || key.equals("Messages") ? "3000000021" : "21"));
                }
            }
        }
    }

    @Test public void russianReadLimitUsesGenitive() throws Exception {
        var ru = strings("values-ru");
        for (String key : new String[]{"HqAiReading", "HqAiReadDetails"}) {
            assertTrue(String.format(Locale.ROOT, ru.get(key + "_one"), 1, "X").endsWith("до 1 сообщения"));
            assertTrue(String.format(Locale.ROOT, ru.get(key + "_few"), 2, "X").endsWith("до 2 сообщений"));
            assertTrue(String.format(Locale.ROOT, ru.get(key + "_many"), 11, "X").endsWith("до 11 сообщений"));
        }
    }
}
