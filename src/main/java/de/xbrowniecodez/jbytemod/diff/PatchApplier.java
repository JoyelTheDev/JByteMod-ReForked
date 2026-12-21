package de.xbrowniecodez.jbytemod.diff;

import java.util.*;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

public final class PatchApplier {
    public static final class PatchApplyResult {
        private final List<String> applied = new ArrayList<>();
        private final List<String> failed = new ArrayList<>();
        public List<String> getApplied() { return Collections.unmodifiableList(applied); }
        public List<String> getFailed() { return Collections.unmodifiableList(failed); }
        public List<String> getSkipped() { return List.of(); }
        public boolean isSuccess() { return failed.isEmpty() && !applied.isEmpty(); }
        public String getSummary() { return "Applied: " + applied.size() + " | Failed: " + failed.size(); }
    }

    public PatchApplyResult apply(BytecodePatch patch, Map<String, ClassNode> classes) {
        PatchApplyResult result = new PatchApplyResult();
        Map<String, ClassNode> staged = new LinkedHashMap<>();
        if (patch.changes().isEmpty()) result.failed.add("Empty patch");
        for (var change : patch.changes()) {
            String name = change.name();
            try {
                String current = BytecodePatch.fingerprint(BytecodePatch.encode(classes.get(name)));
                if (!current.equals(change.before()))
                    throw new IllegalArgumentException("Target differs from original");
                ClassNode replacement = null;
                if (change.after() != null) {
                    replacement = new ClassNode();
                    new ClassReader(change.after()).accept(replacement, ClassReader.EXPAND_FRAMES);
                    if (!name.equals(replacement.name)) throw new IllegalArgumentException("Class name mismatch");
                    BytecodePatch.encode(replacement);
                }
                staged.put(name, replacement);
            } catch (RuntimeException ex) {
                result.failed.add(name + ": " + ex.getMessage());
            }
        }
        if (!result.failed.isEmpty()) return result;
        staged.forEach((name, node) -> {
            if (node == null) classes.remove(name);
            else classes.put(name, node);
            result.applied.add(name);
        });
        return result;
    }
}
