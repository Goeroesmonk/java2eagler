package io.github.goeroesmonk.java2eagler;

/**
 * EaglercraftX (1.8) WebSocket login handshake packet ids (handshake format v2/v3).
 * After the handshake finishes, every WebSocket binary frame carries exactly one vanilla 1.8 play packet
 * (VarInt packet id + data, no length prefix, no compression, no encryption).
 */
public final class EaglerProtocol {

    public static final int CLIENT_VERSION = 0x01;
    public static final int SERVER_VERSION = 0x02;
    public static final int SERVER_VERSION_MISMATCH = 0x03;
    public static final int CLIENT_REQUEST_LOGIN = 0x04;
    public static final int SERVER_ALLOW_LOGIN = 0x05;
    public static final int SERVER_DENY_LOGIN = 0x06;
    public static final int CLIENT_PROFILE_DATA = 0x07;
    public static final int CLIENT_FINISH_LOGIN = 0x08;
    public static final int SERVER_FINISH_LOGIN = 0x09;
    public static final int SERVER_ERROR = 0xFF;

    public static final String CLIENT_BRAND = "ViaProxy";
    public static final String CLIENT_VERSION_STRING = "Java2Eagler";
    public static final String SERVER_BRAND = "ViaProxy";
    public static final String SERVER_VERSION_STRING = "Java2Eagler";

    private EaglerProtocol() {
    }

}
