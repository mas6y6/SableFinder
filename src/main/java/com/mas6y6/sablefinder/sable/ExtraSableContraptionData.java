package com.mas6y6.sablefinder.sable;

import io.netty.buffer.ByteBuf;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

import javax.annotation.Nullable;
import java.util.UUID;

public class ExtraSableContraptionData {

    // Simulated
    private final SimulatedData simulatedData;
    private final AeroClaimsData aeroClaimsData;

    private ExtraSableContraptionData(SimulatedData simulatedData, AeroClaimsData aeroClaimsData) {
        this.simulatedData = simulatedData;
        this.aeroClaimsData = aeroClaimsData;
    }

    public static final StreamCodec<ByteBuf, ExtraSableContraptionData> STREAM_CODEC = StreamCodec.of(
            (buf,packet) -> {
                SimulatedData.STREAM_CODEC.encode(buf, packet.simulatedData());
                AeroClaimsData.STREAM_CODEC.encode(buf, packet.aeroClaimsData());
            },
            (buf) -> create()
                        .withSimulatedData(SimulatedData.STREAM_CODEC.decode(buf))
                        .withAeroClaimsData(AeroClaimsData.STREAM_CODEC.decode(buf))
    );

    public static ExtraSableContraptionData create() {
        return new ExtraSableContraptionData(
                null,
                null
        );
    }

    public SimulatedData simulatedData() {
        return simulatedData;
    }

    public AeroClaimsData aeroClaimsData() {
        return aeroClaimsData;
    }

    public ExtraSableContraptionData withSimulatedData(SimulatedData simulatedData) {
        return new ExtraSableContraptionData(simulatedData, this.aeroClaimsData);
    }

    public ExtraSableContraptionData withAeroClaimsData(AeroClaimsData aeroClaimsData) {
        return new ExtraSableContraptionData(this.simulatedData, aeroClaimsData);
    }

    public record SimulatedData(boolean locked) {
        public static final StreamCodec<ByteBuf, SimulatedData> STREAM_CODEC = StreamCodec.of(
                (buf,packet) -> {
                    buf.writeBoolean(packet.locked());
                },
                (buf) -> new SimulatedData(buf.readBoolean())
        );


        public SimulatedData withLocked(boolean newLocked) {
            return new SimulatedData(newLocked);
        }
    }

    // NOTE: For some goddamn reason AeroClaims UUIDs can be null, so I am passing it as a String to prevent any runtime errors.

    public record AeroClaimsData(boolean claimed, boolean activated, int blocksMax, int blocksUsed, String ownerUUID, String username) {
        public static final StreamCodec<ByteBuf, AeroClaimsData> STREAM_CODEC = StreamCodec.of(
                (buf,packet) -> {
                    buf.writeBoolean(packet.claimed());
                    buf.writeBoolean(packet.activated());
                    ByteBufCodecs.INT.encode(buf, packet.blocksMax());
                    ByteBufCodecs.INT.encode(buf, packet.blocksUsed());
                    ByteBufCodecs.STRING_UTF8.encode(buf, packet.ownerUUID());
                    ByteBufCodecs.STRING_UTF8.encode(buf, packet.username());
                },
                (buf) -> new AeroClaimsData(buf.readBoolean(), buf.readBoolean(), ByteBufCodecs.INT.decode(buf), ByteBufCodecs.INT.decode(buf), ByteBufCodecs.STRING_UTF8.decode(buf), ByteBufCodecs.STRING_UTF8.decode(buf))
        );

        public AeroClaimsData withClaimed(boolean claimed) {
            return new AeroClaimsData(claimed, activated, blocksMax, blocksUsed, ownerUUID, username);
        }

        public AeroClaimsData withActivated(boolean activated) {
            return new AeroClaimsData(claimed, activated, blocksMax, blocksUsed, ownerUUID, username);
        }

        public AeroClaimsData withBlocksMax(int blocksMax) {
            return new AeroClaimsData(claimed, activated, blocksMax, blocksUsed, ownerUUID, username);
        }

        public AeroClaimsData withBlocksUsed(int blocksUsed) {
            return new AeroClaimsData(claimed, activated, blocksMax, blocksUsed, ownerUUID, username);
        }

        public AeroClaimsData withOwnerUUID(String ownerUUID) {
            return new AeroClaimsData(claimed, activated, blocksMax, blocksUsed, ownerUUID, username);
        }

        public AeroClaimsData withUsername(String username) {
            return new AeroClaimsData(claimed, activated, blocksMax, blocksUsed, ownerUUID, username);
        }
    }
}
