package de.xbrowniecodez.jbytemod.diff;

import org.objectweb.asm.tree.ClassNode;
import java.util.Map;

public final class PatchBuilder {
    public BytecodePatch buildFromDiff(DiffResult diff, Map<String, ClassNode> modified, String name) {
        var patch = new BytecodePatch(name, diff.getOriginalJar());
        for (var entry : diff.changes.entrySet()) {
            String key = entry.getKey();
            byte[] bytes = BytecodePatch.encode(modified.get(key));
            if (!BytecodePatch.fingerprint(bytes).equals(entry.getValue().after()))
                throw new IllegalArgumentException("Comparison changed. Run diff again for " + key);
            patch.add(new BytecodePatch.Change(key, entry.getValue().before(), bytes));
        }
        return patch;
    }
}
