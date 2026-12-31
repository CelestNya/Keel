package dev.ascherslink.legacy.asm;

import net.minecraft.launchwrapper.IClassTransformer;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AschersLink ASM transformer (runs after Keel's NetworkTransformer via KeelPlugin list).
 * All hook callbacks live in AschersLink classes and catch their own Throwable so hooks never break vanilla flow.
 */
public final class AschersLinkTransformer implements IClassTransformer, Opcodes {
    private static final String SH = "dev/ascherslink/legacy/hook/ServerHooks";
    private static final String CH = "dev/ascherslink/legacy/hook/ConnectHooks";
    private static final String AR = "dev/ascherslink/legacy/hook/AutoReconnect";
    private static final String FH = "dev/ascherslink/legacy/hook/FrameHooks";
    private static final String PH = "dev/ascherslink/legacy/hook/PacingHook";
    private static final String LGH = "dev/ascherslink/legacy/gui/LanGuiHelper";
    private static final String SFH = "dev/ascherslink/legacy/gui/ServerFormHooks";
    private static final String LDTO = "dev/ascherslink/legacy/fcc/LibDeflateDeflater";
    private static final String DEFLATER = "java/util/zip/Deflater";
    private static final Type[] CHAR_INT = {Type.CHAR_TYPE, Type.INT_TYPE};
    private static final Type[] THREE_INT = {Type.INT_TYPE, Type.INT_TYPE, Type.INT_TYPE};

    @Override public byte[] transform(String name, String transformedName, byte[] basicClass) {
        if (basicClass == null) return null;
        String cls = transformedName != null ? transformedName : name;
        if (!isTarget(cls)) return basicClass;
        try {
            ClassReader reader = new ClassReader(basicClass);
            ClassNode cn = new ClassNode(ASM5);
            reader.accept(cn, 0);
            apply(cn, cls);
            ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
            cn.accept(writer);
            // Never run CheckClassAdapter/SimpleVerifier inside LaunchClassLoader transformer stage:
            // SimpleVerifier calls Class.forName on MC classes and causes ClassCircularityError.
            return writer.toByteArray();
        } catch (Throwable failure) {
            StringWriter sw = new StringWriter();
            failure.printStackTrace(new PrintWriter(sw));
            System.err.println("[AschersLink] Transformer failed on " + cls + ", keeping original class:\n" + sw);
            return basicClass;
        }
    }

    private static boolean isTarget(String cls) {
        switch (cls) {
            case "net.minecraft.client.multiplayer.ServerData":
            case "net.minecraft.server.integrated.IntegratedServer":
            case "net.minecraft.server.management.ServerConfigurationManager":
            case "net.minecraft.entity.player.EntityPlayerMP":
            case "net.minecraft.network.NetworkManager$2":
            case "net.minecraft.network.NetworkSystem$1":
            case "net.minecraft.network.NetworkManager":
            case "net.minecraft.util.MessageSerializer2":
            case "net.minecraft.util.MessageDeserializer2":
            case "net.minecraft.command.ServerCommandManager":
            case "net.minecraft.client.multiplayer.GuiConnecting":
            case "net.minecraft.client.network.NetHandlerPlayClient":
            case "net.minecraft.client.gui.GuiDisconnected":
            case "net.minecraft.network.play.server.S21PacketChunkData":
            case "net.minecraft.network.play.server.S26PacketMapChunkBulk":
            case "net.minecraft.client.gui.GuiShareToLan":
            case "net.minecraft.client.gui.GuiOptions":
            case "net.minecraft.client.gui.GuiScreenAddServer":
            case "net.minecraft.client.gui.GuiScreenServerList":
                return true;
            default:
                return false;
        }
    }

    private static void apply(ClassNode cn, String cls) {
        switch (cls) {
            case "net.minecraft.client.multiplayer.ServerData": hookServerData(cn); break;
            case "net.minecraft.server.integrated.IntegratedServer": hookIntegratedServer(cn); break;
            case "net.minecraft.server.management.ServerConfigurationManager": hookScm(cn); break;
            case "net.minecraft.entity.player.EntityPlayerMP": hookPlayerPacing(cn); break;
            case "net.minecraft.network.NetworkManager$2":
            case "net.minecraft.network.NetworkSystem$1":
                hookChannelInit(cn); break;
            case "net.minecraft.network.NetworkManager": hookNetworkManager(cn); break;
            case "net.minecraft.util.MessageSerializer2": hookFrameLength(cn, true); break;
            case "net.minecraft.util.MessageDeserializer2": hookFrameLength(cn, false); break;
            case "net.minecraft.command.ServerCommandManager": hookCommandManager(cn); break;
            case "net.minecraft.client.multiplayer.GuiConnecting": hookGuiConnecting(cn); break;
            case "net.minecraft.client.network.NetHandlerPlayClient": hookPlayClient(cn); break;
            case "net.minecraft.client.gui.GuiDisconnected": hookGuiDisconnected(cn); break;
            case "net.minecraft.network.play.server.S21PacketChunkData":
            case "net.minecraft.network.play.server.S26PacketMapChunkBulk":
                hookChunkDeflater(cn); break;
            case "net.minecraft.client.gui.GuiShareToLan": hookShareGui(cn); break;
            case "net.minecraft.client.gui.GuiOptions": hookOptionsGui(cn); break;
            case "net.minecraft.client.gui.GuiScreenAddServer": hookServerForm(cn, true); break;
            case "net.minecraft.client.gui.GuiScreenServerList": hookServerForm(cn, false); break;
            default: break;
        }
    }

    private static void hookServerData(ClassNode cn) {
        boolean hasField = false;
        for (Object o : cn.fields) if (((FieldNode) o).name.equals("aschersUdpEndpoint")) hasField = true;
        if (!hasField) cn.fields.add(new FieldNode(ACC_PUBLIC, "aschersUdpEndpoint", "Ljava/lang/String;", null, null));

        MethodNode write = AsmHooks.findMethod(cn, "func_78836_a", "()Lnet/minecraft/nbt/NBTTagCompound;");
        AsmHooks.insertBeforeReturns(write, ARETURN, () -> AsmHooks.ins(
                new InsnNode(DUP), new VarInsnNode(ALOAD, 0),
                new MethodInsnNode(INVOKESTATIC, SH, "writeUdpNbt", "(Ljava/lang/Object;Ljava/lang/Object;)V", false)));

        MethodNode read = AsmHooks.findMethod(cn, "func_78837_a", "(Lnet/minecraft/nbt/NBTTagCompound;)Lnet/minecraft/client/multiplayer/ServerData;");
        AsmHooks.insertBeforeReturns(read, ARETURN, () -> AsmHooks.ins(
                new InsnNode(DUP), new VarInsnNode(ALOAD, 0),
                new MethodInsnNode(INVOKESTATIC, SH, "readUdpNbt", "(Ljava/lang/Object;Ljava/lang/Object;)V", false)));

        MethodNode copy = AsmHooks.findMethod(cn, "func_152583_a", "(Lnet/minecraft/client/multiplayer/ServerData;)V");
        AsmHooks.insertBeforeReturns(copy, RETURN, () -> AsmHooks.ins(
                new VarInsnNode(ALOAD, 0), new VarInsnNode(ALOAD, 1),
                new MethodInsnNode(INVOKESTATIC, SH, "copyUdp", "(Ljava/lang/Object;Ljava/lang/Object;)V", false)));
    }

    private static void hookIntegratedServer(ClassNode cn) {
        MethodNode m = AsmHooks.findMethod(cn, "func_71206_a", "(Lnet/minecraft/world/WorldSettings$GameType;Z)Ljava/lang/String;");
        if (m == null) return;
        AsmHooks.insertAtEntry(m, AsmHooks.ins(
                new VarInsnNode(ALOAD, 0),
                new MethodInsnNode(INVOKESTATIC, SH, "onShareToLan", "(Ljava/lang/Object;)V", false)));
        for (AbstractInsnNode n = m.instructions.getFirst(); n != null; n = n.getNext()) {
            if (n instanceof MethodInsnNode) {
                MethodInsnNode mi = (MethodInsnNode) n;
                if (mi.getOpcode() == INVOKESTATIC && mi.owner.equals("net/minecraft/util/HttpUtil") && mi.name.equals("func_76181_a")) {
                    m.instructions.insertBefore(mi, AsmHooks.ins(new VarInsnNode(ALOAD, 0),
                            new MethodInsnNode(INVOKESTATIC, SH, "pickLanPort", "(Ljava/lang/Object;)I", false)));
                    m.instructions.remove(mi);
                    return;
                }
            }
        }
    }

    private static void hookScm(ClassNode cn) {
        MethodNode m = AsmHooks.findMethod(cn, "func_148542_a", "(Ljava/net/SocketAddress;Lcom/mojang/authlib/GameProfile;)Ljava/lang/String;");
        if (m == null) return;
        for (AbstractInsnNode n = m.instructions.getFirst(); n != null; n = n.getNext()) {
            if (n instanceof MethodInsnNode) {
                MethodInsnNode mi = (MethodInsnNode) n;
                if (mi.getOpcode() == INVOKEVIRTUAL && mi.name.equals("func_152607_e")
                        && mi.desc.equals("(Lcom/mojang/authlib/GameProfile;)Z")) {
                    m.instructions.set(mi, new MethodInsnNode(INVOKESTATIC, SH, "checkVanillaWhitelist",
                            "(Ljava/lang/Object;Ljava/lang/Object;)Z", false));
                    break;
                }
            }
        }
        AsmHooks.insertBeforeReturns(m, ARETURN, () -> AsmHooks.ins(
                new VarInsnNode(ALOAD, 2),
                new MethodInsnNode(INVOKESTATIC, SH, "filterWhitelist", "(Ljava/lang/String;Ljava/lang/Object;)Ljava/lang/String;", false)));
    }

    private static void hookPlayerPacing(ClassNode cn) {
        MethodNode m = AsmHooks.findMethod(cn, "func_70071_h_", "()V");
        if (m == null) return;
        for (AbstractInsnNode n = m.instructions.getFirst(); n != null; n = n.getNext()) {
            if (n instanceof MethodInsnNode) {
                MethodInsnNode mi = (MethodInsnNode) n;
                if (mi.getOpcode() == INVOKESTATIC && mi.owner.equals("net/minecraft/network/play/server/S26PacketMapChunkBulk")
                        && mi.name.equals("func_149258_c")) {
                    // Stack after original call is [count, limit]; push player -> [count, limit, player] -> limit(int, Object).
                    m.instructions.insert(mi, AsmHooks.ins(
                            new VarInsnNode(ALOAD, 0),
                            new MethodInsnNode(INVOKESTATIC, PH, "limit", "(ILjava/lang/Object;)I", false)));
                    return;
                }
            }
        }
    }

    private static void hookChannelInit(ClassNode cn) {
        for (Object mo : cn.methods) {
            MethodNode m = (MethodNode) mo;
            if (!m.desc.equals("(Lio/netty/channel/Channel;)V")) continue;
            for (AbstractInsnNode n = m.instructions.getFirst(); n != null; n = n.getNext()) {
                if (n instanceof MethodInsnNode) {
                    MethodInsnNode mi = (MethodInsnNode) n;
                    if (mi.owner.equals("io/netty/handler/timeout/ReadTimeoutHandler") && mi.name.equals("<init>")
                            && mi.desc.equals("(I)V")) {
                        for (AbstractInsnNode prev = mi.getPrevious(); prev != null; prev = prev.getPrevious()) {
                            if (prev instanceof IntInsnNode) {
                                ((IntInsnNode) prev).operand = 120;
                                break;
                            }
                        }
                    }
                } else if (n instanceof FieldInsnNode) {
                    FieldInsnNode fi = (FieldInsnNode) n;
                    if (fi.getOpcode() == GETSTATIC && fi.owner.equals("io/netty/channel/ChannelOption")
                            && fi.name.equals("TCP_NODELAY")) {
                        int steps = 0;
                        for (AbstractInsnNode next = fi.getNext(); next != null && steps < 5; next = next.getNext(), steps++) {
                            if (next.getOpcode() == ICONST_0) {
                                m.instructions.set(next, new InsnNode(ICONST_1));
                                break;
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Vanilla 1.7.10 reads/writes a single length prefix with at most 3 VarInt bytes (~2 MiB frames).
     * On plain fallback TCP connections widen this to 5 bytes (8 MiB cap, NetFix compatibility).
     * Keel sessions keep their own framing; if a vanilla codec is still on such a pipeline it retains
     * the 3-byte budget. Both directions also enforce the 8 MiB frame cap before allocating.
     */
    private static void hookFrameLength(ClassNode cn, boolean encoder) {
        String desc = encoder
                ? "(Lio/netty/channel/ChannelHandlerContext;Lio/netty/buffer/ByteBuf;Lio/netty/buffer/ByteBuf;)V"
                : "(Lio/netty/channel/ChannelHandlerContext;Lio/netty/buffer/ByteBuf;Ljava/util/List;)V";
        MethodNode m = AsmHooks.findMethod(cn, encoder ? "encode" : "decode", desc);
        if (m == null) return;
        // Every fixed 3-byte prefix literal in these two methods is either the array size, the
        // serializer's width guard, or its error message; all become connection-aware.
        java.util.List<AbstractInsnNode> widthSites = new java.util.ArrayList<>();
        for (AbstractInsnNode n = m.instructions.getFirst(); n != null; n = n.getNext()) {
            if (n.getOpcode() == ICONST_3) widthSites.add(n);
        }
        for (AbstractInsnNode site : widthSites) {
            m.instructions.insertBefore(site, AsmHooks.ins(
                    new VarInsnNode(ALOAD, 1),
                    new MethodInsnNode(INVOKESTATIC, FH, "maxLengthBytes",
                            "(Lio/netty/channel/ChannelHandlerContext;)I", false)));
            m.instructions.remove(site);
        }
        // Cap the measured payload (encoder) or parsed declared length (decoder) right after its
        // local variable is stored, before any buffer allocation follows the length.
        for (AbstractInsnNode n = m.instructions.getFirst(); n != null; n = n.getNext()) {
            if (!(n instanceof MethodInsnNode)) continue;
            MethodInsnNode mi = (MethodInsnNode) n;
            boolean measured = encoder
                    ? mi.getOpcode() == INVOKEVIRTUAL && mi.owner.equals("io/netty/buffer/ByteBuf")
                            && mi.name.equals("readableBytes") && mi.desc.equals("()I")
                    : mi.getOpcode() == INVOKEVIRTUAL && mi.owner.equals("net/minecraft/network/PacketBuffer")
                            && mi.name.equals("func_150792_a") && mi.desc.equals("()I");
            if (!measured) continue;
            AbstractInsnNode next = mi.getNext();
            while (next != null && next.getOpcode() < 0) next = next.getNext();
            if (next instanceof VarInsnNode && next.getOpcode() == ISTORE) {
                int slot = ((VarInsnNode) next).var;
                m.instructions.insert(next, AsmHooks.ins(
                        new VarInsnNode(ILOAD, slot),
                        new MethodInsnNode(INVOKESTATIC, FH, encoder ? "checkOutbound" : "checkInbound", "(I)V", false)));
            }
            break;
        }
    }

    private static void hookNetworkManager(ClassNode cn) {
        MethodNode process = AsmHooks.findMethod(cn, "func_74428_b", "()V");
        if (process != null) {
            for (AbstractInsnNode n = process.instructions.getFirst(); n != null; n = n.getNext()) {
                if (n.getOpcode() == SIPUSH && n instanceof IntInsnNode && ((IntInsnNode) n).operand == 1000) {
                    ((IntInsnNode) n).operand = 5000;
                    break;
                }
            }
        }
        MethodNode active = AsmHooks.findMethod(cn, "channelActive", "(Lio/netty/channel/ChannelHandlerContext;)V");
        AsmHooks.insertBeforeReturns(active, RETURN, () -> AsmHooks.ins(
                new VarInsnNode(ALOAD, 1),
                new MethodInsnNode(INVOKESTATIC, "dev/ascherslink/legacy/AschersLink", "onChannelActive", "(Ljava/lang/Object;)V", false)));
    }

    private static void hookCommandManager(ClassNode cn) {
        MethodNode ctor = AsmHooks.findMethod(cn, "<init>", "()V");
        AsmHooks.insertAfterSuperInit(cn, ctor, AsmHooks.ins(
                new VarInsnNode(ALOAD, 0),
                new MethodInsnNode(INVOKESTATIC, "net/minecraft/server/MinecraftServer", "func_71276_C", "()Lnet/minecraft/server/MinecraftServer;", false),
                new MethodInsnNode(INVOKESTATIC, "dev/ascherslink/legacy/command/AschersCommand", "register", "(Ljava/lang/Object;Ljava/lang/Object;)V", false)));
    }

    private static void hookGuiConnecting(ClassNode cn) {
        MethodNode m = AsmHooks.findMethod(cn, "func_146367_a", "(Ljava/lang/String;I)V");
        AsmHooks.insertAtEntry(m, AsmHooks.ins(
                new VarInsnNode(ALOAD, 0), new VarInsnNode(ALOAD, 1), new VarInsnNode(ILOAD, 2),
                new MethodInsnNode(INVOKESTATIC, CH, "onGuiConnecting", "(Ljava/lang/Object;Ljava/lang/String;I)V", false)));
    }

    /** Entering the PLAY handler means the connection succeeded; end the auto-reconnect episode. */
    private static void hookPlayClient(ClassNode cn) {
        MethodNode ctor = AsmHooks.findMethod(cn, "<init>",
                "(Lnet/minecraft/client/Minecraft;Lnet/minecraft/client/gui/GuiScreen;Lnet/minecraft/network/NetworkManager;)V");
        AsmHooks.insertBeforeReturns(ctor, RETURN, () -> AsmHooks.ins(
                new MethodInsnNode(INVOKESTATIC, AR, "markJoinSuccess", "()V", false)));
    }

    private static void hookGuiDisconnected(ClassNode cn) {
        // GuiDisconnected's constructor assigns its reason/message/parent fields AFTER super().
        // Reading them there would see an empty reason and a null parent screen, so run the
        // reconnect decision at constructor return, once the object is fully populated.
        for (Object mo : cn.methods) {
            MethodNode m = (MethodNode) mo;
            if (m.name.equals("<init>")) {
                AsmHooks.insertBeforeReturns(m, RETURN, () -> AsmHooks.ins(
                        new VarInsnNode(ALOAD, 0),
                        new MethodInsnNode(INVOKESTATIC, AR, "onDisconnected", "(Ljava/lang/Object;)V", false)));
            }
        }
        MethodNode action = AsmHooks.findMethod(cn, "func_146284_a", "(Lnet/minecraft/client/gui/GuiButton;)V");
        AsmHooks.insertBeforeReturns(action, RETURN, () -> AsmHooks.ins(
                new MethodInsnNode(INVOKESTATIC, AR, "markUserCancel", "()V", false)));
        // GuiDisconnected.func_73869_a is an empty override: any key (Esc included) reaches it.
        MethodNode key = AsmHooks.findMethod(cn, "func_73869_a", "(CI)V");
        AsmHooks.insertAtEntry(key, AsmHooks.ins(
                new MethodInsnNode(INVOKESTATIC, AR, "markUserCancel", "()V", false)));
    }

    private static void hookChunkDeflater(ClassNode cn) {
        if (Boolean.getBoolean("ascherslink.fcc.asm.off")) return;
        for (Object mo : cn.methods) {
            MethodNode m = (MethodNode) mo;
            for (AbstractInsnNode n = m.instructions.getFirst(); n != null; n = n.getNext()) {
                if (n instanceof TypeInsnNode) {
                    TypeInsnNode ti = (TypeInsnNode) n;
                    if (ti.getOpcode() == NEW && ti.desc.equals(DEFLATER)) ti.desc = LDTO;
                } else if (n instanceof MethodInsnNode) {
                    MethodInsnNode mi = (MethodInsnNode) n;
                    if (mi.getOpcode() == INVOKESPECIAL && mi.owner.equals(DEFLATER) && mi.name.equals("<init>")) {
                        mi.owner = LDTO;
                    }
                }
            }
        }
    }

    private static void hookShareGui(ClassNode cn) {
        AsmHooks.insertBeforeReturns(AsmHooks.findMethod(cn, "func_73866_w_", "()V"), RETURN, () -> AsmHooks.ins(
                new VarInsnNode(ALOAD, 0),
                new MethodInsnNode(INVOKESTATIC, LGH, "initShare", "(Ljava/lang/Object;)V", false)));
        AsmHooks.insertEntryGuard(cn, AsmHooks.findMethod(cn, "func_146284_a", "(Lnet/minecraft/client/gui/GuiButton;)V"),
                LGH, "shareActionPre", "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                () -> AsmHooks.ins(new VarInsnNode(ALOAD, 0), new VarInsnNode(ALOAD, 1)));

        MethodNode draw = AsmHooks.findMethod(cn, "func_73863_a", "(IIF)V");
        if (draw != null) {
            Map<Integer, Integer> ys = new LinkedHashMap<>();
            ys.put(50, 12);
            ys.put(82, 158);
            AsmHooks.remapDrawY(draw, ys);
        }
        AsmHooks.insertBeforeReturns(draw, RETURN, () -> AsmHooks.ins(
                new VarInsnNode(ALOAD, 0), new VarInsnNode(ILOAD, 1), new VarInsnNode(ILOAD, 2),
                new MethodInsnNode(INVOKESTATIC, LGH, "drawShare", "(Ljava/lang/Object;II)V", false)));

        AsmHooks.addGuardedBridgeMethod(cn, "func_73869_a", "(CI)V", LGH, "keySharePre", "(Ljava/lang/Object;II)Z", CHAR_INT);
        AsmHooks.addGuardedBridgeMethod(cn, "func_73864_a", "(III)V", LGH, "mouseSharePre", "(Ljava/lang/Object;III)Z", THREE_INT);
        if (AsmHooks.findMethod(cn, "func_73876_c", "()V") == null) {
            AsmHooks.addBridgeMethod(cn, "func_73876_c", "()V", "()V", LGH, "tickShare", "(Ljava/lang/Object;)V", new Type[0]);
        }
    }

    private static void hookOptionsGui(ClassNode cn) {
        AsmHooks.insertBeforeReturns(AsmHooks.findMethod(cn, "func_73866_w_", "()V"), RETURN, () -> AsmHooks.ins(
                new VarInsnNode(ALOAD, 0),
                new MethodInsnNode(INVOKESTATIC, LGH, "initOptions", "(Ljava/lang/Object;)V", false)));
        AsmHooks.insertEntryGuard(cn, AsmHooks.findMethod(cn, "func_146284_a", "(Lnet/minecraft/client/gui/GuiButton;)V"),
                LGH, "optionsActionPre", "(Ljava/lang/Object;Ljava/lang/Object;)Z",
                () -> AsmHooks.ins(new VarInsnNode(ALOAD, 0), new VarInsnNode(ALOAD, 1)));
    }

    private static void hookServerForm(ClassNode cn, boolean addServer) {
        AsmHooks.insertBeforeReturns(AsmHooks.findMethod(cn, "func_73866_w_", "()V"), RETURN, () -> AsmHooks.ins(
                new VarInsnNode(ALOAD, 0),
                new MethodInsnNode(INVOKESTATIC, SFH, "initForm", "(Ljava/lang/Object;)V", false)));
        MethodNode draw = AsmHooks.findMethod(cn, "func_73863_a", "(IIF)V");
        if (addServer && draw != null) {
            Map<Integer, Integer> ys = new LinkedHashMap<>();
            ys.put(53, 35);
            ys.put(94, 73);
            AsmHooks.remapDrawY(draw, ys);
        } else if (!addServer && draw != null) {
            Map<Integer, Integer> ys = new LinkedHashMap<>();
            ys.put(100, 104);
            AsmHooks.remapDrawY(draw, ys);
        }
        AsmHooks.insertBeforeReturns(draw, RETURN, () -> AsmHooks.ins(
                new VarInsnNode(ALOAD, 0),
                new MethodInsnNode(INVOKESTATIC, SFH, "drawForm", "(Ljava/lang/Object;)V", false)));

        AsmHooks.insertEntryGuard(cn, AsmHooks.findMethod(cn, "func_73869_a", "(CI)V"),
                SFH, "keyFormPre", "(Ljava/lang/Object;II)Z",
                () -> AsmHooks.ins(new VarInsnNode(ALOAD, 0), new VarInsnNode(ILOAD, 1), new VarInsnNode(ILOAD, 2)));
        AsmHooks.insertEntryGuard(cn, AsmHooks.findMethod(cn, "func_73864_a", "(III)V"),
                SFH, "mouseFormPre", "(Ljava/lang/Object;III)Z",
                () -> AsmHooks.ins(new VarInsnNode(ALOAD, 0), new VarInsnNode(ILOAD, 1), new VarInsnNode(ILOAD, 2), new VarInsnNode(ILOAD, 3)));

        MethodNode action = AsmHooks.findMethod(cn, "func_146284_a", "(Lnet/minecraft/client/gui/GuiButton;)V");
        if (action != null) {
            for (AbstractInsnNode n = action.instructions.getFirst(); n != null; n = n.getNext()) {
                if (n.getOpcode() == PUTFIELD && n instanceof FieldInsnNode) {
                    FieldInsnNode fi = (FieldInsnNode) n;
                    if (fi.name.equals("field_78845_b")) {
                        action.instructions.insert(n, AsmHooks.ins(new VarInsnNode(ALOAD, 0),
                                new MethodInsnNode(INVOKESTATIC, SFH, "afterIpSet", "(Ljava/lang/Object;)V", false)));
                    }
                }
            }
        }
    }
}
