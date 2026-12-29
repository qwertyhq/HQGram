package com.radolyn.ayugram.ai;

import android.view.View;
import org.telegram.messenger.*;
import org.telegram.ui.ActionBar.*;
import org.telegram.ui.ChatActivity;
import java.util.ArrayList;
import static org.telegram.messenger.LocaleController.getString;

public final class Assistant {
    public static final int MESSAGE=9741, COMMENTS=9743;
    public static boolean enabled() { return AiSettings.account.enabled() && !SignInService.busy(); }
    public static boolean available(ChatActivity chat) { return ChatHistory.available(chat,false); }

    public static Runnable menu(ChatActivity chat,ActionBarMenuItem header) {
        ActionBarMenuItem.Item item=header.lazilyAddSubItem(9744,R.drawable.msg_bot,getString(R.string.HqAiTitle));
        item.setOnClickListener(v -> {
            header.toggleSubMenu();
            if (available(chat)) new AssistantSheet(chat,null).show(Mode.MENU);
        });
        return () -> item.setVisibility(available(chat)?View.VISIBLE:View.GONE);
    }

    public static void messageMenu(ChatActivity chat, MessageObject item, ArrayList<Integer> icons,
                                   ArrayList<CharSequence> labels,ArrayList<Integer> options) {
        if (!available(chat) || !ChatHistory.selectable(chat,item)) return;
        if (!explainable(item) && !ChatHistory.available(chat,true)) return;
        icons.add(R.drawable.msg_bot);
        labels.add(getString(R.string.HqAiTitle));
        options.add(MESSAGE);
    }

    static boolean explainable(MessageObject item) {
        return item.messageOwner.media instanceof org.telegram.tgnet.TLRPC.TL_messageMediaPhoto
            || !Selection.clean(item.messageOwner.message).isEmpty();
    }

    public static void open(ChatActivity chat,MessageObject item) {
        if (available(chat) && ChatHistory.selectable(chat,item)) new AssistantSheet(chat,item).show(Mode.MENU);
    }

    static void jump(BaseFragment host,long dialog,int id) {
        if (!ChatHistory.peer(host,dialog,host.getMessagesController().getChat(-dialog))) return;
        android.os.Bundle args=new android.os.Bundle();
        args.putLong(dialog>0?"user_id":"chat_id",Math.abs(dialog));
        if (id!=0) args.putInt("message_id",id);
        if (host.getMessagesController().checkCanOpenChat(args,host)) host.presentFragment(new ChatActivity(args));
    }

    public static void missed(BaseFragment host) {
        if (enabled()) MissedPicker.show(host);
    }

    enum Mode {
        MENU(R.string.HqAiTitle,0), SUMMARY(R.string.HqAiSummary,R.string.HqAiSummaryPrompt),
        TASKS(R.string.HqAiTasks,R.string.HqAiTasksPrompt), QUESTION(R.string.HqAiQuestion,R.string.HqAiQuestionPrompt),
        REPLY(R.string.HqAiReply,R.string.HqAiReplyPrompt), EXPLAIN(R.string.HqAiExplain,R.string.HqAiExplainPrompt),
        SCAM(R.string.HqAiScam,R.string.HqAiScamPrompt), CUSTOM(R.string.HqAiCommands,R.string.HqAiCommandPrompt);
        final int label,prompt;
        Mode(int label,int prompt) { this.label=label; this.prompt=prompt; }
    }
}
