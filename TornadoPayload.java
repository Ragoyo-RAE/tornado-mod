package com.tornado;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

public record TornadoPayload(int id, double x, double y, double z, int ef, float form, boolean alive)
        implements CustomPacketPayload {
    public static final Type<TornadoPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath("tornado", "sync"));
    public static final StreamCodec<RegistryFriendlyByteBuf, TornadoPayload> CODEC = StreamCodec.of(
            (b, p) -> {
                b.writeInt(p.id); b.writeDouble(p.x); b.writeDouble(p.y); b.writeDouble(p.z);
                b.writeInt(p.ef); b.writeFloat(p.form); b.writeBoolean(p.alive);
            },
            b -> new TornadoPayload(b.readInt(), b.readDouble(), b.readDouble(), b.readDouble(),
                    b.readInt(), b.readFloat(), b.readBoolean()));

    @Override
    public Type<? extends CustomPacketPayload> type() { return TYPE; }
}
