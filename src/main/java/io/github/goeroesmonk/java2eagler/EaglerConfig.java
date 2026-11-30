package io.github.goeroesmonk.java2eagler;

import net.raphimc.viaproxy.util.logging.Logger;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.Properties;

/**
 * Plugin settings, stored in plugins/Java2Eagler/config.properties.
 */
public class EaglerConfig {

    private static final String DEFAULT_CONFIG = String.join("\n",
            "# ---------------------------------------------------------------",
            "#  Java2Eagler - ViaProxy plugin configuration",
            "# ---------------------------------------------------------------",
            "",
            "# ===== Java client -> ViaProxy -> Eaglercraft server =====",
            "# Pick \"Eaglercraft (Auto Detect)\" as the server version in ViaProxy and enter the",
            "# server address. How the address is turned into a WebSocket URL:",
            "#   host            -> wss://host/",
            "#   host:443        -> wss://host/",
            "#   host:80         -> ws://host/",
            "#   host:<other>    -> ws://host:<other>/   (wss if secure-custom-ports=true)",
            "# For anything else (custom path etc.) add an override:",
            "#   url.<host>=wss://host/some/path",
            "#   url.<host>:<port>=ws://host:port/",
            "# Example:",
            "# url.play.example.net=wss://play.example.net/eagler",
            "secure-custom-ports=false",
            "",
            "# Origin header sent to Eaglercraft servers. Some servers only accept",
            "# connections from certain origins. Leave empty to send none.",
            "origin=",
            "",
            "# Default skin preset id sent to Eaglercraft servers.",
            "skin-preset=0",
            "",
            "# Password for servers that require one (leave empty for none).",
            "password=",
            "",
            "# Clean up broken scoreboard team packets from Eaglercraft servers.",
            "# Eaglercraft clients ignore them, but Java clients can crash (e.g. on the tab list).",
            "fix-teams=true",
            "",
            "");

    private final Properties properties = new Properties();

    public EaglerConfig(final File folder) {
        final File file = new File(folder, "config.properties");
        try {
            if (!file.exists()) {
                folder.mkdirs();
                Files.write(file.toPath(), DEFAULT_CONFIG.getBytes(StandardCharsets.UTF_8));
            }
            try (InputStream in = new FileInputStream(file); Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                this.properties.load(reader);
            }
        } catch (IOException e) {
            Logger.LOGGER.error("Failed to load Java2Eagler config, using defaults", e);
        }
    }

    public String getString(final String key, final String def) {
        final String v = this.properties.getProperty(key);
        return v == null ? def : v.trim();
    }

    public boolean getBoolean(final String key, final boolean def) {
        final String v = this.properties.getProperty(key);
        return v == null ? def : Boolean.parseBoolean(v.trim());
    }

    public int getInt(final String key, final int def) {
        try {
            return Integer.parseInt(this.getString(key, String.valueOf(def)));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public String origin() {
        return this.getString("origin", "");
    }

    public int skinPreset() {
        return this.getInt("skin-preset", 0);
    }

    public boolean fixTeams() {
        return this.getBoolean("fix-teams", true);
    }

    public String password() {
        return this.getString("password", "");
    }

    /**
     * Resolves the WebSocket URL for a backend address the user typed into ViaProxy.
     *
     * @param host the host name
     * @param port the port (25565 means "no port given")
     */
    public URI resolveUrl(final String host, final int port) {
        final String h = host.toLowerCase(Locale.ROOT);
        String override = this.properties.getProperty("url." + h + ":" + port);
        if (override == null && (port == 25565 || port == 443 || port == 80)) {
            override = this.properties.getProperty("url." + h);
        }
        if (override != null && !override.isBlank()) {
            return URI.create(override.trim());
        }

        final String hostPart = host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
        if (port == 25565 || port == 443) {
            return URI.create("wss://" + hostPart + "/");
        } else if (port == 80) {
            return URI.create("ws://" + hostPart + "/");
        } else {
            final String scheme = this.getBoolean("secure-custom-ports", false) ? "wss" : "ws";
            return URI.create(scheme + "://" + hostPart + ":" + port + "/");
        }
    }

}
