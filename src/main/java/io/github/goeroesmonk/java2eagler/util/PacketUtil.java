package io.github.goeroesmonk.java2eagler.util;

import com.google.gson.JsonObject;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;

import java.nio.charset.StandardCharsets;

/**
 * Small helpers for the vanilla 1.8 wire format and the Eaglercraft handshake format.
 */
public final class PacketUtil {

    private PacketUtil() {
    }

    public static int readVarInt(final ByteBuf buf) {
        int value = 0;
        int position = 0;
        byte b;
        do {
            b = buf.readByte();
            value |= (b & 0x7F) << position;
            position += 7;
            if (position > 35) {
                throw new IllegalArgumentException("VarInt too big");
            }
        } while ((b & 0x80) != 0);
        return value;
    }

    public static void writeVarInt(final ByteBuf buf, int value) {
        while ((value & ~0x7F) != 0) {
            buf.writeByte((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        buf.writeByte(value);
    }

    public static String readString(final ByteBuf buf) {
        final int len = readVarInt(buf);
        final String s = buf.toString(buf.readerIndex(), len, StandardCharsets.UTF_8);
        buf.skipBytes(len);
        return s;
    }

    public static void writeString(final ByteBuf buf, final String s) {
        final byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        writeVarInt(buf, bytes.length);
        buf.writeBytes(bytes);
    }

    /**
     * Eaglercraft handshake strings: unsigned byte length + ASCII/UTF-8 bytes.
     */
    public static String readByteString(final ByteBuf buf) {
        final int len = buf.readUnsignedByte();
        final String s = buf.toString(buf.readerIndex(), len, StandardCharsets.UTF_8);
        buf.skipBytes(len);
        return s;
    }

    public static void writeByteString(final ByteBuf buf, final String s) {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > 255) {
            final byte[] cut = new byte[255];
            System.arraycopy(bytes, 0, cut, 0, 255);
            bytes = cut;
        }
        buf.writeByte(bytes.length);
        buf.writeBytes(bytes);
    }

    /**
     * Reads an Eaglercraft error/deny message. Eaglercraft encodes these as an unsigned short length followed by
     * UTF-16 chars. If the remaining bytes do not match that layout, the rest is decoded as UTF-8 as a fallback.
     */
    public static String readEaglerMessage(final ByteBuf buf) {
        if (buf.readableBytes() >= 2) {
            final int len = buf.getUnsignedShort(buf.readerIndex());
            if (buf.readableBytes() - 2 == len * 2) {
                buf.skipBytes(2);
                final StringBuilder sb = new StringBuilder(len);
                for (int i = 0; i < len; i++) {
                    sb.append(buf.readChar());
                }
                return sb.toString();
            } else if (buf.readableBytes() - 2 == len) {
                buf.skipBytes(2);
                final String s = buf.toString(buf.readerIndex(), len, StandardCharsets.UTF_8);
                buf.skipBytes(len);
                return s;
            }
        }
        final String s = buf.toString(StandardCharsets.UTF_8);
        buf.skipBytes(buf.readableBytes());
        return s;
    }

    public static void writeEaglerMessage(final ByteBuf buf, final String msg) {
        final String m = msg.length() > 65535 ? msg.substring(0, 65535) : msg;
        buf.writeShort(m.length());
        for (int i = 0; i < m.length(); i++) {
            buf.writeChar(m.charAt(i));
        }
    }

    /**
     * Wraps a raw packet (id + data) with a VarInt length prefix, as expected by the netminecraft sizer.
     */
    public static ByteBuf lengthPrefixed(final ByteBufAllocator alloc, final ByteBuf packet) {
        final ByteBuf out = alloc.buffer(packet.readableBytes() + 5);
        writeVarInt(out, packet.readableBytes());
        out.writeBytes(packet);
        return out;
    }

    public static String textJson(final String text) {
        final JsonObject o = new JsonObject();
        o.addProperty("text", text);
        return o.toString();
    }

    /**
     * Returns the message as a JSON chat component, keeping it unchanged if it already looks like JSON.
     */
    public static String toChatJson(final String message) {
        final String trimmed = message.trim();
        if (trimmed.startsWith("{") || trimmed.startsWith("[") || trimmed.startsWith("\"")) {
            return trimmed;
        }
        return textJson(message);
    }

}
