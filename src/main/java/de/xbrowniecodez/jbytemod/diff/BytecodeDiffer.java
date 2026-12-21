package de.xbrowniecodez.jbytemod.diff;

import org.objectweb.asm.tree.*;

import java.util.*;

public class BytecodeDiffer {

    public DiffResult diff(Map<String, ClassNode> original, Map<String, ClassNode> modified,
                           String originalName, String modifiedName) {
        DiffResult result = new DiffResult(originalName, modifiedName);

        Set<String> allClasses = new LinkedHashSet<>();
        allClasses.addAll(original.keySet());
        allClasses.addAll(modified.keySet());

        for (String className : allClasses) {
            ClassNode origClass = original.get(className);
            ClassNode modClass = modified.get(className);
            String before = BytecodePatch.fingerprint(BytecodePatch.encode(origClass));
            String after = BytecodePatch.fingerprint(BytecodePatch.encode(modClass));
            if (before.equals(after)) continue;
            result.changes.put(className, new DiffResult.Fingerprints(before, after));
            var details = diffClass(origClass, modClass, className);
            if (details.isEmpty()) {
                details.add(new BytecodeDiff(BytecodeDiff.DiffType.MODIFIED, className, "<class>", "",
                        -1, before, after));
            }
            result.addAll(details);
        }

        return result;
    }

    private List<BytecodeDiff> diffClass(ClassNode orig, ClassNode mod, String className) {
        List<BytecodeDiff> diffs = new ArrayList<>();

        if (orig == null) {
            diffs.add(new BytecodeDiff(BytecodeDiff.DiffType.METHOD_ADDED, className, "<class>", "", -1, null, "class added"));
            return diffs;
        }
        if (mod == null) {
            diffs.add(new BytecodeDiff(BytecodeDiff.DiffType.METHOD_REMOVED, className, "<class>", "", -1, "class existed", null));
            return diffs;
        }

        if (orig.access != mod.access) {
            diffs.add(new BytecodeDiff(BytecodeDiff.DiffType.CLASS_ACCESS_CHANGED, className, null, null, -1,
                    String.valueOf(orig.access), String.valueOf(mod.access)));
        }

        diffs.addAll(diffFields(orig, mod, className));
        diffs.addAll(diffMethods(orig, mod, className));

        return diffs;
    }

    private List<BytecodeDiff> diffFields(ClassNode orig, ClassNode mod, String className) {
        List<BytecodeDiff> diffs = new ArrayList<>();

        Map<String, FieldNode> origFields = indexFields(orig.fields);
        Map<String, FieldNode> modFields = indexFields(mod.fields);

        for (String key : origFields.keySet()) {
            if (!modFields.containsKey(key)) {
                FieldNode fn = origFields.get(key);
                diffs.add(new BytecodeDiff(BytecodeDiff.DiffType.FIELD_REMOVED, className, fn.name, fn.desc, -1, key, null));
            }
        }
        for (String key : modFields.keySet()) {
            if (!origFields.containsKey(key)) {
                FieldNode fn = modFields.get(key);
                diffs.add(new BytecodeDiff(BytecodeDiff.DiffType.FIELD_ADDED, className, fn.name, fn.desc, -1, null, key));
            }
        }

        return diffs;
    }

    private Map<String, FieldNode> indexFields(List<FieldNode> fields) {
        Map<String, FieldNode> map = new LinkedHashMap<>();
        if (fields == null) return map;
        for (FieldNode fn : fields) {
            map.put(fn.name + ":" + fn.desc, fn);
        }
        return map;
    }

    private List<BytecodeDiff> diffMethods(ClassNode orig, ClassNode mod, String className) {
        List<BytecodeDiff> diffs = new ArrayList<>();

        Map<String, MethodNode> origMethods = indexMethods(orig.methods);
        Map<String, MethodNode> modMethods = indexMethods(mod.methods);

        for (String key : origMethods.keySet()) {
            if (!modMethods.containsKey(key)) {
                MethodNode mn = origMethods.get(key);
                diffs.add(new BytecodeDiff(BytecodeDiff.DiffType.METHOD_REMOVED, className, mn.name, mn.desc, -1, key, null));
            }
        }
        for (String key : modMethods.keySet()) {
            if (!origMethods.containsKey(key)) {
                MethodNode mn = modMethods.get(key);
                diffs.add(new BytecodeDiff(BytecodeDiff.DiffType.METHOD_ADDED, className, mn.name, mn.desc, -1, null, key));
            }
        }
        for (String key : origMethods.keySet()) {
            if (modMethods.containsKey(key)) {
                MethodNode origMn = origMethods.get(key);
                MethodNode modMn = modMethods.get(key);
                diffs.addAll(diffInstructions(origMn, modMn, className));
            }
        }

        return diffs;
    }

    private Map<String, MethodNode> indexMethods(List<MethodNode> methods) {
        Map<String, MethodNode> map = new LinkedHashMap<>();
        if (methods == null) return map;
        for (MethodNode mn : methods) {
            map.put(mn.name + mn.desc, mn);
        }
        return map;
    }

    private List<BytecodeDiff> diffInstructions(MethodNode orig, MethodNode mod, String className) {
        List<BytecodeDiff> diffs = new ArrayList<>();

        List<String> a = render(orig);
        List<String> b = render(mod);
        int start = 0, endA = a.size(), endB = b.size();
        while (start < endA && start < endB && a.get(start).equals(b.get(start))) start++;
        while (endA > start && endB > start && a.get(endA - 1).equals(b.get(endB - 1))) {
            endA--;
            endB--;
        }

        int rows = endA - start, cols = endB - start;
        if ((long) (rows + 1) * (cols + 1) > 1_000_000 || rows + cols > 10_000) {
            diffs.add(new BytecodeDiff(BytecodeDiff.DiffType.MODIFIED, className, orig.name, orig.desc,
                    start, rows + " instructions", cols + " instructions"));
            return diffs;
        }
        int stride = cols + 1;
        int[] lengths = new int[(rows + 1) * stride];
        for (int i = rows - 1; i >= 0; i--) {
            for (int j = cols - 1; j >= 0; j--) {
                int index = i * stride + j;
                lengths[index] = a.get(start + i).equals(b.get(start + j))
                        ? 1 + lengths[index + stride + 1]
                        : Math.max(lengths[index + stride], lengths[index + 1]);
            }
        }
        int i = 0, j = 0;
        while (i < rows || j < cols) {
            int index = i * stride + j;
            if (i < rows && j < cols && a.get(start + i).equals(b.get(start + j))) {
                i++;
                j++;
            } else if (i < rows && (j == cols || lengths[index + stride] >= lengths[index + 1])) {
                diffs.add(new BytecodeDiff(BytecodeDiff.DiffType.REMOVED, className, orig.name, orig.desc,
                        start + i, a.get(start + i), null));
                i++;
            } else {
                diffs.add(new BytecodeDiff(BytecodeDiff.DiffType.ADDED, className, mod.name, mod.desc,
                        start + j, null, b.get(start + j)));
                j++;
            }
        }
        return diffs;
    }

    private static List<String> render(MethodNode method) {
        List<String> lines = new ArrayList<>();
        Map<LabelNode, Integer> labels = new IdentityHashMap<>();
        int pc = 0;
        for (var insn : method.instructions) {
            if (insn instanceof LabelNode label) labels.put(label, pc);
            if (insn.getOpcode() >= 0) pc++;
        }
        for (var insn : method.instructions) {
            if (insn.getOpcode() < 0) continue;
            if (insn instanceof JumpInsnNode jump) {
                lines.add(InsnSerializer.opcodeToName(jump.getOpcode()) + " @" + labels.get(jump.label));
            } else if (insn instanceof TableSwitchInsnNode table) {
                lines.add(InsnSerializer.serialize(table) + " " + table.labels.stream().map(labels::get).toList()
                        + " default @" + labels.get(table.dflt));
            } else if (insn instanceof LookupSwitchInsnNode lookup) {
                lines.add(InsnSerializer.serialize(lookup) + " " + lookup.labels.stream().map(labels::get).toList()
                        + " default @" + labels.get(lookup.dflt));
            } else if (insn instanceof InvokeDynamicInsnNode dyn) {
                lines.add(InsnSerializer.serialize(dyn) + " " + dyn.bsm + " " + Arrays.toString(dyn.bsmArgs));
            } else {
                lines.add(InsnSerializer.serialize(insn));
            }
        }
        return lines;
    }
}
