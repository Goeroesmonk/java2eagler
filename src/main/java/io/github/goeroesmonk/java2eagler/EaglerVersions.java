package io.github.goeroesmonk.java2eagler;

import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import com.viaversion.viaversion.api.protocol.version.VersionType;

import java.util.Comparator;

/**
 * Extra entries for ViaProxy's server version list.
 */
public final class EaglerVersions {

    /**
     * EaglercraftX 1.8.8 servers (EaglerXBungee / EaglerXVelocity / EaglerXServer).
     * On the wire this is the vanilla 1.8 protocol inside WebSocket frames.
     */
    public static final ProtocolVersion EAGLERCRAFT_AUTO = new EaglerProtocolVersion(-1880, "Eaglercraft (Auto Detect)", ProtocolVersion.v1_8);

    private EaglerVersions() {
    }

    public static void register() {
        if (!ProtocolVersion.isRegistered(EAGLERCRAFT_AUTO.getVersionType(), EAGLERCRAFT_AUTO.getVersion())) {
            ProtocolVersion.register(EAGLERCRAFT_AUTO);
        }
    }

    public static boolean isEagler(final ProtocolVersion version) {
        return version instanceof EaglerProtocolVersion;
    }

    public static ProtocolVersion baseVersion(final ProtocolVersion version) {
        return version instanceof EaglerProtocolVersion e ? e.base : version;
    }

    private static final class EaglerProtocolVersion extends ProtocolVersion {

        private final ProtocolVersion base;

        private EaglerProtocolVersion(final int id, final String name, final ProtocolVersion base) {
            super(VersionType.SPECIAL, id, -1, name, null);
            this.base = base;
        }

        @Override
        protected Comparator<ProtocolVersion> customComparator() {
            // Compare like the underlying vanilla version (sorts right above it)
            return (o1, o2) -> {
                final ProtocolVersion a = baseVersion(o1);
                final ProtocolVersion b = baseVersion(o2);
                if (a == b) {
                    return o1 == o2 ? 0 : (o1 instanceof EaglerProtocolVersion ? 1 : -1);
                }
                return a.compareTo(b);
            };
        }

    }

}
