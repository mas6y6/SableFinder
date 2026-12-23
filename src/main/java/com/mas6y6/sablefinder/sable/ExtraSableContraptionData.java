package com.mas6y6.sablefinder.sable;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.StreamCodec;

import javax.annotation.Nullable;

public class ExtraSableContraptionData {

    // Simulated
    private final SimulatedData simulatedData;

    private ExtraSableContraptionData(SimulatedData simulatedData) {
        this.simulatedData = simulatedData;
    }

    public static final StreamCodec<ByteBuf, ExtraSableContraptionData> STREAM_CODEC = StreamCodec.of(
            (buf,packet) -> {
                SimulatedData.STREAM_CODEC.encode(buf, packet.simulatedData());
            },
            (buf) -> create()
                        .withSimulatedData(SimulatedData.STREAM_CODEC.decode(buf))
    );

    public static ExtraSableContraptionData create() {
        return new ExtraSableContraptionData(
                null
        );
    }

    public SimulatedData simulatedData() {
        return simulatedData;
    }

    public ExtraSableContraptionData withSimulatedData(SimulatedData simulatedData) {
        return new ExtraSableContraptionData(simulatedData);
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
}
