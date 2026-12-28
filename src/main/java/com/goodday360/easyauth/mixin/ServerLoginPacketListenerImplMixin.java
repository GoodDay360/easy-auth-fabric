package com.goodday360.easyauth.mixin;

import java.lang.reflect.Method;
import java.util.UUID;

import com.goodday360.easyauth.AuthManager;
import com.goodday360.easyauth.LoginStateBridge;
import com.goodday360.easyauth.PremiumLookup;
import com.mojang.authlib.GameProfile;
import net.minecraft.SharedConstants;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.login.ClientboundKeyPacket;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import net.minecraft.util.StringUtil;
import net.minecraft.util.crypto.SessionCommonInfo;
import net.minecraft.util.crypto.SessionKeyExchange;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerLoginPacketListenerImpl.class)
public abstract class ServerLoginPacketListenerImplMixin {
    @Shadow private String requestedUsername;
    @Shadow private MinecraftServer server;
    @Shadow private Connection connection;
    @Shadow private SessionKeyExchange sessionKeyExchange;
    @Unique private boolean easyauth$premiumAuth;
    @Unique private boolean easyauth$lookupPending;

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
        boolean premium = easyauth$premiumAuth
                || (profile.properties() != null && profile.properties().containsKey("textures"));
        if (premium) {
            AuthManager.markPremium(offline);
        }
        if (offline.equals(profile.id())) {
            return profile;
        }
        return new GameProfile(offline, profile.name(), profile.properties());
    }

    @Inject(method = "handleHello", at = @At("HEAD"), cancellable = true)
    private void easyauth$handleHello(ServerboundHelloPacket packet, CallbackInfo ci) {
        if (server == null || connection == null) {
            return;
        }
        if (server.isSingleplayer() || connection.isMemoryConnection()) {
            return;
        }
        // Online-mode servers already authenticate every player through vanilla; the UUID rewrite
        // above still makes their identity match an offline-mode world.
        if (server.usesAuthentication()) {
            easyauth$premiumAuth = true;
            return;
        }
        if (!LoginStateBridge.isHello(this)) {
            return;
        }
        String name = packet.name();
        if (!StringUtil.isValidPlayerName(name)) {
            return; // Let vanilla reject it.
        }
        if (easyauth$lookupPending) {
            ci.cancel();
            return;
        }
        easyauth$lookupPending = true;
        requestedUsername = name;
        UUID clientProfileId = packet.profileId();
        PremiumLookup.lookupAsync(name, clientProfileId, premium -> {
            server.executeIfPossible(() -> {
                easyauth$lookupPending = false;
                if (!connection.isConnected() || !LoginStateBridge.isHello(this)) {
                    return;
                }
                if (premium) {
                    easyauth$premiumAuth = true;
                    int protocolVersion = SharedConstants.getCurrentVersion().protocolVersion();
                    SessionKeyExchange exchange = server.connectionPeerFactory().createServerSide(
                            connection.channelId(), "server", protocolVersion, true);
                    sessionKeyExchange = exchange;
                    LoginStateBridge.setState(this, "KEY");
                    SessionCommonInfo common = exchange.commonInfo();
                    connection.send(new ClientboundKeyPacket(
                            common.salt(),
                            "server",
                            exchange.publicKey(),
                            common.authenticationRequested()));
                } else {
                    easyauth$premiumAuth = false;
                    easyauth$startOfflineClientVerification(UUIDUtil.createOfflineProfile(name));
                }
            });
        });
        ci.cancel();
    }

    @Unique
    private void easyauth$startOfflineClientVerification(GameProfile profile) {
        try {
            Method method = ServerLoginPacketListenerImpl.class
                    .getDeclaredMethod("startOfflineClientVerification", GameProfile.class);
            method.setAccessible(true);
            method.invoke(this, profile);
        } catch (Exception e) {
            throw new IllegalStateException("Could not start offline login verification", e);
        }
    }
}
