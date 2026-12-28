/* AyuGram local sponsored-message suppression, GNU GPL version 3 or later. */
package com.radolyn.ayugram.sponsored;

import com.radolyn.ayugram.AyuConfig;
import org.telegram.messenger.Utilities;
import org.telegram.tgnet.RequestDelegate;
import org.telegram.tgnet.RequestDelegateTimestamp;
import org.telegram.tgnet.TLObject;

public final class AyuSponsored {
    private AyuSponsored() {}

    public static boolean hidden(int account) { return AyuConfig.hideSponsored(account); }

    public static boolean intercept(int account, TLObject request, RequestDelegate done,
                                    RequestDelegateTimestamp timestampDone) {
        TLObject response = AyuSponsoredRequests.localResponse(hidden(account), request);
        if (response == null) return false;
        Utilities.stageQueue.postRunnable(() -> {
            if (done != null) done.run(response, null);
            else if (timestampDone != null) timestampDone.run(response, null, System.currentTimeMillis());
        });
        return true;
    }
}
