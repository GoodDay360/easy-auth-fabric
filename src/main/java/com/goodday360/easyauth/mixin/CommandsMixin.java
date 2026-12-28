package com.goodday360.easyauth.mixin;

import com.goodday360.easyauth.AuthManager;
import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Commands.class)
public abstract class CommandsMixin {
    @Inject(method = "<init>", at = @At("RETURN"))
    private void easyauth$register(Commands.CommandSelection selection, CommandBuildContext context, CallbackInfo ci) {
        CommandDispatcher<CommandSourceStack> dispatcher = ((Commands) (Object) this).getDispatcher();
        dispatcher.register(Commands.literal("reset_pin").executes(ctx -> {
            AuthManager.resetCommand(ctx.getSource());
            return 1;
        }));
        dispatcher.register(Commands.literal("logout").executes(ctx -> {
            AuthManager.logoutCommand(ctx.getSource());
            return 1;
        }));
    }
}
