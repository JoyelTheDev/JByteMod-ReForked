package dev.joyel.attach;

import dev.joyel.attach.activity.*;

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.IntConsumer;

public final class RemoteAgentConnection implements Closeable {
    private final Socket socket;
    private final DataInputStream input;
    private final DataOutputStream output;

    private RemoteAgentConnection(Socket socket) throws IOException {
        this.socket = socket;
        this.socket.setTcpNoDelay(true);
        this.socket.setSoTimeout(120000);
        this.input = new DataInputStream(socket.getInputStream());
        this.output = new DataOutputStream(socket.getOutputStream());
    }

    public synchronized Map<String, byte[]> loadClasses() throws Exception {
        return loadClasses(progress -> {
        });
    }

    public synchronized Map<String, byte[]> loadClasses(IntConsumer progress) throws Exception {
        output.writeByte(AgentServer.COMMAND_LIST_CLASSES);
        output.flush();
        checkResponse(progress);

        int count = input.readInt();
        if (count < 0 || count > 100000) throw new IOException("Invalid class count: " + count);
        Map<String, byte[]> classes = new LinkedHashMap<>(count);
        for (int i = 0; i < count; i++) {
            String name = AgentServer.readString(input);
            int length = input.readInt();
            if (length < 0 || length > 256 * 1024 * 1024) {
                throw new IOException("Invalid class size for " + name + ": " + length);
            }
            byte[] bytes = input.readNBytes(length);
            if (bytes.length != length) throw new IOException("Target disconnected while loading " + name);
            classes.put(name, bytes);
            if (i % 25 == 0 || i + 1 == count) {
                progress.accept(count == 0 ? 100 : 80 + (i + 1) * 20 / count);
            }
        }
        if (count == 0) progress.accept(100);
        return classes;
    }

    public synchronized int redefineClasses(Map<String, byte[]> classes) throws Exception {
        output.writeByte(AgentServer.COMMAND_REDEFINE_CLASSES);
        output.writeInt(classes.size());
        for (Map.Entry<String, byte[]> entry : classes.entrySet()) {
            AgentServer.writeString(output, entry.getKey());
            output.writeInt(entry.getValue().length);
            output.write(entry.getValue());
        }
        output.flush();
        checkResponse();
        return input.readInt();
    }

    public synchronized void terminate() throws Exception {
        output.writeByte(AgentServer.COMMAND_TERMINATE);
        output.flush();
        checkResponse();
        socket.close();
    }

    public synchronized JvmRuntimeInfo getRuntimeInfo(boolean frozen) throws Exception {
        output.writeByte(AgentServer.COMMAND_RUNTIME_INFO);
        output.flush();
        checkResponse();
        return new JvmRuntimeInfo(
                AgentServer.readString(input), AgentServer.readString(input), AgentServer.readString(input),
                AgentServer.readString(input), AgentServer.readString(input), AgentServer.readString(input),
                input.readLong(), input.readLong(), input.readInt(),
                input.readLong(), input.readLong(), input.readLong(),
                input.readLong(), input.readLong(), input.readLong(),
                input.readInt(), input.readLong(), input.readLong(),
                input.readInt(), input.readInt(), input.readInt(), input.readLong(), frozen);
    }

    public synchronized List<JvmThreadInfo> getThreads(int maxStackDepth) throws Exception {
        if (maxStackDepth < 0 || maxStackDepth > 256) {
            throw new IllegalArgumentException("maxStackDepth must be between 0 and 256");
        }
        output.writeByte(AgentServer.COMMAND_THREADS);
        output.writeInt(maxStackDepth);
        output.flush();
        checkResponse();
        int count = readCount("thread", 100_000);
        List<JvmThreadInfo> threads = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            long id = input.readLong();
            String name = AgentServer.readString(input);
            String state = AgentServer.readString(input);
            boolean daemon = input.readBoolean();
            int priority = input.readInt();
            String lockName = readNullableString();
            String lockOwnerName = readNullableString();
            int stackDepth = readCount("stack frame", 256);
            List<String> stack = new ArrayList<>(stackDepth);
            for (int frame = 0; frame < stackDepth; frame++) stack.add(AgentServer.readString(input));
            threads.add(new JvmThreadInfo(id, name, state, daemon, priority, lockName, lockOwnerName, stack));
        }
        return List.copyOf(threads);
    }

    public synchronized List<JvmClassLoaderInfo> getClassLoaders() throws Exception {
        output.writeByte(AgentServer.COMMAND_CLASS_LOADERS);
        output.flush();
        checkResponse();
        int count = readCount("class loader", 100_000);
        List<JvmClassLoaderInfo> loaders = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            loaders.add(new JvmClassLoaderInfo(AgentServer.readString(input), AgentServer.readString(input),
                    AgentServer.readString(input), readNullableString(), input.readInt(), input.readBoolean()));
        }
        return List.copyOf(loaders);
    }

    public synchronized Map<String, String> getSystemProperties() throws Exception {
        output.writeByte(AgentServer.COMMAND_SYSTEM_PROPERTIES);
        output.flush();
        checkResponse();
        int count = readCount("system property", 100_000);
        Map<String, String> properties = new LinkedHashMap<>(count);
        for (int index = 0; index < count; index++) {
            properties.put(AgentServer.readString(input), AgentServer.readString(input));
        }
        return Map.copyOf(properties);
    }

    public synchronized byte[] invokeAgentExtension(String extensionId, String entryClassName,
                                                     Map<String, byte[]> classFiles, byte[] request) throws Exception {
        if (extensionId == null || extensionId.isBlank()) {
            throw new IllegalArgumentException("extensionId cannot be blank");
        }
        if (entryClassName == null || entryClassName.isBlank()) {
            throw new IllegalArgumentException("entryClassName cannot be blank");
        }
        if (classFiles == null || !classFiles.containsKey(entryClassName)) {
            throw new IllegalArgumentException("classFiles must contain the entry class");
        }
        if (request == null || request.length > 32 * 1024 * 1024) {
            throw new IllegalArgumentException("Agent extension request exceeds 32 MiB");
        }

        TreeMap<String, byte[]> sortedClasses = new TreeMap<>(classFiles);
        validateExtensionClasses(sortedClasses);
        output.writeByte(AgentServer.COMMAND_AGENT_EXTENSION);
        AgentServer.writeString(output, extensionId);
        AgentServer.writeString(output, extensionRevision(entryClassName, sortedClasses));
        AgentServer.writeString(output, entryClassName);
        output.writeInt(sortedClasses.size());
        for (Map.Entry<String, byte[]> entry : sortedClasses.entrySet()) {
            AgentServer.writeString(output, entry.getKey());
            output.writeInt(entry.getValue().length);
            output.write(entry.getValue());
        }
        output.writeInt(request.length);
        output.write(request);
        output.flush();
        checkResponse();
        int length = input.readInt();
        if (length < 0 || length > 256 * 1024 * 1024) throw new IOException("Invalid extension response size");
        byte[] bytes = input.readNBytes(length);
        if (bytes.length != length) throw new IOException("Target disconnected while reading extension response");
        return bytes;
    }

    private static void validateExtensionClasses(Map<String, byte[]> classFiles) {
        if (classFiles.isEmpty() || classFiles.size() > 256) {
            throw new IllegalArgumentException("Agent extension must contain between 1 and 256 classes");
        }
        long totalSize = 0;
        for (Map.Entry<String, byte[]> entry : classFiles.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank() || entry.getValue() == null) {
                throw new IllegalArgumentException("Agent extension contains an invalid class entry");
            }
            if (entry.getValue().length > 8 * 1024 * 1024) {
                throw new IllegalArgumentException("Agent extension class exceeds 8 MiB: " + entry.getKey());
            }
            totalSize += entry.getValue().length;
        }
        if (totalSize > 32L * 1024 * 1024) {
            throw new IllegalArgumentException("Agent extension classes exceed 32 MiB");
        }
    }

    private static String extensionRevision(String entryClassName, Map<String, byte[]> classFiles) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(entryClassName.getBytes(StandardCharsets.UTF_8));
        for (Map.Entry<String, byte[]> entry : classFiles.entrySet()) {
            digest.update(entry.getKey().getBytes(StandardCharsets.UTF_8));
            digest.update(entry.getValue());
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    public synchronized CaptureStatus captureStart(CaptureOptions options) throws Exception {
        output.writeByte(AgentServer.COMMAND_CAPTURE);
        output.writeByte(AgentCapture.OP_START);
        output.writeBoolean(options.onlyNoCodeSource());
        output.writeBoolean(options.includeLambdas());
        output.writeInt(options.maxMegabytes());
        output.flush();
        checkResponse();
        return readCaptureStatus();
    }

    public synchronized CaptureStatus captureStop() throws Exception {
        output.writeByte(AgentServer.COMMAND_CAPTURE);
        output.writeByte(AgentCapture.OP_STOP);
        output.flush();
        checkResponse();
        return readCaptureStatus();
    }

    public synchronized CaptureStatus captureStatus() throws Exception {
        output.writeByte(AgentServer.COMMAND_CAPTURE);
        output.writeByte(AgentCapture.OP_STATUS);
        output.flush();
        checkResponse();
        return readCaptureStatus();
    }

    public synchronized CaptureStatus captureClear() throws Exception {
        output.writeByte(AgentServer.COMMAND_CAPTURE);
        output.writeByte(AgentCapture.OP_CLEAR);
        output.flush();
        checkResponse();
        return readCaptureStatus();
    }

    public synchronized int captureScan(boolean includeLambdas) throws Exception {
        output.writeByte(AgentServer.COMMAND_CAPTURE);
        output.writeByte(AgentCapture.OP_SCAN);
        output.writeBoolean(includeLambdas);
        output.flush();
        checkResponse();
        return input.readInt();
    }

    public synchronized CaptureListing captureList(long sinceSequence) throws Exception {
        output.writeByte(AgentServer.COMMAND_CAPTURE);
        output.writeByte(AgentCapture.OP_LIST);
        output.writeLong(sinceSequence);
        output.flush();
        checkResponse();
        long sequence = input.readLong();
        int count = readCount("captured class", 1_000_000);
        List<CapturedClassInfo> entries = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            long id = input.readLong();
            String name = AgentServer.readString(input);
            String loaderId = AgentServer.readString(input);
            String loaderName = AgentServer.readString(input);
            String loaderType = AgentServer.readString(input);
            String origin = readNullableString();
            long time = input.readLong();
            int size = input.readInt();
            String source = AgentServer.readString(input);
            String thread = readNullableString();
            int frames = readCount("stack frame", 1000);
            List<String> site = new ArrayList<>(frames);
            for (int frame = 0; frame < frames; frame++) {
                site.add(AgentServer.readString(input));
            }
            int seen = input.readInt();
            String sha256 = AgentServer.readString(input);
            entries.add(new CapturedClassInfo(id, name, loaderId, loaderName, loaderType, origin, time, size,
                    source, thread, List.copyOf(site), seen, sha256));
        }
        return new CaptureListing(sequence, List.copyOf(entries));
    }

    public synchronized Map<Long, byte[]> captureFetch(Collection<Long> ids) throws Exception {
        Map<Long, byte[]> result = new LinkedHashMap<>();
        List<Long> pending = new ArrayList<>(ids);
        for (int start = 0; start < pending.size(); start += 500) {
            List<Long> batch = pending.subList(start, Math.min(start + 500, pending.size()));
            output.writeByte(AgentServer.COMMAND_CAPTURE);
            output.writeByte(AgentCapture.OP_FETCH);
            output.writeInt(batch.size());
            for (long id : batch) {
                output.writeLong(id);
            }
            output.flush();
            checkResponse();
            int count = readCount("fetched class", 10_000);
            for (int index = 0; index < count; index++) {
                long id = input.readLong();
                if (input.readBoolean()) {
                    int length = input.readInt();
                    if (length < 0 || length > 256 * 1024 * 1024) {
                        throw new IOException("Invalid captured class size: " + length);
                    }
                    byte[] bytes = input.readNBytes(length);
                    if (bytes.length != length) {
                        throw new IOException("Target disconnected while fetching captured classes");
                    }
                    result.put(id, bytes);
                }
            }
        }
        return result;
    }

    public synchronized CallTimeline timelineStart(String filter) throws Exception {
        output.writeByte(AgentServer.COMMAND_TIMELINE);
        output.writeByte(AgentTimeline.OP_START);
        AgentServer.writeString(output, filter);
        return readTimeline();
    }

    public synchronized CallTimeline timelineStop() throws Exception {
        output.writeByte(AgentServer.COMMAND_TIMELINE);
        output.writeByte(AgentTimeline.OP_STOP);
        return readTimeline();
    }

    public synchronized CallTimeline timelineDrain() throws Exception {
        output.writeByte(AgentServer.COMMAND_TIMELINE);
        output.writeByte(AgentTimeline.OP_DRAIN);
        return readTimeline();
    }

    private CallTimeline readTimeline() throws Exception {
        output.flush();
        checkResponse();
        boolean running = input.readBoolean();
        long dropped = input.readLong();
        int count = readCount("call", 100_000);
        List<CallTimeline.Call> calls = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            calls.add(new CallTimeline.Call(input.readLong(), input.readLong(),
                    AgentServer.readString(input), AgentServer.readString(input)));
        }
        return new CallTimeline(running, dropped, calls);
    }

    public synchronized ArgLog argLog(int operation, String filter) throws Exception {
        output.writeByte(AgentServer.COMMAND_ARG_LOG);
        output.writeByte(operation);
        if (operation == AgentArgLog.OP_START) AgentServer.writeString(output, filter);
        output.flush();
        checkResponse();
        boolean running = input.readBoolean();
        long dropped = input.readLong();
        int count = readCount("log entry", 100_000);
        List<ArgLog.Entry> entries = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            entries.add(new ArgLog.Entry(input.readLong(), AgentServer.readString(input), AgentServer.readString(input),
                    AgentServer.readString(input), AgentServer.readString(input)));
        }
        return new ArgLog(running, dropped, entries);
    }

    public synchronized HttpTrace http(int operation) throws Exception {
        output.writeByte(AgentServer.COMMAND_HTTP);
        output.writeByte(operation);
        output.flush();
        checkResponse();
        boolean running = input.readBoolean();
        long dropped = input.readLong();
        int count = readCount("HTTP request", 100_000);
        List<HttpTrace.Request> requests = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            requests.add(new HttpTrace.Request(Long.parseLong(AgentServer.readString(input)),
                    AgentServer.readString(input), AgentServer.readString(input), AgentServer.readString(input),
                    AgentServer.readString(input), AgentServer.readString(input), AgentServer.readString(input)));
        }
        return new HttpTrace(running, dropped, requests);
    }

    public synchronized ActivityStatus activityStart() throws Exception {
        return activityStatusCall(AgentActivity.OP_START);
    }

    public synchronized ActivityStatus activityStop() throws Exception {
        return activityStatusCall(AgentActivity.OP_STOP);
    }

    public synchronized ActivityStatus activityClear() throws Exception {
        return activityStatusCall(AgentActivity.OP_CLEAR);
    }

    public synchronized ActivityListing activityList(long sinceVersion) throws Exception {
        output.writeByte(AgentServer.COMMAND_ACTIVITY);
        output.writeByte(AgentActivity.OP_LIST);
        output.writeLong(sinceVersion);
        output.flush();
        checkResponse();
        ActivityStatus status = readActivityStatus();
        long cursor = input.readLong();
        int count = readCount("activity entry", 100_000);
        List<ActivityEntry> entries = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            long id = input.readLong();
            String kind = AgentServer.readString(input);
            String target = AgentServer.readString(input);
            String detail = AgentServer.readString(input);
            long firstTime = input.readLong();
            long lastTime = input.readLong();
            long bytes = input.readLong();
            int calls = input.readInt();
            String thread = AgentServer.readString(input);
            String site = AgentServer.readString(input);
            int frameCount = readCount("stack frame", 1000);
            List<String> frames = new ArrayList<>(frameCount);
            for (int frame = 0; frame < frameCount; frame++) {
                frames.add(AgentServer.readString(input));
            }
            entries.add(new ActivityEntry(id, kind, target, detail, firstTime, lastTime, bytes, calls, thread, site,
                    List.copyOf(frames)));
        }
        return new ActivityListing(status, cursor, List.copyOf(entries));
    }

    private ActivityStatus activityStatusCall(int operation) throws Exception {
        output.writeByte(AgentServer.COMMAND_ACTIVITY);
        output.writeByte(operation);
        output.flush();
        checkResponse();
        return readActivityStatus();
    }

    private ActivityStatus readActivityStatus() throws IOException {
        return new ActivityStatus(input.readBoolean(), input.readInt(), input.readLong(), input.readLong());
    }

    private CaptureStatus readCaptureStatus() throws IOException {
        return new CaptureStatus(input.readBoolean(), input.readInt(), input.readLong(), input.readLong(),
                input.readLong(), input.readBoolean(), input.readLong(), input.readBoolean(), input.readBoolean());
    }

    private int readCount(String type, int maximum) throws IOException {
        int count = input.readInt();
        if (count < 0 || count > maximum) throw new IOException("Invalid " + type + " count: " + count);
        return count;
    }

    private String readNullableString() throws Exception {
        return input.readBoolean() ? AgentServer.readString(input) : null;
    }

    private void checkResponse() throws Exception {
        checkResponse(progress -> {
        });
    }

    private void checkResponse(IntConsumer progress) throws Exception {
        while (true) {
            int response = input.readUnsignedByte();
            if (response == AgentServer.RESPONSE_PROGRESS) {
                progress.accept(input.readUnsignedByte());
                continue;
            }
            if (response == AgentServer.RESPONSE_ERROR) {
                throw new IOException("The target JVM rejected the request:\n\n" + AgentServer.readString(input));
            }
            if (response != AgentServer.RESPONSE_OK) throw new IOException("Invalid agent response: " + response);
            return;
        }
    }

    @Override
    public synchronized void close() throws IOException {
        try {
            if (!socket.isClosed()) {
                output.writeByte(AgentServer.COMMAND_CLOSE);
                output.flush();
                checkResponse();
            }
        } catch (Exception ignored) {
        } finally {
            socket.close();
        }
    }

    public static RemoteAgentConnection connect(int port, String token) throws IOException {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 3000);
            RemoteAgentConnection connection = new RemoteAgentConnection(socket);
            connection.output.writeUTF(AgentServer.PROTOCOL);
            connection.output.writeUTF(token);
            connection.output.flush();
            int response = connection.input.readUnsignedByte();
            if (response == AgentServer.HANDSHAKE_BUSY) {
                throw new AgentBusyException("The JByteMod agent is already connected to another client");
            }
            if (response != AgentServer.HANDSHAKE_OK) {
                throw new IOException("The target rejected the reusable JByteMod agent connection");
            }
            return connection;
        } catch (IOException exception) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
            throw exception;
        }
    }

    public static Listener listen() throws IOException {
        return new Listener();
    }

    public static final class AgentBusyException extends IOException {
        public AgentBusyException(String message) {
            super(message);
        }
    }

    public static final class Listener implements Closeable {
        private final ServerSocket server;

        private Listener() throws IOException {
            this.server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            this.server.setSoTimeout(15000);
        }

        public int getPort() {
            return server.getLocalPort();
        }

        public RemoteAgentConnection accept(String token) throws Exception {
            long deadline = System.currentTimeMillis() + 15000;
            while (System.currentTimeMillis() < deadline) {
                try {
                    Socket socket = server.accept();
                    RemoteAgentConnection connection = new RemoteAgentConnection(socket);
                    String protocol = connection.input.readUTF();
                    String receivedToken = connection.input.readUTF();
                    if (AgentServer.PROTOCOL.equals(protocol) && token.equals(receivedToken)) return connection;
                    connection.close();
                } catch (SocketTimeoutException timeout) {
                    break;
                }
            }
            throw new IOException("The target JVM did not open the JByteMod agent connection");
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }
}
