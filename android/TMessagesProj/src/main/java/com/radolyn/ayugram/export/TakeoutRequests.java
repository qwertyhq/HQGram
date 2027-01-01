/*

 This is the source code of exteraGram for Android.

 We do not and cannot prevent the use of our code,
 but be respectful and credit the original author.

 Copyright @exteraGram, 2022-2026

 Licensed under the GNU GPL v. 3 or later, with the additional terms
 in ADDITIONAL_TERMS.md at the root of the repository.

*/

package com.radolyn.ayugram.export;

import org.telegram.tgnet.InputSerializedData;
import org.telegram.tgnet.OutputSerializedData;
import org.telegram.tgnet.TLMethod;
import org.telegram.tgnet.TLObject;
import org.telegram.tgnet.TLParseException;

public final class TakeoutRequests {

    private TakeoutRequests() {
    }

    public static class TL_account_takeout extends TLObject {
        public static final int constructor = 0x4dba4501;

        public long id;

        public static TL_account_takeout TLdeserialize(InputSerializedData stream, int constructor, boolean exception) {
            if (constructor != TL_account_takeout.constructor) {
                TLParseException.doThrowOrLog(stream, "account.Takeout", constructor, exception);
                return null;
            }
            TL_account_takeout result = new TL_account_takeout();
            result.readParams(stream, exception);
            return result;
        }

        @Override
        public void readParams(InputSerializedData stream, boolean exception) {
            id = stream.readInt64(exception);
        }

        @Override
        public void serializeToStream(OutputSerializedData stream) {
            stream.writeInt32(constructor);
            stream.writeInt64(id);
        }
    }

    public static class TL_account_initTakeoutSession extends TLMethod<TL_account_takeout> {
        public static final int constructor = 0x8ef3eab0;

        public int flags;
        public boolean contacts;
        public boolean message_users;
        public boolean message_chats;
        public boolean message_megagroups;
        public boolean message_channels;
        public boolean files;
        public long file_max_size;

        @Override
        public String getName() {
            return "account.initTakeoutSession";
        }

        @Override
        public TL_account_takeout deserializeResponseT(InputSerializedData stream, int constructor, boolean exception) {
            return TL_account_takeout.TLdeserialize(stream, constructor, exception);
        }

        @Override
        public void serializeToStream(OutputSerializedData stream) {
            stream.writeInt32(constructor);
            flags = contacts ? (flags | 1) : (flags & ~1);
            flags = message_users ? (flags | 2) : (flags & ~2);
            flags = message_chats ? (flags | 4) : (flags & ~4);
            flags = message_megagroups ? (flags | 8) : (flags & ~8);
            flags = message_channels ? (flags | 16) : (flags & ~16);
            flags = files ? (flags | 32) : (flags & ~32);
            stream.writeInt32(flags);
            if ((flags & 32) != 0) {
                stream.writeInt64(file_max_size);
            }
        }
    }
}
