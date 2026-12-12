package dev.joyel.attach;

import dev.joyel.bridge.HttpBridge;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Instruction;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.security.ProtectionDomain;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import java.util.function.Predicate;

public final class AgentHttp {
    public static final int OP_START = 0;
    public static final int OP_STOP = 1;
    public static final int OP_DRAIN = 2;

    private static final String LEGACY = "sun/net/www/protocol/http/HttpURLConnection";
    private static final String MODERN = "jdk/internal/net/http/HttpClientImpl";
    private static final int MAX_PENDING = 5000;
    private static final int BATCH = 500;
    private static final int MAX_TEXT = 8000;

    private static final ArrayDeque<String[]> PENDING = new ArrayDeque<>();
    private static final Set<String> HOOKED = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static Instrumentation instrumentation;
    private static ClassFileTransformer transformer;
    private static Class<?>[] targets;
    private static boolean bridgeInstalled;
    private static long dropped;

    private AgentHttp() {
    }

    static void handle(DataInputStream input, DataOutputStream output, Instrumentation target) throws Exception {
        int operation = input.readUnsignedByte();
        switch (operation) {
            case OP_START -> start(target);
            case OP_STOP -> stop();
            case OP_DRAIN -> {
            }
            default -> throw new IllegalArgumentException("Unknown HTTP operation: " + operation);
        }

        List<String[]> batch = new ArrayList<>();
        long lost;
        synchronized (PENDING) {
            while (batch.size() < BATCH && !PENDING.isEmpty()) batch.add(PENDING.poll());
            lost = dropped;
        }
        output.writeByte(AgentServer.RESPONSE_OK);
        output.writeBoolean(transformer != null);
        output.writeLong(lost);
        output.writeInt(batch.size());
        for (String[] request : batch) {
            for (String value : request) AgentServer.writeString(output, value);
        }
        output.flush();
    }

    private static synchronized void start(Instrumentation target) throws Exception {
        stop();
        instrumentation = target;
        installBridge(target);

        List<Class<?>> classes = new ArrayList<>();
        Module javaBase = Object.class.getModule();
        Module self = AgentHttp.class.getModule();
        classes.add(Class.forName(LEGACY.replace('/', '.'), false, null));
        target.redefineModule(javaBase, Set.of(), Map.of(),
                Map.of("sun.net.www", Set.of(self), "sun.net.www.protocol.http", Set.of(self)), Set.of(), Map.of());
        ModuleLayer.boot().findModule("java.net.http")
                .ifPresent(module -> classes.add(Class.forName(module, MODERN.replace('/', '.'))));

        synchronized (PENDING) {
            PENDING.clear();
            dropped = 0;
        }
        HOOKED.clear();
        HttpBridge.sink = AgentHttp::record;
        transformer = new Hook();
        targets = classes.toArray(Class<?>[]::new);
        target.addTransformer(transformer, true);
        try {
            target.retransformClasses(targets);
            if (HOOKED.size() != targets.length) {
                throw new IllegalStateException("Could not hook the HTTP clients of this Java version");
            }
        } catch (Exception | Error failure) {
            stop();
            throw failure;
        }
    }

    static synchronized void stop() throws Exception {
        if (transformer == null) return;
        HttpBridge.sink = null;
        instrumentation.removeTransformer(transformer);
        transformer = null;
        instrumentation.retransformClasses(targets);
    }

    private static void installBridge(Instrumentation target) throws Exception {
        if (bridgeInstalled) return;
        String entry = "dev/joyel/bridge/HttpBridge.class";
        File jar = Files.createTempFile("jbytemod-bridge", ".jar").toFile();
        jar.deleteOnExit();
        try (InputStream bytes = AgentHttp.class.getResourceAsStream("/" + entry);
             JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar.toPath()))) {
            if (bytes == null) throw new IllegalStateException("HTTP bridge class is missing from the agent");
            out.putNextEntry(new JarEntry(entry));
            bytes.transferTo(out);
        }
        target.appendToBootstrapClassLoaderSearch(new JarFile(jar));
        bridgeInstalled = true;
    }

    private static void record(Object source) {
        try {
            String client;
            String method;
            String url;
            StringBuilder headers = new StringBuilder();
            if (source instanceof HttpRequest request) {
                client = "HttpClient";
                method = request.method();
                url = request.uri().toString();
                request.headers().map().forEach((name, values) ->
                        values.forEach(value -> headers.append(name).append(": ").append(value).append('\n')));
            } else {
                HttpURLConnection connection = (HttpURLConnection) source;
                client = "URLConnection";
                method = connection.getRequestMethod();
                url = connection.getURL().toString();
                appendLegacyHeaders(connection, headers);
            }
            String text = headers.length() > MAX_TEXT ? headers.substring(0, MAX_TEXT) : headers.toString();
            String[] request = {Long.toString(System.currentTimeMillis()), Thread.currentThread().getName(),
                    client, method, url.length() > MAX_TEXT ? url.substring(0, MAX_TEXT) : url, caller(), text};
            synchronized (PENDING) {
                if (PENDING.size() >= MAX_PENDING) {
                    PENDING.poll();
                    dropped++;
                }
                PENDING.add(request);
            }
        } catch (Throwable failure) {
            synchronized (PENDING) {
                dropped++;
            }
        }
    }

    private static void appendLegacyHeaders(HttpURLConnection connection, StringBuilder headers) throws Exception {
        Field field = Class.forName(LEGACY.replace('/', '.'), false, null).getDeclaredField("requests");
        field.setAccessible(true);
        Object requests = field.get(connection);
        Method getter = requests.getClass().getMethod("getHeaders");
        Map<?, ?> map = (Map<?, ?>) getter.invoke(requests);
        map.forEach((name, values) -> {
            if (name == null) return;
            for (Object value : (List<?>) values) if (value != null) headers.append(name).append(": ").append(value).append('\n');
        });
    }

    private static String caller() {
        Predicate<String> internal = name -> name.startsWith("java.") || name.startsWith("javax.")
                || name.startsWith("jdk.") || name.startsWith("sun.") || name.startsWith("dev.joyel.");
        return StackWalker.getInstance().walk(frames -> frames
                .filter(frame -> !internal.test(frame.getClassName()))
                .findFirst()
                .map(frame -> frame.getClassName() + "." + frame.getMethodName())
                .orElse(""));
    }

    private static final class AtStart implements CodeTransform {
        @Override
        public void atStart(CodeBuilder builder) {
            Hook.report(builder, 1);
        }

        @Override
        public void accept(CodeBuilder builder, CodeElement element) {
            builder.with(element);
        }
    }

    private static final class Hook implements ClassFileTransformer {
        @Override
        public byte[] transform(Module module, ClassLoader loader, String name, Class<?> redefined,
                                ProtectionDomain domain, byte[] bytes) {
            if (LEGACY.equals(name)) return instrument(name, bytes, "writeRequests", 0, true);
            if (MODERN.equals(name)) return instrument(name, bytes, "sendAsync", 4, false);
            return null;
        }

        private byte[] instrument(String name, byte[] bytes, String method, int parameters, boolean atReturn) {
            Predicate<MethodModel> wanted = model -> model.methodName().equalsString(method)
                    && model.methodTypeSymbol().parameterCount() == parameters;
            CodeTransform code = atReturn ? Hook::beforeReturn : new AtStart();
            ClassFile classFile = ClassFile.of();
            var model = classFile.parse(bytes);
            if (model.methods().stream().noneMatch(wanted)) return null;
            byte[] result = classFile.transformClass(model, ClassTransform.transformingMethodBodies(wanted, code));
            HOOKED.add(name);
            return result;
        }

        private static void beforeReturn(CodeBuilder builder, CodeElement element) {
            if (element instanceof Instruction instruction && instruction.opcode() == Opcode.RETURN) {
                report(builder, 0);
            }
            builder.with(element);
        }

        private static void report(CodeBuilder builder, int slot) {
            builder.aload(slot).invokestatic(ClassDesc.of("dev.joyel.bridge.HttpBridge"), "accept",
                    MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_Object));
        }
    }
}
