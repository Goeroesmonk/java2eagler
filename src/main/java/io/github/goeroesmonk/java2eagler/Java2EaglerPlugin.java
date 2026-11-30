package io.github.goeroesmonk.java2eagler;

import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import io.github.goeroesmonk.java2eagler.client.EaglerClientPipeline;
import io.github.goeroesmonk.java2eagler.client.EaglerProbe;
import io.github.goeroesmonk.java2eagler.patch.Patches;
import io.netty.channel.Channel;
import io.netty.util.AttributeKey;
import net.lenni0451.lambdaevents.EventHandler;
import net.raphimc.viaproxy.ViaProxy;
import net.raphimc.viaproxy.plugins.ViaProxyPlugin;
import net.raphimc.viaproxy.plugins.events.PreConnectEvent;
import net.raphimc.viaproxy.plugins.events.Proxy2ServerChannelInitializeEvent;
import net.raphimc.viaproxy.plugins.events.types.ITyped;
import net.raphimc.viaproxy.proxy.session.ProxyConnection;
import net.raphimc.viaproxy.util.logging.Logger;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.net.URI;

/**
 * Java client -> ViaProxy -> Eaglercraft server.
 * Adds the "Eaglercraft (Auto Detect)" server version to ViaProxy.
 */
public class Java2EaglerPlugin extends ViaProxyPlugin {

    /**
     * Set on the client (C2P) channel when the backend is an Eaglercraft server. Holds the WebSocket URL.
     */
    public static final AttributeKey<URI> EAGLER_TARGET = AttributeKey.valueOf("java2eagler-target");

    private static EaglerConfig config;

    public static EaglerConfig config() {
        return config;
    }

    @Override
    public void onEnable() {
        config = new EaglerConfig(this.getDataFolder());
        EaglerVersions.register();
        Patches.apply(this.getClassLoader());
        ViaProxy.EVENT_MANAGER.register(this);
        Logger.LOGGER.info("Java2Eagler loaded: added \"" + EaglerVersions.EAGLERCRAFT_AUTO.getName() + "\" server version");
    }

    @EventHandler
    private void onPreConnect(final PreConnectEvent event) {
        final Channel c2p = event.getClientChannel();
        if (!EaglerVersions.isEagler(event.getServerVersion())) {
            if (c2p != null) {
                c2p.attr(EAGLER_TARGET).set(null);
            }
            return;
        }

        final SocketAddress address = event.getServerAddress();
        if (!(address instanceof InetSocketAddress inet)) {
            event.setCancelMessage("§cEaglercraft servers need a host name / IP address");
            event.setCancelled(true);
            return;
        }

        final URI url = config.resolveUrl(inet.getHostString(), inet.getPort());
        final boolean secure = "wss".equalsIgnoreCase(url.getScheme()) || "https".equalsIgnoreCase(url.getScheme());
        final int port = url.getPort() != -1 ? url.getPort() : (secure ? 443 : 80);

        final ProtocolVersion detected;
        try {
            detected = EaglerProbe.detect(url, config);
        } catch (Throwable t) {
            final Throwable cause = t instanceof java.util.concurrent.ExecutionException && t.getCause() != null ? t.getCause() : t;
            Logger.LOGGER.warn("Could not detect the version of Eaglercraft server " + url + ": " + cause);
            event.setCancelMessage("§cCould not reach Eaglercraft server " + url + "\n§7" + (cause.getMessage() != null ? cause.getMessage() : cause.getClass().getSimpleName()));
            event.setCancelled(true);
            return;
        }

        c2p.attr(EAGLER_TARGET).set(url);
        event.setServerAddress(new InetSocketAddress(url.getHost(), port));
        event.setServerVersion(detected);
        Logger.LOGGER.info("Connecting to Eaglercraft server " + url + " (Minecraft " + detected.getName() + ")");
    }

    @EventHandler
    private void onProxy2ServerChannelInit(final Proxy2ServerChannelInitializeEvent event) {
        if (event.getType() != ITyped.Type.POST || event.isLegacyPassthrough()) {
            return;
        }
        final ProxyConnection proxyConnection = ProxyConnection.fromChannel(event.getChannel());
        if (proxyConnection == null || proxyConnection.getC2P() == null) {
            return;
        }
        final URI url = proxyConnection.getC2P().attr(EAGLER_TARGET).get();
        if (url != null) {
            EaglerClientPipeline.install(event.getChannel(), url, config, proxyConnection.getServerVersion());
        }
    }

}
