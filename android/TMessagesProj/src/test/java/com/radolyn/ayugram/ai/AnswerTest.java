package com.radolyn.ayugram.ai;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;
public class AnswerTest {
 private void check(String from,String to,Integer... refs){Answer.Prepared a=Answer.prepare(from,n->n>0&&n<=120);assertEquals(to,a.text.replace('\u00a0',' '));assertEquals(Arrays.asList(refs),a.references);}
 @Test public void desktopCases(){
 check("1. One [33, 81], [112][33]; [4]. Two","1. One [1] [2]. Two",33,81);
 check("1. One [33], two [81], three [4]","1. One [1], two [2], three",33,81);
 check("- One [81]\n- Two [33; 81]","- One [1]\n- Two [2] [1]",81,33);
 check("- One [0] [121] [99999999999]","- One");
 check("[1](https://example.com)","[1](https://example.com)");
 check("```\nvalue [1]\n• same\n```\n- Two [5]","```\nvalue [1]\n• same\n```\n- Two [1]",5);
 check("Дела\n• Купить [2]\n\nДаты:\n\n1. Пятница","##### Дела\n- Купить [1]\n\n##### Даты\n\n1. Пятница",2);
 check("# Дела\n**Важно**\n- Да #1","##### Дела\n**Важно**\n- Да #1");
 check("Просто короткий ответ","Просто короткий ответ");check("Это обычная строка.\n- Да","Это обычная строка.\n- Да");
 check("- Один\nпродолжение\n\nконец","- Один\nпродолжение\n\nконец");
 check("- Один\n  продолжение\n- Два","- Один\n  продолжение\n- Два");check("","");
 }
 @Test public void codeClosingFenceDoesNotConsumeReferences(){check("```java\n[33]\n```\n[81]","```java\n[33]\n```\n [1]",81);}
 @Test public void unknownReferencesLeaveNoSeparators(){check("- One [999], [88]; [0].","- One [1].",88);}
 @Test public void threeThousandMessagesFit(){Selection s=new Selection();for(int n=1;n<=3001;n++)s.add(n,"Ann","12:00","Text");assertEquals(3000,s.count());assertTrue(s.dropped);}
}
