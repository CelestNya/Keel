package dev.aschers.splash;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/** Static ASM fixtures only: no game classes are loaded or executed. */
class ALSplashTransformerTest {
    private static final String SP = "cpw/mods/fml/client/SplashProgress";
    private static final String SP_FQCN = "cpw.mods.fml.client.SplashProgress";
    private static final String PM = "cpw/mods/fml/common/ProgressManager";
    private static final String PM_FQCN = "cpw.mods.fml.common.ProgressManager";
    private static final String PB = "cpw/mods/fml/common/ProgressManager$ProgressBar";
    private static final String FIX = "dev/aschers/splash/ALSplashFix";
    private static final String FML = "cpw/mods/fml/client/FMLClientHandler";
    private static final String HANDLER = "cpw/mods/fml/common/FMLCommonHandler";
    private static final String FILE = "java/io/File";
    private static final String FUNC_CRASH = "registerCrashCallable";

    private static final ALSplashTransformer TRANSFORMER = new ALSplashTransformer();

    // ------------------------------------------------------------ fixtures

    private static byte[] splashFixture(boolean withPause) {
        ClassNode cn = new ClassNode();
        cn.version = 50;
        cn.access = Opcodes.ACC_PUBLIC;
        cn.name = SP;
        cn.superName = "java/lang/Object";
        cn.fields.add(new org.objectweb.asm.tree.FieldNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC,
                "enabled", "Z", null, null));
        cn.fields.add(new org.objectweb.asm.tree.FieldNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC,
                "thread", "Ljava/lang/Thread;", null, null));
        cn.fields.add(new org.objectweb.asm.tree.FieldNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC,
                "mcDataDir", "Ljava/io/File;", null, null));
        cn.fields.add(new org.objectweb.asm.tree.FieldNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC,
                "done", "Z", null, null));
        cn.fields.add(new org.objectweb.asm.tree.FieldNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC,
                "d", "Lorg/lwjgl/opengl/Drawable;", null, null));
        cn.fields.add(new org.objectweb.asm.tree.FieldNode(Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC,
                "logoTexture", "Lcpw/mods/fml/client/SplashProgress$Texture;", null, null));

        MethodNode start = method(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "start", "()V");
        InsnList s = start.instructions;
        LabelNode begin = new LabelNode();
        s.add(begin);
        // new File(mcDataDir, "config/splash.properties") -> slot 0
        s.add(new TypeInsnNode(Opcodes.NEW, FILE));
        s.add(new InsnNode(Opcodes.DUP));
        s.add(new FieldInsnNode(Opcodes.GETSTATIC, SP, "mcDataDir", "Ljava/io/File;"));
        s.add(new LdcInsnNode("config/splash.properties"));
        s.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, FILE, "<init>", "(Ljava/io/File;Ljava/lang/String;)V", false));
        s.add(new VarInsnNode(Opcodes.ASTORE, 0));
        // new File(mcDataDir, "resources") -> slot 1
        s.add(new TypeInsnNode(Opcodes.NEW, FILE));
        s.add(new InsnNode(Opcodes.DUP));
        s.add(new FieldInsnNode(Opcodes.GETSTATIC, SP, "mcDataDir", "Ljava/io/File;"));
        s.add(new LdcInsnNode("resources"));
        s.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, FILE, "<init>", "(Ljava/io/File;Ljava/lang/String;)V", false));
        s.add(new VarInsnNode(Opcodes.ASTORE, 1));
        // enabled = getBool("enabled", true) && (!hasOptifine() || Launch.blackboard.containsKey(...))
        s.add(new LdcInsnNode("enabled"));
        s.add(new InsnNode(Opcodes.ICONST_1));
        s.add(new MethodInsnNode(Opcodes.INVOKESTATIC, SP, "getBool", "(Ljava/lang/String;Z)Z", false));
        s.add(new InsnNode(Opcodes.ICONST_0));
        s.add(new InsnNode(Opcodes.ACONST_NULL));
        s.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, FML, "hasOptifine", "()Z", false));
        s.add(new FieldInsnNode(Opcodes.GETSTATIC, "net/minecraft/launchwrapper/Launch", "blackboard", "Ljava/util/Map;"));
        s.add(new LdcInsnNode("optifine.ForgeSplashCompatible"));
        s.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "java/util/Map", "containsKey", "(Ljava/lang/Object;)Z", true));
        s.add(new InsnNode(Opcodes.POP));
        s.add(new InsnNode(Opcodes.POP));
        s.add(new FieldInsnNode(Opcodes.PUTSTATIC, SP, "enabled", "Z"));
        // if enabled -> old startup else return (disabled early return)
        s.add(new FieldInsnNode(Opcodes.GETSTATIC, SP, "enabled", "Z"));
        LabelNode enabledLabel = new LabelNode();
        s.add(new JumpInsnNode(Opcodes.IFNE, enabledLabel));
        s.add(new InsnNode(Opcodes.RETURN));
        s.add(enabledLabel);
        // old enabled startup body
        s.add(new InsnNode(Opcodes.ACONST_NULL));
        s.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, HANDLER, FUNC_CRASH, "(Ljava/lang/Object;)V", false));
        s.add(new LdcInsnNode("Loading screen debug info"));
        s.add(new InsnNode(Opcodes.POP));
        LabelNode tryStart = new LabelNode();
        s.add(tryStart);
        s.add(new TypeInsnNode(Opcodes.NEW, "org/lwjgl/opengl/SharedDrawable"));
        s.add(new InsnNode(Opcodes.DUP));
        s.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "org/lwjgl/opengl/SharedDrawable", "<init>", "()V", false));
        s.add(new InsnNode(Opcodes.POP));
        LabelNode tryEnd = new LabelNode();
        s.add(tryEnd);
        s.add(new TypeInsnNode(Opcodes.NEW, "java/lang/Thread"));
        s.add(new InsnNode(Opcodes.DUP));
        s.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, "java/lang/Thread", "<init>", "()V", false));
        s.add(new VarInsnNode(Opcodes.ASTORE, 2));
        s.add(new VarInsnNode(Opcodes.ALOAD, 2));
        s.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Thread", "start", "()V", false));
        LabelNode mainReturn = new LabelNode();
        s.add(new JumpInsnNode(Opcodes.GOTO, mainReturn));
        LabelNode handler = new LabelNode();
        s.add(handler);
        s.add(new FrameNode(Opcodes.F_FULL, 2,
                new Object[]{FILE, FILE}, 1, new Object[]{"java/lang/Throwable"}));
        s.add(new VarInsnNode(Opcodes.ASTORE, 3));
        s.add(new JumpInsnNode(Opcodes.GOTO, mainReturn));
        s.add(mainReturn);
        s.add(new InsnNode(Opcodes.RETURN));
        start.tryCatchBlocks.add(new TryCatchBlockNode(tryStart, tryEnd, handler, "java/lang/Throwable"));
        cn.methods.add(start);

        MethodNode finish = method(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "finish", "()V");
        InsnList f = finish.instructions;
        f.add(new FieldInsnNode(Opcodes.GETSTATIC, SP, "enabled", "Z"));
        LabelNode finishEnabled = new LabelNode();
        f.add(new JumpInsnNode(Opcodes.IFNE, finishEnabled));
        f.add(new InsnNode(Opcodes.RETURN));
        f.add(finishEnabled);
        f.add(new MethodInsnNode(Opcodes.INVOKESTATIC, SP, "checkThreadState", "()V", false));
        f.add(new InsnNode(Opcodes.ICONST_1));
        f.add(new FieldInsnNode(Opcodes.PUTSTATIC, SP, "done", "Z"));
        f.add(new FieldInsnNode(Opcodes.GETSTATIC, SP, "thread", "Ljava/lang/Thread;"));
        f.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "java/lang/Thread", "join", "()V", false));
        f.add(new FieldInsnNode(Opcodes.GETSTATIC, SP, "d", "Lorg/lwjgl/opengl/Drawable;"));
        f.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "org/lwjgl/opengl/Drawable", "releaseContext", "()V", true));
        f.add(new MethodInsnNode(Opcodes.INVOKESTATIC, "org/lwjgl/opengl/Display", "getDrawable", "()Lorg/lwjgl/opengl/Drawable;", false));
        f.add(new MethodInsnNode(Opcodes.INVOKEINTERFACE, "org/lwjgl/opengl/Drawable", "makeCurrent", "()V", true));
        f.add(new FieldInsnNode(Opcodes.GETSTATIC, SP, "logoTexture", "Lcpw/mods/fml/client/SplashProgress$Texture;"));
        f.add(new MethodInsnNode(Opcodes.INVOKEVIRTUAL, "cpw/mods/fml/client/SplashProgress$Texture", "delete", "()V", false));
        f.add(new InsnNode(Opcodes.RETURN));
        finish.maxStack = 2;
        finish.maxLocals = 1;
        cn.methods.add(finish);

        if (withPause) {
            cn.methods.add(guardBody("pause", true));
            cn.methods.add(guardBody("resume", false));
        }
        return write(cn);
    }

    private static MethodNode guardBody(String name, boolean withEnabledGuard) {
        MethodNode mn = method(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, name, "()V");
        if (withEnabledGuard) {
            mn.instructions.add(new FieldInsnNode(Opcodes.GETSTATIC, SP, "enabled", "Z"));
            LabelNode l = new LabelNode();
            mn.instructions.add(new JumpInsnNode(Opcodes.IFEQ, l));
            mn.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, SP, "checkThreadState", "()V", false));
            mn.instructions.add(new InsnNode(Opcodes.RETURN));
            mn.instructions.add(l);
        } else {
            mn.instructions.add(new MethodInsnNode(Opcodes.INVOKESTATIC, SP, "checkThreadState", "()V", false));
        }
        mn.instructions.add(new InsnNode(Opcodes.RETURN));
        mn.maxStack = 2;
        mn.maxLocals = 1;
        return mn;
    }

    private static byte[] progressManagerFixture() {
        ClassNode cn = new ClassNode();
        cn.version = 50;
        cn.access = Opcodes.ACC_PUBLIC;
        cn.name = PM;
        cn.superName = "java/lang/Object";
        String pbDesc = "L" + PB + ";";
        MethodNode push1 = method(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "push", "(Ljava/lang/String;I)" + pbDesc);
        newBar(push1, Opcodes.ARETURN);
        cn.methods.add(push1);
        MethodNode push2 = method(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "push", "(Ljava/lang/String;IZ)" + pbDesc);
        newBar(push2, Opcodes.ARETURN);
        cn.methods.add(push2);
        MethodNode pop = method(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "pop", "(" + pbDesc + ")V");
        pop.instructions.add(new InsnNode(Opcodes.RETURN));
        cn.methods.add(pop);
        return write(cn);
    }

    private static void newBar(MethodNode mn, int returnOpcode) {
        mn.instructions.add(new TypeInsnNode(Opcodes.NEW, PB));
        mn.instructions.add(new InsnNode(Opcodes.DUP));
        mn.instructions.add(new MethodInsnNode(Opcodes.INVOKESPECIAL, PB, "<init>", "()V", false));
        mn.instructions.add(new InsnNode(returnOpcode));
        mn.maxStack = 2;
        mn.maxLocals = 4;
    }

    private static byte[] progressBarFixture() {
        ClassNode cn = new ClassNode();
        cn.version = 50;
        cn.access = Opcodes.ACC_PUBLIC;
        cn.name = PB;
        cn.superName = "java/lang/Object";
        MethodNode stepClass = method(Opcodes.ACC_PUBLIC, "step", "(Ljava/lang/Class;[Ljava/lang/String;)V");
        stepClass.instructions.add(new InsnNode(Opcodes.RETURN));
        cn.methods.add(stepClass);
        MethodNode stepString = method(Opcodes.ACC_PUBLIC, "step", "(Ljava/lang/String;)V");
        stepString.instructions.add(new InsnNode(Opcodes.RETURN));
        cn.methods.add(stepString);
        return write(cn);
    }

    private static MethodNode method(int access, String name, String desc) {
        MethodNode mn = new MethodNode(access, name, desc, null, null);
        return mn;
    }

    private static byte[] write(ClassNode cn) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cn.accept(cw);
        return cw.toByteArray();
    }

    private static ClassNode read(byte[] bytes) {
        ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, 0);
        return cn;
    }

    private static MethodNode find(ClassNode cn, String name, String desc) {
        for (Object o : cn.methods) {
            MethodNode mn = (MethodNode) o;
            if (mn.name.equals(name) && mn.desc.equals(desc)) return mn;
        }
        return null;
    }

    private static List<AbstractInsnNode> real(MethodNode mn) {
        List<AbstractInsnNode> out = new ArrayList<>();
        for (AbstractInsnNode n = mn.instructions.getFirst(); n != null; n = n.getNext()) {
            if (n.getOpcode() >= 0) out.add(n);
        }
        return out;
    }

    private static boolean hasCall(MethodNode mn, int opcode, String owner, String name) {
        for (AbstractInsnNode n : real(mn)) {
            if (n instanceof MethodInsnNode) {
                MethodInsnNode m = (MethodInsnNode) n;
                if (m.getOpcode() == opcode && m.owner.equals(owner) && m.name.equals(name)) return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------ tests

    @Test
    void startKeepsForgeGateAndReplacesOnlyEnabledBody() {
        byte[] out = TRANSFORMER.transform(SP_FQCN, SP_FQCN, splashFixture(true));
        ClassNode cn = read(out);
        MethodNode start = find(cn, "start", "()V");
        assertNotNull(start);
        assertTrue(hasCall(start, Opcodes.INVOKESTATIC, SP, "getBool"), "getBool(enabled) must be kept");
        assertTrue(hasCall(start, Opcodes.INVOKEVIRTUAL, FML, "hasOptifine"), "OptiFine gate must be kept");
        assertTrue(hasCall(start, Opcodes.INVOKEINTERFACE, "java/util/Map", "containsKey"), "blackboard gate must be kept");
        assertTrue(hasCall(start, Opcodes.INVOKESTATIC, FIX, "onSplashStart"), "helper call must be inserted");
        assertTrue(hasCall(start, Opcodes.INVOKESTATIC, SP, "getBool") || hasCall(start, Opcodes.INVOKEVIRTUAL, FML, "hasOptifine"));
        assertFalse(hasCall(start, Opcodes.INVOKEVIRTUAL, HANDLER, FUNC_CRASH), "registerCrashCallable must be removed");
        assertFalse(hasCall(start, Opcodes.INVOKEVIRTUAL, "java/lang/Thread", "start"), "Thread.start must be removed");
        boolean shared = false, debugInfo = false;
        for (AbstractInsnNode n : real(start)) {
            if (n instanceof TypeInsnNode && ((TypeInsnNode) n).desc.equals("org/lwjgl/opengl/SharedDrawable")) shared = true;
            if (n instanceof LdcInsnNode && "Loading screen debug info".equals(((LdcInsnNode) n).cst)) debugInfo = true;
        }
        assertFalse(shared);
        assertFalse(debugInfo);
        // The configured File slots are loaded right before the helper call.
        List<AbstractInsnNode> r = real(start);
        int call = -1;
        for (int i = 0; i < r.size(); i++) {
            if (r.get(i) instanceof MethodInsnNode && ((MethodInsnNode) r.get(i)).name.equals("onSplashStart")) call = i;
        }
        assertTrue(call >= 2);
        assertTrue(r.get(call - 2) instanceof VarInsnNode && r.get(call - 2).getOpcode() == Opcodes.ALOAD);
        assertTrue(r.get(call - 1) instanceof VarInsnNode && r.get(call - 1).getOpcode() == Opcodes.ALOAD);
        assertEquals(0, ((VarInsnNode) r.get(call - 2)).var);
        assertEquals(1, ((VarInsnNode) r.get(call - 1)).var);
        MethodInsnNode helper = (MethodInsnNode) r.get(call);
        assertEquals("(Ljava/io/File;Ljava/io/File;)V", helper.desc);
        assertEquals(FIX, helper.owner);
        // try/catch fully inside the replaced body is gone; no old texture deletes remain.
        assertTrue(start.tryCatchBlocks.isEmpty());
        // Stack map frames inside the replaced region are dropped with the old bytecode.
        for (AbstractInsnNode n = start.instructions.getFirst(); n != null; n = n.getNext()) {
            assertFalse(n instanceof FrameNode, "frame inside replaced region must be removed");
        }
        assertTrue(find(cn, "finish", "()V") != null);
    }

    @Test
    void disabledBranchReturnsBeforeHelperAndFinishHasEnabledGate() {
        byte[] out = TRANSFORMER.transform(SP_FQCN, SP_FQCN, splashFixture(true));
        ClassNode cn = read(out);
        MethodNode start = find(cn, "start", "()V");
        List<AbstractInsnNode> r = real(start);
        int gate = -1;
        for (int i = 0; i < r.size(); i++) {
            if (r.get(i) instanceof JumpInsnNode && i > 0 && r.get(i - 1) instanceof FieldInsnNode
                    && "enabled".equals(((FieldInsnNode) r.get(i - 1)).name)) { gate = i; break; }
        }
        assertTrue(gate >= 0);
        assertEquals(Opcodes.RETURN, r.get(gate + 1).getOpcode());
        JumpInsnNode jump = (JumpInsnNode) r.get(gate);
        AbstractInsnNode target = jump.label.getNext();
        while (target.getOpcode() < 0) target = target.getNext();
        assertEquals(Opcodes.ALOAD, target.getOpcode());
        assertEquals(Opcodes.ALOAD, target.getNext().getOpcode());
        assertTrue(target.getNext().getNext() instanceof MethodInsnNode);
        assertEquals("onSplashStart", ((MethodInsnNode) target.getNext().getNext()).name);
        MethodNode finish = find(cn, "finish", "()V");
        List<AbstractInsnNode> f = real(finish);
        assertEquals(4, f.size());
        assertEquals(Opcodes.GETSTATIC, f.get(0).getOpcode());
        assertEquals("enabled", ((FieldInsnNode) f.get(0)).name);
        assertEquals(Opcodes.IFEQ, f.get(1).getOpcode());
        assertEquals(Opcodes.INVOKESTATIC, f.get(2).getOpcode());
        assertEquals("onSplashFinish", ((MethodInsnNode) f.get(2)).name);
        assertEquals(Opcodes.RETURN, f.get(3).getOpcode());
        assertSame(((JumpInsnNode) f.get(1)).label, f.get(3).getPrevious(), "disabled branch must jump to the shared final RETURN");
        assertFalse(hasCall(finish, Opcodes.INVOKEVIRTUAL, "java/lang/Thread", "join"));
        assertFalse(hasCall(finish, Opcodes.INVOKEVIRTUAL, "cpw/mods/fml/client/SplashProgress$Texture", "delete"));
        assertFalse(hasCall(finish, Opcodes.INVOKESTATIC, SP, "disableSplash"));
        assertFalse(hasCall(finish, Opcodes.INVOKEINTERFACE, "org/lwjgl/opengl/Drawable", "releaseContext"));
        MethodNode pause = find(cn, "pause", "()V");
        assertEquals(1, real(pause).size());
        assertEquals(Opcodes.RETURN, real(pause).get(0).getOpcode());
        MethodNode resume = find(cn, "resume", "()V");
        assertEquals(1, real(resume).size());
        assertEquals(Opcodes.RETURN, real(resume).get(0).getOpcode());
    }

    @Test
    void structureMismatchFallsBackToOriginalBytes() {
        byte[] missingPause = splashFixture(false);
        assertArrayEquals(missingPause, TRANSFORMER.transform(SP_FQCN, SP_FQCN, missingPause));
        byte[] broken = new byte[]{1, 2, 3, 4, 5, 6, 7, 8, 9};
        assertArrayEquals(broken, TRANSFORMER.transform(SP_FQCN, SP_FQCN, broken));
        byte[] normal = splashFixture(true);
        byte[] normalOut = TRANSFORMER.transform(SP_FQCN, SP_FQCN, normal);
        assertNotEquals(normal.length, normalOut.length);
        assertEquals("start", find(read(normalOut), "start", "()V").name);
    }

    @Test
    void progressPumpsAreInjectedExactlyOnceBeforeReturns() {
        byte[] pmOut = TRANSFORMER.transform("cpw.mods.fml.common.ProgressManager", "cpw.mods.fml.common.ProgressManager", progressManagerFixture());
        ClassNode pm = read(pmOut);
        assertPumpBeforeEveryReturn(find(pm, "push", "(Ljava/lang/String;I)L" + PB + ";"));
        assertPumpBeforeEveryReturn(find(pm, "push", "(Ljava/lang/String;IZ)L" + PB + ";"));
        assertPumpBeforeEveryReturn(find(pm, "pop", "(L" + PB + ";)V"));
        byte[] pbOut = TRANSFORMER.transform("cpw.mods.fml.common.ProgressManager$ProgressBar", "cpw.mods.fml.common.ProgressManager$ProgressBar", progressBarFixture());
        ClassNode pb = read(pbOut);
        assertPumpBeforeEveryReturn(find(pb, "step", "(Ljava/lang/Class;[Ljava/lang/String;)V"));
        assertPumpBeforeEveryReturn(find(pb, "step", "(Ljava/lang/String;)V"));
        new ClassReader(pmOut);
        new ClassReader(pbOut);
    }

    @Test
    void partialProgressStructureFallsBackToOriginalBytes() {
        String pbFqcn = "cpw.mods.fml.common.ProgressManager$ProgressBar";
        ClassNode missingPop = read(progressManagerFixture());
        for (int i = missingPop.methods.size() - 1; i >= 0; i--) {
            MethodNode mn = (MethodNode) missingPop.methods.get(i);
            if ("pop".equals(mn.name)) missingPop.methods.remove(i);
        }
        byte[] missingPopBytes = write(missingPop);
        assertArrayEquals(missingPopBytes, TRANSFORMER.transform(PM_FQCN, PM_FQCN, missingPopBytes));

        ClassNode missingStep = read(progressBarFixture());
        MethodNode step = find(missingStep, "step", "(Ljava/lang/String;)V");
        missingStep.methods.remove(step);
        byte[] missingStepBytes = write(missingStep);
        assertArrayEquals(missingStepBytes, TRANSFORMER.transform(pbFqcn, pbFqcn, missingStepBytes));

        ClassNode noReturnSite = read(progressBarFixture());
        MethodNode stepNoReturn = find(noReturnSite, "step", "(Ljava/lang/String;)V");
        stepNoReturn.instructions.clear();
        stepNoReturn.instructions.add(new InsnNode(Opcodes.ATHROW));
        byte[] noReturnBytes = write(noReturnSite);
        assertArrayEquals(noReturnBytes, TRANSFORMER.transform(pbFqcn, pbFqcn, noReturnBytes));

        ClassNode extraOverload = read(progressManagerFixture());
        MethodNode extra = method(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "push", "(Ljava/lang/String;)V");
        extra.instructions.add(new InsnNode(Opcodes.RETURN));
        extraOverload.methods.add(extra);
        byte[] extraOverloadBytes = write(extraOverload);
        assertArrayEquals(extraOverloadBytes, TRANSFORMER.transform(PM_FQCN, PM_FQCN, extraOverloadBytes));
    }

    private static void assertPumpBeforeEveryReturn(MethodNode mn) {
        assertNotNull(mn);
        List<AbstractInsnNode> r = real(mn);
        int pumps = 0, returns = 0;
        for (int i = 0; i < r.size(); i++) {
            int op = r.get(i).getOpcode();
            if (op == Opcodes.RETURN || op == Opcodes.ARETURN) {
                returns++;
                assertTrue(i > 0);
                AbstractInsnNode prev = r.get(i - 1);
                assertTrue(prev instanceof MethodInsnNode);
                MethodInsnNode m = (MethodInsnNode) prev;
                assertEquals(FIX, m.owner);
                assertEquals("pump", m.name);
                assertEquals("()V", m.desc);
            }
            if (r.get(i) instanceof MethodInsnNode) {
                MethodInsnNode m = (MethodInsnNode) r.get(i);
                if (FIX.equals(m.owner) && "pump".equals(m.name)) pumps++;
            }
        }
        assertTrue(returns > 0);
        assertEquals(returns, pumps);
    }

    @Test
    void readConfigReadsGivenFileAndOpenResourceReadsDirectoryAndZip(@TempDir Path dir) throws Exception {
        Path config = dir.resolve("splash.properties");
        Files.write(config, ("background=0x112233\nfont=0x445566\nrotate=true\nlogoOffset=7\n"
                + "forgeTexture=test:forge.gif\nlogoTexture=minecraft:logo.png\nfontTexture=minecraft:font.png\n"
                + "enabled=false\n").getBytes(StandardCharsets.ISO_8859_1));
        java.util.Properties props = ALSplashFix.readConfig(config.toFile());
        assertEquals("0x112233", props.getProperty("background"));
        assertEquals("false", props.getProperty("enabled"));
        assertEquals(0x112233, staticInt("backgroundColor"));
        assertEquals(0x445566, staticInt("fontColor"));
        assertTrue((Boolean) staticField("rotate"));
        assertEquals(7, staticInt("logoOffset"));
        assertEquals("test:forge.gif", staticField("forgeTexRes"));
        assertEquals("minecraft:logo.png", staticField("logoTexRes"));
        assertEquals("minecraft:font.png", staticField("fontTexRes"));

        byte[] payload = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 1, 2, 3};
        Path resources = dir.resolve("resources");
        Path texFile = resources.resolve("assets/minecraft/textures/gui/title/mojang.png");
        Files.createDirectories(texFile.getParent());
        Files.write(texFile, payload);
        assertResourceBytes(payload, ALSplashFix.openResource("minecraft", "textures/gui/title/mojang.png", resources.toFile()));

        Path zip = dir.resolve("resources.zip");
        byte[] zipBytes;
        {
            ByteArrayOutputStream zout = new ByteArrayOutputStream();
            try (ZipOutputStream out = new ZipOutputStream(zout)) {
                out.putNextEntry(new ZipEntry("assets/minecraft/textures/gui/title/mojang.png"));
                out.write(payload);
                out.closeEntry();
            }
            zipBytes = zout.toByteArray();
        }
        Files.write(zip, zipBytes);
        assertResourceBytes(payload, ALSplashFix.openResource("minecraft", "textures/gui/title/mojang.png", zip.toFile()));
    }

    @Test
    void splashTexturesUseGlNearestFilteringLikeForge() throws Exception {
        String nested = "dev/aschers/splash/ALSplashFix$SplashTexture.class";
        InputStream in = ALSplashTransformerTest.class.getClassLoader().getResourceAsStream(nested);
        assertNotNull(in, "class resource not found: " + nested);
        byte[] bytes;
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
            bytes = out.toByteArray();
        } finally {
            in.close();
        }
        ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, 0);
        MethodNode upload = null;
        for (Object mo : cn.methods) {
            MethodNode mn = (MethodNode) mo;
            if ("uploadBody".equals(mn.name)) upload = mn;
        }
        assertNotNull(upload, "ALSplashFix.SplashTexture.uploadBody must exist");
        int textureParams = 0;
        int nearest = 0;
        int linear = 0;
        for (AbstractInsnNode insn = upload.instructions.getFirst(); insn != null; insn = insn.getNext()) {
            if (insn instanceof MethodInsnNode && "glTexParameteri".equals(((MethodInsnNode) insn).name)) {
                textureParams++;
            }
            int literal = Integer.MIN_VALUE;
            if (insn instanceof IntInsnNode) literal = ((IntInsnNode) insn).operand;
            else if (insn instanceof LdcInsnNode && ((LdcInsnNode) insn).cst instanceof Integer) {
                literal = ((Integer) ((LdcInsnNode) insn).cst).intValue();
            }
            if (literal == 9728) nearest++;
            if (literal == 9729) linear++;
        }
        assertEquals(2, textureParams, "both MIN and MAG filters must be set");
        assertTrue(nearest >= 2, "both filters must use GL_NEAREST (9728)");
        assertEquals(0, linear, "GL_LINEAR (9729) must not be used for splash textures");
    }

    @Test
    void openResourcePropagatesArchiveFailureAndStillReportsMissingFiles(@TempDir Path dir) throws Exception {
        Path brokenZip = dir.resolve("resources.zip");
        Files.write(brokenZip, "not a zip".getBytes(StandardCharsets.ISO_8859_1));
        assertThrows(IOException.class, () -> ALSplashFix.openResource(
                "minecraft", "textures/gui/title/mojang.png", brokenZip.toFile()));
        assertNull(ALSplashFix.openResource("keel-missing-test-domain", "no-such-resource.png", dir.toFile()));
    }

    @Test
    void failedSessionResetsStateAndBlocksRestart() throws Exception {
        Field failedField = ALSplashFix.class.getDeclaredField("failed");
        failedField.setAccessible(true);
        Method end = ALSplashFix.class.getDeclaredMethod("endSession", boolean.class);
        end.setAccessible(true);
        try {
            failedField.setBoolean(null, false);
            setStatic("active", Boolean.TRUE);
            setStatic("frames", 4);
            setStatic("glErr", 2);
            setStatic("stepPumps", 3);
            setStatic("angle", 9);
            setStatic("lastFrame", 123L);
            setStatic("shotsDir", "shots");
            setStatic("mainThread", Thread.currentThread());
            setStatic("configFile", new File("config/splash.properties"));
            setStatic("resourcePackDir", new File("resources"));
            setStatic("texInit", Boolean.TRUE);

            end.invoke(null, Boolean.TRUE);
            assertFalse((Boolean) staticField("active"));
            assertTrue((Boolean) staticField("failed"));
            assertEquals(0, staticInt("frames"));
            assertEquals(0, staticInt("glErr"));
            assertEquals(0, staticInt("stepPumps"));
            assertEquals(0, staticInt("angle"));
            assertEquals(0L, ((Number) staticField("lastFrame")).longValue());
            assertNull(staticField("shotsDir"));
            assertNull(staticField("mainThread"));
            assertNull(staticField("configFile"));
            assertNull(staticField("resourcePackDir"));
            assertFalse((Boolean) staticField("texInit"));

            ALSplashFix.onSplashStart(new File("config/splash.properties"), new File("resources"));
            assertFalse((Boolean) staticField("active"));
            assertNull(staticField("mainThread"));

            failedField.setBoolean(null, false);
            ALSplashFix.onSplashStart(new File("config/splash.properties"), new File("resources"));
            assertTrue((Boolean) staticField("active"));
            ALSplashFix.onSplashFinish();
            assertFalse((Boolean) staticField("active"));
            assertFalse((Boolean) staticField("failed"));
            assertNull(staticField("configFile"));
            assertNull(staticField("resourcePackDir"));
            assertEquals(0, staticInt("frames"));
        } finally {
            end.invoke(null, Boolean.FALSE);
            failedField.setBoolean(null, false);
        }
    }

    @Test
    void glErrorAndStateRestorationPathsArePresentInBytecode() throws Exception {
        ClassNode fix = readClassResource("dev/aschers/splash/ALSplashFix.class");
        MethodNode draw = find(fix, "draw", "()V");
        assertNotNull(draw);
        assertTrue(hasIntConstant(draw, 2976), "draw must read GL_MATRIX_MODE before changing matrices");
        assertTrue(hasIntMaskContaining(draw, 2048 | 4096), "draw must save GL_VIEWPORT_BIT and GL_TRANSFORM_BIT");
        assertTrue(hasCall(draw, Opcodes.INVOKESTATIC, "org/lwjgl/opengl/GL11", "glGetInteger"));
        assertTrue(hasCall(draw, Opcodes.INVOKESTATIC, "org/lwjgl/opengl/GL11", "glGetError"));
        assertTrue(hasOpcode(draw, Opcodes.ATHROW), "draw must fail the session on a GL error");
        MethodNode drain = find(fix, "drainGlErrors", "()I");
        assertNotNull(drain);
        assertTrue(hasCall(drain, Opcodes.INVOKESTATIC, "org/lwjgl/opengl/GL11", "glGetError"));
        ClassNode tex = readClassResource("dev/aschers/splash/ALSplashFix$SplashTexture.class");
        MethodNode upload = find(tex, "upload", "()V");
        assertNotNull(upload);
        assertTrue(hasCall(upload, Opcodes.INVOKESTATIC, "dev/aschers/splash/ALSplashFix", "access$000")
                || hasCall(upload, Opcodes.INVOKESTATIC, "dev/aschers/splash/ALSplashFix", "drainGlErrors"));
        assertTrue(hasTypeInsn(upload, Opcodes.NEW, "java/io/IOException"));
        MethodNode bar = find(fix, "drawBar", "(Ljava/lang/Object;)V");
        assertNotNull(bar);
        assertTrue(hasCall(bar, Opcodes.INVOKESTATIC, "org/lwjgl/opengl/GL11", "glPopMatrix"));
    }

    private static ClassNode readClassResource(String name) throws Exception {
        InputStream in = ALSplashTransformerTest.class.getClassLoader().getResourceAsStream(name);
        assertNotNull(in, "class resource not found: " + name);
        byte[] bytes;
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
            bytes = out.toByteArray();
        } finally {
            in.close();
        }
        ClassNode cn = new ClassNode();
        new ClassReader(bytes).accept(cn, 0);
        return cn;
    }

    private static boolean hasIntConstant(MethodNode mn, int value) {
        for (AbstractInsnNode n : real(mn)) {
            int literal = Integer.MIN_VALUE;
            if (n instanceof IntInsnNode) literal = ((IntInsnNode) n).operand;
            else if (n instanceof LdcInsnNode && ((LdcInsnNode) n).cst instanceof Integer) {
                literal = ((Integer) ((LdcInsnNode) n).cst).intValue();
            }
            if (literal == value) return true;
        }
        return false;
    }

    private static boolean hasIntMaskContaining(MethodNode mn, int bits) {
        for (AbstractInsnNode n : real(mn)) {
            int literal = Integer.MIN_VALUE;
            if (n instanceof IntInsnNode) literal = ((IntInsnNode) n).operand;
            else if (n instanceof LdcInsnNode && ((LdcInsnNode) n).cst instanceof Integer) {
                literal = ((Integer) ((LdcInsnNode) n).cst).intValue();
            }
            if ((literal & bits) == bits) return true;
        }
        return false;
    }

    private static boolean hasOpcode(MethodNode mn, int opcode) {
        for (AbstractInsnNode n : real(mn)) if (n.getOpcode() == opcode) return true;
        return false;
    }

    private static boolean hasTypeInsn(MethodNode mn, int opcode, String desc) {
        for (AbstractInsnNode n : real(mn)) {
            if (n instanceof TypeInsnNode && n.getOpcode() == opcode && desc.equals(((TypeInsnNode) n).desc)) return true;
        }
        return false;
    }

    private static void setStatic(String name, Object value) throws Exception {
        Field f = ALSplashFix.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(null, value);
    }

    private static void assertResourceBytes(byte[] expected, InputStream in) throws Exception {
        assertNotNull(in, "resource must be found");
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[256];
            int n;
            while ((n = in.read(buf)) >= 0) out.write(buf, 0, n);
            assertArrayEquals(expected, out.toByteArray());
        } finally {
            in.close();
        }
    }

    private static Object staticField(String name) throws Exception {
        Field f = ALSplashFix.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(null);
    }

    private static int staticInt(String name) throws Exception {
        return ((Number) staticField(name)).intValue();
    }
}