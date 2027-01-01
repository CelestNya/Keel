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
        if (bytes != null && ("net.minecraft.server.management.ServerConfigurationManager".equals(mapped)
                || "net.minecraft.server.management.PlayerList".equals(mapped))) return playerList(bytes);
        boolean server = "net.minecraft.network.NetworkSystem".equals(mapped);
        //? if cpwfml {
        /*boolean remote = "net.minecraft.network.NetworkSystem$1".equals(mapped);
        *///?} else {
        boolean remote = false;
        //?}
        boolean client = "net.minecraft.network.NetworkManager".equals(mapped);
        boolean login = "net.minecraft.server.network.NetHandlerLoginServer".equals(mapped);
        boolean encoder = "net.minecraft.util.MessageSerializer".equals(mapped) || "net.minecraft.network.NettyPacketEncoder".equals(mapped);
        boolean decoder = "net.minecraft.util.MessageDeserializer".equals(mapped) || "net.minecraft.network.NettyPacketDecoder".equals(mapped);
        boolean commands = "net.minecraft.command.ServerCommandManager".equals(mapped);
        boolean gui = "net.minecraft.client.renderer.EntityRenderer".equals(mapped);
        boolean chat = "net.minecraft.client.entity.EntityClientPlayerMP".equals(mapped)
                || "net.minecraft.client.entity.EntityPlayerSP".equals(mapped);
        boolean keyboard = "net.minecraft.client.Minecraft".equals(mapped);
        boolean options = "net.minecraft.client.settings.GameSettings".equals(mapped);
        boolean bulk = "net.minecraft.server.management.PlayerManager".equals(mapped);
        boolean shared = "net.minecraft.server.management.PlayerChunkMap".equals(mapped);
        boolean keepAlive = "net.minecraft.network.NetHandlerPlayServer".equals(mapped);
        if (bytes == null || !(server || remote || client || login || encoder || decoder || commands || gui || options
                || bulk || shared || keepAlive || keyboard || chat)) return bytes;
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new ClassVisitor(ASM5, writer) {
            @Override public MethodVisitor visitMethod(int access, String method, String desc,
                                                       String signature, String[] exceptions) {
                MethodVisitor original = super.visitMethod(access, method, desc, signature, exceptions);
                if (chat && method.equals("func_71165_d") && desc.equals("(Ljava/lang/String;)V")) {
                    return new MethodVisitor(ASM5, original) {
                        @Override public void visitCode() {
                            super.visitCode();
                            org.objectweb.asm.Label forward = new org.objectweb.asm.Label();
                            super.visitVarInsn(ALOAD, 1);
                            super.visitMethodInsn(INVOKESTATIC, "dev/keel/legacy/LegacyHud", "command",
                                    "(Ljava/lang/String;)Z", false);
                            super.visitJumpInsn(IFEQ, forward);
                            super.visitInsn(RETURN);
                            super.visitLabel(forward);
                            super.visitFrame(F_NEW, 2, new Object[]{reader.getClassName(), "java/lang/String"}, 0, null);
                        }
                    };
                }
                //? if cpwfml {
                /*if (remote && method.equals("initChannel") && desc.equals("(Lio/netty/channel/Channel;)V")) {
                    return new MethodVisitor(ASM5, original) {
                        @Override public void visitMethodInsn(int op, String owner, String call, String type, boolean itf) {
                            if (op == INVOKEINTERFACE && owner.equals("java/util/List") && call.equals("add")
                                    && type.equals("(Ljava/lang/Object;)Z")) {
                                super.visitVarInsn(ALOAD, 1);
                                super.visitMethodInsn(INVOKESTATIC, HOOKS, "deferRegistration",
                                        "(Ljava/util/List;Ljava/lang/Object;Lio/netty/channel/Channel;)Z", false);
                                return;
                            }
                            super.visitMethodInsn(op, owner, call, type, itf);
                        }
                    };
                }
                *///?}
                //? if !cpwfml {
                if (keyboard && method.equals("func_184122_c") && desc.equals("(I)Z")) {
                    return new MethodVisitor(ASM5, original) {
                        @Override public void visitInsn(int op) {
                            if (op == IRETURN) {
                                super.visitVarInsn(ILOAD, 1);
                                super.visitInsn(ICONST_0);
                                super.visitMethodInsn(INVOKESTATIC, "org/lwjgl/input/Keyboard", "isRepeatEvent", "()Z", false);
                                super.visitMethodInsn(INVOKESTATIC, "dev/keel/legacy/LegacyHud", "debugKey", "(ZIIZ)Z", false);
                            }
                            super.visitInsn(op);
                        }
                    };
                }
                //?}
                if (bulk && method.equals("func_72691_b")) {
                    return new MethodVisitor(ASM5, original) {
                        @Override public void visitInsn(int op) {
                            if (op == RETURN) {
                                super.visitVarInsn(ALOAD, 1);
                                super.visitMethodInsn(INVOKESTATIC, "dev/keel/legacy/TrackingOrder", "bulk", "(Ljava/lang/Object;)V", false);
                            }
                            super.visitInsn(op);
                        }
                    };
                }
                if (shared && method.equals("func_72693_b")) {
                    return new MethodVisitor(ASM5, original) {
                        @Override public void visitMethodInsn(int op, String owner, String call, String type, boolean itf) {
                            boolean sort = owner.equals("java/util/Collections") && call.equals("sort")
                                    && type.equals("(Ljava/util/List;Ljava/util/Comparator;)V");
                            if (sort) super.visitInsn(DUP2);
                            super.visitMethodInsn(op, owner, call, type, itf);
                            if (sort) {
                                super.visitInsn(POP);
                                super.visitMethodInsn(INVOKESTATIC, "dev/keel/legacy/TrackingOrder", "shared", "(Ljava/util/List;)V", false);
                            }
                        }
                    };
                }
                if (keepAlive && method.equals("func_73660_a")) {
                    return new MethodVisitor(ASM5, original) {
                        @Override public void visitLdcInsn(Object value) {
                            super.visitLdcInsn(value);
                            if (Long.valueOf(15000).equals(value)) {
                                super.visitVarInsn(ALOAD, 0);
                                super.visitMethodInsn(INVOKESTATIC, "dev/keel/legacy/TrackingOrder", "deadline", "(JLjava/lang/Object;)J", false);
                            }
                        }
                    };
                }
                if (options && method.equals("func_74300_a")) {
                    return new MethodVisitor(ASM5, original) {
                        @Override public void visitCode() {
                            super.visitCode();
                            super.visitVarInsn(ALOAD, 0);
                            super.visitMethodInsn(INVOKESTATIC, "dev/keel/legacy/LegacyHud", "register", "(Ljava/lang/Object;)V", false);
                        }
                    };
                }
                if (gui && (method.equals("func_78480_b") || method.equals("func_181560_a"))) {
                    return new MethodVisitor(ASM5, original) {
                        @Override public void visitMethodInsn(int op, String owner, String call, String type, boolean itf) {
                            super.visitMethodInsn(op, owner, call, type, itf);
                            if (call.equals("func_73830_a") || call.equals("func_175180_a")) {
                                super.visitInsn(ACONST_NULL);
                                super.visitMethodInsn(INVOKESTATIC, "dev/keel/legacy/LegacyHud", "render", "(Ljava/lang/Object;)V", false);
                            }
                        }
                    };
                }
                if (commands && method.equals("<init>")) {
                    return new MethodVisitor(ASM5, original) {
                        @Override public void visitInsn(int op) {
                            if (op == RETURN) {
                                super.visitVarInsn(ALOAD, 0);
                                if (desc.equals("()V")) {
                                    super.visitMethodInsn(INVOKESTATIC, "net/minecraft/server/MinecraftServer", "func_71276_C",
                                            "()Lnet/minecraft/server/MinecraftServer;", false);
                                } else super.visitInsn(ACONST_NULL);
                                super.visitMethodInsn(INVOKESTATIC, "dev/keel/legacy/launchwrapper/Commands", "register",
                                        "(Ljava/lang/Object;Ljava/lang/Object;)V", false);
                            }
                            super.visitInsn(op);
                        }
                    };
                }
                if ((encoder && method.equals("encode") && desc.contains("Lnet/minecraft/network/Packet;"))
                        || (decoder && method.equals("decode") && desc.endsWith("Ljava/util/List;)V"))) {
                    return new MethodVisitor(ASM5, original) {
                        // The 1.12 SRG class discards unused arguments in its stack map frames.
                        // Keep the original parameters live for the hook at the end of the method.
                        @Override public void visitFrame(int type, int n, Object[] locals, int m, Object[] stack) {
                            Object[] live = java.util.Arrays.copyOf(locals, Math.max(n, 4));
                            org.objectweb.asm.Type[] args = org.objectweb.asm.Type.getArgumentTypes(desc);
                            for (int i = 0; i <= 3; i++) {
                                if (i >= n || live[i] == TOP) live[i] = i == 0 ? reader.getClassName() : args[i - 1].getInternalName();
                            }
                            super.visitFrame(type, live.length, live, m, stack);
                        }
                        private void hook(String name) {
                            for (int i = 1; i <= 3; i++) super.visitVarInsn(ALOAD, i);
                            super.visitMethodInsn(INVOKESTATIC, "dev/keel/legacy/LegacyPackets", name,
                                    desc.replace("Lnet/minecraft/network/Packet;", "Ljava/lang/Object;"), false);
                        }
                        @Override public void visitCode() {
                            super.visitCode();
                            if (decoder) hook("mark");
                        }
                        @Override public void visitInsn(int op) {
                            if (op == RETURN) hook(encoder ? "encoded" : "decoded");
                            super.visitInsn(op);
                        }
                    };
                }
                if (client && method.equals("channelActive") && desc.equals("(Lio/netty/channel/ChannelHandlerContext;)V")) {
                    return new MethodVisitor(ASM5, original) {
                        @Override public void visitCode() {
                            super.visitCode();
                            super.visitVarInsn(ALOAD, 1);
                            super.visitMethodInsn(INVOKESTATIC, "dev/keel/legacy/StreamTotals", "install", desc, false);
                        }
                        //? if cpwfml {
                        /*@Override public void visitInsn(int op) {
                            if (op == RETURN) {
                                super.visitVarInsn(ALOAD, 1);
                                super.visitMethodInsn(INVOKESTATIC, HOOKS, "finishRegistration", desc, false);
                            }
                            super.visitInsn(op);
                        }
                        *///?}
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
                if (server && method.equals("<init>") && desc.startsWith("(L")) {
                    return new MethodVisitor(ASM5, original) {
                        @Override public void visitInsn(int op) {
                            if (op == RETURN) {
                                super.visitVarInsn(ALOAD, 0);
                                super.visitVarInsn(ALOAD, 1);
                                super.visitMethodInsn(INVOKESTATIC, HOOKS, "linkListener",
                                        "(Ljava/lang/Object;Ljava/lang/Object;)V", false);
                            }
                            super.visitInsn(op);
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
                            if (bind) super.visitVarInsn(ALOAD, 0);
                            String args = bind ? "Ljava/lang/Object;)" + FUTURE : type.substring(1);
                            super.visitMethodInsn(INVOKESTATIC, HOOKS, call, "(L" + owner + ";" + args, false);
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
        }, ClassReader.EXPAND_FRAMES);
        return writer.toByteArray();
    }

    /** LaunchWrapper equivalent of PlayerListMixin. The original game owns the lifetime. */
    private static byte[] playerList(byte[] bytes) {
        ClassReader reader = new ClassReader(bytes);
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        String owner = reader.getClassName();
        String traffic = "dev/keel/legacy/LegacyTraffic";
        String field = "L" + traffic + ";";
        String snapshot = "()Ldev/keel/netty/ServerTraffic$Snapshot;";
        reader.accept(new ClassVisitor(ASM5, writer) {
            @Override public void visit(int version, int access, String name, String signature,
                                        String parent, String[] interfaces) {
                String[] all = java.util.Arrays.copyOf(interfaces, interfaces.length + 1);
                all[interfaces.length] = "dev/keel/netty/ServerTraffic$Source";
                super.visit(version, access, name, signature, parent, all);
                super.visitField(ACC_PRIVATE | ACC_FINAL, "keel$traffic", field, null, null).visitEnd();
            }

            @Override public MethodVisitor visitMethod(int access, String method, String desc,
                                                       String signature, String[] exceptions) {
                MethodVisitor original = super.visitMethod(access, method, desc, signature, exceptions);
                boolean init = method.equals("<init>");
                // Forge adds the play handler as a third parameter and renames the method.
                boolean join = (method.equals("initializeConnectionToPlayer") || method.equals("func_72355_a"))
                        && desc.startsWith("(Lnet/minecraft/network/NetworkManager;Lnet/minecraft/entity/player/EntityPlayerMP;");
                boolean tick = method.equals("func_72374_b") && desc.equals("()V");
                if (!init && !join && !tick) return original;
                return new MethodVisitor(ASM5, original) {
                    @Override public void visitCode() {
                        super.visitCode();
                        if (join) {
                            super.visitVarInsn(ALOAD, 0);
                            super.visitFieldInsn(GETFIELD, owner, "keel$traffic", field);
                            super.visitVarInsn(ALOAD, 1);
                            super.visitVarInsn(ALOAD, 2);
                            super.visitMethodInsn(INVOKEVIRTUAL, traffic, "joined", "(Ljava/lang/Object;Ljava/lang/Object;)V", false);
                        }
                    }

                    @Override public void visitInsn(int op) {
                        if (op == RETURN && init) {
                            super.visitVarInsn(ALOAD, 0);
                            super.visitTypeInsn(NEW, traffic);
                            super.visitInsn(DUP);
                            super.visitMethodInsn(INVOKESPECIAL, traffic, "<init>", "()V", false);
                            super.visitFieldInsn(PUTFIELD, owner, "keel$traffic", field);
                        } else if (op == RETURN && tick) {
                            super.visitVarInsn(ALOAD, 0);
                            super.visitFieldInsn(GETFIELD, owner, "keel$traffic", field);
                            super.visitVarInsn(ALOAD, 0);
                            super.visitMethodInsn(INVOKEVIRTUAL, traffic, "tick", "(Ljava/lang/Object;)V", false);
                        }
                        super.visitInsn(op);
                    }
                };
            }

            @Override public void visitEnd() {
                MethodVisitor getter = super.visitMethod(ACC_PUBLIC, "keel$hostTraffic", snapshot, null, null);
                getter.visitCode();
                getter.visitVarInsn(ALOAD, 0);
                getter.visitFieldInsn(GETFIELD, owner, "keel$traffic", field);
                getter.visitMethodInsn(INVOKEVIRTUAL, traffic, "snapshot", snapshot, false);
                getter.visitInsn(ARETURN);
                getter.visitMaxs(0, 0);
                getter.visitEnd();
                super.visitEnd();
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
