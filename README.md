# java2eagler

A [ViaProxy](https://github.com/ViaVersion/ViaProxy) plugin that lets **normal Java Edition clients join Eaglercraft servers**.

It adds a server version, **`Eaglercraft (Auto Detect)`**, to ViaProxy's version list. It works with Eaglercraft servers (EaglerXBungee / EaglerXVelocity / EaglerXServer) running 1.8, 1.12.2, 1.21.x, 26.x and so on, from any Java version ViaProxy supports.

For the other direction (Eaglercraft browser clients joining Java servers), see [eagler2java](https://github.com/Goeroesmonk/eagler2java). Both plugins can be installed at the same time.

## Install

1. Download `java2eagler-x.y.z.jar` from [Releases](../../releases), or from the latest [Actions](../../actions) run, or build it yourself (see below).
2. Put it into ViaProxy's `plugins` folder.
3. Start ViaProxy (3.4.0 or newer). The config is created at `plugins/Java2Eagler/config.properties`.

## Usage

1. In ViaProxy, set **Server Version** to `Eaglercraft (Auto Detect)`.
   Before connecting, the plugin asks the server which Minecraft version it runs, picking the highest it supports, and ViaProxy translates your client to it.
2. Enter the server address:

| You type | URL used |
|---|---|
| `play.example.net` | `wss://play.example.net/` |
| `play.example.net:443` | `wss://play.example.net/` |
| `play.example.net:80` | `ws://play.example.net/` |
| `1.2.3.4:8081` | `ws://1.2.3.4:8081/` (`wss` if `secure-custom-ports=true`) |

   The plugin stops ViaProxy from following the domain's Java SRV record (`_minecraft._tcp.<host>`). On many networks that record points to the Java server instead of the Eaglercraft one. If the patch can't be applied, a warning is logged; then add `:443` to the address (for example `mc.arch.lol:443`).

   ViaProxy doesn't accept full URLs as an address. For a custom path, add an override to the config:

   ```properties
   url.play.example.net=wss://play.example.net/eagler
   ```

3. Connect your Java client to ViaProxy (default `localhost:25568`). Server list pings use the Eaglercraft MOTD query.

## Config options

- `origin`: some servers only accept connections that send a certain `Origin` header.
- `skin-preset`: the default skin preset to use.
- `password`: for servers that need one. Only plaintext password auth is supported.
- `fix-teams`: cleans up broken scoreboard team packets for 1.8 servers, which can crash vanilla 1.8 clients. On by default.

## How it works

Eaglercraft uses the vanilla game protocol inside WebSocket frames, with one packet per frame and no length prefix, compression or encryption. Before that comes a short Eaglercraft login handshake (v2/v3).

The plugin handles the WebSocket and the handshake and gives ViaProxy plain packets. ViaVersion and its addons do the version translation.

## Build

```sh
./gradlew build
```

The jar is written to `build/libs/`. The build downloads the ViaProxy release jar to compile against.

## License

GPL-3.0, same as ViaProxy.
