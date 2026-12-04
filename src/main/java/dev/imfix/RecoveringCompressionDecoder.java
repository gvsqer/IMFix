package dev.imfix;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.DecoderException;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.zip.Inflater;
import net.minecraft.network.CompressionDecoder;
import net.minecraft.network.VarInt;

final class RecoveringCompressionDecoder extends CompressionDecoder {
    private final BooleanSupplier enabled;
    private final Runnable dropped;
    private int threshold;
    private boolean validate;
    RecoveringCompressionDecoder(int threshold, boolean validate, BooleanSupplier enabled, Runnable dropped) {
        super(threshold, validate);
        this.threshold = threshold; this.validate = validate;
        this.enabled = enabled; this.dropped = dropped;
    }
    @Override public void setThreshold(com.velocitypowered.natives.compression.VelocityCompressor compressor, int threshold, boolean validate) {
        // This decoder uses a fresh Java inflater for each independent frame.
        this.threshold = threshold; this.validate = validate;
    }
    @Override protected void decode(ChannelHandlerContext ctx, ByteBuf in, List<Object> out) throws Exception {
        try {
            int size = VarInt.read(in);
            if (size == 0) { out.add(in.readRetainedSlice(in.readableBytes())); return; }
            if (size < 0 || size > 8388608 || (validate && size < threshold))
                throw new DecoderException("Invalid uncompressed packet length");
            byte[] compressed = new byte[in.readableBytes()]; in.readBytes(compressed);
            byte[] data = new byte[size];
            Inflater inflater = new Inflater();
            try {
                inflater.setInput(compressed);
                int offset = 0;
                while (offset < size) {
                    int count = inflater.inflate(data, offset, size - offset);
                    if (count == 0) break;
                    offset += count;
                }
                if (offset != size || !inflater.finished() || inflater.getRemaining() != 0)
                    throw new DecoderException("Invalid compressed packet body");
            } finally { inflater.end(); }
            out.add(io.netty.buffer.Unpooled.wrappedBuffer(data));
        } catch (Exception ex) {
            if (!enabled.getAsBoolean()) throw ex;
            in.skipBytes(in.readableBytes()); dropped.run();
        }
    }
}
