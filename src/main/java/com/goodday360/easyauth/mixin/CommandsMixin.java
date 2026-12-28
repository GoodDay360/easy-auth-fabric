package com.goodday360.easyauth.mixin;

import java.util.function.Consumer;

import com.goodday360.easyauth.AuthManager;
import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(Commands.class)
public abstract class CommandsMixin {
    @ModifyVariable(method = "<init>", at = @At("HEAD"), argsOnly = true)
    private static Consumer<CommandDispatcher<CommandSourceStack>> easyauth$wrapCommandBuilder(
            Consumer<CommandDispatcher<CommandSourceStack>> original) {
        return dispatcher -> {
            original.accept(dispatcher);
            dispatcher.register(Commands.literal("reset_pin").executes(ctx -> {
                AuthManager.resetCommand(ctx.getSource());
                return 1;
            }));
            dispatcher.register(Commands.literal("logout").executes(ctx -> {
                AuthManager.logoutCommand(ctx.getSource());
                return 1;
            }));
        };
    }
}
