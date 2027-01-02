//? if cpwfml {
package dev.aschers.splash;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.ListIterator;
import java.util.Set;

import net.minecraft.launchwrapper.IClassTransformer;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Main-thread single-context splash transformer for 1.7.10 Forge (cpwfml only).
 * Visual geometry follows Forge SplashProgress (LGPL 2.1); see ALSplashFix.
 *
 * SplashProgress (Forge 1.7.10, class version 50): stack map frames inside the
 * replaced start() region are dropped with it; frames in the kept prefix remain.
 *  - start(): keep Forge's config parsing, enabled/OptiFine gate and disabled early
 *    return; replace only the enabled startup body with
 *    ALSplashFix.onSplashStart(configFile, resourcePackDir); return;
 *    => no SharedDrawable, no releaseContext/makeCurrent handoff, no background thread.
 *  - finish(): keep the enabled guard and call ALSplashFix.onSplashFinish() instead
 *    of join/context switch/texture delete.
 *  - pause()/resume(): plain return (no checkThreadState/context swap).
 *
 * ProgressManager.push / pop / ProgressManager$ProgressBar.step:
 *  - ALSplashFix.pump() injected before each return => frame pump on the main thread.
 *
 * If a target class does not have the exact expected 1.7.10 Forge structure, or
 * anything else fails, transform logs the reason and returns the original bytes
 * so LaunchWrapper continues with Forge's original splash implementation.
 */
public class ALSplashTransformer implements IClassTransformer, Opcodes {

    private static final String SP = "cpw.mods.fml.client.SplashProgress";
    private static final String SPI = "cpw/mods/fml/client/SplashProgress";
    private static final String PM = "cpw.mods.fml.common.ProgressManager";
    private static final String PB = "cpw.mods.fml.common.ProgressManager$ProgressBar";
    private static final String FIX = "dev/aschers/splash/ALSplashFix";
    private static final String FILE = "java/io/File";

    private static final String PBI = "cpw/mods/fml/common/ProgressManager$ProgressBar";

    /** Exact 1.7.10 ProgressManager methods whose returns must be pumped. */
    private static final String[][] PM_PUMP_METHODS = {
            {"push", "(Ljava/lang/String;I)L" + PBI + ";"},
            {"push", "(Ljava/lang/String;IZ)L" + PBI + ";"},
            {"pop", "(L" + PBI + ";)V"},
    };

    /** Exact 1.7.10 ProgressBar methods whose returns must be pumped. */
    private static final String[][] PB_PUMP_METHODS = {
            {"step", "(Ljava/lang/Class;[Ljava/lang/String;)V"},
            {"step", "(Ljava/lang/String;)V"},
    };

    @Override
    public byte[] transform(String name, String transformedName, byte[] bytes) {
        if (bytes == null) return null;
        String cls = transformedName != null ? transformedName : name;
        try {
            if (SP.equals(cls)) return patchSplash(bytes);
            if (PM.equals(cls)) return injectPump(bytes, PM.replace('.', '/'), PM_PUMP_METHODS);
            if (PB.equals(cls)) return injectPump(bytes, PB.replace('.', '/'), PB_PUMP_METHODS);
        } catch (Throwable t) {
            System.out.println("[ALSplash] transform fallback for " + cls + ": " + t);
            return bytes;
        }
        return bytes;
    }

    private static byte[] patchSplash(byte[] bytes) {
        ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, 0);
        MethodNode start = findUnique(cn, "start", "()V");
        MethodNode finish = findUnique(cn, "finish", "()V");
        MethodNode pause = findUnique(cn, "pause", "()V");
        MethodNode resume = findUnique(cn, "resume", "()V");
        patchStart(start);
        replaceFinish(finish);
        replaceBody(pause, null, null);
        replaceBody(resume, null, null);
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(cw);
        return cw.toByteArray();
    }

    private static MethodNode findUnique(ClassNode cn, String name, String desc) {
        MethodNode found = null;
        int count = 0;
        for (Object o : cn.methods) {
            MethodNode mn = (MethodNode) o;
            if (!mn.name.equals(name)) continue;
            if (!desc.equals(mn.desc)) {
                throw new IllegalStateException("[ALSplash] unexpected overload " + name + mn.desc);
            }
            found = mn;
            count++;
        }
        if (count != 1) {
            throw new IllegalStateException("[ALSplash] missing or duplicate method " + name + desc);
        }
        if ((found.access & (ACC_PUBLIC | ACC_STATIC)) != (ACC_PUBLIC | ACC_STATIC)) {
            throw new IllegalStateException("[ALSplash] unexpected access for " + name + found.access);
        }
        return found;
    }

    private static void patchStart(MethodNode mn) {
        List<AbstractInsnNode> real = realInstructions(mn);
        int putEnabled = -1, gate = -1;
        FieldInsnNode gateGet = null;
        JumpInsnNode gateJump = null;
        int enabledStart = -1, disabledReturn = -1, endReturn = -1;

        // The original Forge putstatic enabled must exist before the startup gate.
        for (int i = 0; i < real.size(); i++) {
            AbstractInsnNode n = real.get(i);
            if (n.getOpcode() == PUTSTATIC && n instanceof FieldInsnNode) {
                FieldInsnNode f = (FieldInsnNode) n;
                if (SPI.equals(f.owner) && "enabled".equals(f.name) && "Z".equals(f.desc)) {
                    if (putEnabled >= 0) throw new IllegalStateException("[ALSplash] duplicate putstatic enabled");
                    putEnabled = i;
                }
            }
        }
        if (putEnabled < 0) throw new IllegalStateException("[ALSplash] missing putstatic enabled");

        for (int i = putEnabled + 1; i < real.size(); i++) {
            AbstractInsnNode n = real.get(i);
            if (n.getOpcode() != GETSTATIC || !(n instanceof FieldInsnNode)) continue;
            FieldInsnNode f = (FieldInsnNode) n;
            if (!SPI.equals(f.owner) || !"enabled".equals(f.name) || !"Z".equals(f.desc)) continue;
            if (gate >= 0) throw new IllegalStateException("[ALSplash] duplicate enabled gate");
            gate = i;
            gateGet = f;
            if (i + 1 >= real.size()) throw new IllegalStateException("[ALSplash] gate has no branch");
            AbstractInsnNode next = real.get(i + 1);
            if (!(next instanceof JumpInsnNode)) throw new IllegalStateException("[ALSplash] gate is not a conditional jump");
            gateJump = (JumpInsnNode) next;
            if (gateJump.getOpcode() == IFNE) {
                // ifne enabledLabel; return; enabledLabel: <old startup>
                if (i + 2 >= real.size() || real.get(i + 2).getOpcode() != RETURN)
                    throw new IllegalStateException("[ALSplash] ifne gate is not followed by the disabled return");
                disabledReturn = i + 2;
                enabledStart = firstRealIndex(mn, real, gateJump.label);
            } else if (gateJump.getOpcode() == IFEQ) {
                // ifeq disabledLabel; <old startup>; return; disabledLabel: return
                disabledReturn = firstRealIndex(mn, real, gateJump.label);
                if (disabledReturn < 0 || real.get(disabledReturn).getOpcode() != RETURN)
                    throw new IllegalStateException("[ALSplash] ifeq target is not the disabled return");
                enabledStart = i + 2;
            } else {
                throw new IllegalStateException("[ALSplash] unexpected gate opcode " + gateJump.getOpcode());
            }
            if (enabledStart < 0 || enabledStart >= real.size())
                throw new IllegalStateException("[ALSplash] missing enabled branch start");
        }
        if (gate < 0 || gateJump == null || enabledStart < 0 || disabledReturn < 0) {
            throw new IllegalStateException("[ALSplash] missing enabled gate");
        }

        for (int i = enabledStart; i < real.size(); i++) {
            int op = real.get(i).getOpcode();
            if (op == RETURN) {
                endReturn = i;
                break;
            }
        }
        if (endReturn < 0) throw new IllegalStateException("[ALSplash] missing enabled-path return");
        if (disabledReturn >= enabledStart && disabledReturn <= endReturn)
            throw new IllegalStateException("[ALSplash] disabled return inside enabled body");

        validateGatePatterns(real, gate);

        // Validate the old enabled startup body: registerCrashCallable, SharedDrawable and Thread.start.
        int crashCall = -1, sharedDrawable = -1, threadStart = -1;
        for (int i = enabledStart; i <= endReturn; i++) {
            AbstractInsnNode n = real.get(i);
            if (n instanceof TypeInsnNode && n.getOpcode() == NEW
                    && "org/lwjgl/opengl/SharedDrawable".equals(((TypeInsnNode) n).desc)) {
                if (sharedDrawable >= 0) throw new IllegalStateException("[ALSplash] duplicate SharedDrawable");
                sharedDrawable = i;
            }
            if (n instanceof MethodInsnNode && n.getOpcode() == INVOKEVIRTUAL
                    && "java/lang/Thread".equals(((MethodInsnNode) n).owner)
                    && "start".equals(((MethodInsnNode) n).name)
                    && "()V".equals(((MethodInsnNode) n).desc)) {
                if (threadStart >= 0) throw new IllegalStateException("[ALSplash] duplicate Thread.start");
                threadStart = i;
            }
            if (n instanceof MethodInsnNode && ((MethodInsnNode) n).getOpcode() == INVOKEVIRTUAL
                    && "cpw/mods/fml/common/FMLCommonHandler".equals(((MethodInsnNode) n).owner)
                    && "registerCrashCallable".equals(((MethodInsnNode) n).name)) {
                if (crashCall < 0) crashCall = i;
            }
        }
        if (crashCall < 0 || sharedDrawable < 0 || threadStart < 0 || crashCall - enabledStart > 8
                || !(crashCall < sharedDrawable && sharedDrawable < threadStart)) {
            throw new IllegalStateException("[ALSplash] unexpected enabled startup layout");
        }

        // Locate the two Forge File constructor slots by their string constants.
        int configSlot = -1, resourceSlot = -1;
        int configStore = -1, resourceStore = -1;
        for (int i = 0; i < gate; i++) {
            AbstractInsnNode n = real.get(i);
            if (n.getOpcode() != NEW || !(n instanceof TypeInsnNode) || !FILE.equals(((TypeInsnNode) n).desc)) continue;
            boolean sawConfig = false, sawResource = false;
            int init = -1;
            for (int j = i + 1; j < gate && j < i + 30; j++) {
                AbstractInsnNode m = real.get(j);
                if (m instanceof LdcInsnNode && "config/splash.properties".equals(((LdcInsnNode) m).cst)) sawConfig = true;
                if (m instanceof LdcInsnNode && "resources".equals(((LdcInsnNode) m).cst)) sawResource = true;
                int mop = m.getOpcode();
                if (mop >= ISTORE && mop <= ASTORE) break;
                if (mop == INVOKESPECIAL && m instanceof MethodInsnNode) {
                    MethodInsnNode call = (MethodInsnNode) m;
                    if (FILE.equals(call.owner) && "<init>".equals(call.name)
                            && "(Ljava/io/File;Ljava/lang/String;)V".equals(call.desc)) {
                        init = j;
                        break;
                    }
                }
            }
            if (init < 0 || (!sawConfig && !sawResource)) continue;
            if (sawConfig == sawResource) throw new IllegalStateException("[ALSplash] ambiguous File constructor constants");
            AbstractInsnNode store = init + 1 < real.size() ? real.get(init + 1) : null;
            if (!(store instanceof VarInsnNode) || store.getOpcode() != ASTORE)
                throw new IllegalStateException("[ALSplash] File constructor not stored into a local");
            int slot = ((VarInsnNode) store).var;
            if (sawConfig) {
                if (configSlot >= 0) throw new IllegalStateException("[ALSplash] duplicate config File slot");
                configSlot = slot; configStore = init + 1;
            } else {
                if (resourceSlot >= 0) throw new IllegalStateException("[ALSplash] duplicate resource File slot");
                resourceSlot = slot; resourceStore = init + 1;
            }
        }
        if (configSlot < 0 || resourceSlot < 0)
            throw new IllegalStateException("[ALSplash] missing config/resource File slots");
        if (configSlot == resourceSlot)
            throw new IllegalStateException("[ALSplash] config/resource use the same local slot");
        for (int i = configStore + 1; i < gate; i++) {
            if (writesLocal(real.get(i), configSlot)) throw new IllegalStateException("[ALSplash] config slot overwritten");
        }
        for (int i = resourceStore + 1; i < gate; i++) {
            if (writesLocal(real.get(i), resourceSlot)) throw new IllegalStateException("[ALSplash] resource slot overwritten");
        }

        // No retained jump may target a label inside the replaced block. Stack map
        // frames inside the replaced block are dropped with it; frames before the
        // first replaced instruction (including the enabled-branch target) are kept.
        Set<AbstractInsnNode> removedNodes = new HashSet<>();
        List<AbstractInsnNode> removedFrames = new ArrayList<>();
        AbstractInsnNode startNode = real.get(enabledStart), endNode = real.get(endReturn);
        for (AbstractInsnNode x = startNode; x != null; x = x.getNext()) {
            removedNodes.add(x);
            if (x instanceof org.objectweb.asm.tree.FrameNode) removedFrames.add(x);
            if (x == endNode) break;
        }
        Set<AbstractInsnNode> removedReal = new HashSet<>();
        for (int i = enabledStart; i <= endReturn; i++) removedReal.add(real.get(i));
        for (AbstractInsnNode n : all(mn)) {
            if (n instanceof JumpInsnNode && !removedReal.contains(n)) {
                if (removedNodes.contains(((JumpInsnNode) n).label)
                        && !(n == gateJump && ((JumpInsnNode) n).label == startLabel(mn, startNode)))
                    throw new IllegalStateException("[ALSplash] retained jump into replaced start block");
            }
        }

        // Drop exception table entries fully inside the replaced block; reject partial overlap.
        List<TryCatchBlockNode> removeTcb = new ArrayList<>();
        for (Object o : mn.tryCatchBlocks) {
            TryCatchBlockNode tcb = (TryCatchBlockNode) o;
            boolean s = removedNodes.contains(tcb.start), e = removedNodes.contains(tcb.end), h = removedNodes.contains(tcb.handler);
            if (s || e || h) {
                if (!(s && e && h)) throw new IllegalStateException("[ALSplash] try-catch overlaps replaced start block");
                removeTcb.add(tcb);
            }
        }
        mn.tryCatchBlocks.removeAll(removeTcb);

        InsnList replacement = new InsnList();
        replacement.add(new VarInsnNode(ALOAD, configSlot));
        replacement.add(new VarInsnNode(ALOAD, resourceSlot));
        replacement.add(new MethodInsnNode(INVOKESTATIC, FIX, "onSplashStart", "(Ljava/io/File;Ljava/io/File;)V", false));
        replacement.add(new InsnNode(RETURN));
        mn.instructions.insertBefore(startNode, replacement);
        for (int i = enabledStart; i <= endReturn; i++) mn.instructions.remove(real.get(i));
        for (AbstractInsnNode frame : removedFrames) mn.instructions.remove(frame);
        mn.localVariables = null;
        mn.maxStack = 0;
        mn.maxLocals = 0;
    }

    private static LabelNode startLabel(MethodNode mn, AbstractInsnNode firstReal) {
        AbstractInsnNode n = firstReal.getPrevious();
        while (n != null) {
            if (n instanceof LabelNode) return (LabelNode) n;
            n = n.getPrevious();
        }
        return null;
    }

    private static void validateGatePatterns(List<AbstractInsnNode> real, int gate) {
        boolean getBool = false, optifine = false, blackboard = false;
        for (int i = 0; i < gate; i++) {
            AbstractInsnNode n = real.get(i);
            if (n instanceof LdcInsnNode && "enabled".equals(((LdcInsnNode) n).cst)
                    && i + 2 < gate && real.get(i + 1).getOpcode() == ICONST_1) {
                AbstractInsnNode callN = real.get(i + 2);
                if (callN instanceof MethodInsnNode) {
                    MethodInsnNode call = (MethodInsnNode) callN;
                    if (call.getOpcode() == INVOKESTATIC && SPI.equals(call.owner)
                            && "getBool".equals(call.name) && "(Ljava/lang/String;Z)Z".equals(call.desc)) {
                        getBool = true;
                    }
                }
            }
            if (n instanceof MethodInsnNode) {
                MethodInsnNode call = (MethodInsnNode) n;
                if (call.getOpcode() == INVOKEVIRTUAL
                        && "cpw/mods/fml/client/FMLClientHandler".equals(call.owner)
                        && "hasOptifine".equals(call.name) && "()Z".equals(call.desc)) {
                    optifine = true;
                }
            }
            if (n instanceof LdcInsnNode && "optifine.ForgeSplashCompatible".equals(((LdcInsnNode) n).cst)
                    && i + 1 < gate) {
                AbstractInsnNode contains = real.get(i + 1);
                if (contains instanceof MethodInsnNode) {
                    MethodInsnNode call = (MethodInsnNode) contains;
                    if (call.getOpcode() == INVOKEINTERFACE && "java/util/Map".equals(call.owner)
                            && "containsKey".equals(call.name) && "(Ljava/lang/Object;)Z".equals(call.desc)) {
                        blackboard = true;
                    }
                }
            }
        }
        if (!(getBool && optifine && blackboard)) {
            throw new IllegalStateException("[ALSplash] missing enabled/OptiFine gate pattern "
                    + getBool + optifine + blackboard);
        }
    }

    private static boolean writesLocal(AbstractInsnNode n, int slot) {
        if (!(n instanceof VarInsnNode)) return false;
        int op = n.getOpcode();
        if (op < ISTORE || op > ASTORE) return false;
        int var = ((VarInsnNode) n).var;
        if (op == LSTORE || op == DSTORE) return var == slot || var + 1 == slot;
        return var == slot;
    }

    private static List<AbstractInsnNode> realInstructions(MethodNode mn) {
        List<AbstractInsnNode> out = new ArrayList<>();
        for (AbstractInsnNode n = mn.instructions.getFirst(); n != null; n = n.getNext()) {
            if (n.getOpcode() >= 0) out.add(n);
        }
        return out;
    }

    private static List<AbstractInsnNode> all(MethodNode mn) {
        List<AbstractInsnNode> out = new ArrayList<>();
        for (AbstractInsnNode n = mn.instructions.getFirst(); n != null; n = n.getNext()) out.add(n);
        return out;
    }

    private static int firstRealIndex(MethodNode mn, List<AbstractInsnNode> real, LabelNode label) {
        AbstractInsnNode n = label;
        while (n != null && n.getOpcode() < 0) n = n.getNext();
        if (n == null) return -1;
        for (int i = 0; i < real.size(); i++) {
            if (real.get(i) == n) return i;
        }
        return -1;
    }

    private static void replaceFinish(MethodNode mn) {
        mn.instructions.clear();
        mn.tryCatchBlocks.clear();
        mn.localVariables = null;
        LabelNode disabled = new LabelNode();
        mn.instructions.add(new FieldInsnNode(GETSTATIC, SPI, "enabled", "Z"));
        mn.instructions.add(new JumpInsnNode(IFEQ, disabled));
        mn.instructions.add(new MethodInsnNode(INVOKESTATIC, FIX, "onSplashFinish", "()V", false));
        mn.instructions.add(disabled);
        mn.instructions.add(new InsnNode(RETURN));
        mn.maxStack = 0;
        mn.maxLocals = 0;
    }

    private static void replaceBody(MethodNode mn, String hook, String hookDesc) {
        mn.instructions.clear();
        mn.tryCatchBlocks.clear();
        mn.localVariables = null;
        if (hook != null) {
            mn.instructions.add(new MethodInsnNode(INVOKESTATIC, FIX, hook, hookDesc, false));
        }
        mn.instructions.add(new InsnNode(RETURN));
        mn.maxStack = 0;
        mn.maxLocals = 0;
    }

    /**
     * Injects pump() before every return of the exact expected 1.7.10 Forge
     * methods. Any missing method, unexpected overload, wrong return type or
     * method without a return site rejects the whole class so transform()
     * falls back to the original bytes.
     */
    private static byte[] injectPump(byte[] bytes, String owner, String[][] expected) {
        ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, 0);
        if (!owner.equals(cn.name)) {
            throw new IllegalStateException("[ALSplash] unexpected class " + cn.name + " (wanted " + owner + ")");
        }
        Set<String> expectedNames = new HashSet<>();
        for (String[] spec : expected) expectedNames.add(spec[0]);
        for (Object mo : cn.methods) {
            MethodNode mn = (MethodNode) mo;
            if (!expectedNames.contains(mn.name)) continue;
            boolean matched = false;
            for (String[] spec : expected) {
                if (spec[0].equals(mn.name) && spec[1].equals(mn.desc)) matched = true;
            }
            if (!matched) {
                throw new IllegalStateException("[ALSplash] unexpected overload " + mn.name + mn.desc);
            }
        }
        List<MethodNode> targets = new ArrayList<>();
        for (String[] spec : expected) {
            MethodNode found = null;
            for (Object mo : cn.methods) {
                MethodNode mn = (MethodNode) mo;
                if (!spec[0].equals(mn.name) || !spec[1].equals(mn.desc)) continue;
                if (found != null) {
                    throw new IllegalStateException("[ALSplash] duplicate method " + mn.name + mn.desc);
                }
                found = mn;
            }
            if (found == null) {
                throw new IllegalStateException("[ALSplash] missing method " + spec[0] + spec[1]);
            }
            if ((found.access & ACC_PUBLIC) == 0 || (found.access & (ACC_ABSTRACT | ACC_NATIVE)) != 0) {
                throw new IllegalStateException("[ALSplash] unexpected access for " + found.name + found.desc);
            }
            int expectedReturn = Type.getReturnType(found.desc).getSort() == Type.VOID ? RETURN : ARETURN;
            int returns = 0;
            for (AbstractInsnNode n : all(found)) {
                int op = n.getOpcode();
                if (op == RETURN || op == ARETURN || op == IRETURN || op == LRETURN
                        || op == FRETURN || op == DRETURN) {
                    if (op != expectedReturn) {
                        throw new IllegalStateException("[ALSplash] unexpected return in " + found.name + found.desc);
                    }
                    returns++;
                }
            }
            if (returns == 0) {
                throw new IllegalStateException("[ALSplash] no return site in " + found.name + found.desc);
            }
            targets.add(found);
        }
        for (MethodNode mn : targets) {
            ListIterator<AbstractInsnNode> it = mn.instructions.iterator();
            while (it.hasNext()) {
                AbstractInsnNode ain = it.next();
                int op = ain.getOpcode();
                if (op == RETURN || op == ARETURN) {
                    mn.instructions.insertBefore(ain, new MethodInsnNode(INVOKESTATIC,
                            FIX, "pump", "()V", false));
                }
            }
        }
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(cw);
        return cw.toByteArray();
    }
}
//?}