package com.radolyn.ayugram.ai;

import java.util.List;

/** What the owner allowed to read from the News tab: the tab itself and, as one more decision, its private channels. */
final class NewsAccess {
    private final Account account;
    private final long owner;
    private final Conversation chat;
    NewsAccess(Account account,long owner,Conversation chat) {
        this.account=account;
        this.owner=owner;
        this.chat=chat;
    }

    String tabKey() { return "news_"+owner; }
    private String closedKey() { return "news_closed_"+owner; }
    private boolean yes(String key) { return "yes".equals(account.get(key)); }

    /** The tab is one source with one question. General access or all public channels replace it. */
    boolean tab() { return chat.news || account.fullAccess(owner) || yes(tabKey()) || yes("channels_"+owner); }

    /** The answer about private channels given for good. Null means there is none. */
    Boolean remembered() { return account.get(closedKey()).isEmpty()?null:yes(closedKey()); }

    /** The answer that works in this conversation. Null means the owner was not asked yet. */
    Boolean closed() { return account.fullAccess(owner)?Boolean.TRUE:chat.newsClosed!=null?chat.newsClosed:remembered(); }

    /** The question about the tab also offers its private channels, unless that is decided for good. */
    boolean both() { return !account.fullAccess(owner) && remembered()==null; }

    /** @param open the channel has a public address
     *  @param single it is allowed on its own, as any other chat */
    boolean reads(boolean open,boolean single) { return single || tab() && (open || Boolean.TRUE.equals(closed())); }

    /** An answer about the tab, about its private channels or about both. Null leaves that part as it is. */
    void allow(Boolean tab,Boolean closed,boolean remember) throws Http.Failure {
        if (Boolean.TRUE.equals(tab)) {
            if (remember) account.set(tabKey(),"yes"); else chat.news=true;
        }
        if (closed==null) return;
        if (remember) account.set(closedKey(),closed?"yes":"no");
        chat.newsClosed=remember?null:closed;
    }

    /** The switch in the permissions. Off means that every conversation asks again. */
    void closed(boolean on,List<Conversation> history) throws Http.Failure {
        account.set(closedKey(),on?"yes":null);
        for (Conversation c:history) c.newsClosed=null;
    }
}
