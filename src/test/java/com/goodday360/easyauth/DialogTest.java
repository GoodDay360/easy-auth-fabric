package com.goodday360.easyauth;

import static org.junit.jupiter.api.Assertions.*;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.dialog.Dialog;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.NoticeDialog;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class DialogTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void everyDialogEncodesAndDecodes() {
        String[] ids = {
                Dialogs.REGISTER, Dialogs.REGISTER_FREE, Dialogs.LOGIN, Dialogs.RESET,
                Dialogs.ERR_MISMATCH, Dialogs.ERR_MISMATCH_FREE, Dialogs.ERR_INVALID,
                Dialogs.ERR_INVALID_FREE, Dialogs.ERR_WRONG, Dialogs.ERR_WRONG_FREE,
                Dialogs.ERR_WRONG_CURRENT, Dialogs.ERR_WRONG_CURRENT_FREE,
                Dialogs.ERR_LOCKED, Dialogs.ERR_LOCKED_FREE, Dialogs.ERR_STORAGE,
                Dialogs.ERR_STORAGE_FREE, Dialogs.ERR_ALREADY, Dialogs.ERR_ALREADY_FREE
        };
        for (String id : ids) {
            Dialog dialog = Dialogs.create(id);
            ByteBuf raw = Unpooled.buffer();
            FriendlyByteBuf buf = new FriendlyByteBuf(raw);
            Dialog.CONTEXT_FREE_STREAM_CODEC.encode(buf, dialog);
            Dialog decoded = Dialog.CONTEXT_FREE_STREAM_CODEC.decode(buf);
            assertEquals(dialog, decoded, id);
            assertEquals(Dialogs.TITLE, decoded.common().title().getString(), id);
            assertEquals(dialog.getClass(), decoded.getClass(), id);
            if (id.equals(Dialogs.REGISTER)) {
                MultiActionDialog form = (MultiActionDialog) decoded;
                assertEquals(2, form.actions().size());
                assertEquals(1, form.columns());
                assertFalse(form.common().canCloseWithEscape());
                assertEquals(2, form.common().inputs().size());
            }
            if (id.equals(Dialogs.LOGIN)) {
                MultiActionDialog form = (MultiActionDialog) decoded;
                assertEquals(1, form.common().inputs().size());
                assertEquals("pin", form.common().inputs().get(0).key());
            }
            if (id.equals(Dialogs.ERR_WRONG)) {
                NoticeDialog notice = (NoticeDialog) decoded;
                assertFalse(notice.common().canCloseWithEscape());
            }
            buf.release();
        }
    }
}
