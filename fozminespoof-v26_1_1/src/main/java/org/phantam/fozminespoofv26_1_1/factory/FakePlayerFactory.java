package org.phantam.fozminespoofv26_1_1.factory;

import com.google.common.collect.ImmutableMultimap;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.authlib.properties.PropertyMap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.bukkit.Location;
import org.phantam.fozminespoofv26_1_1.network.FakeNetworkManager;
import org.phantam.fozminespoofv26_1_1.network.FakeServerGamePacketListenerImpl;

import java.util.UUID;

/**
 * Factory for creating initialized fake ServerPlayer instances in Minecraft 26.1.1.
 */
public final class FakePlayerFactory {

    private FakePlayerFactory() {
        throw new UnsupportedOperationException("Utility class cannot be instantiated");
    }

    public static ServerPlayer create(MinecraftServer server, ServerLevel level,
                                      String name, UUID uuid, Location loc) {
        return create(server, level, name, uuid, loc, null, null);
    }

    public static ServerPlayer create(MinecraftServer server, ServerLevel level,
                                      String name, UUID uuid, Location loc,
                                      String texture, String signature) {
        GameProfile profile;
        if (texture != null && !texture.isBlank()) {
            PropertyMap propertyMap = new PropertyMap(ImmutableMultimap.of("textures", new Property("textures", texture, signature)));
            profile = new GameProfile(uuid, name, propertyMap);
        } else {
            profile = new GameProfile(uuid, name);
        }

        ClientInformation clientInfo = ClientInformation.createDefault();
        ServerPlayer fakePlayer = new FakeServerPlayer(server, level, profile, clientInfo);

        FakeNetworkManager networkManager = new FakeNetworkManager();
        fakePlayer.connection = new FakeServerGamePacketListenerImpl(server, networkManager, fakePlayer);

        fakePlayer.setPos(loc.getX(), loc.getY(), loc.getZ());
        fakePlayer.setRot(loc.getYaw(), loc.getPitch());

        return fakePlayer;
    }
}
