package dev.keel.mc;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Compare the compiled mixins with mapped game bytecode without initializing Minecraft. */
class MixinTargetTest {
    private static ClassNode read(String name) throws IOException {
        try (var input = MixinTargetTest.class.getResourceAsStream("/" + name + ".class")) {
            assertNotNull(input, name);
            var node = new ClassNode();
            new ClassReader(input).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return node;
        }
    }

    private static MethodNode hook(String mixin, String name) throws IOException {
        return read("dev/keel/mc/mixin/" + mixin).methods.stream()
                .filter(m -> m.name.equals(name)).findFirst().orElseThrow();
    }

    private static Object attribute(AnnotationNode annotation, String name) {
        var values = annotation.values;
        for (int i = 0; i < values.size(); i += 2) {
            if (values.get(i).equals(name)) return values.get(i + 1);
        }
        throw new AssertionError("Missing " + name + " on " + annotation.desc);
    }

    private static AnnotationNode injection(MethodNode hook) {
        return hook.visibleAnnotations.stream().filter(annotation -> annotation.desc.endsWith("/Inject;")
                || annotation.desc.endsWith("/ModifyExpressionValue;")).findFirst().orElseThrow();
    }

    private static String selector(MethodNode hook) {
        return (String) ((List<?>) attribute(injection(hook), "method")).get(0);
    }

    @Test
    void debugKeyCallAndCapturedArgumentsMatch() throws IOException {
        var hook = hook("KeyboardHandlerMixin", "keel$debugKey");
        var at = (List<?>) attribute(injection(hook), "at");
        var target = attribute((AnnotationNode) at.get(0), "target");
        var keyboard = read("net/minecraft/client/KeyboardHandler");
        // ModifyExpressionValue receives the original boolean before the enclosing method arguments.
        var args = Type.getArgumentTypes(hook.desc);
        assertEquals(Type.BOOLEAN_TYPE, args[0]);
        var descriptor = Type.getMethodDescriptor(Type.VOID_TYPE, Arrays.copyOfRange(args, 1, args.length));
        var signature = selector(hook) + descriptor;
        var method = keyboard.methods.stream().filter(m -> signature.equals(m.name + m.desc))
                .findFirst().orElseThrow(() -> new AssertionError(signature));
        for (var instruction : method.instructions) {
            if (instruction instanceof MethodInsnNode call
                    && target.equals("L" + call.owner + ";" + call.name + call.desc)) return;
        }
        fail("Missing debug key call " + target);
    }

    @Test
    void hudCallbackCapturesTheRenderArguments() throws IOException {
        var hook = hook("GuiMixin", "keel$renderOverlays");
        var method = selector(hook);
        // Both FML 47 targets compile against vanilla. ForgeGui overrides Gui.render in production.
        if (method.equals("m_280421_")) method = "render";
        var gui = read("net/minecraft/client/gui/" + (method.equals("render") ? "Gui" : "Hud"));
        var args = Type.getArgumentTypes(hook.desc);
        var signature = method + Type.getMethodDescriptor(Type.VOID_TYPE, Arrays.copyOf(args, args.length - 1));
        assertTrue(gui.methods.stream().anyMatch(m -> signature.equals(m.name + m.desc)), signature);
    }

    @Test
    void loginQueryTargetsAnExistingMethod() throws IOException {
        var method = selector(hook("ServerLoginMixin", "keel$negotiate"));
        var login = read("net/minecraft/server/network/ServerLoginPacketListenerImpl");
        assertTrue(login.methods.stream().anyMatch(m -> method.equals(m.name) && m.desc.endsWith(")V")), method);
    }
}
