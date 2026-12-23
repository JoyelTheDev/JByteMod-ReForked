package dev.joyel.attach;

import de.xbrowniecodez.jbytemod.Main;
import de.xbrowniecodez.jbytemod.utils.BytecodeUtils;
import me.grax.jbytemod.JarArchive;
import dev.joyel.attach.activity.*;
import org.objectweb.asm.tree.ClassNode;

import java.io.Closeable;
import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntConsumer;

public final class RemoteJarArchive extends JarArchive implements Closeable {
    private final RemoteAgentConnection connection;
    private final long processId;
    private boolean frozen;

    public RemoteJarArchive(RemoteAgentConnection connection, long processId) throws Exception {
        this(connection, processId, progress -> {
        });
    }

    public RemoteJarArchive(RemoteAgentConnection connection, long processId, IntConsumer progress) throws Exception {
        super(new HashMap<>(), new HashMap<>());
        this.connection = connection;
        this.processId = processId;
        refresh(progress);
    }

    public synchronized void refresh() throws Exception {
        refresh(progress -> {
        });
    }

    public synchronized void refresh(IntConsumer progress) throws Exception {
        Map<String, byte[]> loaded = connection.loadClasses(value -> progress.accept(value * 90 / 100));
        Map<String, ClassNode> parsedClasses = new LinkedHashMap<>();
        Map<String, byte[]> originalBytes = new LinkedHashMap<>();
        int skipped = 0;
        int processed = 0;
        for (Map.Entry<String, byte[]> entry : loaded.entrySet()) {
            try {
                ClassNode classNode = BytecodeUtils.getClassNodeFromBytes(entry.getValue());
                parsedClasses.put(entry.getKey(), classNode);
                originalBytes.put(entry.getKey(), BytecodeUtils.getClassNodeBytes(classNode));
            } catch (Throwable ignored) {
                skipped++;
            }
            processed++;
            if (processed % 25 == 0 || processed == loaded.size()) {
                progress.accept(loaded.isEmpty() ? 100 : 90 + processed * 10 / loaded.size());
            }
        }
        if (loaded.isEmpty()) {
            progress.accept(100);
        }
        classes = parsedClasses;
        output = originalBytes;
        Main.INSTANCE.getLogger().log("Loaded " + classes.size() + " classes from attached process"
                + (skipped == 0 ? "" : " (skipped " + skipped + ")"));
    }

    public int redefine(Map<String, byte[]> classes) throws Exception {
        return connection.redefineClasses(classes);
    }

    public synchronized JvmRuntimeInfo getRuntimeInfo() throws Exception {
        requireRunning();
        return connection.getRuntimeInfo(frozen);
    }

    public synchronized List<JvmThreadInfo> getThreads(int maxStackDepth) throws Exception {
        requireRunning();
        return connection.getThreads(maxStackDepth);
    }

    public synchronized List<JvmClassLoaderInfo> getClassLoaders() throws Exception {
        requireRunning();
        return connection.getClassLoaders();
    }

    public synchronized Map<String, String> getSystemProperties() throws Exception {
        requireRunning();
        return connection.getSystemProperties();
    }

    public synchronized byte[] invokeAgentExtension(String extensionId, String entryClassName,
                                                    Map<String, byte[]> classFiles, byte[] request) throws Exception {
        requireRunning();
        return connection.invokeAgentExtension(extensionId, entryClassName, classFiles, request);
    }

    public synchronized CaptureStatus captureStart(CaptureOptions options) throws Exception {
        requireRunning();
        return connection.captureStart(options);
    }

    public synchronized CaptureStatus captureStop() throws Exception {
        requireRunning();
        return connection.captureStop();
    }

    public synchronized CaptureStatus captureStatus() throws Exception {
        requireRunning();
        return connection.captureStatus();
    }

    public synchronized CaptureStatus captureClear() throws Exception {
        requireRunning();
        return connection.captureClear();
    }

    public synchronized int captureScan(boolean includeLambdas) throws Exception {
        requireRunning();
        return connection.captureScan(includeLambdas);
    }

    public synchronized CaptureListing captureList(long sinceSequence) throws Exception {
        requireRunning();
        return connection.captureList(sinceSequence);
    }

    public synchronized CallTimeline timelineStart(String filter) throws Exception {
        requireRunning();
        return connection.timelineStart(filter);
    }

    public synchronized CallTimeline timelineStop() throws Exception {
        requireRunning();
        return connection.timelineStop();
    }

    public synchronized CallTimeline timelineDrain() throws Exception {
        requireRunning();
        return connection.timelineDrain();
    }

    public synchronized ArgLog argLog(int operation, String filter) throws Exception {
        requireRunning();
        return connection.argLog(operation, filter);
    }

    public synchronized HttpTrace http(int operation) throws Exception {
        requireRunning();
        return connection.http(operation);
    }

    public synchronized ActivityStatus activityStart() throws Exception {
        requireRunning();
        return connection.activityStart();
    }

    public synchronized ActivityStatus activityStop() throws Exception {
        requireRunning();
        return connection.activityStop();
    }

    public synchronized ActivityStatus activityClear() throws Exception {
        requireRunning();
        return connection.activityClear();
    }

    public synchronized ActivityListing activityList(long sinceVersion) throws Exception {
        requireRunning();
        return connection.activityList(sinceVersion);
    }

    public synchronized Map<Long, byte[]> captureFetch(java.util.Collection<Long> ids) throws Exception {
        requireRunning();
        return connection.captureFetch(ids);
    }

    public boolean isFrozen() {
        return frozen;
    }

    public long getProcessId() {
        return processId;
    }

    private void requireRunning() {
        if (frozen) {
            throw new IllegalStateException("Resume the attached JVM before inspecting it");
        }
    }

    public synchronized void terminate() throws Exception {
        if (frozen) {
            setFrozen(false);
        }
        connection.terminate();
    }

    public synchronized void setFrozen(boolean frozen) throws Exception {
        if (this.frozen == frozen) {
            return;
        }
        ProcessSuspender.setSuspended(processId, frozen);
        this.frozen = frozen;
    }

    @Override
    public synchronized void close() throws IOException {
        IOException failure = null;
        if (frozen) {
            try {
                ProcessSuspender.setSuspended(processId, false);
                frozen = false;
            } catch (IOException exception) {
                failure = exception;
            }
        }
        try {
            connection.close();
        } catch (IOException exception) {
            if (failure == null) {
                failure = exception;
            } else {
                failure.addSuppressed(exception);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
