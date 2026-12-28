package com.goodday360.easyauth.mixin;

import com.goodday360.easyauth.AuthManager;
import net.minecraft.network.Connection;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PlayerList.class)
public abstract class PlayerListMixin {
    @Inject(method = "placeNewPlayer", at = @At("TAIL"))
    private void easyauth$join(Connection connection, ServerPlayer player, CommonListenerCookie cookie, CallbackInfo ci) {
        AuthManager.onPlayerJoin(((PlayerList) (Object) this).getServer(), player);
    }

    @Inject(method = "remove", at = @At("HEAD"))
    private void easyauth$leave(ServerPlayer player, CallbackInfo ci) {
        AuthManager.onPlayerLogout(((PlayerList) (Object) this).getServer(), player);
    }

    @Inject(method = "tick", at = @At("TAIL"))
    private void easyauth$tick(CallbackInfo ci) {
        AuthManager.tick(((PlayerList) (Object) this).getServer());
    }
}
