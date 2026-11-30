package io.github.goeroesmonk.java2eagler.client;

import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import com.viaversion.viaversion.api.protocol.version.VersionType;
import io.github.goeroesmonk.java2eagler.EaglerConfig;
import io.github.goeroesmonk.java2eagler.EaglerProtocol;
import io.github.goeroesmonk.java2eagler.util.PacketUtil;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Finds out which Minecraft version an Eaglercraft server runs: opens a WebSocket, sends the Eaglercraft
 * client-version packet offering every game version ViaProxy supports, and reads which one the server picks.
 */
public final class EaglerProbe {

    /**
     * 26.3, 26.2, 26.1, 1.21.11, 1.21.9, 1.21.7, 1.21.6, 1.21.5, 1.21.4, 1.21.2, 1.21, 1.20.3, 1.20, 1.16.5, 1.12.2, 1.8
     */
    private static final int[] OFFERED_PROTOCOLS = {777, 776, 775, 774, 773, 772, 771, 770, 769, 768, 767, 765, 763, 754, 340, 47};

    private static final long CACHE_MILLIS = TimeUnit.MINUTES.toMillis(10);
    private static final Map<String, Cached> CACHE = new ConcurrentHashMap<>();

    private record Cached(ProtocolVersion version, long time) {
    }

    private EaglerProbe() {
    }

    /**
     * @return the server's game version
     * @throws Exception with a readable message if detection fails
     */
    /**
     * Like ViaProxy's own auto detection: ask the server for its version and use that. Eaglercraft MOTDs carry no
     * version number, so this uses the handshake instead: offer a list of versions (EaglerXServer rejects more than
     * 16) and take the one the server picks, which is the newest it supports.
     */
    public static ProtocolVersion detect(final URI url, final EaglerConfig config) throws Exception {
        final String key = url.toString();
        final Cached cached = CACHE.get(key);
        if (cached != null && System.currentTimeMillis() - cached.time < CACHE_MILLIS) {
            return cached.version;
        }

        final List<Integer> offered = new ArrayList<>();
        for (int protocol : OFFERED_PROTOCOLS) {
            if (ProtocolVersion.isRegistered(VersionType.RELEASE, protocol)) {
                offered.add(protocol);
            }
        }
        final ProtocolVersion version = probe(url, config, offered);
        CACHE.put(key, new Cached(version, System.currentTimeMillis()));
        return version;
    }

    private static ProtocolVersion probe(final URI url, final EaglerConfig config, final List<Integer> offered) throws Exception {

        final ByteBuf hello = Unpooled.buffer();
        hello.writeByte(EaglerProtocol.CLIENT_VERSION);
        hello.writeByte(2);
        hello.writeShort(2);
        hello.writeShort(2);
        hello.writeShort(3);
        hello.writeShort(offered.size());
        for (int protocol : offered) {
            hello.writeShort(protocol);
        }
        PacketUtil.writeByteString(hello, EaglerProtocol.CLIENT_BRAND);
        PacketUtil.writeByteString(hello, EaglerProtocol.CLIENT_VERSION_STRING);
        hello.writeBoolean(false);
        PacketUtil.writeByteString(hello, "ViaProxyProbe");
        final byte[] helloBytes = new byte[hello.readableBytes()];
        hello.readBytes(helloBytes);

        final CompletableFuture<byte[]> response = new CompletableFuture<>();
        final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
        final WebSocket.Builder builder = client.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(8));
        if (!config.origin().isEmpty()) {
            builder.header("Origin", config.origin());
        }
        builder.header("User-Agent", "Mozilla/5.0 ViaProxy-Java2Eagler");

        final WebSocket ws = builder.buildAsync(url, new WebSocket.Listener() {
            private final ByteArrayOutputStream data = new ByteArrayOutputStream();

            @Override
            public CompletionStage<?> onBinary(final WebSocket webSocket, final ByteBuffer buffer, final boolean last) {
                final byte[] bytes = new byte[buffer.remaining()];
                buffer.get(bytes);
                this.data.writeBytes(bytes);
                if (last) {
                    response.complete(this.data.toByteArray());
                }
                webSocket.request(1);
                return null;
            }

            @Override
            public CompletionStage<?> onClose(final WebSocket webSocket, final int statusCode, final String reason) {
                response.completeExceptionally(new IllegalStateException("Server closed the connection (" + statusCode + " " + reason + ")"));
                return null;
            }

            @Override
            public void onError(final WebSocket webSocket, final Throwable error) {
                response.completeExceptionally(error);
            }
        }).get(10, TimeUnit.SECONDS);

        try {
            ws.sendBinary(ByteBuffer.wrap(helloBytes), true).get(5, TimeUnit.SECONDS);
            final ByteBuf buf = Unpooled.wrappedBuffer(response.get(8, TimeUnit.SECONDS));
            final int type = buf.readUnsignedByte();
            if (type == EaglerProtocol.SERVER_VERSION) {
                buf.readUnsignedShort(); // eagler protocol
                final int gameProtocol = buf.readUnsignedShort();
                if (!ProtocolVersion.isRegistered(VersionType.RELEASE, gameProtocol)) {
                    throw new IllegalStateException("Server runs unknown game protocol " + gameProtocol);
                }
                return ProtocolVersion.getProtocol(VersionType.RELEASE, gameProtocol);
            } else if (type == EaglerProtocol.SERVER_VERSION_MISMATCH) {
                throw new IllegalStateException("The server supports none of the offered Minecraft versions");
            } else if (type == EaglerProtocol.SERVER_ERROR) {
                buf.readUnsignedByte();
                throw new IllegalStateException(PacketUtil.readEaglerMessage(buf));
            } else if (type == EaglerProtocol.SERVER_DENY_LOGIN) {
                throw new IllegalStateException(PacketUtil.readEaglerMessage(buf));
            }
            throw new IllegalStateException("Unexpected answer 0x" + Integer.toHexString(type));
        } finally {
            ws.abort();
        }
    }

}
