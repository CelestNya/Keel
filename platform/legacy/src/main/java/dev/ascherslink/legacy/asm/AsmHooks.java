package dev.ascherslink.legacy.asm;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** ASM tree helpers. Every inserted block is either straight-line or carries an explicit F_NEW frame. */
public final class AsmHooks implements Opcodes {
    private AsmHooks() {}

    public static MethodNode findMethod(ClassNode cn, String name, String desc) {
        for (Object o : cn.methods) {
            MethodNode m = (MethodNode) o;
            if (m.name.equals(name) && m.desc.equals(desc)) return m;
        }
        return null;
    }

    /** Inserts code immediately after the first non-self &lt;init&gt; call (after super/this init on stack). */
    public static void insertAfterSuperInit(ClassNode cn, MethodNode m, InsnList code) {
        if (m == null) return;
        for (AbstractInsnNode n = m.instructions.getFirst(); n != null; n = n.getNext()) {
            if (n instanceof MethodInsnNode) {
                MethodInsnNode mi = (MethodInsnNode) n;
                if (mi.getOpcode() == INVOKESPECIAL && mi.name.equals("<init>") && !mi.owner.equals(cn.name)) {
                    m.instructions.insert(mi, code);
                    return;
                }
            }
        }
    }

    public static void insertAtEntry(MethodNode m, InsnList code) {
        if (m == null || m.instructions.getFirst() == null) return;
        m.instructions.insertBefore(m.instructions.getFirst(), code);
    }

    /** Inserts fresh code (from supplier) before every matching return opcode. */
    public static void insertBeforeReturns(MethodNode m, int returnOpcode, Supplier<InsnList> code) {
        if (m == null) return;
        List<AbstractInsnNode> targets = new ArrayList<>();
        for (AbstractInsnNode n = m.instructions.getFirst(); n != null; n = n.getNext()) {
            if (n.getOpcode() == returnOpcode) targets.add(n);
        }
        for (AbstractInsnNode t : targets) {
            m.instructions.insertBefore(t, code.get());
        }
    }

    /**
     * Entry guard: if static helper(pre-args...) returns true, RETURN immediately and skip the original body.
     * Only for non-constructor methods without long/double parameters.
     */
    public static void insertEntryGuard(ClassNode cn, MethodNode m, String helperOwner, String helperName,
                                        String helperDesc, Supplier<InsnList> argsLoader) {
        if (m == null) return;
        LabelNode proceed = new LabelNode();
        InsnList guard = new InsnList();
        guard.add(argsLoader.get());
        guard.add(new MethodInsnNode(INVOKESTATIC, helperOwner, helperName, helperDesc, false));
        guard.add(new JumpInsnNode(IFEQ, proceed));
        guard.add(new InsnNode(RETURN));
        guard.add(proceed);

        List<Object> locals = new ArrayList<>();
        locals.add(cn.name);
        for (Type arg : Type.getArgumentTypes(m.desc)) {
            switch (arg.getSort()) {
                case Type.OBJECT: locals.add(arg.getInternalName()); break;
                case Type.ARRAY: locals.add(arg.getDescriptor()); break;
                default: locals.add(INTEGER); break;
            }
        }
        guard.add(new FrameNode(F_NEW, locals.size(), locals.toArray(new Object[0]), 0, new Object[0]));
        m.instructions.insertBefore(m.instructions.getFirst(), guard);
    }

    public static InsnList ins(AbstractInsnNode... nodes) {
        InsnList list = new InsnList();
        for (AbstractInsnNode n : nodes) list.add(n);
        return list;
    }

    /**
     * Rewrites the y literal passed to a drawString/drawCenteredString call (the BIPUSH/SIPUSH right before
     * the color constant). Map keys are original integer constants.
     */
    public static void remapDrawY(MethodNode m, java.util.Map<Integer, Integer> yMap) {
        if (m == null || yMap.isEmpty()) return;
        for (AbstractInsnNode n = m.instructions.getFirst(); n != null; n = n.getNext()) {
            if (n instanceof MethodInsnNode) {
                MethodInsnNode mi = (MethodInsnNode) n;
                if (mi.getOpcode() != INVOKEVIRTUAL) continue;
                if (!mi.desc.equals("(Lnet/minecraft/client/gui/FontRenderer;Ljava/lang/String;III)V")) continue;
                for (AbstractInsnNode prev = n.getPrevious(); prev != null; prev = prev.getPrevious()) {
                    if (prev instanceof IntInsnNode) {
                        IntInsnNode ii = (IntInsnNode) prev;
                        if (ii.getOpcode() == BIPUSH || ii.getOpcode() == SIPUSH) {
                            Integer mapped = yMap.get(ii.operand);
                            if (mapped != null) ii.operand = mapped;
                            break;
                        }
                    }
                }
            }
        }
    }

    /**
     * Injects a public bridge method: if static pre(gui, ...args) returns true, skip super; otherwise call super.
     */
    public static void addGuardedBridgeMethod(ClassNode cn, String name, String desc, String hookOwner,
                                              String hookName, String hookDesc, Type[] argTypes) {
        if (findMethod(cn, name, desc) != null) return;
        MethodNode mn = new MethodNode(ASM5, ACC_PUBLIC, name, desc, null, null);
        LabelNode callSuper = new LabelNode();
        mn.instructions.add(new org.objectweb.asm.tree.VarInsnNode(ALOAD, 0));
        for (int i = 0, slot = 1; i < argTypes.length; i++) {
            mn.instructions.add(new org.objectweb.asm.tree.VarInsnNode(argTypes[i].getOpcode(ILOAD), slot));
            slot += argTypes[i].getSize();
        }
        mn.instructions.add(new MethodInsnNode(INVOKESTATIC, hookOwner, hookName, hookDesc, false));
        mn.instructions.add(new JumpInsnNode(IFEQ, callSuper));
        mn.instructions.add(new InsnNode(RETURN));
        mn.instructions.add(callSuper);
        List<Object> locals = new ArrayList<>();
        locals.add(cn.name);
        for (int i = 0; i < argTypes.length; i++) {
            Type t = argTypes[i];
            locals.add(t.getSort() == Type.OBJECT ? t.getInternalName() : INTEGER);
        }
        mn.instructions.add(new FrameNode(F_NEW, locals.size(), locals.toArray(new Object[0]), 0, new Object[0]));
        mn.instructions.add(new org.objectweb.asm.tree.VarInsnNode(ALOAD, 0));
        for (int i = 0, slot = 1; i < argTypes.length; i++) {
            mn.instructions.add(new org.objectweb.asm.tree.VarInsnNode(argTypes[i].getOpcode(ILOAD), slot));
            slot += argTypes[i].getSize();
        }
        mn.instructions.add(new MethodInsnNode(INVOKESPECIAL, "net/minecraft/client/gui/GuiScreen", name, desc, false));
        mn.instructions.add(new InsnNode(RETURN));
        cn.methods.add(mn);
    }

    /** Injects a public bridge method that calls super and then a static hook(gui, ...args). */
    public static void addBridgeMethod(ClassNode cn, String name, String desc, String superDesc,
                                       String hookOwner, String hookName, String hookDesc, Type[] argTypes) {
        if (findMethod(cn, name, desc) != null) return;
        MethodNode mn = new MethodNode(ASM5, ACC_PUBLIC, name, desc, null, null);
        mn.instructions.add(new org.objectweb.asm.tree.VarInsnNode(ALOAD, 0));
        for (int i = 0, slot = 1; i < argTypes.length; i++) {
            mn.instructions.add(new org.objectweb.asm.tree.VarInsnNode(argTypes[i].getOpcode(ILOAD), slot));
            slot += argTypes[i].getSize();
        }
        mn.instructions.add(new MethodInsnNode(INVOKESPECIAL, "net/minecraft/client/gui/GuiScreen", name, superDesc, false));
        mn.instructions.add(new org.objectweb.asm.tree.VarInsnNode(ALOAD, 0));
        for (int i = 0, slot = 1; i < argTypes.length; i++) {
            mn.instructions.add(new org.objectweb.asm.tree.VarInsnNode(argTypes[i].getOpcode(ILOAD), slot));
            slot += argTypes[i].getSize();
        }
        mn.instructions.add(new MethodInsnNode(INVOKESTATIC, hookOwner, hookName, hookDesc, false));
        mn.instructions.add(new InsnNode(RETURN));
        mn.maxStack = 8;
        mn.maxLocals = 8;
        cn.methods.add(mn);
    }
}
