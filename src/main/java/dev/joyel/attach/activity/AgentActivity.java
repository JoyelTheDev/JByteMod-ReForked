package dev.joyel.attach.activity;

import dev.joyel.attach.AgentServer;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import jdk.jfr.FlightRecorder;
import jdk.jfr.consumer.RecordedClass;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingStream;

public final class AgentActivity {
    public static final int OP_START = 0;
    public static final int OP_STOP = 1;
    public static final int OP_CLEAR = 2;
    public static final int OP_LIST = 3;

    static final String NET_READ = "NET READ";
    static final String NET_WRITE = "NET WRITE";
    static final String FILE_READ = "FILE READ";
    static final String FILE_WRITE = "FILE WRITE";
    static final String FILE_FORCE = "FILE FORCE";
    static final String PROCESS = "PROCESS";

    private static final int MAX_ENTRIES = 5000;
    private static final int MAX_FRAMES = 24;
    private static final int LIST_LIMIT = 2000;
    private static final String[] EVENTS = {
            "jdk.SocketRead", "jdk.SocketWrite", 
            "jdk.FileRead", "jdk.FileWrite", 
            "jdk.FileForce", "jdk.ProcessStart"
    };
    private static final String[] RUNTIME_PREFIXES = {"java.", "javax.", "jdk.", "sun.", "com.sun."};
    private static final String AGENT_PREFIX = "dev.joyel.attach.";

    private static final Object LOCK = new Object();
    private static final Map<String, Entry> ENTRIES = new LinkedHashMap<>();

    private static long nextId = 1;
    private static long version = 0;
    private static long dropped = 0;
    private static Recorder recorder;

    private AgentActivity() {
    }

    public static void handle(DataInputStream input, DataOutputStream output) throws Exception {
        int operation = input.readUnsignedByte();
        switch (operation) {
            case OP_START -> {
                start();
                writeStatusResponse(output);
            }
            case OP_STOP -> {
                stop();
                writeStatusResponse(output);
            }
            case OP_CLEAR -> {
                clear();
                writeStatusResponse(output);
            }
            case OP_LIST -> list(input.readLong(), output);
            default -> throw new IllegalArgumentException("Unknown activity operation: " + operation);
        }
    }

    public static void shutdown() {
        stop();
        clear();
    }

    private static void start() {
        if (ModuleLayer.boot().findModule("jdk.jfr").isEmpty()) {
            throw new IllegalStateException("The target JVM has no Flight Recorder (jdk.jfr module), "
                    + "so network and file activity cannot be recorded");
        }
        synchronized (LOCK) {
            if (recorder == null) recorder = new Recorder();
        }
    }

    private static void stop() {
        Recorder current;
        synchronized (LOCK) {
            current = recorder;
            recorder = null;
        }
        if (current != null) current.close();
    }

    private static void clear() {
        synchronized (LOCK) {
            ENTRIES.clear();
            dropped = 0;
            version++;
        }
    }

    private static void writeStatusResponse(DataOutputStream output) throws Exception {
        byte[] payload;
        synchronized (LOCK) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeByte(AgentServer.RESPONSE_OK);
            writeStatus(out);
            payload = buffer.toByteArray();
        }
        output.write(payload);
        output.flush();
    }

    private static void writeStatus(DataOutputStream out) throws Exception {
        out.writeBoolean(recorder != null);
        out.writeInt(ENTRIES.size());
        out.writeLong(dropped);
        out.writeLong(version);
    }

    private static void list(long since, DataOutputStream output) throws Exception {
        byte[] payload;
        synchronized (LOCK) {
            List<Entry> changed = new ArrayList<>();
            for (Entry entry : ENTRIES.values()) {
                if (entry.stamp > since) changed.add(entry);
            }
            changed.sort(Comparator.comparingLong(entry -> entry.stamp));
            boolean truncated = changed.size() > LIST_LIMIT;
            if (truncated) changed = changed.subList(0, LIST_LIMIT);
            long cursor = truncated ? changed.get(changed.size() - 1).stamp : version;

            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeByte(AgentServer.RESPONSE_OK);
            writeStatus(out);
            out.writeLong(cursor);
            out.writeInt(changed.size());
            for (Entry entry : changed) {
                out.writeLong(entry.id);
                AgentServer.writeString(out, entry.kind);
                AgentServer.writeString(out, entry.target);
                AgentServer.writeString(out, entry.detail);
                out.writeLong(entry.firstTime);
                out.writeLong(entry.lastTime);
                out.writeLong(entry.bytes);
                out.writeInt(entry.count);
                AgentServer.writeString(out, entry.thread);
                AgentServer.writeString(out, entry.site);
                out.writeInt(entry.frames.size());
                for (String frame : entry.frames) AgentServer.writeString(out, frame);
            }
            payload = buffer.toByteArray();
        }
        output.write(payload);
        output.flush();
    }

    private static void record(RecordedEvent event) {
        String type = event.getEventType().getName();
        String kind;
        String target;
        String detail = "";
        long bytes = 0;
        switch (type) {
            case "jdk.SocketRead" -> {
                kind = NET_READ;
                target = endpoint(event);
                detail = text(event, "address");
                bytes = Math.max(0, number(event, "bytesRead"));
            }
            case "jdk.SocketWrite" -> {
                kind = NET_WRITE;
                target = endpoint(event);
                detail = text(event, "address");
                bytes = Math.max(0, number(event, "bytesWritten"));
            }
            case "jdk.FileRead" -> {
                kind = FILE_READ;
                target = text(event, "path");
                bytes = Math.max(0, number(event, "bytesRead"));
            }
            case "jdk.FileWrite" -> {
                kind = FILE_WRITE;
                target = text(event, "path");
                bytes = Math.max(0, number(event, "bytesWritten"));
            }
            case "jdk.FileForce" -> {
                kind = FILE_FORCE;
                target = text(event, "path");
            }
            case "jdk.ProcessStart" -> {
                kind = PROCESS;
                target = text(event, "command");
                detail = "pid " + number(event, "pid") + ", directory " + text(event, "directory");
            }
            default -> {
                return;
            }
        }
        if (target.isEmpty() && !kind.equals(PROCESS)) target = "(unnamed stream)";
        if (target.equals(detail)) detail = "";

        List<String> frames = new ArrayList<>();
        String site = "";
        RecordedStackTrace trace = event.getStackTrace();
        if (trace != null) {
            for (RecordedFrame frame : trace.getFrames()) {
                RecordedMethod method = frame.getMethod();
                RecordedClass owner = method == null ? null : method.getType();
                String className = owner == null ? "?" : owner.getName();
                if (className.startsWith(AGENT_PREFIX)) return;
                String name = className + "." + (method == null ? "?" : method.getName());
                int line = frame.getLineNumber();
                String rendered = line > 0 ? name + ":" + line : name;
                if (site.isEmpty() && !isRuntimeClass(className)) site = rendered;
                if (frames.size() < MAX_FRAMES) frames.add(rendered);
            }
        }

        RecordedThread thread = event.getThread();
        String threadName = thread == null || thread.getJavaName() == null ? "" : thread.getJavaName();
        long time = event.getStartTime().toEpochMilli();
        String key = kind + '\0' + target + '\0' + threadName + '\0' + site;

        synchronized (LOCK) {
            if (recorder == null) return;
            Entry entry = ENTRIES.get(key);
            if (entry == null) {
                if (ENTRIES.size() >= MAX_ENTRIES) {
                    Iterator<Entry> oldest = ENTRIES.values().iterator();
                    oldest.next();
                    oldest.remove();
                    dropped++;
                }
                entry = new Entry(nextId++, kind, target, detail, time, threadName, site, List.copyOf(frames));
                ENTRIES.put(key, entry);
            }
            entry.lastTime = Math.max(entry.lastTime, time);
            entry.bytes += bytes;
            entry.count++;
            entry.stamp = ++version;
        }
    }

    private static String endpoint(RecordedEvent event) {
        String host = text(event, "host");
        String address = text(event, "address");
        String name = host.isEmpty() ? address : host;
        return name + ":" + number(event, "port");
    }

    private static String text(RecordedEvent event, String field) {
        if (!event.hasField(field)) return "";
        Object value = event.getValue(field);
        return value == null ? "" : value.toString();
    }

    private static long number(RecordedEvent event, String field) {
        if (!event.hasField(field)) return 0;
        Object value = event.getValue(field);
        return value instanceof Number number ? number.longValue() : 0;
    }

    private static boolean isRuntimeClass(String className) {
        for (String prefix : RUNTIME_PREFIXES) {
            if (className.startsWith(prefix)) return true;
        }
        return false;
    }

    private static final class Entry {
        final long id;
        final String kind;
        final String target;
        final String detail;
        final long firstTime;
        final String thread;
        final String site;
        final List<String> frames;
        long lastTime;
        long bytes;
        int count;
        long stamp;

        Entry(long id, String kind, String target, String detail, long firstTime, String thread, String site,
              List<String> frames) {
            this.id = id;
            this.kind = kind;
            this.target = target;
            this.detail = detail;
            this.firstTime = firstTime;
            this.lastTime = firstTime;
            this.thread = thread;
            this.site = site;
            this.frames = frames;
        }
    }

    private static final class Recorder {
        private final RecordingStream stream;

        Recorder() {
            if (!FlightRecorder.isAvailable()) {
                throw new IllegalStateException("Flight Recorder is not available in the target JVM");
            }
            stream = new RecordingStream();
            try {
                for (String name : EVENTS) {
                    stream.enable(name).withThreshold(Duration.ZERO).withStackTrace();
                    stream.onEvent(name, AgentActivity::record);
                }
                stream.setOrdered(false);
                stream.startAsync();
            } catch (RuntimeException | Error failure) {
                stream.close();
                throw failure;
            }
        }

        void close() {
            stream.close();
        }
    }
}
