package com.goodday360.easyauth;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.dialog.ActionButton;
import net.minecraft.server.dialog.CommonButtonData;
import net.minecraft.server.dialog.CommonDialogData;
import net.minecraft.server.dialog.Dialog;
import net.minecraft.server.dialog.DialogAction;
import net.minecraft.server.dialog.Input;
import net.minecraft.server.dialog.MultiActionDialog;
import net.minecraft.server.dialog.NoticeDialog;
import net.minecraft.server.dialog.action.Action;
import net.minecraft.server.dialog.action.CustomAll;
import net.minecraft.server.dialog.body.DialogBody;
import net.minecraft.server.dialog.body.PlainMessage;
import net.minecraft.server.dialog.input.TextInput;

/** Builds the vanilla dialogs directly, so the mod needs no data pack. */
public final class Dialogs {
    public static final String MOD_ID = "easy_auth";
    public static final String TITLE = "Secure Account Connection";

    public static final String REGISTER = "easy_auth:register";
    public static final String REGISTER_FREE = "easy_auth:register_free";
    public static final String LOGIN = "easy_auth:login";
    public static final String RESET = "easy_auth:reset";

    public static final String REGISTER_ACTION = "easy_auth:register";
    public static final String LOGIN_ACTION = "easy_auth:login";
    public static final String RESET_ACTION = "easy_auth:reset";
    public static final String RETRY = "easy_auth:retry";
    public static final String CANCEL = "easy_auth:cancel";
    public static final String DISCONNECT = "easy_auth:disconnect";

    public static final String ERR_MISMATCH = "easy_auth:error_mismatch";
    public static final String ERR_MISMATCH_FREE = "easy_auth:error_mismatch_free";
    public static final String ERR_INVALID = "easy_auth:error_invalid";
    public static final String ERR_INVALID_FREE = "easy_auth:error_invalid_free";
    public static final String ERR_WRONG = "easy_auth:error_wrong";
    public static final String ERR_WRONG_FREE = "easy_auth:error_wrong_free";
    public static final String ERR_WRONG_CURRENT = "easy_auth:error_wrong_current";
    public static final String ERR_WRONG_CURRENT_FREE = "easy_auth:error_wrong_current_free";
    public static final String ERR_LOCKED = "easy_auth:error_locked";
    public static final String ERR_LOCKED_FREE = "easy_auth:error_locked_free";
    public static final String ERR_STORAGE = "easy_auth:error_storage";
    public static final String ERR_STORAGE_FREE = "easy_auth:error_storage_free";
    public static final String ERR_ALREADY = "easy_auth:error_already";
    public static final String ERR_ALREADY_FREE = "easy_auth:error_already_free";

    private static final String BODY_MISMATCH = "The two PINs do not match.";
    private static final String BODY_INVALID = "The PIN must be 6 to 16 characters, using only ASCII characters.";
    private static final String BODY_WRONG = "That PIN is incorrect.";
    private static final String BODY_WRONG_CURRENT = "The current PIN is incorrect.";
    private static final String BODY_LOCKED = "Too many attempts. Try again in a minute.";
    private static final String BODY_STORAGE = "Account storage is unavailable. Try again, or contact an administrator.";
    private static final String BODY_ALREADY = "This account is already registered. Enter its PIN.";

    private static final String[][] ERRORS = {
            {ERR_MISMATCH, ERR_MISMATCH_FREE, BODY_MISMATCH},
            {ERR_INVALID, ERR_INVALID_FREE, BODY_INVALID},
            {ERR_WRONG, ERR_WRONG_FREE, BODY_WRONG},
            {ERR_WRONG_CURRENT, ERR_WRONG_CURRENT_FREE, BODY_WRONG_CURRENT},
            {ERR_LOCKED, ERR_LOCKED_FREE, BODY_LOCKED},
            {ERR_STORAGE, ERR_STORAGE_FREE, BODY_STORAGE},
            {ERR_ALREADY, ERR_ALREADY_FREE, BODY_ALREADY},
    };

    private Dialogs() {}

    public static String free(String base) {
        for (String[] entry : ERRORS) {
            if (entry[0].equals(base)) {
                return entry[1];
            }
        }
        return ERR_STORAGE_FREE;
    }

    private record Button(String label, String actionId) {}

    private record InputSpec(String key, String label) {}

    public static Dialog create(String id) {
        return switch (id) {
            case REGISTER -> form(
                    "Create a PIN to secure your account. Use 6 to 16 ASCII characters.",
                    List.of(new Button("Register", REGISTER_ACTION), new Button("Disconnect", DISCONNECT)),
                    List.of(new InputSpec("new_pin", "Create new PIN"), new InputSpec("confirm_pin", "Confirm new PIN")),
                    false,
                    1);
            case REGISTER_FREE -> form(
                    "Choose a PIN for your account. Use 6 to 16 ASCII characters.",
                    List.of(new Button("Register", REGISTER_ACTION)),
                    List.of(new InputSpec("new_pin", "Create new PIN"), new InputSpec("confirm_pin", "Confirm new PIN")),
                    true,
                    1);
            case LOGIN -> form(
                    "Enter your PIN to continue.",
                    List.of(new Button("Login", LOGIN_ACTION), new Button("Disconnect", DISCONNECT)),
                    List.of(new InputSpec("pin", "PIN")),
                    false,
                    1);
            case RESET -> form(
                    "Enter your current PIN, then choose a new one.",
                    List.of(new Button("Cancel", CANCEL), new Button("Change PIN", RESET_ACTION)),
                    List.of(
                            new InputSpec("current_pin", "Current PIN"),
                            new InputSpec("new_pin", "Create new PIN"),
                            new InputSpec("confirm_pin", "Confirm new PIN")),
                    true,
                    2);
            default -> {
                for (String[] entry : ERRORS) {
                    if (entry[0].equals(id)) {
                        yield error(entry[2], false);
                    }
                    if (entry[1].equals(id)) {
                        yield error(entry[2], true);
                    }
                }
                yield error(BODY_STORAGE, false);
            }
        };
    }

    private static Dialog form(String body, List<Button> buttons, List<InputSpec> inputSpecs, boolean canClose, int columns) {
        List<Input> inputs = new ArrayList<>();
        for (InputSpec spec : inputSpecs) {
            inputs.add(new Input(spec.key(), new TextInput(
                    220,
                    Component.literal(spec.label()),
                    true,
                    "",
                    16,
                    Optional.empty())));
        }
        List<ActionButton> actions = new ArrayList<>();
        for (Button button : buttons) {
            actions.add(button(button.label(), button.actionId()));
        }
        CommonDialogData common = new CommonDialogData(
                Component.literal(TITLE),
                Optional.empty(),
                canClose,
                false,
                DialogAction.CLOSE,
                List.of(body(body)),
                inputs);
        return new MultiActionDialog(common, actions, Optional.empty(), Math.max(1, Math.min(columns, 2)));
    }

    private static Dialog error(String body, boolean canClose) {
        CommonDialogData common = new CommonDialogData(
                Component.literal(TITLE),
                Optional.empty(),
                canClose,
                false,
                DialogAction.CLOSE,
                List.of(body(body)),
                List.of());
        return new NoticeDialog(common, button("Try again", RETRY));
    }

    private static DialogBody body(String text) {
        return new PlainMessage(Component.literal(text), PlainMessage.DEFAULT_WIDTH);
    }

    private static ActionButton button(String label, String actionId) {
        Action action = new CustomAll(Identifier.parse(actionId), Optional.empty());
        return new ActionButton(
                new CommonButtonData(Component.literal(label), CommonButtonData.DEFAULT_WIDTH),
                Optional.of(action));
    }
}
