package dev.keel.legacy.launchwrapper;

import net.minecraft.launchwrapper.IClassTransformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/** LaunchWrapper runs this after FML's SRG remapper. */
public final class NetworkTransformer implements IClassTransformer, Opcodes {
    private static final String HOOKS = "dev/keel/legacy/LegacyNetwork";
    private static final String NETTY = "io/netty/bootstrap/";
    private static final String FUTURE = "Lio/netty/channel/ChannelFuture;";
    private static final String PIPELINE = "io/netty/channel/ChannelPipeline";
    private static final String HANDLER_ARGS = "Ljava/lang/String;Ljava/lang/String;Lio/netty/channel/ChannelHandler;";

    @Override public byte[] transform(String name, String mapped, byte[] bytes) {
        boolean server = "net.minecraft.network.NetworkSystem".equals(mapped);
        boolean client = "net.minecraft.network.NetworkManager".equals(mapped);
        boolean login = "net.minecraft.server.network.NetHandlerLoginServer".equals(mapped);
        if (bytes == null || !(server || client || login)) return bytes;
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(ASM5, writer) {
            @Override public MethodVisitor visitMethod(int access, String method, String desc,
                                                       String signature, String[] exceptions) {
                MethodVisitor original = super.visitMethod(access, method, desc, signature, exceptions);
                if (client && method.equals("channelActive") && desc.equals("(Lio/netty/channel/ChannelHandlerContext;)V")) {
                    return new MethodVisitor(ASM5, original) {
                        @Override public void visitCode() {
                            super.visitCode();
                            super.visitVarInsn(ALOAD, 1);
                            super.visitMethodInsn(INVOKESTATIC, "dev/keel/legacy/StreamTotals", "install", desc, false);
                        }
                    };
                }
                if (client && method.equals("func_150727_a") && desc.equals("(Ljavax/crypto/SecretKey;)V")) {
                    return new MethodNode(ASM5, access, method, desc, signature, exceptions) {
                        @Override public void visitEnd() {
                            routeCiphers(this);
                            accept(original);
                        }
                    };
                }
                boolean bind = server && desc.equals("(Ljava/net/InetAddress;I)V");
                boolean connect = client && desc.startsWith("(Ljava/net/InetAddress;I");
                boolean accept = login && (method.equals("func_147326_c") || method.equals("tryAcceptPlayer"));
                if (!(bind || connect || accept)) return original;
                return new MethodVisitor(ASM5, original) {
                    @Override public void visitMethodInsn(int op, String owner, String call, String type, boolean itf) {
                        if (op == INVOKEVIRTUAL && ((bind && owner.equals(NETTY + "ServerBootstrap")
                                && call.equals("bind") && type.equals("()" + FUTURE))
                                || (connect && owner.equals(NETTY + "Bootstrap") && call.equals("connect")
                                && type.equals("(Ljava/net/InetAddress;I)" + FUTURE)))) {
                            super.visitMethodInsn(INVOKESTATIC, HOOKS, call, "(L" + owner + ";" + type.substring(1), false);
                            return;
                        }
                        super.visitMethodInsn(op, owner, call, type, itf);
                        // 1.12: adjust only the login compression threshold, leaving FML and TCP unchanged.
                        if (accept && owner.equals("net/minecraft/server/MinecraftServer") && type.equals("()I")
                                && (call.equals("func_175577_aI") || call.equals("getNetworkCompressionThreshold"))) {
                            super.visitVarInsn(ALOAD, 0);
                            super.visitMethodInsn(INVOKESTATIC, HOOKS, "threshold", "(ILjava/lang/Object;)I", false);
                        }
                    }
                };
            }
        }, 0);
        return writer.toByteArray();
    }

    /** Preserve the game's cipher instances and encrypted flag. Match both directions before editing. */
    private static void routeCiphers(MethodNode method) {
        MethodInsnNode[] calls = new MethodInsnNode[2];
        int count = 0;
        for (AbstractInsnNode node : method.instructions.toArray()) {
            if (node.getOpcode() != INVOKEINTERFACE) continue;
            MethodInsnNode call = (MethodInsnNode) node;
            if (!call.owner.equals(PIPELINE) || !call.name.equals("addBefore")
                    || !call.desc.equals("(" + HANDLER_ARGS + ")L" + PIPELINE + ";")) continue;
            AbstractInsnNode ctor = call.getPrevious();
            if (count == 2 || ctor.getOpcode() != INVOKESPECIAL
                    || !((MethodInsnNode) ctor).desc.equals("(Ljavax/crypto/Cipher;)V")) return;
            calls[count++] = call;
        }
        if (count != 2) return;
        int cipher = method.maxLocals++;
        for (MethodInsnNode call : calls) {
            AbstractInsnNode ctor = call.getPrevious();
            method.instructions.insertBefore(ctor, new InsnNode(DUP));
            method.instructions.insertBefore(ctor, new VarInsnNode(ASTORE, cipher));
            method.instructions.insertBefore(call, new VarInsnNode(ALOAD, cipher));
            method.instructions.set(call, new MethodInsnNode(INVOKESTATIC, HOOKS, "installCipher",
                    "(L" + PIPELINE + ";" + HANDLER_ARGS + "Ljavax/crypto/Cipher;)L" + PIPELINE + ";", false));
        }
    }
}
