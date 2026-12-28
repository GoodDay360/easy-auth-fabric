package com.goodday360.easyauth.mixin;

import java.util.UUID;

import com.mojang.authlib.GameProfile;
import net.minecraft.core.UUIDUtil;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Makes every player use the offline username UUID so offline and online identities match. */
@Mixin(ServerLoginPacketListenerImpl.class)
public abstract class ServerLoginPacketListenerImplMixin {
    @ModifyVariable(method = "startOfflineClientVerification", at = @At("HEAD"), argsOnly = true)
    private GameProfile easyauth$forceOfflineUuidOffline(GameProfile profile) {
        return easyauth$forceOfflineUuid(profile);
    }

    @ModifyVariable(method = "applyConnectionEncryption", at = @At("HEAD"), argsOnly = true)
    private GameProfile easyauth$forceOfflineUuidOnline(GameProfile profile) {
        return easyauth$forceOfflineUuid(profile);
    }

    @Unique
    private GameProfile easyauth$forceOfflineUuid(GameProfile profile) {
        if (profile == null || profile.name() == null) {
            return profile;
        }
        UUID offline = UUIDUtil.createOfflinePlayerUUID(profile.name());
        if (offline.equals(profile.id())) {
            return profile;
        }
        return new GameProfile(offline, profile.name(), profile.properties());
    }
}
