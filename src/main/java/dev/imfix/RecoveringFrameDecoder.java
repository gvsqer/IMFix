package dev.imfix;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import java.util.List;
import java.util.function.BooleanSupplier;
import net.minecraft.network.Varint21FrameDecoder;
import net.minecraft.network.BandwidthDebugMonitor;

final class RecoveringFrameDecoder extends Varint21FrameDecoder {
    private final BooleanSupplier enabled;
    private final Runnable dropped;
    RecoveringFrameDecoder(BandwidthDebugMonitor monitor, BooleanSupplier enabled, Runnable dropped) {
        super(monitor);
        this.enabled = enabled;
        this.dropped = dropped;
    }
    @Override protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) {
        try { super.decode(ctx, in, out); }
        catch (io.netty.handler.codec.DecoderException ex) {
            if (!enabled.getAsBoolean()) throw ex;
            // No trustworthy frame boundary remains in this chunk.
            in.skipBytes(in.readableBytes());
            dropped.run();
        }
    }
}
