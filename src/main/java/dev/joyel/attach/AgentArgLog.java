package dev.joyel.attach;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Label;
import java.lang.classfile.MethodModel;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.security.ProtectionDomain;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Consumer;

public final class AgentArgLog {
    public static final int OP_START = 0;
    public static final int OP_STOP = 1;
    public static final int OP_DRAIN = 2;

    private static final String SINK = "jbytemod.arglog";
    private static final int MAX_PENDING = 5000;
    private static final int BATCH = 1000;
    private static final int MAX_TEXT = 500;
    private static final String[] BLOCKED = {"java.", "javax.", "jdk.", "sun.", "com.sun.", "dev.joyel.attach."};

    private static final ArrayDeque<Entry> PENDING = new ArrayDeque<>();
    private static final ThreadLocal<Boolean> BUSY = new ThreadLocal<>();
    private static Instrumentation instrumentation;
    private static Transformer transformer;
    private static long dropped;

    private AgentArgLog() {
    }

    static synchronized void handle(DataInputStream input, DataOutputStream output, Instrumentation inst)
            throws Exception {
        int operation = input.readUnsignedByte();
        switch (operation) {
            case OP_START -> start(AgentServer.readString(input), inst);
            case OP_STOP -> stop();
            case OP_DRAIN -> {
            }
            default -> throw new IllegalArgumentException("Unknown argument log operation: " + operation);
        }

        List<Entry> batch = new ArrayList<>();
        long lost;
        synchronized (PENDING) {
            while (batch.size() < BATCH && !PENDING.isEmpty()) batch.add(PENDING.poll());
            lost = dropped;
        }

        output.writeByte(AgentServer.RESPONSE_OK);
        output.writeBoolean(transformer != null);
        output.writeLong(lost);
        output.writeInt(batch.size());
        for (Entry entry : batch) {
            output.writeLong(entry.time);
            AgentServer.writeString(output, entry.thread);
            AgentServer.writeString(output, entry.method);
            AgentServer.writeString(output, entry.event);
            AgentServer.writeString(output, entry.values);
        }
        output.flush();
    }

    private static void start(String filter, Instrumentation inst) throws Exception {
        Map<String, Set<String>> targets = parse(filter);
        stop();
        synchronized (PENDING) {
            PENDING.clear();
            dropped = 0;
        }
        Consumer<Object[]> sink = AgentArgLog::record;
        System.getProperties().put(SINK, sink);
        instrumentation = inst;
        transformer = new Transformer(targets);
        inst.addTransformer(transformer, true);
        try {
            retransform(targets.keySet());
        } catch (Exception | Error failure) {
            stop();
            throw failure;
        }
    }

    static synchronized void stop() throws Exception {
        if (transformer == null) return;
        Set<String> names = transformer.targets.keySet();
        instrumentation.removeTransformer(transformer);
        transformer = null;
        retransform(names);
    }

    private static Map<String, Set<String>> parse(String filter) {
        Map<String, Set<String>> targets = new HashMap<>();
        Set<String> whole = new HashSet<>();
        for (String part : filter.split(";")) {
            String[] pieces = part.trim().split("::", 2);
            String type = pieces[0].replace('/', '.');
            if (type.isEmpty()) continue;
            for (String prefix : BLOCKED) {
                if (type.startsWith(prefix)) throw new IllegalArgumentException("Cannot log " + type);
            }
            String internal = type.replace('.', '/');
            Set<String> methods = targets.computeIfAbsent(internal, key -> new HashSet<>());
            if (pieces.length == 1) whole.add(internal);
            else methods.add(pieces[1]);
        }
        whole.forEach(name -> targets.get(name).clear());
        if (targets.isEmpty()) throw new IllegalArgumentException("Enter at least one class to log");
        return targets;
    }

    private static void retransform(Set<String> names) throws Exception {
        List<Class<?>> classes = new ArrayList<>();
        for (Class<?> type : instrumentation.getAllLoadedClasses()) {
            if (names.contains(type.getName().replace('.', '/')) && instrumentation.isModifiableClass(type)) {
                classes.add(type);
            }
        }
        if (!classes.isEmpty()) instrumentation.retransformClasses(classes.toArray(new Class<?>[0]));
    }

    private static void record(Object[] call) {
        if (BUSY.get() != null) return;
        BUSY.set(Boolean.TRUE);
        try {
            Object[] values = (Object[]) call[2];
            StringBuilder text = new StringBuilder();
            for (Object value : values) {
                if (!text.isEmpty()) text.append(", ");
                text.append(describe(value));
            }
            add((String) call[0], (String) call[1], text.toString());
        } finally {
            BUSY.remove();
        }
    }

    private static String describe(Object value) {
        try {
            String text;
            if (value instanceof String string) {
                text = '"' + string + '"';
            } else if (value instanceof char[] chars) {
                text = "char[] \"" + new String(chars) + '"';
            } else if (value instanceof byte[] bytes) {
                text = "byte[" + bytes.length + "] " + HexFormat.of().formatHex(bytes, 0, Math.min(bytes.length, 64));
            } else if (value instanceof int[] numbers) {
                text = Arrays.toString(numbers);
            } else if (value instanceof long[] numbers) {
                text = Arrays.toString(numbers);
            } else if (value instanceof Object[] objects) {
                text = Arrays.deepToString(objects);
            } else {
                text = String.valueOf(value);
            }
            return text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) + "..." : text;
        } catch (Throwable failure) {
            return "<" + failure.getClass().getSimpleName() + ">";
        }
    }

    private static void add(String method, String event, String values) {
        Entry entry = new Entry(System.currentTimeMillis(), Thread.currentThread().getName(), method, event, values);
        synchronized (PENDING) {
            if (PENDING.size() >= MAX_PENDING) {
                PENDING.poll();
                dropped++;
            }
            PENDING.add(entry);
        }
    }

    private static void emit(CodeBuilder code, String method, String event, List<ClassDesc> types, int[] slots) {
        ClassDesc properties = ClassDesc.of(Properties.class.getName());
        ClassDesc consumer = ClassDesc.of(Consumer.class.getName());
        code.invokestatic(ClassDesc.of("java.lang.System"), "getProperties", MethodTypeDesc.of(properties));
        code.ldc(SINK);
        code.invokevirtual(properties, "get", MethodTypeDesc.of(ConstantDescs.CD_Object, ConstantDescs.CD_Object));
        code.checkcast(consumer);
        code.loadConstant(3);
        code.anewarray(ConstantDescs.CD_Object);
        code.dup();
        code.loadConstant(0);
        code.ldc(method);
        code.aastore();
        code.dup();
        code.loadConstant(1);
        code.ldc(event);
        code.aastore();
        code.dup();
        code.loadConstant(2);
        code.loadConstant(types.size());
        code.anewarray(ConstantDescs.CD_Object);
        for (int i = 0; i < types.size(); i++) {
            code.dup();
            code.loadConstant(i);
            load(code, types.get(i), slots[i]);
            code.aastore();
        }
        code.aastore();
        code.invokeinterface(consumer, "accept", MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object));
    }

    private static void load(CodeBuilder code, ClassDesc type, int slot) {
        code.loadLocal(TypeKind.from(type).asLoadable(), slot);
        if (!type.isPrimitive()) return;
        ClassDesc box = switch (type.descriptorString().charAt(0)) {
            case 'Z' -> ConstantDescs.CD_Boolean;
            case 'B' -> ConstantDescs.CD_Byte;
            case 'C' -> ConstantDescs.CD_Character;
            case 'S' -> ConstantDescs.CD_Short;
            case 'I' -> ConstantDescs.CD_Integer;
            case 'J' -> ConstantDescs.CD_Long;
            case 'F' -> ConstantDescs.CD_Float;
            default -> ConstantDescs.CD_Double;
        };
        code.invokestatic(box, "valueOf", MethodTypeDesc.of(box, type));
    }

    private static final class Hook implements CodeTransform {
        private final String name;
        private final MethodTypeDesc type;
        private Label start;

        private Hook(String name, MethodTypeDesc type) {
            this.name = name;
            this.type = type;
        }

        @Override
        public void atStart(CodeBuilder code) {
            int[] slots = new int[type.parameterCount()];
            for (int i = 0; i < slots.length; i++) slots[i] = code.parameterSlot(i);
            emit(code, name, "CALL", type.parameterList(), slots);
            start = code.newBoundLabel();
        }

        @Override
        public void atEnd(CodeBuilder code) {
            if (name.contains(".<init>(")) return;
            Label handler = code.newBoundLabel();
            int slot = code.allocateLocal(TypeKind.REFERENCE);
            code.astore(slot);
            emit(code, name, "THROW", List.of(ConstantDescs.CD_Throwable), new int[]{slot});
            code.aload(slot);
            code.athrow();
            code.exceptionCatchAll(start, handler, handler);
        }

        @Override
        public void accept(CodeBuilder code, CodeElement element) {
            if (element instanceof ReturnInstruction exit) {
                if (exit.typeKind() == TypeKind.VOID) {
                    emit(code, name, "RETURN", List.of(), new int[0]);
                } else {
                    int slot = code.allocateLocal(exit.typeKind());
                    code.storeLocal(exit.typeKind(), slot);
                    emit(code, name, "RETURN", List.of(type.returnType()), new int[]{slot});
                    code.loadLocal(exit.typeKind(), slot);
                }
            }
            code.with(element);
        }
    }

    private static final class Transformer implements ClassFileTransformer {
        private final Map<String, Set<String>> targets;

        private Transformer(Map<String, Set<String>> targets) {
            this.targets = targets;
        }

        @Override
        public byte[] transform(ClassLoader loader, String className, Class<?> classBeingRedefined,
                                ProtectionDomain protectionDomain, byte[] classfileBuffer) {
            Set<String> methods = className == null ? null : targets.get(className);
            if (methods == null) return null;
            try {
                ClassHierarchyResolver resolver = loader == null ? ClassHierarchyResolver.defaultResolver()
                        : ClassHierarchyResolver.ofResourceParsing(loader)
                        .orElse(ClassHierarchyResolver.defaultResolver());
                ClassFile classFile = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(resolver));
                ClassTransform transform = (builder, element) -> {
                    if (element instanceof MethodModel method && method.code().isPresent()
                            && (methods.isEmpty() || methods.contains(method.methodName().stringValue()))) {
                        String name = className.replace('/', '.') + "." + method.methodName().stringValue()
                                + method.methodType().stringValue();
                        builder.transformMethod(method, (methodBuilder, part) -> {
                            if (part instanceof java.lang.classfile.CodeModel body) {
                                methodBuilder.transformCode(body, new Hook(name, method.methodTypeSymbol()));
                            } else {
                                methodBuilder.with(part);
                            }
                        });
                    } else {
                        builder.with(element);
                    }
                };
                return classFile.transformClass(classFile.parse(classfileBuffer), transform);
            } catch (Throwable failure) {
                add(className.replace('/', '.'), "ERROR", failure.toString());
                return null;
            }
        }
    }

    private record Entry(long time, String thread, String method, String event, String values) {
    }
}
