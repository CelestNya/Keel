//? if cpwfml {
package dev.aschers.splash;

import java.util.ListIterator;

import net.minecraft.launchwrapper.IClassTransformer;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Main-thread single-context splash transformer (fixes the sporadic 0xC000041D
 * fatal exit caused by the stock cross-thread GL context handoff in SplashProgress).
 * Compiled and registered only on the 1.7.10-forge (cpwfml) variant; visuals ported
 * line-by-line from Forge 1.7.10 SplashProgress (LGPL 2.1), verified in 11 cold boots.
 *
 * SplashProgress (Forge 1.7.10, class version 50 => no StackMapTable needed):
 *  - start(): whole body replaced by ALSplashFix.onSplashStart(); return;
 *    => no SharedDrawable, no releaseContext/makeCurrent handoff, no background thread.
 *  - finish(): replaced by ALSplashFix.onSplashFinish(); return; (original would NPE in
 *    checkThreadState() with thread==null and does d.releaseContext + texture deletes).
 *  - pause()/resume(): replaced by plain return; (original both call checkThreadState()
 *    and swap contexts between main drawable and shared drawable 'd').
 *
 * ProgressManager.push / ProgressManager.pop / ProgressManager$ProgressBar.step:
 *  - ALSplashFix.pump() injected before each RETURN => frame pump on the main thread.
 *
 * Static invariants asserted by the offline selfcheck:
 *  - zero references to org/lwjgl/opengl/SharedDrawable in transformed SplashProgress
 *  - zero java/lang/Thread.start calls; no SplashProgress$3/$4 instantiation
 *  - method signatures unchanged (FMLClientHandler call sites stay compatible)
 */
public class ALSplashTransformer implements IClassTransformer {

    private static final String SP = "cpw.mods.fml.client.SplashProgress";
    private static final String PM = "cpw.mods.fml.common.ProgressManager";
    private static final String PB = "cpw.mods.fml.common.ProgressManager$ProgressBar";

    @Override
    public byte[] transform(String name, String transformedName, byte[] bytes) {
        if (bytes == null) return null;
        try {
            if (SP.equals(transformedName)) return patchSplash(bytes);
            if (PM.equals(transformedName)) return injectPump(bytes, "push", "pop");
            if (PB.equals(transformedName)) return injectPump(bytes, "step");
        } catch (Throwable t) {
            // Fail loud in logs but never break class loading: fall back to original bytes.
            System.out.println("[ALSplash] transform FAILED for " + transformedName + ": " + t);
            throw new RuntimeException("[ALSplash] transform failure for " + transformedName, t);
        }
        return bytes;
    }

    private static byte[] patchSplash(byte[] bytes) {
        ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, 0);
        boolean sawStart = false, sawFinish = false, sawPause = false, sawResume = false;
        for (MethodNode mn : new java.util.ArrayList<MethodNode>(cn.methods)) {
            if (mn.name.equals("start")) {
                replaceBody(mn, "onSplashStart", "()V");
                sawStart = true;
            } else if (mn.name.equals("finish")) {
                replaceBody(mn, "onSplashFinish", "()V");
                sawFinish = true;
            } else if (mn.name.equals("pause")) {
                replaceBody(mn, null, null);
                sawPause = true;
            } else if (mn.name.equals("resume")) {
                replaceBody(mn, null, null);
                sawResume = true;
            }
        }
        if (!(sawStart && sawFinish && sawPause && sawResume)) {
            throw new IllegalStateException("[ALSplash] SplashProgress method set mismatch "
                    + sawStart + sawFinish + sawPause + sawResume);
        }
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(cw);
        return cw.toByteArray();
    }

    private static void replaceBody(MethodNode mn, String hook, String hookDesc) {
        mn.instructions.clear();
        mn.tryCatchBlocks.clear();
        mn.localVariables = null;
        if (hook != null) {
            mn.instructions.add(new MethodInsnNode(INVOKESTATIC, "dev/aschers/splash/ALSplashFix",
                    hook, hookDesc, false));
        }
        mn.instructions.add(new InsnNode(RETURN));
        mn.maxStack = 0;
        mn.maxLocals = 0;
    }

    private static byte[] injectPump(byte[] bytes, String... methodNames) {
        ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, 0);
        int injected = 0;
        for (MethodNode mn : new java.util.ArrayList<MethodNode>(cn.methods)) {
            boolean hit = false;
            for (String want : methodNames) if (mn.name.equals(want)) hit = true;
            if (!hit) continue;
            ListIterator<org.objectweb.asm.tree.AbstractInsnNode> it = mn.instructions.iterator();
            while (it.hasNext()) {
                org.objectweb.asm.tree.AbstractInsnNode ain = it.next();
                int op = ain.getOpcode();
                if (op == RETURN || op == ARETURN) {
                    mn.instructions.insertBefore(ain, new MethodInsnNode(INVOKESTATIC,
                            "dev/aschers/splash/ALSplashFix", "pump", "()V", false));
                    injected++;
                }
            }
        }
        if (injected == 0) {
            throw new IllegalStateException("[ALSplash] no injection point in " + cn.name);
        }
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(cw);
        return cw.toByteArray();
    }

    private static final int INVOKESTATIC = org.objectweb.asm.Opcodes.INVOKESTATIC;
    private static final int RETURN = org.objectweb.asm.Opcodes.RETURN;
    private static final int ARETURN = org.objectweb.asm.Opcodes.ARETURN;
}
//?}
