package dev.imfix;

import io.netty.buffer.ByteBuf;
import io.netty.channel.*;
import io.netty.handler.codec.DecoderException;
import java.util.function.BooleanSupplier;

/** Keeps malformed packet bodies from leaving unread bytes in the decoder. */
final class DecodeGuard extends ChannelInboundHandlerAdapter {
    private final BooleanSupplier enabled;
    private final Runnable dropped;
    private ByteBuf frame;
    private final Runnable recover;

    DecodeGuard(BooleanSupplier enabled, Runnable dropped) {
        this(enabled, dropped, () -> {});
    }
    DecodeGuard(BooleanSupplier enabled, Runnable dropped, Runnable recover) {
        this.enabled = enabled;
        this.dropped = dropped;
        this.recover = recover;
    }

    @Override public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        if (!(msg instanceof ByteBuf buffer)) { super.channelRead(ctx, msg); return; }
        frame = buffer.retain();
        try { ctx.fireChannelRead(msg); }
        finally { frame = null; buffer.release(); }
    }

    ChannelInboundHandlerAdapter exceptionHandler() {
        return new ChannelInboundHandlerAdapter() {
            @Override public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
                if (enabled.getAsBoolean() && frame != null && cause instanceof DecoderException) {
                    frame.skipBytes(frame.readableBytes());
                    recover.run();
                    dropped.run();
                    return;
                }
                ctx.fireExceptionCaught(cause);
            }
        };
    }
}
