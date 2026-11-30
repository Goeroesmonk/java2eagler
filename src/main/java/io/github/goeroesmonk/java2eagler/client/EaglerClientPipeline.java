package io.github.goeroesmonk.java2eagler.client;

import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import io.github.goeroesmonk.java2eagler.EaglerConfig;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.codec.http.DefaultHttpHeaders;
import io.netty.handler.codec.http.HttpClientCodec;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.websocketx.WebSocketClientProtocolConfig;
import io.netty.handler.codec.http.websocketx.WebSocketClientProtocolHandler;
import io.netty.handler.codec.http.websocketx.WebSocketFrameAggregator;
import io.netty.handler.codec.http.websocketx.WebSocketVersion;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.SslHandler;
import net.raphimc.netminecraft.constants.MCPipeline;
import net.raphimc.viaproxy.proxy.proxy2server.Proxy2ServerChannelInitializer;
import net.raphimc.viaproxy.util.logging.Logger;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLParameters;
import java.net.URI;

/**
 * Rewires a ViaProxy proxy->server channel so it talks to an Eaglercraft server over WebSocket.
 */
public final class EaglerClientPipeline {

    public static final int MAX_FRAME_SIZE = 16 * 1024 * 1024;

    private static SslContext sslContext;

    private EaglerClientPipeline() {
    }

    private static synchronized SslContext sslContext() throws SSLException {
        if (sslContext == null) {
            sslContext = SslContextBuilder.forClient().build();
        }
        return sslContext;
    }

    public static void install(final Channel channel, final URI url, final EaglerConfig config, final ProtocolVersion gameVersion) {
        final ChannelPipeline pipeline = channel.pipeline();

        // Eaglercraft never uses vanilla encryption/compression - WebSocket frames carry raw packets
        removeIfPresent(pipeline, MCPipeline.ENCRYPTION_HANDLER_NAME);
        removeIfPresent(pipeline, MCPipeline.COMPRESSION_HANDLER_NAME);
        if (pipeline.get(Proxy2ServerChannelInitializer.VIAPROXY_HAPROXY_ENCODER_NAME) != null) {
            Logger.LOGGER.warn("HAProxy protocol is not supported for Eaglercraft backends, ignoring it");
            pipeline.remove(Proxy2ServerChannelInitializer.VIAPROXY_HAPROXY_ENCODER_NAME);
        }

        final boolean secure = "wss".equalsIgnoreCase(url.getScheme()) || "https".equalsIgnoreCase(url.getScheme());
        final String host = url.getHost();
        final int port = url.getPort() != -1 ? url.getPort() : (secure ? 443 : 80);

        final HttpHeaders headers = new DefaultHttpHeaders();
        if (!config.origin().isEmpty()) {
            headers.set(HttpHeaderNames.ORIGIN, config.origin());
        }
        headers.set(HttpHeaderNames.USER_AGENT, "Mozilla/5.0 ViaProxy-Java2Eagler");

        final WebSocketClientProtocolConfig wsConfig = WebSocketClientProtocolConfig.newBuilder()
                .webSocketUri(url)
                .version(WebSocketVersion.V13)
                .customHeaders(headers)
                .allowExtensions(false)
                .maxFramePayloadLength(MAX_FRAME_SIZE)
                .handleCloseFrames(true)
                .dropPongFrames(true)
                .handshakeTimeoutMillis(15000L)
                .build();

        String anchor = pipeline.get(Proxy2ServerChannelInitializer.VIAPROXY_PROXY_HANDLER_NAME) != null ? Proxy2ServerChannelInitializer.VIAPROXY_PROXY_HANDLER_NAME : null;
        if (secure) {
            try {
                final SslHandler sslHandler = sslContext().newHandler(channel.alloc(), host, port);
                final SSLEngine engine = sslHandler.engine();
                final SSLParameters params = engine.getSSLParameters();
                params.setEndpointIdentificationAlgorithm("HTTPS");
                engine.setSSLParameters(params);
                anchor = add(pipeline, anchor, "eagler-ssl", sslHandler);
            } catch (SSLException e) {
                throw new RuntimeException("Failed to set up TLS for " + url, e);
            }
        }
        anchor = add(pipeline, anchor, "eagler-http-codec", new HttpClientCodec());
        anchor = add(pipeline, anchor, "eagler-http-aggregator", new HttpObjectAggregator(65536));
        anchor = add(pipeline, anchor, "eagler-ws", new WebSocketClientProtocolHandler(wsConfig));
        anchor = add(pipeline, anchor, "eagler-ws-aggregator", new WebSocketFrameAggregator(MAX_FRAME_SIZE));
        add(pipeline, anchor, EaglerClientCodec.NAME, new EaglerClientCodec(config, url, gameVersion));
    }

    private static String add(final ChannelPipeline pipeline, final String after, final String name, final ChannelHandler handler) {
        if (after == null) {
            pipeline.addFirst(name, handler);
        } else {
            pipeline.addAfter(after, name, handler);
        }
        return name;
    }

    private static void removeIfPresent(final ChannelPipeline pipeline, final String name) {
        if (pipeline.get(name) != null) {
            pipeline.remove(name);
        }
    }

}
