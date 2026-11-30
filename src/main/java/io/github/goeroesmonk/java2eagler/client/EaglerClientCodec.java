package io.github.goeroesmonk.java2eagler.client;

import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.goeroesmonk.java2eagler.EaglerConfig;
import io.github.goeroesmonk.java2eagler.EaglerProtocol;
import io.github.goeroesmonk.java2eagler.util.PacketUtil;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelInboundHandlerAdapter;
import net.raphimc.netminecraft.constants.MCPipeline;
import net.raphimc.netminecraft.packet.impl.status.C2SStatusPingRequestPacket;
import net.raphimc.netminecraft.packet.impl.status.S2CStatusPongResponsePacket;
import net.raphimc.viaproxy.proxy.session.ProxyConnection;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.haproxy.HAProxyMessage;
import io.netty.handler.codec.http.websocketx.BinaryWebSocketFrame;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketClientProtocolHandler;
import io.netty.util.ReferenceCountUtil;
import net.raphimc.viaproxy.util.logging.Logger;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Sits between the WebSocket handlers and ViaProxy's Minecraft pipeline on a proxy->Eaglercraft-server channel.
 * <ul>
 *     <li>Swallows the vanilla handshake + login start that ViaProxy sends and performs the Eaglercraft login instead.</li>
 *     <li>Once logged in, fakes a vanilla Login Success so ViaProxy switches to play state.</li>
 *     <li>In play state, converts between WebSocket binary frames and length-prefixed packets.</li>
 *     <li>For status pings, performs an Eaglercraft MOTD query and converts the answer to a vanilla status response.</li>
 * </ul>
 */
public class EaglerClientCodec extends ChannelDuplexHandler {

    public static final String NAME = "eagler-client-codec";

    private enum Mode {
        JAVA_HANDSHAKE, LOGIN, STATUS, PLAY, CLOSED
    }

    private final EaglerConfig config;
    private final URI url;

    private Mode mode = Mode.JAVA_HANDSHAKE;
    private boolean wsReady;
    private boolean eaglerLoginStarted;
    private boolean statusRequested;
    private boolean motdSent;
    private boolean statusDelivered;
    private boolean pongSent;
    private boolean inactiveDeferred;
    private String username;
    private ChannelHandlerContext ctx;

    public EaglerClientCodec(final EaglerConfig config, final URI url, final ProtocolVersion gameVersion) {
        this.config = config;
        this.url = url;
        this.gameVersion = gameVersion;
        this.gameProtocol = gameVersion.getVersion();
        // TeamSanitizer understands 1.8 packet ids only
        this.teamSanitizer = config.fixTeams() && this.gameProtocol == 47 ? new TeamSanitizer() : null;
    }

    private final TeamSanitizer teamSanitizer;
    private final ProtocolVersion gameVersion;
    private final int gameProtocol;
    private boolean dropLoginAck;

    @Override
    public void handlerAdded(final ChannelHandlerContext ctx) {
        this.ctx = ctx;
    }

    // ------------------------------------------------------------------ outbound (ViaProxy -> server)

    @Override
    public void write(final ChannelHandlerContext ctx, final Object msg, final ChannelPromise promise) {
        if (msg instanceof HAProxyMessage) {
            // not applicable to WebSocket backends
            ReferenceCountUtil.release(msg);
            promise.setSuccess();
            return;
        }
        if (!(msg instanceof ByteBuf buf)) {
            // e.g. the WebSocket upgrade request, which netty writes from the tail of the pipeline
            ctx.write(msg, promise);
            return;
        }

        try {
            if (this.mode == Mode.PLAY) {
                boolean wrote = false;
                while (buf.isReadable()) {
                    final int len = PacketUtil.readVarInt(buf);
                    final ByteBuf packet = buf.readSlice(len);
                    if (this.dropLoginAck) {
                        this.dropLoginAck = false;
                        if (len == 1 && packet.getByte(packet.readerIndex()) == 0x03) {
                            continue; // Login Acknowledged: the Eaglercraft server already left the login state
                        }
                    }
                    wrote = true;
                    ctx.write(new BinaryWebSocketFrame(packet.retain()), buf.isReadable() ? ctx.voidPromise() : promise);
                }
                if (!wrote) {
                    promise.setSuccess();
                }
                return;
            }

            while (buf.isReadable()) {
                final int len = PacketUtil.readVarInt(buf);
                final ByteBuf packet = buf.readSlice(len);
                this.handleOutboundPreLogin(packet);
            }
            promise.setSuccess();
        } catch (Throwable t) {
            promise.setFailure(t);
        } finally {
            buf.release();
        }
    }

    private void handleOutboundPreLogin(final ByteBuf packet) {
        final int id = PacketUtil.readVarInt(packet);
        switch (this.mode) {
            case JAVA_HANDSHAKE -> {
                if (id == 0x00) {
                    PacketUtil.readVarInt(packet); // protocol
                    PacketUtil.readString(packet); // address
                    packet.readUnsignedShort(); // port
                    final int next = PacketUtil.readVarInt(packet);
                    this.mode = next == 1 ? Mode.STATUS : Mode.LOGIN;
                }
            }
            case LOGIN -> {
                if (id == 0x00 && this.username == null) { // Login Start
                    this.username = PacketUtil.readString(packet);
                    this.tryStartEaglerLogin();
                }
                // anything else (plugin responses, ...) is not used by Eaglercraft
            }
            case STATUS -> {
                if (id == 0x00) { // Status Request
                    this.statusRequested = true;
                    this.trySendMotdRequest();
                } else if (id == 0x01) { // Ping Request -> answer locally
                    final long time = packet.readLong();
                    final ByteBuf pong = this.ctx.alloc().buffer();
                    PacketUtil.writeVarInt(pong, 0x01);
                    pong.writeLong(time);
                    this.fireInboundPacket(pong);
                    this.pongSent = true;
                    if (this.inactiveDeferred) {
                        this.inactiveDeferred = false;
                        this.ctx.fireChannelInactive();
                    }
                }
            }
            default -> {
            }
        }
    }

    // ------------------------------------------------------------------ events

    @Override
    public void channelInactive(final ChannelHandlerContext ctx) throws Exception {
        // Eaglercraft servers hang up right after answering the MOTD query. Keep the Java client's
        // status session alive a moment longer so its ping can still be answered locally.
        if (this.mode == Mode.STATUS && this.statusDelivered && !this.pongSent) {
            this.inactiveDeferred = true;
            ctx.executor().schedule(() -> {
                if (this.inactiveDeferred) {
                    this.inactiveDeferred = false;
                    ctx.fireChannelInactive();
                }
            }, 5, TimeUnit.SECONDS);
            return;
        }
        super.channelInactive(ctx);
    }

    @Override
    public void userEventTriggered(final ChannelHandlerContext ctx, final Object evt) throws Exception {
        if (evt == WebSocketClientProtocolHandler.ClientHandshakeStateEvent.HANDSHAKE_COMPLETE) {
            this.wsReady = true;
            this.tryStartEaglerLogin();
            this.trySendMotdRequest();
        } else if (evt == WebSocketClientProtocolHandler.ClientHandshakeStateEvent.HANDSHAKE_TIMEOUT) {
            this.fail("WebSocket handshake with " + this.url + " timed out");
        }
        super.userEventTriggered(ctx, evt);
    }

    private void tryStartEaglerLogin() {
        if (!this.wsReady || this.username == null || this.eaglerLoginStarted) {
            return;
        }
        this.eaglerLoginStarted = true;

        final ByteBuf buf = this.ctx.alloc().buffer();
        buf.writeByte(EaglerProtocol.CLIENT_VERSION);
        buf.writeByte(2); // handshake format v2+
        buf.writeShort(2); // supported eagler protocols
        buf.writeShort(2);
        buf.writeShort(3);
        buf.writeShort(1); // supported game protocols
        buf.writeShort(this.gameProtocol);
        PacketUtil.writeByteString(buf, EaglerProtocol.CLIENT_BRAND);
        PacketUtil.writeByteString(buf, EaglerProtocol.CLIENT_VERSION_STRING);
        buf.writeBoolean(!this.config.password().isEmpty());
        PacketUtil.writeByteString(buf, this.username);
        this.sendBinary(buf);
    }

    private void trySendMotdRequest() {
        if (!this.wsReady || !this.statusRequested || this.motdSent) {
            return;
        }
        this.motdSent = true;
        this.ctx.writeAndFlush(new TextWebSocketFrame("Accept: MOTD")).addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE);
    }

    // ------------------------------------------------------------------ inbound (server -> ViaProxy)

    @Override
    public void channelRead(final ChannelHandlerContext ctx, final Object msg) {
        try {
            if (msg instanceof BinaryWebSocketFrame frame) {
                final ByteBuf content = frame.content();
                if (this.mode == Mode.PLAY) {
                    List<ByteBuf> replacement = null;
                    if (this.teamSanitizer != null) {
                        try {
                            replacement = this.teamSanitizer.process(ctx.alloc(), content);
                        } catch (Throwable t) {
                            replacement = null; // unparsable -> forward as is
                        }
                    }
                    if (replacement == null) {
                        this.fireInboundPacket(content.retain());
                    } else {
                        for (ByteBuf packet : replacement) {
                            this.fireInboundPacket(packet);
                        }
                    }
                } else if (this.mode == Mode.LOGIN) {
                    this.handleEaglerLoginPacket(content);
                }
            } else if (msg instanceof TextWebSocketFrame frame) {
                if (this.mode == Mode.STATUS) {
                    this.handleMotd(frame.text());
                }
            }
        } catch (Throwable t) {
            Logger.LOGGER.error("Error while handling Eaglercraft packet", t);
            this.fail("Error while handling Eaglercraft packet: " + t);
        } finally {
            ReferenceCountUtil.release(msg);
        }
    }

    private void handleEaglerLoginPacket(final ByteBuf buf) {
        final int type = buf.readUnsignedByte();
        switch (type) {
            case EaglerProtocol.SERVER_VERSION -> {
                final int eaglerProtocol = buf.readUnsignedShort();
                final int gameProtocol = buf.readUnsignedShort();
                final String brand = PacketUtil.readByteString(buf);
                final String version = PacketUtil.readByteString(buf);
                final int authType = buf.readUnsignedByte();
                final int saltLength = buf.readUnsignedShort();
                buf.skipBytes(Math.min(saltLength, buf.readableBytes()));
                Logger.LOGGER.info("Eaglercraft server: " + brand + " " + version + " (eagler protocol " + eaglerProtocol + ", game protocol " + gameProtocol + ")");
                if (gameProtocol != this.gameProtocol) {
                    this.fail("This Eaglercraft server runs game protocol " + gameProtocol + ", not " + this.gameVersion.getName() + ". Pick the matching Eaglercraft version in ViaProxy.");
                    return;
                }

                final byte[] password;
                if (authType == 0) {
                    password = new byte[0];
                } else if (authType == 1 && !this.config.password().isEmpty()) { // plaintext
                    password = this.config.password().getBytes(StandardCharsets.UTF_8);
                } else if (this.config.password().isEmpty()) {
                    this.fail("This Eaglercraft server requires a password. Set 'password' in plugins/Java2Eagler/config.properties");
                    return;
                } else {
                    this.fail("This Eaglercraft server uses an unsupported password auth type (" + authType + ")");
                    return;
                }

                final ByteBuf out = this.ctx.alloc().buffer();
                out.writeByte(EaglerProtocol.CLIENT_REQUEST_LOGIN);
                PacketUtil.writeByteString(out, this.username);
                PacketUtil.writeByteString(out, "default");
                out.writeByte(Math.min(password.length, 255));
                out.writeBytes(password, 0, Math.min(password.length, 255));
                this.sendBinary(out);
            }
            case EaglerProtocol.SERVER_ALLOW_LOGIN -> {
                final String name = PacketUtil.readByteString(buf);
                final UUID uuid = new UUID(buf.readLong(), buf.readLong());

                // Skin (preset)
                final ByteBuf skin = this.ctx.alloc().buffer();
                skin.writeByte(EaglerProtocol.CLIENT_PROFILE_DATA);
                PacketUtil.writeByteString(skin, "skin_v1");
                skin.writeShort(5);
                skin.writeByte(1); // preset skin
                skin.writeInt(this.config.skinPreset());
                this.sendBinary(skin);

                final ByteBuf finish = this.ctx.alloc().buffer();
                finish.writeByte(EaglerProtocol.CLIENT_FINISH_LOGIN);
                this.sendBinary(finish);

                this.username = name;
                this.pendingUuid = uuid;
            }
            case EaglerProtocol.SERVER_FINISH_LOGIN -> {
                // Fake a vanilla Login Success so ViaProxy moves on (to play, or to configuration on 1.20.2+)
                final UUID uuid = this.pendingUuid != null ? this.pendingUuid : UUID.nameUUIDFromBytes(("OfflinePlayer:" + this.username).getBytes(StandardCharsets.UTF_8));
                final int p = this.gameProtocol;
                final ByteBuf success = this.ctx.alloc().buffer();
                PacketUtil.writeVarInt(success, 0x02);
                if (p >= 735) { // 1.16+: binary uuid
                    success.writeLong(uuid.getMostSignificantBits());
                    success.writeLong(uuid.getLeastSignificantBits());
                } else {
                    PacketUtil.writeString(success, uuid.toString());
                }
                PacketUtil.writeString(success, this.username);
                if (p >= 759) { // 1.19+: properties
                    PacketUtil.writeVarInt(success, 0);
                }
                if (p == 766 || p == 767) { // 1.20.5-1.21.1: strict error handling
                    success.writeBoolean(false);
                }
                this.mode = Mode.PLAY;
                this.dropLoginAck = p >= 764;
                this.fireInboundPacket(success);
            }
            case EaglerProtocol.SERVER_VERSION_MISMATCH -> this.fail("The Eaglercraft server does not support this client's protocol version");
            case EaglerProtocol.SERVER_DENY_LOGIN -> this.fail(PacketUtil.readEaglerMessage(buf));
            case EaglerProtocol.SERVER_ERROR -> {
                buf.readUnsignedByte(); // error code
                this.fail(PacketUtil.readEaglerMessage(buf));
            }
            default -> Logger.LOGGER.debug("Ignoring Eaglercraft handshake packet 0x" + Integer.toHexString(type));
        }
    }

    private UUID pendingUuid;

    private void handleMotd(final String text) {
        final JsonObject eagler = JsonParser.parseString(text).getAsJsonObject();
        final JsonObject data = eagler.has("data") && eagler.get("data").isJsonObject() ? eagler.getAsJsonObject("data") : new JsonObject();

        final StringBuilder description = new StringBuilder();
        if (data.has("motd") && data.get("motd").isJsonArray()) {
            for (JsonElement line : data.getAsJsonArray("motd")) {
                if (description.length() > 0) {
                    description.append('\n');
                }
                description.append(line.getAsString());
            }
        }

        final JsonObject version = new JsonObject();
        version.addProperty("name", "Eaglercraft " + this.gameVersion.getName());
        version.addProperty("protocol", this.gameProtocol);

        final JsonObject players = new JsonObject();
        players.addProperty("max", data.has("max") ? data.get("max").getAsInt() : 0);
        players.addProperty("online", data.has("online") ? data.get("online").getAsInt() : 0);
        if (data.has("players") && data.get("players").isJsonArray()) {
            final JsonArray sample = new JsonArray();
            for (JsonElement p : data.getAsJsonArray("players")) {
                final JsonObject entry = new JsonObject();
                entry.addProperty("name", p.getAsString());
                entry.addProperty("id", "00000000-0000-0000-0000-000000000000");
                sample.add(entry);
            }
            players.add("sample", sample);
        }

        final JsonObject response = new JsonObject();
        response.add("version", version);
        response.add("players", players);
        final JsonObject desc = new JsonObject();
        desc.addProperty("text", description.toString());
        response.add("description", desc);

        final ByteBuf packet = this.ctx.alloc().buffer();
        PacketUtil.writeVarInt(packet, 0x00);
        PacketUtil.writeString(packet, response.toString());
        this.statusDelivered = true;
        this.installClientPongHandler();
        this.fireInboundPacket(packet);
    }

    /**
     * Eaglercraft servers close the connection right after the MOTD, so ViaProxy would drop the client's
     * ping request. Answer it directly on the client side instead.
     */
    private void installClientPongHandler() {
        final ProxyConnection proxyConnection = ProxyConnection.fromChannel(this.ctx.channel());
        if (proxyConnection == null || proxyConnection.getC2P() == null) {
            return;
        }
        final Channel c2p = proxyConnection.getC2P();
        c2p.eventLoop().execute(() -> {
            if (c2p.pipeline().get(MCPipeline.HANDLER_HANDLER_NAME) == null || c2p.pipeline().get("eagler-status-pong") != null) {
                return;
            }
            c2p.pipeline().addBefore(MCPipeline.HANDLER_HANDLER_NAME, "eagler-status-pong", new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(final ChannelHandlerContext ctx, final Object msg) throws Exception {
                    if (msg instanceof C2SStatusPingRequestPacket ping) {
                        ctx.writeAndFlush(new S2CStatusPongResponsePacket(ping.startTime)).addListener(ChannelFutureListener.CLOSE);
                        return;
                    }
                    super.channelRead(ctx, msg);
                }
            });
        });
    }

    // ------------------------------------------------------------------ helpers

    private void sendBinary(final ByteBuf buf) {
        this.ctx.writeAndFlush(new BinaryWebSocketFrame(buf)).addListener(ChannelFutureListener.FIRE_EXCEPTION_ON_FAILURE);
    }

    /**
     * Passes a raw packet (id + data) on to ViaProxy's pipeline. Takes ownership of the buffer.
     */
    private void fireInboundPacket(final ByteBuf packet) {
        try {
            this.ctx.fireChannelRead(PacketUtil.lengthPrefixed(this.ctx.alloc(), packet));
        } finally {
            packet.release();
        }
    }

    private void fail(final String message) {
        if (this.mode == Mode.CLOSED) {
            return;
        }
        Logger.LOGGER.warn("Eaglercraft connection to " + this.url + " failed: " + message);
        if (this.mode == Mode.LOGIN || this.mode == Mode.JAVA_HANDSHAKE) {
            // vanilla Login Disconnect -> ViaProxy kicks the client with this message
            final ByteBuf disconnect = this.ctx.alloc().buffer();
            PacketUtil.writeVarInt(disconnect, 0x00);
            final String trimmed = message.trim();
            PacketUtil.writeString(disconnect, trimmed.startsWith("{") ? trimmed : PacketUtil.textJson("§c" + message));
            this.fireInboundPacket(disconnect);
        }
        this.mode = Mode.CLOSED;
        this.ctx.close();
    }

}
