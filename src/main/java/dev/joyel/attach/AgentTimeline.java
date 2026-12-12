package dev.joyel.attach;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingStream;

public final class AgentTimeline {
    public static final int OP_START = 0;
    public static final int OP_STOP = 1;
    public static final int OP_DRAIN = 2;

    private static final String EVENT = "jdk.MethodTrace";
    private static final int MAX_PENDING = 20000;
    private static final int BATCH = 5000;

    private static final ArrayDeque<Call> PENDING = new ArrayDeque<>();
    private static RecordingStream stream;
    private static long dropped;

    private AgentTimeline() {
    }

    static void handle(DataInputStream input, DataOutputStream output) throws Exception {
        int operation = input.readUnsignedByte();
        switch (operation) {
            case OP_START -> start(AgentServer.readString(input));
            case OP_STOP -> stop();
            case OP_DRAIN -> {
            }
            default -> throw new IllegalArgumentException("Unknown timeline operation: " + operation);
        }

        List<Call> batch = new ArrayList<>();
        boolean running;
        long lost;
        synchronized (PENDING) {
            while (batch.size() < BATCH && !PENDING.isEmpty()) batch.add(PENDING.poll());
            running = stream != null;
            lost = dropped;
        }

        output.writeByte(AgentServer.RESPONSE_OK);
        output.writeBoolean(running);
        output.writeLong(lost);
        output.writeInt(batch.size());
        for (Call call : batch) {
            output.writeLong(call.start);
            output.writeLong(call.duration);
            AgentServer.writeString(output, call.thread);
            AgentServer.writeString(output, call.method);
        }
        output.flush();
    }

    private static void start(String filter) {
        if (filter.isBlank()) throw new IllegalArgumentException("Enter at least one class to trace");
        stop();
        synchronized (PENDING) {
            PENDING.clear();
            dropped = 0;
        }
        RecordingStream next = new RecordingStream();
        try {
            next.enable(EVENT).with("filter", filter).withoutStackTrace();
            next.onEvent(EVENT, AgentTimeline::record);
            next.setOrdered(false);
            next.startAsync();
        } catch (RuntimeException | Error failure) {
            next.close();
            throw failure;
        }
        synchronized (PENDING) {
            stream = next;
        }
    }

    static void stop() {
        RecordingStream current;
        synchronized (PENDING) {
            current = stream;
            stream = null;
        }
        if (current == null) return;
        try {
            current.stop();
        } finally {
            current.close();
        }
    }

    private static void record(RecordedEvent event) {
        RecordedMethod method = event.getValue("method");
        RecordedThread thread = event.getThread();
        String threadName = thread == null || thread.getJavaName() == null ? "?" : thread.getJavaName();
        Instant started = event.getStartTime();
        Call call = new Call(started.getEpochSecond() * 1_000_000_000L + started.getNano(),
                event.getDuration().toNanos(), threadName,
                method.getType().getName() + "." + method.getName() + method.getDescriptor());
        synchronized (PENDING) {
            if (PENDING.size() >= MAX_PENDING) {
                PENDING.poll();
                dropped++;
            }
            PENDING.add(call);
        }
    }

    private record Call(long start, long duration, String thread, String method) {
    }
}
