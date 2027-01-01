package dev.ascherslink.legacy.asm;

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
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReconnectTransformerTest {
    private static final String AUTO = "dev/ascherslink/legacy/hook/AutoReconnect";

    @Test void guiDisconnectedHookRunsAfterFieldsAreAssigned() throws Exception {
        ClassNode cn = transform("net.minecraft.client.gui.GuiDisconnected");
        MethodNode ctor = find(cn, "<init>", "(Lnet/minecraft/client/gui/GuiScreen;Ljava/lang/String;Lnet/minecraft/util/IChatComponent;)V");
        assertNotNull(ctor);
        List<AbstractInsnNode> code = real(ctor);
        int superInit = indexOf(code, Opcodes.INVOKESPECIAL, "net/minecraft/client/gui/GuiScreen", "<init>");
        assertTrue(superInit >= 0, "constructor must call super");
        int disconnected = indexOf(code, Opcodes.INVOKESTATIC, AUTO, "onDisconnected");
        assertTrue(disconnected > superInit, "hook must not run right after super()");
        for (String field : new String[]{"field_146307_h", "field_146306_a", "field_146304_f"}) {
            int assigned = indexOfFieldPut(code, field);
            assertTrue(assigned >= 0, "expected field assignment: " + field);
            assertTrue(disconnected > assigned, "onDisconnected must observe " + field);
        }
        assertTrue(indexOf(code, Opcodes.INVOKESTATIC, AUTO, "onDisconnected") < indexOfOpcodeAfter(code, disconnected, Opcodes.RETURN),
                "hook runs before constructor return");
    }

    @Test void guiDisconnectedAnyKeyCancels() throws Exception {
        ClassNode cn = transform("net.minecraft.client.gui.GuiDisconnected");
        MethodNode key = find(cn, "func_73869_a", "(CI)V");
        assertNotNull(key);
        List<AbstractInsnNode> code = real(key);
        assertEquals(Opcodes.INVOKESTATIC, code.get(0).getOpcode());
        MethodInsnNode call = (MethodInsnNode) code.get(0);
        assertEquals(AUTO, call.owner);
        assertEquals("markUserCancel", call.name);
        MethodNode action = find(cn, "func_146284_a", "(Lnet/minecraft/client/gui/GuiButton;)V");
        assertNotNull(action);
        assertTrue(indexOf(real(action), Opcodes.INVOKESTATIC, AUTO, "markUserCancel") >= 0);
    }

    @Test void playHandlerMarksJoinSuccessAtJoinGame() throws Exception {
        ClassNode cn = transform("net.minecraft.client.network.NetHandlerPlayClient");
        MethodNode join = find(cn, "func_147282_a",
                "(Lnet/minecraft/network/play/server/S01PacketJoinGame;)V");
        assertNotNull(join, "Join Game handler must exist");
        List<AbstractInsnNode> code = real(join);
        assertEquals(Opcodes.INVOKESTATIC, code.get(0).getOpcode());
        MethodInsnNode call = (MethodInsnNode) code.get(0);
        assertEquals(AUTO, call.owner);
        assertEquals("markJoinSuccess", call.name);
        MethodNode ctor = find(cn, "<init>",
                "(Lnet/minecraft/client/Minecraft;Lnet/minecraft/client/gui/GuiScreen;Lnet/minecraft/network/NetworkManager;)V");
        assertNotNull(ctor);
        assertEquals(-1, indexOf(real(ctor), Opcodes.INVOKESTATIC, AUTO, "markJoinSuccess"),
                "constructing the play handler at login success must not end the reconnect episode");
    }

    private static ClassNode transform(String name) throws IOException {
        byte[] original = resource(name);
        assertNotNull(original, "mc-libs 1.7.10 classes are required for transformer tests");
        byte[] transformed = new AschersLinkTransformer().transform(name, name, original);
        ClassNode cn = new ClassNode();
        new ClassReader(transformed).accept(cn, 0);
        return cn;
    }

    private static byte[] resource(String name) throws IOException {
        InputStream in = ReconnectTransformerTest.class.getClassLoader().getResourceAsStream(name.replace('.', '/') + ".class");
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

    private static MethodNode find(ClassNode cn, String name, String desc) {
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

    private static int indexOf(List<AbstractInsnNode> code, int opcode, String owner, String name) {
        for (int i = 0; i < code.size(); i++) {
            AbstractInsnNode n = code.get(i);
            if (n.getOpcode() == opcode && n instanceof MethodInsnNode) {
                MethodInsnNode call = (MethodInsnNode) n;
                if (call.owner.equals(owner) && call.name.equals(name)) return i;
            }
        }
        return -1;
    }

    private static int indexOfFieldPut(List<AbstractInsnNode> code, String field) {
        for (int i = 0; i < code.size(); i++) {
            AbstractInsnNode n = code.get(i);
            if (n.getOpcode() == Opcodes.PUTFIELD && n instanceof org.objectweb.asm.tree.FieldInsnNode
                    && ((org.objectweb.asm.tree.FieldInsnNode) n).name.equals(field)) return i;
        }
        return -1;
    }

    private static int indexOfOpcodeAfter(List<AbstractInsnNode> code, int start, int opcode) {
        for (int i = start + 1; i < code.size(); i++) if (code.get(i).getOpcode() == opcode) return i;
        return -1;
    }
}
