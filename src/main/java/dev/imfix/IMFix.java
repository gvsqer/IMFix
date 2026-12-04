package dev.imfix;

import io.netty.channel.*;
import java.lang.reflect.Field;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketUtils;
import net.minecraft.network.protocol.game.*;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.network.Connection;
import io.papermc.paper.configuration.GlobalConfiguration;
import org.bukkit.command.*;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.plugin.java.JavaPlugin;

public final class IMFix extends JavaPlugin implements Listener, CommandExecutor {
    private static final String HANDLER = "imfix_position";
    private static final String GUARD = "imfix_world_guard";
    private static final String DECODE_FRAME = "imfix_decode_frame";
    private static final String DECODE_ERRORS = "imfix_decode_errors";
    private final java.util.concurrent.atomic.AtomicLong decodeDropped = new java.util.concurrent.atomic.AtomicLong();
    private static final net.kyori.adventure.key.Key INIT_KEY = net.kyori.adventure.key.Key.key("imfix", "world_guard");
    private Field positionFlag;
    private Field packetCounter;
    private final Set<Channel> channels = ConcurrentHashMap.newKeySet();
    private volatile boolean active;
    private volatile boolean preventInvalidKicks;
    private final java.util.concurrent.atomic.AtomicLong dropped = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong prevented = new java.util.concurrent.atomic.AtomicLong();
    private static final Set<PlayerKickEvent.Cause> PACKET_CAUSES = EnumSet.of(
        PlayerKickEvent.Cause.INVALID_PLAYER_MOVEMENT, PlayerKickEvent.Cause.INVALID_VEHICLE_MOVEMENT,
        PlayerKickEvent.Cause.INVALID_ENTITY_ATTACKED, PlayerKickEvent.Cause.INVALID_PAYLOAD,
        PlayerKickEvent.Cause.INVALID_COOKIE, PlayerKickEvent.Cause.ILLEGAL_ACTION,
        PlayerKickEvent.Cause.ILLEGAL_CHARACTERS, PlayerKickEvent.Cause.SELF_INTERACTION,
        PlayerKickEvent.Cause.OUT_OF_ORDER_CHAT, PlayerKickEvent.Cause.UNSIGNED_CHAT,
        PlayerKickEvent.Cause.CHAT_VALIDATION_FAILED, PlayerKickEvent.Cause.TOO_MANY_PENDING_CHATS,
        PlayerKickEvent.Cause.INVALID_PUBLIC_KEY_SIGNATURE);
    private boolean enabled, multiple, debug, logBlocked;
    private Set<String> worlds = Set.of();
    private long bypassed, invalid, lastLog;

    @Override public void onEnable() {
        saveDefaultConfig();
        if (!getServer().getMinecraftVersion().equals("26.3")) {
            getLogger().severe("This build requires Minecraft/Paper 26.3.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        try {
            positionFlag = ServerGamePacketListenerImpl.class.getDeclaredField("receivedPositionThisTick");
            positionFlag.setAccessible(true);
            packetCounter = Connection.class.getDeclaredField("allPacketCounts");
            packetCounter.setAccessible(true);
        } catch (ReflectiveOperationException e) {
            getLogger().severe("Unsupported Paper: " + e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        loadSettings(); active = true;
        io.papermc.paper.network.ChannelInitializeListenerHolder.addListener(INIT_KEY, this::guard);
        Objects.requireNonNull(getCommand("imfix")).setExecutor(this);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getOnlinePlayers().forEach(this::inject);
    }
    private void loadSettings() {
        reloadConfig();
        preventInvalidKicks = getConfig().getBoolean("settings.prevent-invalid-packet-kicks", true);
        enabled = getConfig().getBoolean("settings.enabled", true);
        multiple = getConfig().getBoolean("settings.allow-multiple-position-packets", true);
        debug = getConfig().getBoolean("settings.debug", false);
        logBlocked = getConfig().getBoolean("settings.log-blocked-packets", true);
        worlds = Set.copyOf(getConfig().getStringList("settings.worlds"));
    }
    @EventHandler(priority = EventPriority.LOWEST) public void join(PlayerJoinEvent e) { inject(e.getPlayer()); }
    @EventHandler(priority = EventPriority.HIGHEST) public void preventPacketKick(PlayerKickEvent e) {
        if (active && enabled && preventInvalidKicks && PACKET_CAUSES.contains(e.getCause())) {
            e.setCancelled(true);
            prevented.incrementAndGet();
        }
    }
    private void inject(Player player) {
        Connection connection = ((CraftPlayer)player).getHandle().connection.connection;
        Channel ch = connection.channel;
        guard(ch);
        channels.add(ch);
        ch.closeFuture().addListener(f -> channels.remove(ch));
        ch.eventLoop().execute(() -> {
            if (!active || !ch.isOpen() || ch.pipeline().get(HANDLER) != null) return;
            ch.pipeline().addBefore("packet_handler", HANDLER, new ChannelInboundHandlerAdapter() {
                private boolean warned;
                @Override public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
                    if (active && enabled && preventInvalidKicks && invalidMovement(msg)) {
                        dropped.incrementAndGet();
                        return;
                    }
                    // Connection's fast path checks the exact class before walking its hierarchy.
                    // When global accounting is disabled, leave specifically limited packets intact.
                    if (msg instanceof ServerboundMovePlayerPacket && packetCounter.get(connection) == null
                            && GlobalConfiguration.get().packetLimiter.overrides.containsKey(msg.getClass())) {
                        if (!warned) {
                            warned = true;
                            getLogger().warning("Movement override with disabled global packet limiter: leaving packets unchanged to preserve Paper limits.");
                        }
                        super.channelRead(ctx, msg); return;
                    }
                    if (active && msg.getClass() == ServerboundMovePlayerPacket.Pos.class)
                        msg = new Position((ServerboundMovePlayerPacket.Pos)msg);
                    else if (active && msg.getClass() == ServerboundMovePlayerPacket.PosRot.class)
                        msg = new PositionRotation((ServerboundMovePlayerPacket.PosRot)msg);
                    super.channelRead(ctx, msg);
                }
            });
        });
    }
    static boolean invalidMovement(Object msg) {
        if (msg instanceof ServerboundMovePlayerPacket p) {
            return !validPosition(p.getX(0), p.getY(0), p.getZ(0))
                || !Float.isFinite(p.getYRot(0)) || !Float.isFinite(p.getXRot(0));
        }
        if (msg instanceof ServerboundMoveVehiclePacket p) {
            var target = p.movingTo();
            var pos = target.position();
            return !validPosition(pos.x, pos.y, pos.z)
                || !Float.isFinite(target.yRot()) || !Float.isFinite(target.xRot());
        }
        return false;
    }
    private static boolean validPosition(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
            && Math.abs(x) <= 3.0E7 && Math.abs(y) <= 2.0E7 && Math.abs(z) <= 3.0E7;
    }
    private void guard(Channel ch) {
        channels.add(ch);
        ch.closeFuture().addListener(f -> channels.remove(ch));
        ch.eventLoop().execute(() -> {
            if (!active || !ch.isOpen() || ch.pipeline().get(GUARD) != null) return;
            installRecovery(ch);
            if (ch.pipeline().get("decoder") != null) {
                DecodeGuard decode = new DecodeGuard(() -> active && enabled && preventInvalidKicks,
                    () -> decodeDropped.incrementAndGet());
                ch.pipeline().addBefore("decoder", DECODE_FRAME, decode);
                ch.pipeline().addBefore("packet_handler", DECODE_ERRORS, decode.exceptionHandler());
            }
            ch.pipeline().addBefore("packet_handler", GUARD, new ChannelDuplexHandler() {
                @Override public void userEventTriggered(ChannelHandlerContext ctx, Object event) throws Exception {
                    installRecovery(ctx.channel());
                    super.userEventTriggered(ctx, event);
                }
                private boolean ready;
                private ClientboundChangeDifficultyPacket pending;
                @Override public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
                    // Login creates the client's levelData; difficulty must follow it.
                    if (msg instanceof ClientboundChangeDifficultyPacket difficulty && !ready) {
                        pending = difficulty;
                        promise.trySuccess();
                        return;
                    }
                    super.write(ctx, msg, promise);
                    if (msg instanceof ClientboundLoginPacket) {
                        ready = true;
                        if (pending != null) { ctx.write(pending); pending = null; }
                    } else if (msg instanceof ClientboundStartConfigurationPacket) {
                        ready = false;
                        pending = null;
                    }
                }
            });
        });
    }
    private void installRecovery(Channel ch) {
        try {
            var splitter = ch.pipeline().get("splitter");
            if (splitter instanceof net.minecraft.network.Varint21FrameDecoder && !(splitter instanceof RecoveringFrameDecoder)) {
                Field monitor = net.minecraft.network.Varint21FrameDecoder.class.getDeclaredField("monitor");
                monitor.setAccessible(true);
                ch.pipeline().replace("splitter", "splitter", new RecoveringFrameDecoder(
                    (net.minecraft.network.BandwidthDebugMonitor) monitor.get(splitter),
                    () -> active && enabled && preventInvalidKicks, () -> decodeDropped.incrementAndGet()));
            }
            var compression = ch.pipeline().get("decompress");
            if (compression instanceof net.minecraft.network.CompressionDecoder && !(compression instanceof RecoveringCompressionDecoder)) {
                Field threshold = net.minecraft.network.CompressionDecoder.class.getDeclaredField("threshold");
                Field validate = net.minecraft.network.CompressionDecoder.class.getDeclaredField("validateDecompressed");
                threshold.setAccessible(true); validate.setAccessible(true);
                // Paper shares this native compressor with the outbound encoder.
                // Replacing the inbound handler must not dispose that shared object.
                Field compressor = net.minecraft.network.CompressionDecoder.class.getDeclaredField("compressor");
                Field inflater = net.minecraft.network.CompressionDecoder.class.getDeclaredField("inflater");
                compressor.setAccessible(true); inflater.setAccessible(true);
                if (compressor.get(compression) != null) {
                    compressor.set(compression, null);
                    inflater.set(compression, new java.util.zip.Inflater());
                }
                ch.pipeline().replace("decompress", "decompress", new RecoveringCompressionDecoder(
                    threshold.getInt(compression), validate.getBoolean(compression),
                    () -> active && enabled && preventInvalidKicks, () -> decodeDropped.incrementAndGet()));
            }
        } catch (ReflectiveOperationException ex) {
            getLogger().severe("Cannot install decoder recovery: " + ex);
        }
    }
    @Override public void onDisable() {
        active = false;
        io.papermc.paper.network.ChannelInitializeListenerHolder.removeListener(INIT_KEY);
        for (Channel ch : channels) ch.eventLoop().execute(() -> {
            if (ch.pipeline().get(DECODE_FRAME) != null) ch.pipeline().remove(DECODE_FRAME);
            if (ch.pipeline().get(DECODE_ERRORS) != null) ch.pipeline().remove(DECODE_ERRORS);
            if (ch.pipeline().get(GUARD) != null) ch.pipeline().remove(GUARD);
            if (ch.pipeline().get(HANDLER) != null) ch.pipeline().remove(HANDLER);
        });
        channels.clear();
    }
    private boolean prepare(ServerboundMovePlayerPacket packet, ServerGamePacketListener listener) {
        if (!(listener instanceof ServerGamePacketListenerImpl impl)) return true;
        PacketUtils.ensureRunningOnSameThread(packet, listener, impl.player.level());
        if (!active || !enabled || !multiple || !worlds.contains(impl.player.getBukkitEntity().getWorld().getName())) return true;
        if (!Double.isFinite(packet.getX(0)) || !Double.isFinite(packet.getY(0)) || !Double.isFinite(packet.getZ(0))
                || !Float.isFinite(packet.getYRot(0)) || !Float.isFinite(packet.getXRot(0))) {
            invalid++;
            long now = System.currentTimeMillis();
            if (logBlocked && now - lastLog >= 5000) {
                lastLog = now;
                getLogger().warning("Rejected non-finite movement; total=" + invalid);
            }
            if (!preventInvalidKicks) impl.disconnect(Component.translatable("multiplayer.disconnect.invalid_player_movement"), PlayerKickEvent.Cause.INVALID_PLAYER_MOVEMENT);
            return false;
        }
        try {
            if (positionFlag.getBoolean(impl)) {
                positionFlag.setBoolean(impl, false); bypassed++;
                if (debug && bypassed % 1000 == 1) getLogger().info("Allowed repeated positions=" + bypassed);
            }
        } catch (IllegalAccessException e) { throw new IllegalStateException("IMFix field access failed", e); }
        return true;
    }
    private final class Position extends ServerboundMovePlayerPacket.Pos {
        Position(ServerboundMovePlayerPacket p) { super(p.getX(0), p.getY(0), p.getZ(0), p.isOnGround(), p.horizontalCollision()); }
        @Override public void handle(ServerGamePacketListener listener) { if (prepare(this, listener)) super.handle(listener); }
    }
    private final class PositionRotation extends ServerboundMovePlayerPacket.PosRot {
        PositionRotation(ServerboundMovePlayerPacket p) { super(p.getX(0), p.getY(0), p.getZ(0), p.getYRot(0), p.getXRot(0), p.isOnGround(), p.horizontalCollision()); }
        @Override public void handle(ServerGamePacketListener listener) { if (prepare(this, listener)) super.handle(listener); }
    }
    @Override public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!sender.hasPermission("imfix.admin")) { sender.sendMessage("No permission: imfix.admin"); return true; }
        String sub = args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "reload" -> { loadSettings(); sender.sendMessage("IMFix configuration reloaded."); }
            case "debug" -> { debug = !debug; getConfig().set("settings.debug", debug); saveConfig(); sender.sendMessage("IMFix debug=" + debug); }
            case "status" -> sender.sendMessage("IMFix: enabled=" + enabled + ", multiple=" + multiple + ", debug=" + debug + ", worlds=" + worlds + ", connections=" + channels.size() + ", repeated=" + bypassed + ", invalid=" + invalid + ", dropped=" + dropped.get() + ", preventedKicks=" + prevented.get() + ", decodeDropped=" + decodeDropped.get());
            default -> sender.sendMessage("/imfix reload|status|debug");
        }
        return true;
    }
}
