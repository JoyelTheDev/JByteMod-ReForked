package de.xbrowniecodez.jbytemod.diff;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.tree.ClassNode;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

public final class BytecodePatch {
    private static final int MAGIC = 0x4a425032;
    private static final int MAX_CHANGES = 100_000;
    private static final int MAX_BYTES = 256 * 1024 * 1024;
    record Change(String name, String before, byte[] after) {}
    private final List<Change> changes = new ArrayList<>();
    private final String name;
    private final String target;
    private String description = "";

    public BytecodePatch(String name, String target) {
        this.name = name;
        this.target = Objects.toString(target, "");
    }

    public String getPatchName() { return name; }
    public String getTargetJar() { return target; }
    public String getDescription() { return description; }
    public void setDescription(String text) { description = Objects.toString(text, ""); }
    List<Change> changes() { return Collections.unmodifiableList(changes); }
    void add(Change change) { changes.add(change); }

    static byte[] encode(ClassNode node) {
        if (node == null) return null;
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    static String fingerprint(byte[] bytes) {
        if (bytes == null) return "";
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    public void save(File file) throws IOException {
        if (changes.size() > MAX_CHANGES) throw new IOException("Too many class changes");
        Path targetPath = file.toPath().toAbsolutePath();
        Path temp = Files.createTempFile(targetPath.getParent(), ".jbpatch-", ".tmp");
        try {
            write(temp.toFile());
            try {
                Files.move(temp, targetPath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, targetPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private void write(File file) throws IOException {
        try (var out = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(file)))) {
            out.writeInt(MAGIC);
            out.writeUTF(name);
            out.writeUTF(target);
            out.writeUTF(description);
            out.writeInt(changes.size());
            for (Change c : changes) {
                out.writeUTF(c.name());
                out.writeUTF(c.before());
                out.writeInt(c.after() == null ? 0 : c.after().length);
                if (c.after() != null) out.write(c.after());
                if (out.size() > MAX_BYTES) throw new IOException("Patch exceeds 256 MiB");
            }
        }
    }

    public static BytecodePatch load(File file) throws IOException {
        if (file.length() > MAX_BYTES) throw new IOException("Patch exceeds 256 MiB");
        try (var in = new DataInputStream(new BufferedInputStream(new FileInputStream(file)))) {
            if (in.readInt() != MAGIC)
                throw new IOException("Unsupported patch. Regenerate legacy patches from both original archives.");
            var patch = new BytecodePatch(in.readUTF(), in.readUTF());
            patch.setDescription(in.readUTF());
            int count = in.readInt();
            if (count < 0 || count > MAX_CHANGES) throw new IOException("Invalid class count");
            Set<String> names = new HashSet<>();
            for (int i = 0; i < count; i++) {
                String name = in.readUTF();
                String before = in.readUTF();
                int size = in.readInt();
                if (name.isEmpty() || !names.add(name) || size < 0 || size > MAX_BYTES
                        || (before.isEmpty() && size == 0) || (!before.isEmpty() && !before.matches("[0-9a-f]{64}")))
                    throw new IOException("Invalid change for " + name);
                byte[] after = size == 0 ? null : in.readNBytes(size);
                if (after != null && after.length != size) throw new EOFException("Truncated patch");
                patch.add(new Change(name, before, after));
            }
            if (in.read() != -1) throw new IOException("Trailing patch data");
            return patch;
        }
    }

    public String toTextFormat() {
        StringBuilder text = new StringBuilder(name).append(" (").append(target).append(")\n")
                .append(description).append('\n');
        for (Change c : changes)
            text.append(c.after() == null ? "Remove " : c.before().isEmpty() ? "Add " : "Replace ")
                    .append(c.name()).append('\n');
        return text.toString();
    }

    public void saveAsText(File file) throws IOException { Files.writeString(file.toPath(), toTextFormat()); }
}
