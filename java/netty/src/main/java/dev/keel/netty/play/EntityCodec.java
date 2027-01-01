package dev.keel.netty.play;

import dev.keel.netty.NettyTransport;
import dev.keel.netty.VarInts;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.CorruptedFrameException;

/** Fixed-size history of serialized entity fields. No world or tick state is needed. */
final class EntityCodec {
    enum Kind {
        POSITION(7), POSITION_ROTATION(9), ROTATION(3), MOTION(6), HEAD(1), TELEPORT(27);

        final int bytes;

        Kind(int bytes) {
            this.bytes = bytes;
        }
    }

    private static final Kind[] KINDS = Kind.values();
    private static final int PREVIOUS = 0;
    private static final int SUCCESSOR = 1;
    private static final int SLOT = 2;
    private static final int LITERAL = 3;
    private static final int REPEAT = 2;
    private final State[] slots = new State[256];
    private final int[] packetIds = new int[KINDS.length];
    private final ByteBuf scratch = Unpooled.wrappedBuffer(new byte[40]);
    private final boolean fixedIds;
    private final ByteBuf normalized;
    private State last;

    EntityCodec() { this(NettyTransport.FIXED_ENTITY_IDS); }

    EntityCodec(boolean fixedIds) {
        this.fixedIds = fixedIds;
        normalized = fixedIds ? Unpooled.wrappedBuffer(new byte[40]) : null;
    }

    private static final class State {
        final int id;
        final int[] next = new int[KINDS.length];
        final short[] position = new short[3];
        final short[] motion = new short[3];
        final long[] coordinates = new long[3];
        byte yaw;
        byte pitch;

        State(int id) {
            this.id = id;
        }
    }

    static Kind kind(String name) {
        switch (name) {
            case "move_entity_pos": return Kind.POSITION;
            case "move_entity_pos_rot": return Kind.POSITION_ROTATION;
            case "move_entity_rot": return Kind.ROTATION;
            case "set_entity_motion": return Kind.MOTION;
            case "rotate_head": return Kind.HEAD;
            case "teleport_entity": return Kind.TELEPORT;
            default: return null;
        }
    }

    void encode(Kind kind, ByteBuf packet) {
        if (fixedIds) {
            // Protocol 5 has int IDs, byte movement, fixed-point coordinates and no ground flag.
            int fields = kind == Kind.TELEPORT ? 14 : kind == Kind.POSITION ? 3 : kind == Kind.POSITION_ROTATION ? 5
                    : kind == Kind.ROTATION ? 2 : kind.bytes;
            if (packet.readableBytes() != 5 + fields || packet.getInt(packet.readerIndex() + 1) < 0) return;
            ByteBuf in = packet.slice();
            normalized.clear().writeByte(in.readByte());
            VarInts.write(normalized, in.readInt());
            if (kind == Kind.POSITION || kind == Kind.POSITION_ROTATION) {
                for (int i = 0; i < 3; i++) normalized.writeShort(in.readByte());
            } else if (kind == Kind.TELEPORT) {
                for (int i = 0; i < 3; i++) normalized.writeLong(in.readInt() & 0xffffffffL);
            }
            normalized.writeBytes(in);
            if (hasGround(kind)) normalized.writeByte(0);
            encodeNormalized(kind, normalized);
            packet.writerIndex(packet.readerIndex()).writeBytes(normalized);
        } else encodeNormalized(kind, packet);
    }

    private void encodeNormalized(Kind kind, ByteBuf packet) {
        int size = packet.readableBytes();
        if (size < kind.bytes + 2 || size > kind.bytes + 6) {
            return;
        }
        int start = packet.readerIndex();
        int packetId = packet.getUnsignedByte(start);
        int ground = hasGround(kind) ? packet.getUnsignedByte(packet.writerIndex() - 1) : 0;
        if (ground > 1) {
            return;
        }
        ByteBuf in = packet.slice();
        in.skipBytes(1);
        int id;
        try {
            id = VarInts.readCanonical(in);
        } catch (IndexOutOfBoundsException | CorruptedFrameException unsupported) {
            return;
        }
        if (id < 0 || in.readableBytes() != kind.bytes) {
            return;
        }

        int type = kind.ordinal();
        State state = slots[id & 255];
        int mode;
        ByteBuf out = scratch.clear().writeByte(0);
        if (state == null || state.id != id || packetIds[type] != packetId + 1) {
            mode = LITERAL;
            out.writeByte(packetId);
            VarInts.write(out, id);
            state = define(type, packetId, id);
        } else if (state == last) {
            mode = PREVIOUS;
        } else if (last != null && last.next[type] == id + 1) {
            mode = SUCCESSOR;
        } else {
            mode = SLOT;
            out.writeByte(id);
        }
        advance(type, state);
        int flags = writeFields(kind, state, in, out);
        out.setByte(0, PlayCompression.ENTITY | type << 4 | mode << 2 | flags | ground);
        packet.writerIndex(start).writeBytes(out);
    }

    void decode(int tag, ByteBuf in, ByteBuf out) {
        if (fixedIds) {
            Kind kind = KINDS[(tag >>> 4) & 7];
            decodeNormalized(tag, in, normalized.clear());
            out.writeByte(normalized.readByte()).writeInt(VarInts.readCanonical(normalized));
            if (kind == Kind.POSITION || kind == Kind.POSITION_ROTATION) {
                for (int i = 0; i < 3; i++) {
                    int delta = normalized.readShort();
                    if (delta != (byte) delta) throw new CorruptedFrameException("Invalid legacy movement");
                    out.writeByte(delta);
                }
            } else if (kind == Kind.TELEPORT) {
                for (int i = 0; i < 3; i++) {
                    long coordinate = normalized.readLong();
                    if ((coordinate >>> 32) != 0) throw new CorruptedFrameException("Invalid legacy teleport");
                    out.writeInt((int) coordinate);
                }
            }
            if (hasGround(kind)) normalized.writerIndex(normalized.writerIndex() - 1);
            out.writeBytes(normalized);
        } else decodeNormalized(tag, in, out);
    }

    private void decodeNormalized(int tag, ByteBuf in, ByteBuf out) {
        int type = (tag >>> 4) & 7;
        Kind kind = KINDS[type];
        int mode = (tag >>> 2) & 3;
        State state;
        if (mode == LITERAL) {
            int packetId = in.readUnsignedByte();
            int id = VarInts.readCanonical(in);
            if (packetId >= 128 || id < 0) {
                throw new CorruptedFrameException("Invalid entity literal");
            }
            state = define(type, packetId, id);
        } else if (mode == SLOT) {
            state = slots[in.readUnsignedByte()];
        } else if (mode == SUCCESSOR) {
            int next = last == null ? 0 : last.next[type];
            state = slots[(next - 1) & 255];
            if (next == 0 || state == null || state.id + 1 != next) {
                throw new CorruptedFrameException("Invalid entity successor");
            }
        } else {
            state = last;
        }
        if (state == null || packetIds[type] == 0 || (!hasGround(kind) && (tag & 1) != 0)) {
            throw new CorruptedFrameException("Missing entity history or invalid flags");
        }
        advance(type, state);
        out.writeByte(packetIds[type] - 1);
        VarInts.write(out, state.id);
        readFields(kind, state, in, out, (tag & REPEAT) != 0);
        if (hasGround(kind)) {
            out.writeByte(tag & 1);
        }
    }

    private State define(int type, int packetId, int id) {
        packetIds[type] = packetId + 1;
        State state = new State(id);
        slots[id & 255] = state;
        return state;
    }

    private void advance(int type, State state) {
        if (last != null) {
            last.next[type] = state.id + 1;
        }
        last = state;
    }

    private static boolean hasGround(Kind kind) {
        return kind != Kind.MOTION && kind != Kind.HEAD;
    }

    private static int writeFields(Kind kind, State state, ByteBuf in, ByteBuf out) {
        if (kind == Kind.HEAD) {
            byte head = in.readByte();
            if (head == state.yaw) {
                return REPEAT;
            }
            out.writeByte(head);
            return 0;
        }
        int flags = 0;
        if (kind == Kind.TELEPORT) {
            for (int i = 0; i < 3; i++) {
                long bits = in.readLong();
                long xor = state.coordinates[i] ^ bits;
                state.coordinates[i] = bits;
                int bytes = 8 - Long.numberOfLeadingZeros(xor) / 8;
                out.writeByte(bytes);
                for (int j = bytes - 1; j >= 0; j--) {
                    out.writeByte((int) (xor >>> (8 * j)));
                }
            }
        } else if (kind != Kind.ROTATION) {
            short[] vector = kind == Kind.MOTION ? state.motion : state.position;
            if (VectorCodec.write(in, out, vector)) {
                flags = REPEAT;
            }
            if (kind != Kind.POSITION_ROTATION) {
                return flags;
            }
        }
        byte yaw = in.readByte();
        byte pitch = in.readByte();
        int dx = (byte) (yaw - state.yaw);
        int dy = (byte) (pitch - state.pitch);
        if (dx < -8 || dx > 7 || dy < -8 || dy > 7) {
            out.writeByte(yaw).writeByte(pitch);
        } else if (dx != 0 || dy != 0) {
            out.writeByte((dx << 4) | (dy & 15));
        }
        state.yaw = yaw;
        state.pitch = pitch;
        return flags;
    }

    private static void readFields(Kind kind, State state, ByteBuf in, ByteBuf out, boolean repeat) {
        if (kind == Kind.HEAD) {
            out.writeByte(repeat ? state.yaw : in.readByte());
            return;
        }
        if (kind == Kind.TELEPORT || kind == Kind.ROTATION) {
            if (repeat) {
                throw new CorruptedFrameException("Unexpected vector flag");
            }
            if (kind == Kind.TELEPORT) {
                for (int i = 0; i < 3; i++) {
                    int bytes = in.readUnsignedByte();
                    if (bytes > 8) {
                        throw new CorruptedFrameException("Invalid coordinate width");
                    }
                    long xor = 0;
                    for (int j = 0; j < bytes; j++) {
                        xor = (xor << 8) | in.readUnsignedByte();
                    }
                    state.coordinates[i] ^= xor;
                    out.writeLong(state.coordinates[i]);
                }
            }
        } else {
            VectorCodec.read(in, out, kind == Kind.MOTION ? state.motion : state.position, repeat);
            if (kind != Kind.POSITION_ROTATION) {
                return;
            }
        }
        // Rotation is always last. The outer length distinguishes the three forms.
        if (in.readableBytes() == 1) {
            int delta = in.readByte();
            state.yaw = (byte) (state.yaw + (delta >> 4));
            state.pitch = (byte) (state.pitch + ((delta << 28) >> 28));
        } else if (in.isReadable()) {
            state.yaw = in.readByte();
            state.pitch = in.readByte();
        }
        out.writeByte(state.yaw).writeByte(state.pitch);
    }
}
