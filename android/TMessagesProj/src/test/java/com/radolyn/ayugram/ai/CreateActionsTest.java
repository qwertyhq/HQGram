package com.radolyn.ayugram.ai;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.Test;
import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.*;
import static org.junit.Assert.*;

public class CreateActionsTest {
    @Test public void groupIncludesOnlyChosenPeopleAndHonorsLimit() {
        TLGen_InputUser_inputUser a=new TLGen_InputUser_inputUser(); a.user_id=21;
        TLGen_InputUser_inputUser b=new TLGen_InputUser_inputUser(); b.user_id=22;
        TLMethod_messages_createChat request=CreateActions.group("Team",List.of(a,b),30);
        assertEquals("Team",request.title);
        assertEquals(List.of(a,b),request.users);
        assertThrows(IllegalArgumentException.class,()->CreateActions.group("",List.of(a),30));
        assertThrows(IllegalArgumentException.class,()->CreateActions.group("Team",List.of(),30));
        assertThrows(IllegalArgumentException.class,()->CreateActions.group("Team",List.of(a,b),1));
        assertFalse(CreateActions.person(21,21,true,false,false));
        assertFalse(CreateActions.person(777000,21,true,false,false));
        assertFalse(CreateActions.person(-1,21,true,false,false));
        assertFalse(CreateActions.person(22,21,false,false,false));
        assertFalse(CreateActions.person(22,21,true,true,false));
        assertFalse(CreateActions.person(22,21,true,false,true));
        assertTrue(CreateActions.person(22,21,true,false,false));
    }

    @Test public void rejectedInvitesOnlyReportRequestedPeople() {
        TLGen_MissingInvitee first=new TLGen_MissingInvitee();first.user_id=21;
        TLGen_MissingInvitee other=new TLGen_MissingInvitee();other.user_id=99;
        assertEquals(Set.of(21L),CreateActions.missing(Set.of(21L,22L),List.of(first,other,first)));
    }

    @Test public void pollUsesPlainQuestionAndDistinctAnswerTokens() {
        TLRPC.TL_messageMediaPoll media=CreateActions.poll("When?",List.of("Today","Tomorrow"),false,true,255,100);
        assertEquals("When?",media.poll.question.text);
        assertTrue(media.poll.public_voters);
        assertTrue(media.poll.multiple_choice);
        assertFalse(media.poll.quiz);
        assertNotNull(media.results);
        assertEquals("Today",media.poll.answers.get(0).text.text);
        assertArrayEquals(new byte[]{48},media.poll.answers.get(0).option);
        assertArrayEquals(new byte[]{49},media.poll.answers.get(1).option);
        assertTrue(media.poll.question.entities.isEmpty());
        assertThrows(IllegalArgumentException.class,()->CreateActions.poll("When?",List.of("Today"),true,false,255,100));
        assertThrows(IllegalArgumentException.class,()->CreateActions.poll("When?",List.of("Same","Same"),true,false,255,100));
        assertThrows(IllegalArgumentException.class,()->CreateActions.poll("When?",List.of("", "Tomorrow"),true,false,255,100));
        assertThrows(IllegalArgumentException.class,()->CreateActions.poll("Long",List.of("Today","Tomorrow"),true,false,3,100));
        assertThrows(IllegalArgumentException.class,()->CreateActions.poll("When?",List.of("Today","Tomorrow"),true,false,255,3));
        assertTrue(CreateActions.poll("When?",List.of("A","B"),true,false,255,100).poll.public_voters==false);
    }

    @Test public void filesCannotBeDetachedOrRepeatedBeforeSending() {
        Attachment a=new Attachment();a.bytes=new byte[]{1,2};a.size=2;a.kind="file";a.name="notes.txt";a.mime="text/plain";
        assertNull(CreateActions.files(List.of(a)));
        assertEquals("invalid attachments",CreateActions.files(List.of(a,a)));
        a.bytes=null;
        assertEquals("changed",CreateActions.files(List.of(a)));
        a.bytes=new byte[Attachment.MAX_FILE+1];
        assertEquals("attachment limit",CreateActions.files(List.of(a)));
    }

    @Test public void doNotEraseSourcesWhileAnyUploadMayStillNeedThem() {
        CreateActions.Uploads queue=new CreateActions.Uploads();
        queue.pending.addAll(List.of(1,2,3));
        assertFalse(queue.receive(1,true));
        assertFalse(queue.receive(1,false));
        assertFalse(queue.receive(3,false));
        assertTrue(queue.receive(2,false));
        assertTrue(queue.failed);
    }

    @Test public void staleTemporaryFilesAreRemovedButActiveOnesRemain() throws Exception {
        File root=Files.createTempDirectory("assistant-outgoing-test").toFile();
        File old=new File(root,UUID.randomUUID().toString());assertTrue(old.mkdir());
        File current=new File(root,UUID.randomUUID().toString());assertTrue(current.mkdir());
        Files.write(new File(old,"payload").toPath(),new byte[]{1});
        Files.write(new File(current,"payload").toPath(),new byte[]{2});
        File other=new File(root,"foreign-cache");assertTrue(other.mkdir());
        Files.write(new File(other,"payload").toPath(),new byte[]{3});
        CreateActions.cleanup(root,Set.of(current));
        assertFalse(old.exists());assertTrue(current.exists());
        CreateActions.cleanup(root,Collections.emptySet());
        assertFalse(current.exists());assertTrue(other.exists());
        assertTrue(new File(other,"payload").delete());assertTrue(other.delete());assertTrue(root.delete());
    }
}
