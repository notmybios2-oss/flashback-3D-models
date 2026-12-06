package com.flashbackgltf.client.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.flashbackgltf.mixin.FlashbackGltfMixinPlugin;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationElement;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.classfile.instruction.StoreInstruction;
import java.lang.classfile.MethodModel;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * Verifies every mixin in {@code flashback_gltf.mixins.json} against the real class files of
 * Minecraft 26.1.2 / Iris 1.10.9 / Flashback 0.43.3 on the test classpath, using the JDK 25
 * {@code java.lang.classfile} API (no class loading, no javap): target class exists, every
 * {@code @Inject} method + descriptor exists, the handler signature matches (target args +
 * CallbackInfo / CallbackInfoReturnable), every {@code @Shadow} field exists with the same type.
 * Also pins the Flashback members read by the live tick / replay environment.
 */
class MixinBytecodeTargetTest {

    private static final String MIXIN = "Lorg/spongepowered/asm/mixin/Mixin;";
    private static final String PSEUDO = "Lorg/spongepowered/asm/mixin/Pseudo;";
    private static final String INJECT = "Lorg/spongepowered/asm/mixin/injection/Inject;";
    private static final String SHADOW = "Lorg/spongepowered/asm/mixin/Shadow;";
    private static final String MODIFY_VARIABLE = "Lorg/spongepowered/asm/mixin/injection/ModifyVariable;";
    private static final String REDIRECT = "Lorg/spongepowered/asm/mixin/injection/Redirect;";
    private static final String MODIFY_ARG = "Lorg/spongepowered/asm/mixin/injection/ModifyArg;";
    private static final String ACCESSOR = "Lorg/spongepowered/asm/mixin/gen/Accessor;";
    private static final String CI = "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;";
    private static final String CIR = "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;";

    private record MixinConfig(String pkg, String plugin, List<String> mixins) {
    }

    private static MixinConfig config() throws IOException {
        try (InputStream in = resource("flashback_gltf.mixins.json")) {
            JsonObject o = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            List<String> names = new ArrayList<>();
            for (String section : List.of("mixins", "client", "server")) {
                JsonArray arr = o.has(section) ? o.getAsJsonArray(section) : new JsonArray();
                for (JsonElement e : arr) {
                    names.add(e.getAsString());
                }
            }
            return new MixinConfig(o.get("package").getAsString(),
                    o.has("plugin") ? o.get("plugin").getAsString() : null, names);
        }
    }

    private static InputStream resource(String path) {
        InputStream in = MixinBytecodeTargetTest.class.getClassLoader().getResourceAsStream(path);
        assertNotNull(in, "resource not on test classpath: " + path);
        return in;
    }

    private static ClassModel classModel(String internalName) throws IOException {
        try (InputStream in = resource(internalName + ".class")) {
            return ClassFile.of().parse(in.readAllBytes());
        }
    }

    private static List<Annotation> annotations(java.lang.classfile.AttributedElement el) {
        List<Annotation> out = new ArrayList<>();
        el.findAttribute(Attributes.runtimeInvisibleAnnotations()).ifPresent(a -> out.addAll(a.annotations()));
        el.findAttribute(Attributes.runtimeVisibleAnnotations()).ifPresent(a -> out.addAll(a.annotations()));
        return out;
    }

    private static Optional<Annotation> find(List<Annotation> list, String desc) {
        return list.stream().filter(a -> a.className().stringValue().equals(desc)).findFirst();
    }

    private static Optional<AnnotationValue> element(Annotation a, String name) {
        for (AnnotationElement e : a.elements()) {
            if (e.name().stringValue().equals(name)) {
                return Optional.of(e.value());
            }
        }
        return Optional.empty();
    }

    private static List<AnnotationValue> array(AnnotationValue v) {
        return v instanceof AnnotationValue.OfArray arr ? arr.values() : List.of(v);
    }

    /** Internal names of the @Mixin targets (value = classes, targets = strings). */
    private static List<String> mixinTargets(Annotation mixin) {
        List<String> out = new ArrayList<>();
        element(mixin, "value").ifPresent(v -> array(v).forEach(c ->
                out.add(((AnnotationValue.OfClass) c).classSymbol().descriptorString()
                        .replaceAll("^L|;$", ""))));
        element(mixin, "targets").ifPresent(v -> array(v).forEach(s ->
                out.add(((AnnotationValue.OfString) s).stringValue().replace('.', '/'))));
        return out;
    }

    private static int verifiedInjectors;

    /** Expected injector count (@Inject + @ModifyVariable) per mixin. */
    private static final java.util.Map<String, Integer> EXPECTED_INJECTORS = java.util.Map.of(
            "MixinLevelRenderer", 1,
            "MixinMainMenuBar", 1,
            "MixinReplayUI", 4,
            "MixinShadowRenderer", 1,
            "MixinTimelineWindow", 12,
            "MixinEditorScene", 2,
            "EditorSceneAccessor", 0,
            "EditorSceneHistoryAccessor", 0,
            "EditorStateAccessor", 0,
            "MixinCustomImGuiImplGlfw", 2);

    @Test
    void everyMixinTargetMethodDescriptorAndShadowExistsInTheRealJars() throws Exception {
        MixinConfig cfg = config();
        assertEquals("com.flashbackgltf.mixin", cfg.pkg());
        assertEquals(FlashbackGltfMixinPlugin.class.getName(), cfg.plugin());
        assertEquals(List.of("EditorSceneAccessor", "EditorSceneHistoryAccessor", "EditorStateAccessor",
                "MixinCustomImGuiImplGlfw", "MixinEditorScene",
                "MixinLevelRenderer", "MixinMainMenuBar", "MixinReplayUI", "MixinShadowRenderer",
                "MixinTimelineWindow"), cfg.mixins());
        verifiedInjectors = 0;
        List<String> problems = new ArrayList<>();
        for (String simple : cfg.mixins()) {
            String mixinName = (cfg.pkg() + "." + simple).replace('.', '/');
            ClassModel mixin = classModel(mixinName);
            Annotation mixinAnn = find(annotations(mixin), MIXIN).orElseThrow(() -> new AssertionError(simple + " lacks @Mixin"));
            List<String> targets = mixinTargets(mixinAnn);
            assertFalse(targets.isEmpty(), simple + " has no targets");
            for (String target : targets) {
                ClassModel tm = classModel(target);
                int before = verifiedInjectors;
                verifyMixin(simple, mixin, tm, problems);
                assertEquals(EXPECTED_INJECTORS.get(simple), verifiedInjectors - before, simple + " injector count");
            }
        }
        assertTrue(problems.isEmpty(), "mixin target problems:\n  " + String.join("\n  ", problems));
        assertEquals(23, verifiedInjectors, "all @Inject / @ModifyVariable / @Redirect / @ModifyArg handlers verified");
    }

    /** Target method named by an injector's single {@code method} selector, or null (problem recorded). */
    private static MethodModel selectorTarget(String simple, MethodModel m, Annotation inj, ClassModel target,
            List<String> problems) {
        List<AnnotationValue> methods = element(inj, "method").map(MixinBytecodeTargetTest::array).orElse(List.of());
        if (methods.size() != 1) {
            problems.add(simple + "." + m.methodName() + ": expected exactly one method selector");
            return null;
        }
        String selector = ((AnnotationValue.OfString) methods.get(0)).stringValue();
        int paren = selector.indexOf('(');
        if (paren < 0) {
            problems.add(simple + ": selector without descriptor is ambiguous: " + selector);
            return null;
        }
        String name = selector.substring(0, paren);
        String desc = selector.substring(paren);
        Optional<MethodModel> tm = target.methods().stream()
                .filter(t -> t.methodName().stringValue().equals(name) && t.methodType().stringValue().equals(desc))
                .findFirst();
        if (tm.isEmpty()) {
            problems.add(simple + ": " + target.thisClass().asInternalName() + "." + selector + " not found");
            return null;
        }
        if (tm.get().flags().has(AccessFlag.STATIC) != m.flags().has(AccessFlag.STATIC)) {
            problems.add(simple + "." + m.methodName() + ": static mismatch with target");
        }
        return tm.get();
    }

    private static void verifyMixin(String simple, ClassModel mixin, ClassModel target, List<String> problems) {
        String tn = target.thisClass().asInternalName();
        for (MethodModel m : mixin.methods()) {
            List<Annotation> anns = annotations(m);
            Optional<Annotation> inject = find(anns, INJECT);
            Optional<Annotation> modify = find(anns, MODIFY_VARIABLE);
            Optional<Annotation> shadow = find(anns, SHADOW);
            if (shadow.isPresent()) {
                verifyShadowMethod(simple, m, target, problems);
                continue;
            }
            Optional<Annotation> accessor = find(anns, ACCESSOR);
            if (accessor.isPresent()) {
                String field = str(accessor.get(), "value");
                String type = MethodTypeDesc.ofDescriptor(m.methodType().stringValue()).returnType().descriptorString();
                boolean found = target.fields().stream().anyMatch(t -> t.fieldName().stringValue().equals(field)
                        && t.fieldType().stringValue().equals(type) && !t.flags().has(AccessFlag.STATIC));
                if (!found) {
                    problems.add(simple + ": @Accessor " + type + " " + field + " not in " + tn);
                }
                continue;
            }
            Optional<Annotation> redirect = find(anns, REDIRECT);
            Optional<Annotation> modifyArg = find(anns, MODIFY_ARG);
            if (redirect.isPresent() || modifyArg.isPresent()) {
                Annotation inj = redirect.orElseGet(modifyArg::get);
                MethodModel tmm = selectorTarget(simple, m, inj, target, problems);
                if (tmm == null) {
                    continue;
                }
                MethodTypeDesc handler = MethodTypeDesc.ofDescriptor(m.methodType().stringValue());
                String call = str(nested(element(inj, "at").orElseThrow()), "target");
                MethodTypeDesc callType = MethodTypeDesc.ofDescriptor(call.substring(call.indexOf('(')));
                if (redirect.isPresent()) {
                    // static redirect of a virtual call: (receiver, call args...) -> call return
                    List<ClassDesc> expected = new ArrayList<>();
                    expected.add(ClassDesc.ofDescriptor(call.substring(0, call.indexOf(';') + 1)));
                    expected.addAll(callType.parameterList());
                    if (!handler.parameterList().equals(expected) || !handler.returnType().equals(callType.returnType())) {
                        problems.add(simple + "." + m.methodName() + " @Redirect handler " + handler.descriptorString()
                                + " does not match " + expected + " -> " + callType.returnType().descriptorString());
                    }
                } else {
                    int index = intElement(inj, "index", -1);
                    if (index < 0 || index >= callType.parameterCount() || handler.parameterCount() != 1
                            || !handler.parameterType(0).equals(callType.parameterType(index))
                            || !handler.returnType().equals(callType.parameterType(index))) {
                        problems.add(simple + "." + m.methodName() + " @ModifyArg handler " + handler.descriptorString()
                                + " does not match arg " + index + " of " + call);
                    }
                }
                verifyAnchor(simple + "." + m.methodName(), inj, false, tn, tmm, handler, problems);
                verifiedInjectors++;
                continue;
            }
            if (inject.isEmpty() && modify.isEmpty()) {
                continue;
            }
            Annotation inj = inject.orElseGet(modify::get);
            MethodModel tmm = selectorTarget(simple, m, inj, target, problems);
            if (tmm == null) {
                continue;
            }
            String desc = tmm.methodType().stringValue();
            MethodTypeDesc targetType = MethodTypeDesc.ofDescriptor(desc);
            MethodTypeDesc handler = MethodTypeDesc.ofDescriptor(m.methodType().stringValue());
            if (inject.isPresent()) {
                // handler = target params + CallbackInfo(Returnable), void
                boolean returnsValue = !targetType.returnType().descriptorString().equals("V");
                List<ClassDesc> expected = new ArrayList<>(targetType.parameterList());
                expected.add(ClassDesc.ofDescriptor(returnsValue ? CIR : CI));
                if (!handler.parameterList().equals(expected) || !handler.returnType().descriptorString().equals("V")) {
                    problems.add(simple + "." + m.methodName() + " handler " + handler.descriptorString()
                            + " does not match " + expected);
                }
            } else {
                // @ModifyVariable handler: (T)T, T = type of the stored local
                if (handler.parameterCount() != 1 || !handler.parameterType(0).equals(handler.returnType())) {
                    problems.add(simple + "." + m.methodName() + " @ModifyVariable handler must be (T)T: "
                            + handler.descriptorString());
                }
            }
            verifyAnchor(simple + "." + m.methodName(), inj, modify.isPresent(), tn, tmm, handler, problems);
            verifiedInjectors++;
        }
        for (FieldModel f : mixin.fields()) {
            if (find(annotations(f), SHADOW).isEmpty()) {
                continue;
            }
            boolean mixinStatic = f.flags().has(AccessFlag.STATIC);
            boolean found = target.fields().stream().anyMatch(t ->
                    t.fieldName().stringValue().equals(f.fieldName().stringValue())
                            && t.fieldType().stringValue().equals(f.fieldType().stringValue())
                            && t.flags().has(AccessFlag.STATIC) == mixinStatic);
            if (!found) {
                problems.add(simple + ": @Shadow " + (mixinStatic ? "static " : "") + f.fieldType().stringValue() + " "
                        + f.fieldName().stringValue() + " not in " + tn);
            }
        }
    }

    private static void verifyShadowMethod(String simple, MethodModel m, ClassModel target, List<String> problems) {
        boolean found = target.methods().stream().anyMatch(t ->
                t.methodName().stringValue().equals(m.methodName().stringValue())
                        && t.methodType().stringValue().equals(m.methodType().stringValue())
                        && t.flags().has(AccessFlag.STATIC) == m.flags().has(AccessFlag.STATIC));
        if (!found) {
            problems.add(simple + ": @Shadow method " + m.methodName().stringValue() + m.methodType().stringValue()
                    + " not in " + target.thisClass().asInternalName());
        }
    }

    /**
     * Anchor checks against the real bytecode: INVOKE targets must exist (exactly once when no ordinal
     * is given, since Mixin would otherwise inject at every match; more than {@code ordinal} times
     * otherwise), counted after an optional slice {@code from}; STORE anchors need a store of the
     * handler type into {@code index}.
     */
    private static void verifyAnchor(String who, Annotation inj, boolean modifyVariable, String owner, MethodModel tmm,
            MethodTypeDesc handler, List<String> problems) {
        Annotation at = nested(element(inj, "at").orElseThrow());
        String value = str(at, "value");
        switch (value) {
            case "HEAD", "TAIL", "RETURN" -> {
            }
            case "INVOKE" -> {
                List<String> calls = invokesOf(tmm);
                int from = 0;
                Optional<AnnotationValue> slice = element(inj, "slice");
                if (slice.isPresent()) {
                    Annotation fromAt = nested(element(nested(slice.get()), "from").orElseThrow());
                    from = calls.indexOf(str(fromAt, "target"));
                    if (from < 0) {
                        problems.add(who + ": slice anchor " + str(fromAt, "target") + " not found");
                        return;
                    }
                }
                String targetCall = str(at, "target");
                long count = calls.subList(from, calls.size()).stream().filter(targetCall::equals).count();
                int ordinal = intElement(at, "ordinal", -1);
                if (ordinal < 0 ? count != 1 : count <= ordinal) {
                    problems.add(who + ": " + targetCall + " occurs " + count + "x in " + owner + "."
                            + tmm.methodName().stringValue() + " (ordinal " + ordinal + ")");
                }
            }
            case "STORE" -> {
                if (!modifyVariable) {
                    problems.add(who + ": STORE anchor on a non-@ModifyVariable");
                    return;
                }
                int index = intElement(inj, "index", -1);
                int ordinal = intElement(at, "ordinal", -1);
                TypeKind kind = TypeKind.from(handler.returnType());
                long stores = tmm.code().orElseThrow().elementStream()
                        .filter(e -> e instanceof StoreInstruction st && st.slot() == index && st.typeKind() == kind)
                        .count();
                if (index < 0 || stores == 0 || (ordinal >= 0 && stores <= ordinal)) {
                    problems.add(who + ": no " + kind + " store #" + ordinal + " into local " + index + " of "
                            + owner + "." + tmm.methodName().stringValue());
                }
            }
            default -> problems.add(who + ": unsupported @At(\"" + value + "\")");
        }
    }

    private static List<String> invokesOf(MethodModel m) {
        List<String> out = new ArrayList<>();
        m.code().orElseThrow().forEach(e -> {
            if (e instanceof InvokeInstruction inv) {
                out.add("L" + inv.owner().asInternalName() + ";" + inv.name().stringValue() + inv.type().stringValue());
            }
        });
        return out;
    }

    @Test
    void levelRendererHookPinsSubmitEntitiesTail() throws Exception {
        ClassModel mixin = classModel("com/flashbackgltf/mixin/MixinLevelRenderer");
        assertTrue(find(annotations(mixin), PSEUDO).isEmpty(), "vanilla target must not be @Pseudo");
        assertEquals(List.of("net/minecraft/client/renderer/LevelRenderer"),
                mixinTargets(find(annotations(mixin), MIXIN).orElseThrow()));
        ClassModel lr = classModel("net/minecraft/client/renderer/LevelRenderer");
        assertTrue(lr.methods().stream().anyMatch(m -> m.methodName().stringValue().equals("submitEntities")
                && m.methodType().stringValue().equals("(Lcom/mojang/blaze3d/vertex/PoseStack;"
                        + "Lnet/minecraft/client/renderer/state/level/LevelRenderState;"
                        + "Lnet/minecraft/client/renderer/SubmitNodeCollector;)V")));
        assertEquals("TAIL", atValue(mixin));
        assertEquals(-1, requireValue(mixin), "vanilla hook keeps defaultRequire = 1");
    }

    @Test
    void shadowRendererHookIsPseudoOptionalAndIrisGuarded() throws Exception {
        ClassModel mixin = classModel("com/flashbackgltf/mixin/MixinShadowRenderer");
        assertTrue(find(annotations(mixin), PSEUDO).isPresent(), "@Pseudo");
        assertEquals(List.of("net/irisshaders/iris/shadows/ShadowRenderer"),
                mixinTargets(find(annotations(mixin), MIXIN).orElseThrow()));
        assertEquals("TAIL", atValue(mixin));
        assertEquals(0, requireValue(mixin), "require = 0");

        ClassModel sr = classModel("net/irisshaders/iris/shadows/ShadowRenderer");
        MethodModel re = sr.methods().stream().filter(m -> m.methodName().stringValue().equals("renderEntities"))
                .findFirst().orElseThrow();
        assertEquals("I", MethodTypeDesc.ofDescriptor(re.methodType().stringValue()).returnType().descriptorString(),
                "renderEntities returns the entity count -> CallbackInfoReturnable<Integer>");
        assertTrue(sr.fields().stream().anyMatch(f -> f.fieldName().stringValue().equals("submitNodeStorage")
                && f.flags().has(AccessFlag.FINAL)), "@Final @Shadow submitNodeStorage");

        FlashbackGltfMixinPlugin noIris = new FlashbackGltfMixinPlugin(() -> false);
        FlashbackGltfMixinPlugin iris = new FlashbackGltfMixinPlugin(() -> true);
        String shadowTarget = "net.irisshaders.iris.shadows.ShadowRenderer";
        assertFalse(noIris.shouldApplyMixin(shadowTarget, FlashbackGltfMixinPlugin.SHADOW_RENDERER_MIXIN));
        assertTrue(iris.shouldApplyMixin(shadowTarget, FlashbackGltfMixinPlugin.SHADOW_RENDERER_MIXIN));
        assertTrue(noIris.shouldApplyMixin("net.minecraft.client.renderer.LevelRenderer",
                "com.flashbackgltf.mixin.MixinLevelRenderer"));
    }

    private static String atValue(ClassModel mixin) {
        for (MethodModel m : mixin.methods()) {
            Optional<Annotation> inject = find(annotations(m), INJECT);
            if (inject.isPresent()) {
                AnnotationValue at = array(element(inject.get(), "at").orElseThrow()).get(0);
                Annotation atAnn = ((AnnotationValue.OfAnnotation) at).annotation();
                return ((AnnotationValue.OfString) element(atAnn, "value").orElseThrow()).stringValue();
            }
        }
        throw new AssertionError("no @Inject");
    }

    /** {@code require} of the single @Inject, or -1 when not set. */
    private static int requireValue(ClassModel mixin) {
        for (MethodModel m : mixin.methods()) {
            Optional<Annotation> inject = find(annotations(m), INJECT);
            if (inject.isPresent()) {
                return element(inject.get(), "require").map(v -> ((AnnotationValue.OfInt) v).intValue()).orElse(-1);
            }
        }
        throw new AssertionError("no @Inject");
    }

    @Test
    void flashbackMembersUsedByTheTickProviderExist() throws Exception {
        assertField("com/moulberry/flashback/playback/ReplayServer", "replayPaused", "Z", false);
        assertField("com/moulberry/flashback/playback/ReplayServer", "jumpToTick", "I", false);
        assertMethod("com/moulberry/flashback/playback/ReplayServer", "getPartialReplayTick", "()D", false);
        assertMethod("com/moulberry/flashback/playback/ReplayServer", "getMetadata",
                "()Lcom/moulberry/flashback/record/FlashbackMeta;", false);
        assertField("com/moulberry/flashback/record/FlashbackMeta", "replayIdentifier", "Ljava/util/UUID;", false);
        assertField("com/moulberry/flashback/Flashback", "EXPORT_JOB", "Lcom/moulberry/flashback/exporting/ExportJob;", true);
        assertMethod("com/moulberry/flashback/Flashback", "isExporting", "()Z", true);
        assertMethod("com/moulberry/flashback/Flashback", "getReplayServer",
                "()Lcom/moulberry/flashback/playback/ReplayServer;", true);
        assertMethod("com/moulberry/flashback/Flashback", "getDataDirectory", "()Ljava/nio/file/Path;", true);
        assertMethod("com/moulberry/flashback/exporting/ExportJob", "getCurrentTickDouble", "()D", false);
        assertMethod("com/moulberry/flashback/exporting/ExportJob", "getSettings",
                "()Lcom/moulberry/flashback/exporting/ExportSettings;", false);
        assertMethod("com/moulberry/flashback/exporting/ExportSettings", "startTick", "()I", false);
        assertMethod("com/moulberry/flashback/editor/ui/windows/TimelineWindow", "getCursorTick", "()I", true);
        assertMethod("net/irisshaders/iris/pipeline/IrisPipelines", "copyPipeline",
                "(Lcom/mojang/blaze3d/pipeline/RenderPipeline;Lcom/mojang/blaze3d/pipeline/RenderPipeline;)V", true);
    }

    private static void assertField(String owner, String name, String desc, boolean isStatic) throws IOException {
        ClassModel c = classModel(owner);
        FieldModel f = c.fields().stream().filter(x -> x.fieldName().stringValue().equals(name)).findFirst()
                .orElseThrow(() -> new AssertionError(owner + "." + name + " missing"));
        assertEquals(desc, f.fieldType().stringValue(), owner + "." + name);
        assertTrue(f.flags().has(AccessFlag.PUBLIC), owner + "." + name + " must be public");
        assertEquals(isStatic, f.flags().has(AccessFlag.STATIC), owner + "." + name + " static");
    }

    private static void assertMethod(String owner, String name, String desc, boolean isStatic) throws IOException {
        ClassModel c = classModel(owner);
        MethodModel m = c.methods().stream().filter(x -> x.methodName().stringValue().equals(name)
                && x.methodType().stringValue().equals(desc)).findFirst().orElse(null);
        if (m == null) {
            fail(owner + "." + name + desc + " missing");
        }
        assertTrue(m.flags().has(AccessFlag.PUBLIC), owner + "." + name + " must be public");
        assertEquals(isStatic, m.flags().has(AccessFlag.STATIC), owner + "." + name + " static");
    }

    // ------------------------------------------------------------------ M4 editor UI hooks

    private static final String TIMELINE = "com/moulberry/flashback/editor/ui/windows/TimelineWindow";
    private static final String REPLAY_UI = "com/moulberry/flashback/editor/ui/ReplayUI";
    private static final String MAIN_MENU = "com/moulberry/flashback/editor/ui/windows/MainMenuBar";
    private static final String GET_TYPES = "Lcom/moulberry/flashback/keyframe/KeyframeRegistry;getTypes()Ljava/util/List;";
    private static final String END_POPUP = "Limgui/moulberry90/ImGui;endPopup()V";
    private static final String TIMELINE_RENDER = "Lcom/moulberry/flashback/editor/ui/windows/TimelineWindow;render()V";

    /** The @Inject / @ModifyVariable annotation of the handler method {@code handler}. */
    private static Annotation injector(ClassModel mixin, String handler) {
        for (MethodModel m : mixin.methods()) {
            if (m.methodName().stringValue().equals(handler)) {
                List<Annotation> anns = annotations(m);
                return find(anns, INJECT).or(() -> find(anns, MODIFY_VARIABLE))
                        .orElseThrow(() -> new AssertionError(handler + " has no injector"));
            }
        }
        throw new AssertionError(mixin.thisClass().asInternalName() + "." + handler + " missing");
    }

    /** The single @Inject annotation of a mixin class. */
    private static Annotation singleInject(ClassModel mixin) {
        List<Annotation> found = new ArrayList<>();
        for (MethodModel m : mixin.methods()) {
            find(annotations(m), INJECT).ifPresent(found::add);
        }
        assertEquals(1, found.size(), mixin.thisClass().asInternalName() + " @Inject count");
        return found.get(0);
    }

    private static Annotation nested(AnnotationValue v) {
        return ((AnnotationValue.OfAnnotation) array(v).get(0)).annotation();
    }

    private static String str(Annotation a, String name) {
        return element(a, name).map(v -> ((AnnotationValue.OfString) v).stringValue()).orElse(null);
    }

    private static int intElement(Annotation a, String name, int dflt) {
        return element(a, name).map(v -> ((AnnotationValue.OfInt) v).intValue()).orElse(dflt);
    }

    /** "Lowner;name(desc)" of every INVOKE* in a method, in bytecode order. */
    private static List<String> invokes(String owner, String name, String desc) throws IOException {
        MethodModel m = classModel(owner).methods().stream()
                .filter(x -> x.methodName().stringValue().equals(name) && x.methodType().stringValue().equals(desc))
                .findFirst().orElseThrow(() -> new AssertionError(owner + "." + name + desc + " missing"));
        CodeModel code = m.code().orElseThrow();
        List<String> out = new ArrayList<>();
        code.forEach(e -> {
            if (e instanceof InvokeInstruction inv) {
                out.add("L" + inv.owner().asInternalName() + ";" + inv.name().stringValue() + inv.type().stringValue());
            }
        });
        return out;
    }

    @Test
    void timelineAddElementHookTargetsFirstEndPopupAfterKeyframeRegistryGetTypes() throws Exception {
        ClassModel mixin = classModel("com/flashbackgltf/mixin/MixinTimelineWindow");
        assertEquals(List.of(TIMELINE), mixinTargets(find(annotations(mixin), MIXIN).orElseThrow()));
        Annotation inject = injector(mixin, "flashbackGltf$onAddElementPopup");
        assertEquals(0, intElement(inject, "require", -1), "require = 0");
        Annotation at = nested(element(inject, "at").orElseThrow());
        assertEquals("INVOKE", str(at, "value"));
        assertEquals(END_POPUP, str(at, "target"));
        assertEquals(0, intElement(at, "ordinal", -1));
        Annotation slice = nested(element(inject, "slice").orElseThrow());
        Annotation from = nested(element(slice, "from").orElseThrow());
        assertEquals("INVOKE", str(from, "value"));
        assertEquals(GET_TYPES, str(from, "target"));

        List<String> calls = invokes(TIMELINE, "renderKeyframeElements", "(FFII)V");
        int getTypes = calls.indexOf(GET_TYPES);
        assertTrue(getTypes >= 0, "renderKeyframeElements loops KeyframeRegistry.getTypes()");
        int endPopup = calls.subList(getTypes, calls.size()).indexOf(END_POPUP);
        assertTrue(endPopup > 0, "an ImGui.endPopup() follows getTypes(): " + calls);
        List<String> between = calls.subList(getTypes, getTypes + endPopup);
        assertTrue(between.contains("Limgui/moulberry90/ImGui;selectable(Ljava/lang/String;)Z")
                || between.stream().anyMatch(c -> c.startsWith("Limgui/moulberry90/ImGui;selectable(")),
                "the sliced popup is the Add Element selectable loop: " + between);
        assertTrue(calls.stream().anyMatch(c -> c.contains("beginPopup(Ljava/lang/String;)Z")),
                "##AddKeyframeElement popup is opened in the same method");
        assertMethodPresent("imgui/moulberry90/ImGui", "endPopup", "()V", true);
        assertMethodPresent("imgui/moulberry90/ImGui", "closeCurrentPopup", "()V", true);
        assertMethod("com/moulberry/flashback/keyframe/KeyframeRegistry", "getTypes", "()Ljava/util/List;", true);
    }

    private static final String NEW_FRAME = "Limgui/moulberry90/ImGui;newFrame()V";
    private static final String IS_WINDOW_HOVERED = "Limgui/moulberry90/ImGui;isWindowHovered()Z";
    private static final String HANDLE_BASIC_INPUTS = "L" + "com/moulberry/flashback/editor/ui/ReplayUI"
            + ";handleBasicInputs()V";
    private static final String RENDER_INNER_DESC =
            "(Lcom/moulberry/flashback/playback/ReplayServer;Lcom/moulberry/flashback/record/FlashbackMeta;)V";

    private static String atTarget(Annotation inj) {
        return str(nested(element(inj, "at").orElseThrow()), "target");
    }

    private static String atKind(Annotation inj) {
        return str(nested(element(inj, "at").orElseThrow()), "value");
    }

    private static String shiftOf(Annotation inj) {
        return element(nested(element(inj, "at").orElseThrow()), "shift")
                .map(v -> ((AnnotationValue.OfEnum) v).constantName().stringValue()).orElse(null);
    }

    private static boolean cancellable(Annotation inj) {
        return element(inj, "cancellable").map(v -> ((AnnotationValue.OfBoolean) v).booleanValue()).orElse(false);
    }

    @Test
    void replayUiHooksFollowTheViewportFrameOrder() throws Exception {
        ClassModel mixin = classModel("com/flashbackgltf/mixin/MixinReplayUI");
        assertEquals(List.of(REPLAY_UI), mixinTargets(find(annotations(mixin), MIXIN).orElseThrow()));

        Annotation a = injector(mixin, "flashbackGltf$beginGizmoFrame");
        assertEquals(NEW_FRAME, atTarget(a));
        assertEquals("AFTER", shiftOf(a), "Hook A: ImGuizmo.beginFrame() after ImGui.newFrame()");
        Annotation b = injector(mixin, "flashbackGltf$renderViewport");
        assertEquals(IS_WINDOW_HOVERED, atTarget(b));
        assertEquals(0, intElement(nested(element(b, "at").orElseThrow()), "ordinal", -1));
        assertNull(shiftOf(b), "Hook B runs BEFORE isWindowHovered()");
        Annotation c = injector(mixin, "flashbackGltf$viewportInput");
        assertEquals("HEAD", atKind(c));
        assertTrue(cancellable(c), "Hook C must be able to cancel the camera grab");
        Annotation d = injector(mixin, "flashbackGltf$afterTimeline");
        assertEquals(TIMELINE_RENDER, atTarget(d));
        assertEquals("AFTER", shiftOf(d));
        for (Annotation inj : List.of(a, b, c, d)) {
            assertEquals(0, intElement(inj, "require", -1), "require = 0");
        }

        List<String> calls = invokes(REPLAY_UI, "drawOverlayInternal", "()V");
        int newFrame = calls.indexOf(NEW_FRAME);
        int hovered = calls.indexOf(IS_WINDOW_HOVERED);
        int basic = calls.indexOf(HANDLE_BASIC_INPUTS);
        int timeline = calls.indexOf(TIMELINE_RENDER);
        int render = calls.lastIndexOf("Limgui/moulberry90/ImGui;render()V");
        assertTrue(newFrame >= 0 && hovered > newFrame && basic > hovered && timeline > basic && render > timeline,
                "newFrame < isWindowHovered (B) < handleBasicInputs (C) < TimelineWindow.render (D) < render: " + calls);
        int begin = calls.indexOf("Limgui/moulberry90/ImGui;begin(Ljava/lang/String;I)Z");
        assertTrue(begin > newFrame && begin < hovered, "Hook B sits inside ImGui.begin(\"Main\")");
        for (String unique : List.of(NEW_FRAME, TIMELINE_RENDER, HANDLE_BASIC_INPUTS)) {
            assertEquals(1, calls.stream().filter(unique::equals).count(), "unique: " + unique);
        }
        // isWindowHovered() is unique in the whole ReplayUI class
        long hoveredInClass = 0;
        for (MethodModel m : classModel(REPLAY_UI).methods()) {
            if (m.code().isPresent()) {
                hoveredInClass += invokesOf(m).stream().filter(IS_WINDOW_HOVERED::equals).count();
            }
        }
        assertEquals(1, hoveredInClass, "ImGui.isWindowHovered() is unique in ReplayUI");
        // handleBasicInputs is the only camera grab site
        List<String> basicCalls = invokes(REPLAY_UI, "handleBasicInputs", "()V");
        assertTrue(basicCalls.stream().anyMatch(x -> x.endsWith(";setGrabbed(ZIZDD)V")), basicCalls.toString());
        assertTrue(basicCalls.stream().anyMatch(x -> x.endsWith(";getLookTarget()Lnet/minecraft/world/phys/HitResult;")),
                basicCalls.toString());
        assertMethod(REPLAY_UI, "drawOverlayInternal", "()V", true);
    }

    @Test
    void timelineHooksPinOptionARowsInputAndPopups() throws Exception {
        ClassModel mixin = classModel("com/flashbackgltf/mixin/MixinTimelineWindow");
        Annotation height = injector(mixin, "flashbackGltf$totalTrackHeight");
        assertEquals("STORE", atKind(height));
        assertEquals(7, intElement(height, "index", -1), "totalTrackHeight is local slot 7");
        assertEquals(0, intElement(nested(element(height, "at").orElseThrow()), "ordinal", -1));
        assertEquals("Limgui/moulberry90/ImGui;smallButton(Ljava/lang/String;)Z",
                atTarget(injector(mixin, "flashbackGltf$rows")));
        assertEquals("TAIL", atKind(injector(mixin, "flashbackGltf$keyframes")));
        assertTrue(cancellable(injector(mixin, "flashbackGltf$click")));
        assertEquals("HEAD", atKind(injector(mixin, "flashbackGltf$release")));
        assertTrue(cancellable(injector(mixin, "flashbackGltf$keys")));
        assertEquals("Limgui/moulberry90/ImGui;isPopupOpen(Ljava/lang/String;I)Z",
                atTarget(injector(mixin, "flashbackGltf$popups")));
        for (String h : List.of("flashbackGltf$totalTrackHeight", "flashbackGltf$rows", "flashbackGltf$keyframes",
                "flashbackGltf$click", "flashbackGltf$release", "flashbackGltf$keys", "flashbackGltf$popups",
                "flashbackGltf$onAddElementPopup")) {
            assertEquals(0, intElement(injector(mixin, h), "require", -1), h + " require = 0");
        }

        // totalTrackHeight: the first float store into slot 7 precedes the showTrackScroll compare
        MethodModel inner = classModel(TIMELINE).methods().stream()
                .filter(m -> m.methodName().stringValue().equals("renderInner")
                        && m.methodType().stringValue().equals(RENDER_INNER_DESC))
                .findFirst().orElseThrow();
        List<String> lvt = new ArrayList<>();
        inner.code().orElseThrow().forEach(e -> {
            if (e instanceof java.lang.classfile.instruction.LocalVariable lv && lv.slot() == 7) {
                lvt.add(lv.name().stringValue() + ":" + lv.typeSymbol().descriptorString());
            }
        });
        assertTrue(lvt.contains("totalTrackHeight:F"), "slot 7 = float totalTrackHeight: " + lvt);

        // smallButton ("Add Element") follows setCursorPosX(8f); renderKeyframes is called once by renderInner
        List<String> elements = invokes(TIMELINE, "renderKeyframeElements", "(FFII)V");
        int small = elements.indexOf("Limgui/moulberry90/ImGui;smallButton(Ljava/lang/String;)Z");
        List<String> imguiBefore = elements.subList(0, Math.max(0, small)).stream()
                .filter(x -> x.startsWith("Limgui/moulberry90/")).toList();
        assertTrue(small > 0 && imguiBefore.get(imguiBefore.size() - 1).equals("Limgui/moulberry90/ImGui;setCursorPosX(F)V"),
                "setCursorPosX(8f) is the last ImGui call before smallButton (only the I18n label in between)");
        List<String> innerCalls = invokesOf(inner);
        assertEquals(1, innerCalls.stream().filter(x -> x.equals("L" + TIMELINE + ";renderKeyframes(FFFIFI)V")).count());
        assertEquals(1, innerCalls.stream().filter(x -> x.equals("L" + TIMELINE + ";renderKeyframeElements(FFII)V")).count());
        int popupGate = innerCalls.indexOf("Limgui/moulberry90/ImGui;isPopupOpen(Ljava/lang/String;I)Z");
        assertTrue(popupGate > innerCalls.indexOf("L" + TIMELINE + ";renderKeyframes(FFFIFI)V"),
                "popup gate after keyframe rendering");
        for (String[] m : new String[][] {
                {"handleClick", "(Lcom/moulberry/flashback/playback/ReplayServer;IF)V"},
                {"releaseGrabbed", "(Lcom/moulberry/flashback/playback/ReplayServer;IF)V"},
                {"handleKeyPresses", "(Lcom/moulberry/flashback/playback/ReplayServer;II)V"},
                {"replayTickToTimelineX", "(I)I"},
                {"timelineDeltaToReplayTickDelta", "(F)I"},
                {"timelineXToReplayTick", "(F)I"},
                {"findClosestKeyframeForSnap", "(I)I"}}) {
            assertTrue(classModel(TIMELINE).methods().stream().anyMatch(x -> x.methodName().stringValue().equals(m[0])
                    && x.methodType().stringValue().equals(m[1]) && x.flags().has(AccessFlag.STATIC)), m[0] + m[1]);
        }
        assertField("com/moulberry/flashback/state/EditorScene", "keyframeTracks", "Ljava/util/List;", false);
    }

    @Test
    void mainMenuBarHookAppendsAtTailOfRenderInner() throws Exception {
        ClassModel mixin = classModel("com/flashbackgltf/mixin/MixinMainMenuBar");
        assertEquals(List.of(MAIN_MENU), mixinTargets(find(annotations(mixin), MIXIN).orElseThrow()));
        Annotation inject = singleInject(mixin);
        assertEquals(0, intElement(inject, "require", -1), "require = 0");
        assertEquals("TAIL", str(nested(element(inject, "at").orElseThrow()), "value"));
        assertMethod(MAIN_MENU, "renderInner", "()V", true);
        List<String> render = invokes(MAIN_MENU, "render", "()V");
        int begin = render.indexOf("Limgui/moulberry90/ImGui;beginMainMenuBar()Z");
        int inner = render.indexOf("L" + MAIN_MENU + ";renderInner()V");
        int end = render.indexOf("Limgui/moulberry90/ImGui;endMainMenuBar()V");
        assertTrue(begin >= 0 && inner > begin && end > inner, "renderInner runs inside the main menu bar: " + render);
    }

    @Test
    void flashbackImGuiAndImGuizmoMembersUsedByTheEditorExist() throws Exception {
        for (String f : List.of("frameX", "frameY", "frameWidth", "frameHeight")) {
            assertField(REPLAY_UI, f, "I", true);
        }
        assertField(REPLAY_UI, "lastViewQuaternion", "Lorg/joml/Quaternionf;", true);
        assertField(REPLAY_UI, "lastProjectionMatrix", "Lorg/joml/Matrix4f;", true);
        assertField(REPLAY_UI, "hasAnyPopupOpen", "Z", true);
        assertMethod(REPLAY_UI, "isActive", "()Z", true);
        assertMethod(REPLAY_UI, "isMovingCamera", "()Z", true);
        assertMethod(REPLAY_UI, "isCtrlOrCmdDown", "()Z", true);
        assertMethod(REPLAY_UI, "getMouseLookVector", "()Lnet/minecraft/world/phys/Vec3;", true);
        assertMethod("com/moulberry/flashback/Flashback", "isInReplay", "()Z", true);
        String gizmo = "imgui/moulberry90/extension/imguizmo/ImGuizmo";
        assertMethod(gizmo, "manipulate", "([F[FII[F)V", true);
        assertMethod(gizmo, "manipulate", "([F[FII[F[F[F)V", true);
        assertMethod(gizmo, "beginFrame", "()V", true);
        assertMethod(gizmo, "isUsing", "()Z", true);
        assertMethod(gizmo, "setRect", "(FFFF)V", true);
        assertMethod(gizmo, "setOrthographic", "(Z)V", true);
        assertMethod(gizmo, "setDrawList", "(Limgui/moulberry90/ImDrawList;)V", true);
        assertMethod(gizmo, "enable", "(Z)V", true);
        assertMethod(gizmo, "isOver", "()Z", true);
        assertMethod(REPLAY_UI, "getMouseLookVectorFromForwards",
                "(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;", true);
        assertMethod(REPLAY_UI, "getForwardsVector", "(FF)Lnet/minecraft/world/phys/Vec3;", true);
        assertMethod("imgui/moulberry90/ImGui", "getMainViewport", "()Limgui/moulberry90/ImGuiViewport;", true);
        assertMethod("imgui/moulberry90/ImGui", "isPopupOpen", "(Ljava/lang/String;I)Z", true);
    }

    private static void assertMethodPresent(String owner, String name, String desc, boolean isStatic) throws IOException {
        assertMethod(owner, name, desc, isStatic);
    }

    // ------------------------------------------------------------------ M6-B undo / redo / keyframe jump hooks

    private static final String EDITOR_SCENE = "com/moulberry/flashback/state/EditorScene";
    private static final String HISTORY = "com/moulberry/flashback/state/EditorSceneHistory";
    private static final String KEY_PRESSES = "(Lcom/moulberry/flashback/playback/ReplayServer;II)V";

    private static Annotation anyInjector(ClassModel mixin, String handler, String desc) {
        for (MethodModel m : mixin.methods()) {
            if (m.methodName().stringValue().equals(handler)) {
                return find(annotations(m), desc).orElseThrow(() -> new AssertionError(handler + " lacks " + desc));
            }
        }
        throw new AssertionError(handler + " missing");
    }

    /** Instance field of any visibility. */
    private static void assertAnyField(String owner, String name, String desc) throws IOException {
        assertTrue(classModel(owner).fields().stream().anyMatch(f -> f.fieldName().stringValue().equals(name)
                && f.fieldType().stringValue().equals(desc) && !f.flags().has(AccessFlag.STATIC)), owner + "." + name + ":" + desc);
    }

    // ------------------------------------------------------------------ M7 GLFW key routing

    private static final String CUSTOM_GLFW = "com/moulberry/flashback/editor/ui/CustomImGuiImplGlfw";
    private static final String SHOULD_PASS = "(Limgui/moulberry90/ImGuiIO;JIII)Z";

    @Test
    void customImGuiGlfwHooksPinKeyCallbackAndShouldPassToMinecraft() throws Exception {
        ClassModel target = classModel(CUSTOM_GLFW);
        MethodModel should = target.methods().stream()
                .filter(m -> m.methodName().stringValue().equals("shouldPassToMinecraft")
                        && m.methodType().stringValue().equals(SHOULD_PASS))
                .findFirst().orElseThrow(() -> new AssertionError("shouldPassToMinecraft" + SHOULD_PASS + " missing"));
        assertTrue(should.flags().has(AccessFlag.PRIVATE) && !should.flags().has(AccessFlag.STATIC), "private instance");
        assertMethod(CUSTOM_GLFW, "keyCallback", "(JIIII)V", false);
        // keyCallback decides Minecraft-vs-ImGui exactly once through shouldPassToMinecraft
        String call = "L" + CUSTOM_GLFW + ";shouldPassToMinecraft" + SHOULD_PASS;
        assertEquals(1, invokes(CUSTOM_GLFW, "keyCallback", "(JIIII)V").stream().filter(call::equals).count());
        assertTrue(target.fields().stream().anyMatch(f -> f.fieldName().stringValue().equals("IS_APPLE")
                && f.fieldType().stringValue().equals("Z") && f.flags().has(AccessFlag.STATIC)), "IS_APPLE");
        assertMethod("com/moulberry/flashback/editor/ui/ImGuiHelper", "getEditingKeybind",
                "()Lcom/moulberry/flashback/editor/keybinds/Keybind;", true);
        assertMethod("com/moulberry/flashback/editor/ui/ReplayUI", "isActive", "()Z", true);
        assertMethod("org/lwjgl/glfw/GLFW", "glfwGetKeyName", "(II)Ljava/lang/String;", true);

        ClassModel mixin = classModel("com/flashbackgltf/mixin/MixinCustomImGuiImplGlfw");
        Annotation keep = anyInjector(mixin, "flashbackGltf$keepEditorKeys", INJECT);
        assertEquals("HEAD", str(nested(element(keep, "at").orElseThrow()), "value"));
        Annotation queue = anyInjector(mixin, "flashbackGltf$queueEditorKeys", INJECT);
        assertEquals("HEAD", str(nested(element(queue, "at").orElseThrow()), "value"));
        assertTrue(new com.flashbackgltf.mixin.FlashbackGltfMixinPlugin(() -> false)
                .shouldApplyMixin(CUSTOM_GLFW.replace('/', '.'), com.flashbackgltf.mixin.FlashbackGltfMixinPlugin.CUSTOM_IMGUI_GLFW_MIXIN),
                "key routing applies with or without Iris");
    }

    @Test
    void undoRedoArbitrationAndKeyJumpHooksPinTheRealHandleKeyPresses() throws Exception {
        // EditorScene / EditorSceneHistory internals used by the accessors (javap: entries + position cursor)
        assertAnyField(EDITOR_SCENE, "history", "L" + HISTORY + ";");
        assertAnyField(HISTORY, "entries", "Ljava/util/List;");
        assertAnyField(HISTORY, "position", "I");
        assertMethod(EDITOR_SCENE, "push", "(Lcom/moulberry/flashback/state/EditorSceneHistoryEntry;)V", false);
        assertMethod(EDITOR_SCENE, "undo", "(Ljava/util/function/Consumer;)V", false);
        assertMethod(EDITOR_SCENE, "redo", "(Ljava/util/function/Consumer;)V", false);

        ClassModel mixin = classModel("com/flashbackgltf/mixin/MixinTimelineWindow");
        String undo = "L" + EDITOR_SCENE + ";undo(Ljava/util/function/Consumer;)V";
        String redo = "L" + EDITOR_SCENE + ";redo(Ljava/util/function/Consumer;)V";
        assertEquals(undo, str(nested(element(anyInjector(mixin, "flashbackGltf$undo", REDIRECT), "at").orElseThrow()), "target"));
        assertEquals(redo, str(nested(element(anyInjector(mixin, "flashbackGltf$redo", REDIRECT), "at").orElseThrow()), "target"));

        List<String> calls = invokes(TIMELINE, "handleKeyPresses", KEY_PRESSES);
        assertEquals(1, calls.stream().filter(undo::equals).count(), "one native undo call");
        assertEquals(1, calls.stream().filter(redo::equals).count(), "one native redo call");
        assertTrue(calls.indexOf(undo) < calls.indexOf(redo));

        // goToReplayTick #2 = Up (next keyframe, ceilingKey), #3 = Down (previous keyframe, floorKey)
        String go = "Lcom/moulberry/flashback/playback/ReplayServer;goToReplayTick(I)V";
        List<Integer> goIdx = new ArrayList<>();
        for (int i = 0; i < calls.size(); i++) {
            if (calls.get(i).equals(go)) {
                goIdx.add(i);
            }
        }
        assertEquals(4, goIdx.size(), "Left step, Right step, Up jump, Down jump");
        List<String> upSpan = calls.subList(goIdx.get(1), goIdx.get(2));
        List<String> downSpan = calls.subList(goIdx.get(2), goIdx.get(3));
        assertTrue(upSpan.contains("Ljava/util/TreeMap;ceilingKey(Ljava/lang/Object;)Ljava/lang/Object;"), "Up = next");
        assertTrue(downSpan.contains("Ljava/util/TreeMap;floorKey(Ljava/lang/Object;)Ljava/lang/Object;"), "Down = previous");
        assertEquals(2, intElement(nested(element(anyInjector(mixin, "flashbackGltf$nextKey", MODIFY_ARG), "at").orElseThrow()),
                "ordinal", -1));
        assertEquals(3, intElement(nested(element(anyInjector(mixin, "flashbackGltf$prevKey", MODIFY_ARG), "at").orElseThrow()),
                "ordinal", -1));
        assertTrue(classModel(TIMELINE).methods().stream().anyMatch(x -> x.methodName().stringValue().equals("upgradeToSceneWrite")
                && x.methodType().stringValue().equals("()V") && x.flags().has(AccessFlag.STATIC)), "upgradeToSceneWrite()V");

        // reflective keybinds (Keybind implements a nested-jar interface absent from the compile classpath)
        for (String k : List.of("UNDO", "REDO", "COPY", "PASTE")) {
            assertField("com/moulberry/flashback/editor/keybinds/Keybinds", k,
                    "Lcom/moulberry/flashback/editor/keybinds/Keybind;", true);
        }
        assertMethod("com/moulberry/flashback/editor/keybinds/Keybind", "isPressed", "(Z)Z", false);
        assertMethod("com/moulberry/flashback/keyframe/handler/MinecraftKeyframeHandler", "applyCameraPosition",
                "(Lorg/joml/Vector3d;DDD)V", false);
        assertMethod(REPLAY_UI, "setInfoOverlayShort", "(Ljava/lang/String;)V", true);
        assertMethod(REPLAY_UI, "setInfoOverlay", "(Ljava/lang/String;)V", true);

        ClassModel scene = classModel("com/flashbackgltf/mixin/MixinEditorScene");
        assertEquals(List.of(EDITOR_SCENE), mixinTargets(find(annotations(scene), MIXIN).orElseThrow()));
        assertEquals("TAIL", atKind(anyInjector(scene, "flashbackGltf$push", INJECT)));
        assertEquals("HEAD", atKind(anyInjector(scene, "flashbackGltf$undo", INJECT)));
    }

    // ------------------------------------------------------------------ M9 Flashback scenes (lock-free)

    private static final String EDITOR_STATE = "com/moulberry/flashback/state/EditorState";

    @Test
    void sceneSnapshotMembersExistAndAccessorIsLockFree() throws Exception {
        // EditorState.scenes (private final List) + lock-free getSceneIndex(); EditorScene.name (public)
        assertAnyField(EDITOR_STATE, "scenes", "Ljava/util/List;");
        assertAnyField(EDITOR_STATE, "sceneIndex", "I");
        assertMethod(EDITOR_STATE, "getSceneIndex", "()I", false);
        assertAnyField(EDITOR_SCENE, "name", "Ljava/lang/String;");
        assertMethod("com/moulberry/flashback/state/EditorStateManager", "getCurrent",
                "()L" + EDITOR_STATE + ";", true);
        assertMethod("com/moulberry/flashback/playback/ReplayServer", "getEditorState", "()L" + EDITOR_STATE + ";", false);
        assertMethod("com/moulberry/flashback/Flashback", "isExporting", "()Z", true);
        // the StampedLock entry points we must never call still exist (so the zero-reference scan is meaningful)
        assertMethod(EDITOR_STATE, "acquireRead", "()J", false);
        assertMethod(EDITOR_STATE, "acquireWrite", "()J", false);
        assertMethod(EDITOR_STATE, "getScenes", "(J)Ljava/util/List;", false);
        assertMethod(EDITOR_STATE, "getCurrentScene", "(J)L" + EDITOR_SCENE + ";", false);

        ClassModel accessor = classModel("com/flashbackgltf/mixin/EditorStateAccessor");
        assertEquals(List.of(EDITOR_STATE), mixinTargets(find(annotations(accessor), MIXIN).orElseThrow()));
        assertTrue(FlashbackGltfMixinPlugin.EDITOR_SCENE_MIXINS.contains("com.flashbackgltf.mixin.EditorStateAccessor"));
    }
}
