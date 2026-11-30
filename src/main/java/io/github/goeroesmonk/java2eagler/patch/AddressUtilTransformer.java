package io.github.goeroesmonk.java2eagler.patch;

import com.google.common.net.HostAndPort;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import net.lenni0451.classtransform.InjectionCallback;
import net.lenni0451.classtransform.annotations.CTarget;
import net.lenni0451.classtransform.annotations.CTransformer;
import net.lenni0451.classtransform.annotations.injection.CInject;
import net.raphimc.viaproxy.util.AddressUtil;

import java.net.InetSocketAddress;

/**
 * When an Eaglercraft version is selected, parse the server address as a plain host:port instead of following the
 * domain's Java SRV record (_minecraft._tcp.host), which usually points to the network's Java server.
 * <p>
 * NOTE: This code gets copied into ViaProxy's AddressUtil, so it may only use classes ViaProxy itself can see.
 */
@CTransformer(AddressUtil.class)
public abstract class AddressUtilTransformer {

    @CInject(method = "parse(Ljava/lang/String;Lcom/viaversion/viaversion/api/protocol/version/ProtocolVersion;)Ljava/net/SocketAddress;", target = @CTarget("HEAD"), cancellable = true)
    private static void eaglerSkipSrv(final String serverAddress, final ProtocolVersion version, final InjectionCallback callback) {
        if (version != null && serverAddress != null && version.getName().startsWith("Eaglercraft ") && !serverAddress.contains("://")) {
            final HostAndPort hostAndPort = HostAndPort.fromString(serverAddress.trim());
            if (!hostAndPort.getHost().isBlank()) {
                callback.setReturnValue(new InetSocketAddress(hostAndPort.getHost(), hostAndPort.getPortOrDefault(25565)));
            }
        }
    }

}
