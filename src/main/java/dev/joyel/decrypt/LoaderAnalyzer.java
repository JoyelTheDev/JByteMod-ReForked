package dev.joyel.decrypt;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

public final class LoaderAnalyzer {
    private static final int MAX_METHODS = 60;
    private static final int MAX_STRINGS = 12;

    private final Map<String, ClassNode> classes = new TreeMap<>();
    private final Map<String, byte[]> resources;

    public record Site(ClassNode owner, MethodNode method, String kind, String report) {
        public String title() {
            return owner.name.replace('/', '.') + "." + method.name;
        }
    }

    public record Result(List<Site> sites, List<String> payloads) {
    }

    private record Ref(ClassNode owner, MethodNode method) {
    }

    private LoaderAnalyzer(Map<String, ClassNode> input, Map<String, byte[]> resources) {
        input.values().forEach(node -> classes.put(node.name, node));
        this.resources = resources;
    }

    public static Result analyze(Map<String, ClassNode> classes, Map<String, byte[]> resources) {
        return new LoaderAnalyzer(classes, resources).run();
    }

    private Result run() {
        List<Site> sites = new ArrayList<>();
        Set<String> strings = new LinkedHashSet<>();
        for (ClassNode owner : classes.values()) {
            boolean transformer = owner.interfaces.contains("java/lang/instrument/ClassFileTransformer");
            for (MethodNode method : owner.methods) {
                for (AbstractInsnNode insn : method.instructions) {
                    if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof String text) strings.add(text);
                }
                MethodInsnNode define = defineCall(method);
                if (define != null) {
                    sites.add(site(owner, method, define, "Defines a class from bytes"));
                } else if (reflectiveDefine(method)) {
                    sites.add(site(owner, method, null, "Likely defines a class through reflection"));
                } else if (transformer && method.name.equals("transform") && (method.access & Opcodes.ACC_SYNTHETIC) == 0) {
                    sites.add(site(owner, method, null, "Rewrites classes while they load (agent transformer)"));
                }
            }
        }
        return new Result(sites, payloads(strings));
    }

    private boolean isLoader(String name) {
        Set<String> seen = new LinkedHashSet<>();
        while (name != null && seen.add(name)) {
            if (name.endsWith("ClassLoader") && !classes.containsKey(name)) return true;
            ClassNode node = classes.get(name);
            name = node == null ? null : node.superName;
        }
        return false;
    }

    private MethodInsnNode defineCall(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof MethodInsnNode call
                    && (call.name.equals("defineClass") || call.name.startsWith("defineHiddenClass")
                    || call.name.equals("defineAnonymousClass"))
                    && (isLoader(call.owner) || call.owner.equals("java/lang/invoke/MethodHandles$Lookup")
                    || call.owner.endsWith("/Unsafe"))) {
                return call;
            }
        }
        return null;
    }

    private static boolean reflectiveDefine(MethodNode method) {
        for (AbstractInsnNode insn : method.instructions) {
            if (insn instanceof LdcInsnNode ldc && "defineClass".equals(ldc.cst)) return true;
        }
        return false;
    }

    private Site site(ClassNode owner, MethodNode method, MethodInsnNode define, String kind) {
        StringBuilder text = new StringBuilder(kind).append("\nIn ").append(name(owner, method)).append('\n');
        Map<String, Ref> related = related(new Ref(owner, method));
        Set<String> summary = new LinkedHashSet<>();
        StringBuilder clues = new StringBuilder();
        for (Ref ref : related.values()) {
            List<String> found = clues(ref.method(), summary);
            if (found.isEmpty()) continue;
            clues.append('\n').append(name(ref.owner(), ref.method())).append('\n');
            found.forEach(line -> clues.append("  ").append(line).append('\n'));
        }

        text.append("\nSUMMARY\n");
        if (summary.isEmpty()) {
            text.append("  No decryption step found. The bytes may be used unchanged, or be decoded\n")
                    .append("  somewhere this scan cannot follow (reflection, interfaces, native code).\n");
        } else {
            summary.forEach(line -> text.append("  ").append(line).append('\n'));
        }
        if (define != null) {
            text.append("\nWHERE THE CLASS BYTES COME FROM\n");
            trace(owner, method, define).forEach(line -> text.append("  ").append(line).append('\n'));
        }
        return new Site(owner, method, kind, text.append("\nDETAILS BY METHOD\n").append(clues).toString());
    }

    private Ref resolve(String owner, String name, String desc) {
        Set<String> seen = new LinkedHashSet<>();
        while (owner != null && seen.add(owner)) {
            ClassNode node = classes.get(owner);
            if (node == null) return null;
            for (MethodNode method : node.methods) {
                if (method.name.equals(name) && method.desc.equals(desc)) return new Ref(node, method);
            }
            owner = node.superName;
        }
        return null;
    }

    private Map<String, Ref> related(Ref start) {
        Map<String, Ref> found = new LinkedHashMap<>();
        found.put(name(start.owner(), start.method()), start);
        List<Ref> frontier = List.of(start);
        for (int depth = 0; depth < 2; depth++) {
            List<Ref> callers = new ArrayList<>();
            for (ClassNode node : classes.values()) {
                for (MethodNode method : node.methods) {
                    if (callsAny(method, frontier) && found.size() < MAX_METHODS
                            && found.putIfAbsent(name(node, method), new Ref(node, method)) == null) {
                        callers.add(new Ref(node, method));
                    }
                }
            }
            frontier = callers;
        }
        frontier = List.copyOf(found.values());
        for (int depth = 0; depth < 3; depth++) {
            List<Ref> next = new ArrayList<>();
            for (Ref ref : frontier) {
                for (AbstractInsnNode insn : ref.method().instructions) {
                    Ref target = null;
                    if (insn instanceof MethodInsnNode call) target = resolve(call.owner, call.name, call.desc);
                    if (insn instanceof FieldInsnNode field) target = resolve(field.owner, "<clinit>", "()V");
                    if (target != null && found.size() < MAX_METHODS
                            && found.putIfAbsent(name(target.owner(), target.method()), target) == null) {
                        next.add(target);
                    }
                }
            }
            frontier = next;
        }
        Ref initializer = resolve(start.owner().name, "<clinit>", "()V");
        if (initializer != null) found.putIfAbsent(name(initializer.owner(), initializer.method()), initializer);
        return found;
    }

    private boolean callsAny(MethodNode method, List<Ref> targets) {
        for (AbstractInsnNode insn : method.instructions) {
            if (!(insn instanceof MethodInsnNode call)) continue;
            Ref called = resolve(call.owner, call.name, call.desc);
            if (called != null && targets.contains(called)) return true;
        }
        return false;
    }

    private static List<String> clues(MethodNode method, Set<String> summary) {
        List<String> lines = new ArrayList<>();
        Set<Integer> arithmetic = new LinkedHashSet<>();
        boolean reads = false;
        boolean writes = false;
        boolean loops = false;
        int strings = 0;
        String lastString = null;
        if ((method.access & Opcodes.ACC_NATIVE) != 0) {
            lines.add("Native method: the work happens in a native library (use Native Bridge)");
            summary.add("Uses native code");
        }
        for (AbstractInsnNode insn : method.instructions) {
            int opcode = insn.getOpcode();
            if (opcode == Opcodes.BALOAD) reads = true;
            if (opcode == Opcodes.BASTORE) writes = true;
            if (opcode == Opcodes.IXOR || opcode == Opcodes.IADD || opcode == Opcodes.ISUB) arithmetic.add(opcode);
            if (insn instanceof JumpInsnNode jump
                    && method.instructions.indexOf(jump.label) < method.instructions.indexOf(jump)) loops = true;
            if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof String text) {
                lastString = text;
                if (strings++ < MAX_STRINGS) lines.add("String \"" + printable(text) + "\"");
            }
            if (insn instanceof IntInsnNode array && opcode == Opcodes.NEWARRAY && array.operand == Opcodes.T_BYTE) {
                byte[] literal = literal(array);
                if (literal != null) lines.add("Hardcoded bytes (possible key or IV): " + HexFormat.of().formatHex(literal));
            }
            if (insn instanceof MethodInsnNode call) {
                String step = step(call, lastString);
                if (step != null) {
                    lines.add(step);
                    summary.add(step);
                }
            }
        }
        if (loops && reads && writes && !arithmetic.isEmpty()) {
            String kind = arithmetic.contains(Opcodes.IXOR) ? "XOR loop over a byte array"
                    : "Add/subtract loop over a byte array";
            lines.add(kind);
            summary.add(kind);
        }
        return lines;
    }

    private static String step(MethodInsnNode call, String lastString) {
        String owner = call.owner;
        String name = call.name;
        String type = owner.substring(owner.lastIndexOf('/') + 1);
        if (name.equals("getInstance") && (owner.startsWith("javax/crypto/") || owner.equals("java/security/MessageDigest"))) {
            return type + " " + (lastString == null ? "(algorithm built at runtime)" : "\"" + printable(lastString) + "\"");
        }
        if (owner.equals("javax/crypto/Cipher") && (name.equals("doFinal") || name.equals("update"))) return "Cipher processes data";
        if (name.equals("<init>") && (owner.startsWith("javax/crypto/spec/") || type.equals("CipherInputStream"))) {
            return "Creates " + type;
        }
        if (owner.startsWith("java/util/Base64")) return name.equals("decode") ? "Base64 decode" : null;
        if (name.equals("<init>") && (type.equals("GZIPInputStream") || type.equals("InflaterInputStream")
                || type.equals("Inflater") || type.equals("ZipInputStream"))) return "Decompresses with " + type;
        if (name.equals("getResourceAsStream") || name.equals("getResource")) return "Reads a resource from the JAR";
        if (owner.equals("java/net/URL") && (name.equals("openStream") || name.equals("openConnection"))) {
            return "Downloads data from the network";
        }
        if (owner.equals("java/nio/file/Files") && name.equals("readAllBytes")
                || name.equals("<init>") && type.equals("FileInputStream")) return "Reads a file from disk";
        if (owner.equals("java/lang/System") && (name.equals("load") || name.equals("loadLibrary"))) return "Loads a native library";
        if (owner.equals("java/lang/reflect/Method") && name.equals("invoke")) return "Calls a method by reflection";
        return null;
    }

    private static byte[] literal(IntInsnNode array) {
        Integer length = constant(array.getPrevious());
        if (length == null || length <= 0 || length > 4096) return null;
        byte[] bytes = new byte[length];
        int stored = 0;
        AbstractInsnNode insn = array.getNext();
        while (insn != null && insn.getOpcode() == Opcodes.DUP) {
            AbstractInsnNode indexInsn = insn.getNext();
            Integer index = constant(indexInsn);
            Integer value = index == null ? null : constant(indexInsn.getNext());
            if (value == null || index < 0 || index >= length) return null;
            AbstractInsnNode store = indexInsn.getNext().getNext();
            if (store == null || store.getOpcode() != Opcodes.BASTORE) return null;
            bytes[index] = value.byteValue();
            stored++;
            insn = store.getNext();
        }
        return stored == 0 ? null : bytes;
    }

    private static Integer constant(AbstractInsnNode insn) {
        if (insn == null) return null;
        int opcode = insn.getOpcode();
        if (opcode >= Opcodes.ICONST_M1 && opcode <= Opcodes.ICONST_5) return opcode - Opcodes.ICONST_0;
        if (opcode == Opcodes.BIPUSH || opcode == Opcodes.SIPUSH) return ((IntInsnNode) insn).operand;
        return null;
    }

    private static List<String> trace(ClassNode owner, MethodNode method, MethodInsnNode define) {
        Type[] arguments = Type.getArgumentTypes(define.desc);
        int wanted = -1;
        for (int i = 0; i < arguments.length && wanted < 0; i++) {
            String descriptor = arguments[i].getDescriptor();
            if (descriptor.equals("[B") || descriptor.equals("Ljava/nio/ByteBuffer;")) wanted = i;
        }
        if (wanted < 0) return List.of("The call takes no byte array");
        Set<String> lines = new LinkedHashSet<>();
        try {
            Frame<SourceValue>[] frames = new Analyzer<>(new SourceInterpreter()).analyze(owner.name, method);
            Frame<SourceValue> frame = frames[method.instructions.indexOf(define)];
            if (frame != null) {
                SourceValue value = frame.getStack(frame.getStackSize() - arguments.length + wanted);
                follow(method, frames, value, new LinkedHashSet<>(), lines);
            }
        } catch (AnalyzerException e) {
            return List.of("Could not analyse this method: " + e.getMessage());
        }
        return lines.isEmpty() ? List.of("Unknown") : List.copyOf(lines);
    }

    private static void follow(MethodNode method, Frame<SourceValue>[] frames, SourceValue value,
                               Set<AbstractInsnNode> seen, Set<String> lines) {
        for (AbstractInsnNode insn : value.insns) {
            if (!seen.add(insn) || seen.size() > 50) continue;
            Frame<SourceValue> frame = frames[method.instructions.indexOf(insn)];
            if (insn instanceof MethodInsnNode call) {
                lines.add("Returned by " + call.owner.replace('/', '.') + "." + call.name + call.desc);
            } else if (insn instanceof FieldInsnNode field) {
                lines.add("Field " + field.owner.replace('/', '.') + "." + field.name);
            } else if (insn instanceof VarInsnNode variable && insn.getOpcode() == Opcodes.ALOAD) {
                SourceValue local = frame.getLocal(variable.var);
                if (local.insns.isEmpty()) lines.add("A parameter of this method (see its callers below)");
                follow(method, frames, local, seen, lines);
            } else if (insn instanceof VarInsnNode && insn.getOpcode() == Opcodes.ASTORE) {
                follow(method, frames, frame.getStack(frame.getStackSize() - 1), seen, lines);
            } else if (insn.getOpcode() == Opcodes.NEWARRAY) {
                lines.add("A new byte array filled inside this method");
            }
        }
    }

    private List<String> payloads(Set<String> strings) {
        List<String> found = new ArrayList<>();
        new TreeMap<>(resources).forEach((path, data) -> {
            if (data.length < 256 || knownFormat(data)) return;
            double entropy = entropy(data);
            if (entropy < 7.0 || entropy < 8 - 300.0 / data.length - 0.1) return;
            String file = path.substring(path.lastIndexOf('/') + 1);
            boolean named = strings.stream().anyMatch(text -> text.length() > 2
                    && (text.equals(path) || text.equals("/" + path) || text.equals(file)));
            found.add(path + "  (" + data.length + " bytes, randomness " + String.format("%.2f", entropy) + "/8"
                    + (named ? ", named in the code" : "") + ")");
        });
        return found;
    }

    private static boolean knownFormat(byte[] data) {
        String start = HexFormat.of().formatHex(data, 0, 4);
        return start.startsWith("504b0304") || start.startsWith("89504e47") || start.startsWith("ffd8ff")
                || start.startsWith("1f8b") || start.startsWith("4f676753") || start.startsWith("47494638")
                || start.equals("cafebabe");
    }

    private static double entropy(byte[] data) {
        int[] counts = new int[256];
        for (byte value : data) counts[value & 255]++;
        double total = 0;
        for (int count : counts) {
            if (count == 0) continue;
            double share = (double) count / data.length;
            total -= share * Math.log(share) / Math.log(2);
        }
        return total;
    }

    private static String printable(String text) {
        String cut = text.length() > 80 ? text.substring(0, 80) + "..." : text;
        return cut.replaceAll("\\p{Cntrl}", "?");
    }

    private static String name(ClassNode owner, MethodNode method) {
        return owner.name.replace('/', '.') + "." + method.name + method.desc;
    }
}
