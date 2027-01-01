package dev.ascherslink.legacy.asm;

import dev.ascherslink.legacy.hook.FrameHooks;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.CorruptedFrameException;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FrameLengthTransformerTest {
    private static final String ENCODER = "net.minecraft.util.MessageSerializer2";
    private static final String DECODER = "net.minecraft.util.MessageDeserializer2";
    private static final String HOOKS = "dev/ascherslink/legacy/hook/FrameHooks";

    @Test void transformsBothCodecsWithDynamicWidthAndCaps() throws Exception {
        for (String name : new String[]{ENCODER, DECODER}) {
            ClassNode cn = node(name);
            boolean encoder = name.equals(ENCODER);
            MethodNode m = method(cn, encoder ? "encode" : "decode",
                    encoder ? "(Lio/netty/channel/ChannelHandlerContext;Lio/netty/buffer/ByteBuf;Lio/netty/buffer/ByteBuf;)V"
                            : "(Lio/netty/channel/ChannelHandlerContext;Lio/netty/buffer/ByteBuf;Ljava/util/List;)V");
            assertNotNull(m, "codec method must exist in " + name);
            List<AbstractInsnNode> code = real(m);
            int width = 0, checks = 0;
            for (AbstractInsnNode n : code) {
                assertNotEquals(Opcodes.ICONST_3, n.getOpcode(), "fixed 3-byte width must be replaced in " + name);
                if (n.getOpcode() == Opcodes.INVOKESTATIC && n instanceof MethodInsnNode) {
                    MethodInsnNode call = (MethodInsnNode) n;
                    if (HOOKS.equals(call.owner) && call.name.equals("maxLengthBytes")) width++;
                    if (HOOKS.equals(call.owner) && call.name.equals(encoder ? "checkOutbound" : "checkInbound")) checks++;
                }
            }
            assertEquals(encoder ? 2 : 1, width, "width guard sites in " + name);
            assertEquals(1, checks, "one frame cap in " + name);
        }
    }

    @Test void plainEncoderWritesFourBytePrefixForThreeMibAndHonoursEightMibCap() throws Exception {
        EmbeddedChannel channel = encoderChannel(ENCODER);
        try {
            Object codec = codec(channel);
            Method encode = encodeMethod(codec);
            ChannelHandlerContext ctx = channel.pipeline().context((ChannelHandler) codec);
            int payload = 3 << 20;
            ByteBuf out = channel.alloc().buffer();
            ByteBuf in = Unpooled.wrappedBuffer(new byte[payload]);
            encode.invoke(codec, ctx, in, out);
            assertEquals(payload + 4, out.readableBytes(), "a 3 MiB frame needs a 4-byte VarInt prefix");
            int length = readVarInt(out);
            assertEquals(payload, length);
            assertEquals(payload, out.readableBytes());
            out.release();
            in.release();
        } finally {
            channel.finish();
        }

        EmbeddedChannel big = encoderChannel(ENCODER);
        try {
            Object codec = codec(big);
            Method encode = encodeMethod(codec);
            ChannelHandlerContext ctx = big.pipeline().context((ChannelHandler) codec);
            ByteBuf in = Unpooled.wrappedBuffer(new byte[FrameHooks.MAX_FRAME_BYTES + 1]);
            ByteBuf out = big.alloc().buffer();
            InvocationTargetException thrown = assertThrows(InvocationTargetException.class,
                    () -> encode.invoke(codec, ctx, in, out));
            assertTrue(thrown.getCause() instanceof IllegalArgumentException, "outbound cap must reject > 8 MiB");
            out.release();
            in.release();
        } finally {
            big.finish();
        }
    }

    @Test void keelEncoderKeepsThreeByteBudget() throws Exception {
        EmbeddedChannel channel = encoderChannel(ENCODER);
        try {
            activateKeel(channel);
            Object codec = codec(channel);
            Method encode = encodeMethod(codec);
            ChannelHandlerContext ctx = channel.pipeline().context((ChannelHandler) codec);
            ByteBuf in = Unpooled.wrappedBuffer(new byte[3 << 20]);
            ByteBuf out = channel.alloc().buffer();
            InvocationTargetException thrown = assertThrows(InvocationTargetException.class,
                    () -> encode.invoke(codec, ctx, in, out));
            assertTrue(thrown.getCause() instanceof IllegalArgumentException, "Keel session must keep 3-byte prefix");
            out.release();
            in.release();
        } finally {
            channel.finish();
        }
    }

    @Test void decoderAcceptsFourBytePlainPrefixAndRejectsOverEightMib() throws Exception {
        EmbeddedChannel channel = decoderChannel(DECODER);
        try {
            Object codec = codec(channel);
            Method decode = decodeMethod(codec);
            ChannelHandlerContext ctx = channel.pipeline().context((ChannelHandler) codec);
            int payload = 3 << 20;
            ByteBuf in = Unpooled.buffer();
            writeVarInt(in, payload);
            in.writeZero(payload);
            List<Object> out = new ArrayList<>();
            decode.invoke(codec, ctx, in, out);
            assertEquals(1, out.size(), "a 3 MiB plain TCP frame must be accepted");
            ByteBuf frame = (ByteBuf) out.get(0);
            assertEquals(payload, frame.readableBytes());
            frame.release();
            in.release();
        } finally {
            channel.finish();
        }

        EmbeddedChannel tooBig = decoderChannel(DECODER);
        try {
            Object codec = codec(tooBig);
            Method decode = decodeMethod(codec);
            ChannelHandlerContext ctx = tooBig.pipeline().context((ChannelHandler) codec);
            ByteBuf in = Unpooled.buffer();
            writeVarInt(in, FrameHooks.MAX_FRAME_BYTES + 1);
            List<Object> out = new ArrayList<>();
            InvocationTargetException thrown = assertThrows(InvocationTargetException.class,
                    () -> decode.invoke(codec, ctx, in, out));
            assertTrue(thrown.getCause() instanceof CorruptedFrameException, "inbound cap must reject > 8 MiB");
            in.release();
        } finally {
            tooBig.finish();
        }
    }

    @Test void keelDecoderDoesNotAcceptFourBytePrefix() throws Exception {
        EmbeddedChannel channel = decoderChannel(DECODER);
        try {
            activateKeel(channel);
            Object codec = codec(channel);
            Method decode = decodeMethod(codec);
            ChannelHandlerContext ctx = channel.pipeline().context((ChannelHandler) codec);
            ByteBuf in = Unpooled.buffer();
            writeVarInt(in, 3 << 20);
            List<Object> out = new ArrayList<>();
            InvocationTargetException thrown = assertThrows(InvocationTargetException.class,
                    () -> decode.invoke(codec, ctx, in, out));
            assertTrue(thrown.getCause() instanceof CorruptedFrameException, "Keel active keeps 21-bit width");
            in.release();
        } finally {
            channel.finish();
        }
    }

    private static EmbeddedChannel encoderChannel(String name) throws Exception {
        Object codec = newCodec(name, resource(name));
        return new EmbeddedChannel((ChannelHandler) codec);
    }

    private static EmbeddedChannel decoderChannel(String name) throws Exception {
        Object codec = newCodec(name, resource(name));
        return new EmbeddedChannel((ChannelHandler) codec);
    }

    private static Object codec(EmbeddedChannel channel) {
        for (java.util.Map.Entry<String, ChannelHandler> entry : channel.pipeline()) {
            ChannelHandler handler = entry.getValue();
            if (handler.getClass().getName().equals(ENCODER) || handler.getClass().getName().equals(DECODER)) return handler;
        }
        throw new AssertionError("codec not found in pipeline");
    }

    private static Method encodeMethod(Object codec) throws Exception {
        Method m = codec.getClass().getDeclaredMethod("encode",
                ChannelHandlerContext.class, ByteBuf.class, ByteBuf.class);
        m.setAccessible(true);
        return m;
    }

    private static Method decodeMethod(Object codec) throws Exception {
        Method m = codec.getClass().getDeclaredMethod("decode",
                ChannelHandlerContext.class, ByteBuf.class, List.class);
        m.setAccessible(true);
        return m;
    }

    private static int readVarInt(ByteBuf out) {
        int value = 0;
        for (int i = 0; i < 5; i++) {
            int b = out.readUnsignedByte();
            value |= (b & 127) << (7 * i);
            if (b < 128) return value;
        }
        throw new AssertionError("prefix too wide");
    }

    private static void writeVarInt(ByteBuf out, int value) {
        while (value >= 128) {
            out.writeByte((value & 127) | 128);
            value >>>= 7;
        }
        out.writeByte(value);
    }

    private static Object newCodec(String name, byte[] original) throws Exception {
        assertNotNull(original, "mc-libs 1.7.10 classes are required for codec tests");
        byte[] transformed = new AschersLinkTransformer().transform(name, name, original);
        ClassLoader loader = new ClassLoader(FrameLengthTransformerTest.class.getClassLoader()) {
            @Override protected Class<?> loadClass(String n, boolean resolve) throws ClassNotFoundException {
                if (!n.equals(name)) return super.loadClass(n, resolve);
                Class<?> c = findLoadedClass(n);
                if (c == null) c = defineClass(n, transformed, 0, transformed.length);
                if (resolve) resolveClass(c);
                return c;
            }
        };
        return loader.loadClass(name).getDeclaredConstructor().newInstance();
    }

    private static ClassNode node(String name) throws IOException {
        byte[] transformed = new AschersLinkTransformer().transform(name, name, resource(name));
        ClassNode cn = new ClassNode();
        new ClassReader(transformed).accept(cn, 0);
        return cn;
    }

    private static byte[] resource(String name) throws IOException {
        InputStream in = FrameLengthTransformerTest.class.getClassLoader().getResourceAsStream(name.replace('.', '/') + ".class");
        if (in == null) return null;
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) >= 0; ) out.write(buffer, 0, n);
            return out.toByteArray();
        } finally {
            in.close();
        }
    }

    private static MethodNode method(ClassNode cn, String name, String desc) {
        for (Object o : cn.methods) {
            MethodNode m = (MethodNode) o;
            if (m.name.equals(name) && m.desc.equals(desc)) return m;
        }
        return null;
    }

    private static List<AbstractInsnNode> real(MethodNode m) {
        List<AbstractInsnNode> list = new ArrayList<>();
        for (AbstractInsnNode n = m.instructions.getFirst(); n != null; n = n.getNext()) {
            if (n.getOpcode() >= 0) list.add(n);
        }
        return list;
    }

    private static void activateKeel(Channel channel) throws Exception {
        Class<?> session = Class.forName("dev.keel.netty.KeelSession");
        Method activate = session.getDeclaredMethod("activate", Channel.class, int.class);
        activate.setAccessible(true);
        activate.invoke(null, channel, 0);
    }
}
