package io.github.goeroesmonk.java2eagler.client;

import io.github.goeroesmonk.java2eagler.util.PacketUtil;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufAllocator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Eaglercraft servers often send scoreboard team packets that do not add up (creating a team that already exists,
 * touching teams that were never created, ...). The Eaglercraft client tolerates that, but a vanilla Java client
 * ends up with a broken scoreboard and crashes (e.g. while drawing the tab list).
 * <p>
 * This tracks the team state like a 1.8 client would and rewrites/drops 1.8 Teams packets (0x3E) so that only
 * consistent operations reach ViaProxy.
 */
public class TeamSanitizer {

    private static final int JOIN_GAME = 0x01;
    private static final int RESPAWN = 0x07;
    private static final int TEAMS = 0x3E;

    private final Map<String, Set<String>> teams = new HashMap<>();
    private final Map<String, String> playerTeams = new HashMap<>();
    private int dimension = Integer.MIN_VALUE;

    /**
     * @param packet a raw 1.8 play packet (id + data); not consumed
     * @return null to forward the packet unchanged, otherwise the packets to forward instead (may be empty)
     */
    public List<ByteBuf> process(final ByteBufAllocator alloc, final ByteBuf packet) {
        final ByteBuf buf = packet.duplicate();
        final int id = PacketUtil.readVarInt(buf);
        if (id == JOIN_GAME) {
            buf.readInt(); // entity id
            buf.readUnsignedByte(); // gamemode
            this.dimension = buf.readByte();
            this.clear();
            return null;
        } else if (id == RESPAWN) {
            final int newDimension = buf.readInt();
            if (newDimension != this.dimension) { // the 1.8 client creates a new world -> new scoreboard
                this.clear();
            }
            this.dimension = newDimension;
            return null;
        } else if (id != TEAMS) {
            return null;
        }

        final String name = PacketUtil.readString(buf);
        final int mode = buf.readByte();
        final boolean exists = this.teams.containsKey(name);
        switch (mode) {
            case 0 -> { // create
                final TeamInfo rawInfo = TeamInfo.read(buf);
                final TeamInfo info = rawInfo.sanitized();
                final List<String> players = readPlayers(buf);
                if (!exists) {
                    this.teams.put(name, new HashSet<>());
                    this.addPlayers(name, players);
                    return info == rawInfo ? null : List.of(teamPacket(alloc, name, 0, info, players));
                }
                // already exists -> update info + add players
                final List<ByteBuf> out = new ArrayList<>();
                out.add(teamPacket(alloc, name, 2, info, null));
                final List<String> added = this.addPlayers(name, players);
                if (!added.isEmpty()) {
                    out.add(teamPacket(alloc, name, 3, null, added));
                }
                return out;
            }
            case 1 -> { // remove
                if (!exists) {
                    return Collections.emptyList();
                }
                for (String player : this.teams.remove(name)) {
                    this.playerTeams.remove(player);
                }
                return null;
            }
            case 2 -> { // update info
                if (!exists) {
                    return Collections.emptyList();
                }
                final TeamInfo rawInfo = TeamInfo.read(buf);
                final TeamInfo info = rawInfo.sanitized();
                return info == rawInfo ? null : List.of(teamPacket(alloc, name, 2, info, null));
            }
            case 3 -> { // add players
                if (!exists) {
                    return Collections.emptyList();
                }
                final List<String> players = readPlayers(buf);
                this.addPlayers(name, players);
                return null;
            }
            case 4 -> { // remove players
                if (!exists) {
                    return Collections.emptyList();
                }
                final List<String> players = readPlayers(buf);
                final List<String> removable = new ArrayList<>();
                for (String player : players) {
                    if (name.equals(this.playerTeams.get(player))) {
                        removable.add(player);
                        this.playerTeams.remove(player);
                        this.teams.get(name).remove(player);
                    }
                }
                if (removable.size() == players.size()) {
                    return null;
                }
                return removable.isEmpty() ? Collections.emptyList() : List.of(teamPacket(alloc, name, 4, null, removable));
            }
            default -> {
                return Collections.emptyList();
            }
        }
    }

    private List<String> addPlayers(final String team, final List<String> players) {
        final List<String> added = new ArrayList<>(players.size());
        for (String player : players) {
            final String old = this.playerTeams.put(player, team);
            if (old != null && !old.equals(team)) {
                final Set<String> oldMembers = this.teams.get(old);
                if (oldMembers != null) {
                    oldMembers.remove(player);
                }
            }
            this.teams.get(team).add(player);
            added.add(player);
        }
        return added;
    }

    private void clear() {
        this.teams.clear();
        this.playerTeams.clear();
    }

    private static List<String> readPlayers(final ByteBuf buf) {
        final int count = PacketUtil.readVarInt(buf);
        final List<String> players = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            players.add(PacketUtil.readString(buf));
        }
        return players;
    }

    private static ByteBuf teamPacket(final ByteBufAllocator alloc, final String name, final int mode, final TeamInfo info, final List<String> players) {
        final ByteBuf out = alloc.buffer();
        PacketUtil.writeVarInt(out, TEAMS);
        PacketUtil.writeString(out, name);
        out.writeByte(mode);
        if (info != null) {
            info.write(out);
        }
        if (players != null) {
            PacketUtil.writeVarInt(out, players.size());
            for (String player : players) {
                PacketUtil.writeString(out, player);
            }
        }
        return out;
    }

    private record TeamInfo(String displayName, String prefix, String suffix, byte friendlyFire, String nameTagVisibility, byte color) {

        static TeamInfo read(final ByteBuf buf) {
            return new TeamInfo(PacketUtil.readString(buf), PacketUtil.readString(buf), PacketUtil.readString(buf), buf.readByte(), PacketUtil.readString(buf), buf.readByte());
        }

        /**
         * The 1.8 client only knows team colors -1..15. Anything else (e.g. newer formatting ids up to 21) turns into
         * a null color and crashes the client in GuiIngame.
         */
        TeamInfo sanitized() {
            if (this.color <= 15) {
                return this;
            }
            return new TeamInfo(this.displayName, this.prefix, this.suffix, this.friendlyFire, this.nameTagVisibility, (byte) -1);
        }

        void write(final ByteBuf buf) {
            PacketUtil.writeString(buf, this.displayName);
            PacketUtil.writeString(buf, this.prefix);
            PacketUtil.writeString(buf, this.suffix);
            buf.writeByte(this.friendlyFire);
            PacketUtil.writeString(buf, this.nameTagVisibility);
            buf.writeByte(this.color);
        }

    }

}
