package dev.joyel.vmmap;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.*;
import org.objectweb.asm.tree.analysis.*;
import org.objectweb.asm.util.Printer;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

public final class VmAnalyzer {
    private static final int MIN_HANDLERS = 6;
    private static final Map<Integer, String> MATH = new LinkedHashMap<>();

    static {
        String[] names = {"add", "subtract", "multiply", "divide", "remainder", "negate", "shift left",
                "shift right", "unsigned shift right", "and", "or", "xor"};
        int[] first = {Opcodes.IADD, Opcodes.ISUB, Opcodes.IMUL, Opcodes.IDIV, Opcodes.IREM, Opcodes.INEG,
                Opcodes.ISHL, Opcodes.ISHR, Opcodes.IUSHR, Opcodes.IAND, Opcodes.IOR, Opcodes.IXOR};
        for (int i = 0; i < names.length; i++) {
            int variants = first[i] >= Opcodes.ISHL ? 2 : 4;
            for (int offset = 0; offset < variants; offset++) MATH.put(first[i] + offset, names[i]);
        }
    }

    public record Handler(String opcodes, String suggestion, int operands, String evidence, String code) {
    }

    public record Machine(ClassNode owner, MethodNode method, String codeSource, String decoding,
                          List<Handler> handlers) {
        public String title() {
            return owner.name.replace('/', '.') + "." + method.name + " (" + handlers.size() + " instructions)";
        }
    }

    private final ClassNode owner;
    private final MethodNode method;
    private final AbstractInsnNode[] code;
    private final Frame<SourceValue>[] frames;
    private String codeArray;
    private String counter;

    private VmAnalyzer(ClassNode owner, MethodNode method, Frame<SourceValue>[] frames) {
        this.owner = owner;
        this.method = method;
        this.code = method.instructions.toArray();
        this.frames = frames;
    }

    public static List<Machine> analyze(Map<String, ClassNode> classes) {
        List<Machine> machines = new ArrayList<>();
        for (ClassNode owner : new TreeMap<>(classes).values()) {
            for (MethodNode method : owner.methods) {
                for (AbstractInsnNode insn : method.instructions) {
                    if (!(insn instanceof TableSwitchInsnNode || insn instanceof LookupSwitchInsnNode)) continue;
                    if (cases(insn).size() < MIN_HANDLERS) continue;
                    try {
                        Frame<SourceValue>[] frames = new Analyzer<>(new SourceInterpreter()).analyze(owner.name, method);
                        Machine machine = new VmAnalyzer(owner, method, frames).machine(insn);
                        if (machine != null) machines.add(machine);
                    } catch (AnalyzerException ignored) {
                    }
                }
            }
        }
        machines.sort(Comparator.comparingInt((Machine machine) -> machine.handlers().size()).reversed());
        return machines;
    }

    private static Map<LabelNode, List<Integer>> cases(AbstractInsnNode insn) {
        Map<LabelNode, List<Integer>> cases = new LinkedHashMap<>();
        if (insn instanceof TableSwitchInsnNode table) {
            for (int i = 0; i < table.labels.size(); i++) {
                LabelNode label = table.labels.get(i);
                if (label != table.dflt) cases.computeIfAbsent(label, key -> new ArrayList<>()).add(table.min + i);
            }
        } else if (insn instanceof LookupSwitchInsnNode lookup) {
            for (int i = 0; i < lookup.labels.size(); i++) {
                LabelNode label = lookup.labels.get(i);
                if (label != lookup.dflt) cases.computeIfAbsent(label, key -> new ArrayList<>()).add(lookup.keys.get(i));
            }
        }
        return cases;
    }

    private Machine machine(AbstractInsnNode dispatch) {
        int at = index(dispatch);
        if (frames[at] == null || !findFetch(dispatch)) return null;

        Set<String> stackPointers = stackPointers();
        boolean loops = false;
        List<Handler> handlers = new ArrayList<>();
        for (Map.Entry<LabelNode, List<Integer>> entry : cases(dispatch).entrySet()) {
            BitSet body = new BitSet();
            Deque<Integer> queue = new ArrayDeque<>(List.of(index(entry.getKey())));
            while (!queue.isEmpty()) {
                int current = queue.pop();
                if (current >= code.length || body.get(current)) continue;
                if (current <= at) {
                    loops = true;
                    continue;
                }
                body.set(current);
                successors(current).forEach(queue::push);
            }
            handlers.add(describe(entry.getValue(), body, stackPointers));
        }
        boolean machineLike = handlers.stream().anyMatch(h -> h.evidence().contains("changes the program counter"))
                || handlers.stream().anyMatch(h -> h.evidence().contains("pops "))
                && handlers.stream().anyMatch(h -> h.evidence().contains("pushes "));
        if (!loops || !machineLike) return null;
        handlers.sort(Comparator.comparingInt(handler -> Integer.parseInt(handler.opcodes().split(",")[0])));
        return new Machine(owner, method, readable(codeArray), decoding(at), handlers);
    }

    private boolean findFetch(AbstractInsnNode dispatch) {
        Frame<SourceValue> frame = frames[index(dispatch)];
        Deque<SourceValue> values = new ArrayDeque<>(List.of(frame.getStack(frame.getStackSize() - 1)));
        Set<AbstractInsnNode> seen = new LinkedHashSet<>();
        while (!values.isEmpty() && seen.size() < 60) {
            for (AbstractInsnNode insn : values.poll().insns) {
                if (!seen.add(insn)) continue;
                int position = index(insn);
                Frame<SourceValue> before = frames[position];
                int opcode = insn.getOpcode();
                if (opcode >= Opcodes.IALOAD && opcode <= Opcodes.SALOAD) {
                    codeArray = identity(before.getStack(before.getStackSize() - 2));
                    counter = identity(before.getStack(before.getStackSize() - 1));
                    return codeArray != null;
                }
                if (insn instanceof MethodInsnNode call) {
                    if (call.name.startsWith("read") || call.owner.endsWith("Buffer") && call.name.startsWith("get")) {
                        codeArray = "stream " + call.owner.substring(call.owner.lastIndexOf('/') + 1);
                        return true;
                    }
                    if (call.owner.equals(owner.name) && readsArray(call)) return true;
                } else if (insn instanceof VarInsnNode variable && opcode >= Opcodes.ILOAD && opcode <= Opcodes.ALOAD) {
                    values.add(before.getLocal(variable.var));
                } else {
                    for (int i = 0; i < before.getStackSize() && i < 2; i++) {
                        if (opcode == Opcodes.IAND || opcode == Opcodes.IXOR || opcode == Opcodes.IADD
                                || opcode == Opcodes.ISUB || opcode == Opcodes.I2B || opcode == Opcodes.I2C
                                || opcode >= Opcodes.ISTORE && opcode <= Opcodes.ASTORE || opcode == Opcodes.DUP) {
                            values.add(before.getStack(before.getStackSize() - 1 - i));
                        }
                    }
                }
            }
        }
        return false;
    }

    private boolean readsArray(MethodInsnNode call) {
        MethodNode helper = helper(call);
        if (helper == null) return false;
        for (AbstractInsnNode insn : helper.instructions) {
            if (insn instanceof FieldInsnNode field && field.desc.equals("I")) counter = "f:" + field.name;
        }
        for (AbstractInsnNode insn : helper.instructions) {
            int opcode = insn.getOpcode();
            if (opcode >= Opcodes.IALOAD && opcode <= Opcodes.SALOAD) {
                for (AbstractInsnNode previous = insn; previous != null; previous = previous.getPrevious()) {
                    if (previous instanceof FieldInsnNode field && field.desc.startsWith("[")) {
                        codeArray = "f:" + field.name;
                        return true;
                    }
                }
                codeArray = "array read by " + helper.name;
                return true;
            }
        }
        return false;
    }

    private MethodNode helper(MethodInsnNode call) {
        if (!call.owner.equals(owner.name)) return null;
        return owner.methods.stream().filter(m -> m.name.equals(call.name) && m.desc.equals(call.desc))
                .findFirst().orElse(null);
    }

    private String identity(SourceValue value) {
        for (AbstractInsnNode insn : value.insns) {
            if (insn instanceof FieldInsnNode field) return "f:" + field.name;
            if (insn instanceof VarInsnNode variable) return "v:" + variable.var;
            if (insn instanceof IincInsnNode increment) return "v:" + increment.var;
        }
        return null;
    }

    private String readable(String identity) {
        if (identity == null) return "unknown";
        if (identity.startsWith("f:")) return "field " + identity.substring(2);
        if (identity.startsWith("v:")) return "local variable " + identity.substring(2);
        return identity;
    }

    private String decoding(int dispatch) {
        Set<String> steps = new LinkedHashSet<>();
        for (int i = dispatch - 1; i >= 0 && i >= dispatch - 12; i--) {
            if (code[i].getOpcode() == Opcodes.IXOR) steps.add("XOR");
            if (code[i].getOpcode() == Opcodes.IADD && constant(i - 1) != 1) steps.add("add");
            if (code[i].getOpcode() == Opcodes.ISUB && constant(i - 1) != 1) steps.add("subtract");
        }
        return steps.isEmpty() ? "none seen" : "opcode is changed before dispatch: " + String.join(", ", steps);
    }

    private List<Integer> successors(int at) {
        AbstractInsnNode insn = code[at];
        int opcode = insn.getOpcode();
        List<Integer> next = new ArrayList<>();
        if (insn instanceof JumpInsnNode jump) {
            next.add(index(jump.label));
            if (opcode != Opcodes.GOTO) next.add(at + 1);
        } else if (insn instanceof TableSwitchInsnNode table) {
            next.add(index(table.dflt));
            table.labels.forEach(label -> next.add(index(label)));
        } else if (insn instanceof LookupSwitchInsnNode lookup) {
            next.add(index(lookup.dflt));
            lookup.labels.forEach(label -> next.add(index(label)));
        } else if (!(opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN) && opcode != Opcodes.ATHROW) {
            next.add(at + 1);
        }
        return next;
    }

    private static final class Facts {
        int pushes;
        int pops;
        int operands;
        boolean jumps;
        boolean branches;
        boolean returns;
        boolean throwing;
        final Set<String> math = new LinkedHashSet<>();
        final Set<String> actions = new LinkedHashSet<>();
        final Set<String> calls = new LinkedHashSet<>();
    }

    private Handler describe(List<Integer> opcodes, BitSet body, Set<String> stackPointers) {
        Facts facts = new Facts();
        StringBuilder listing = new StringBuilder();
        for (int i = body.nextSetBit(0); i >= 0; i = body.nextSetBit(i + 1)) {
            if (code[i].getOpcode() < 0) continue;
            listing.append(format(code[i])).append('\n');
            inspect(i, facts, stackPointers);
        }
        List<String> evidence = new ArrayList<>();
        if (facts.pops > 0) evidence.add("pops " + facts.pops);
        if (facts.pushes > 0) evidence.add("pushes " + facts.pushes);
        if (facts.operands > 0) evidence.add("reads " + facts.operands + " operand(s)");
        if (!facts.math.isEmpty()) evidence.add("math: " + String.join(", ", facts.math));
        if (facts.jumps) evidence.add("changes the program counter");
        evidence.addAll(facts.calls);
        String labels = opcodes.stream().map(String::valueOf).reduce((a, b) -> a + ", " + b).orElse("");
        return new Handler(labels, suggest(facts), facts.operands, String.join("; ", evidence), listing.toString());
    }

    private void inspect(int at, Facts facts, Set<String> stackPointers) {
        AbstractInsnNode insn = code[at];
        int opcode = insn.getOpcode();
        Frame<SourceValue> frame = frames[at];
        if (opcode >= Opcodes.IRETURN && opcode <= Opcodes.RETURN) facts.returns = true;
        if (opcode == Opcodes.ATHROW) facts.throwing = true;
        if (insn instanceof JumpInsnNode && opcode != Opcodes.GOTO) facts.branches = true;
        if (frame != null && opcode >= Opcodes.IALOAD && opcode <= Opcodes.SALOAD
                && codeArray != null && codeArray.equals(identity(frame.getStack(frame.getStackSize() - 2)))) {
            facts.operands++;
        }
        if (insn instanceof IincInsnNode increment && !("v:" + increment.var).equals(counter)) {
            if (increment.incr == 1) facts.pushes++;
            if (increment.incr == -1) facts.pops++;
        }
        if (insn instanceof VarInsnNode variable && opcode == Opcodes.ISTORE && ("v:" + variable.var).equals(counter)) {
            facts.jumps = true;
        }
        if (insn instanceof IincInsnNode increment && ("v:" + increment.var).equals(counter) && increment.incr != 1
                && increment.incr != 2 && increment.incr != 4) {
            facts.jumps = true;
        }
        if (insn instanceof FieldInsnNode field && opcode == Opcodes.PUTFIELD) {
            int step = at >= 2 ? constant(at - 2) : 0;
            boolean increment = at >= 1 && code[at - 1].getOpcode() == Opcodes.IADD && step >= 1;
            boolean decrement = at >= 1 && code[at - 1].getOpcode() == Opcodes.ISUB && step == 1;
            if (("f:" + field.name).equals(counter)) {
                if (!increment) facts.jumps = true;
            } else if (field.desc.equals("I")) {
                if (increment && step == 1) facts.pushes++;
                if (decrement) facts.pops++;
            }
        }
        String math = MATH.get(opcode);
        if (math != null && !housekeeping(at, stackPointers)) facts.math.add(math);
        if (insn instanceof MethodInsnNode call) inspectCall(call, facts);
        if (insn instanceof TypeInsnNode type && opcode == Opcodes.NEW) {
            if (!type.desc.startsWith("java/lang/")) facts.actions.add("new object");
        }
    }

    private Set<String> stackPointers() {
        Set<String> found = new LinkedHashSet<>();
        for (AbstractInsnNode insn : code) {
            if (insn instanceof IincInsnNode increment && Math.abs(increment.incr) == 1) found.add("v:" + increment.var);
        }
        found.remove(counter);
        return found;
    }

    private boolean housekeeping(int at, Set<String> stackPointers) {
        int value = constant(at - 1);
        if (value == 1 || value == 255) return true;
        if (value == Integer.MIN_VALUE || at < 2) return false;
        return code[at - 2] instanceof VarInsnNode variable && stackPointers.contains("v:" + variable.var);
    }

    private void inspectCall(MethodInsnNode call, Facts facts) {
        String type = call.owner;
        String name = call.name;
        if (type.equals("java/lang/reflect/Method") && name.equals("invoke") || type.startsWith("java/lang/invoke/MethodHandle")
                && name.startsWith("invoke")) facts.actions.add("call method");
        else if (type.equals("java/lang/reflect/Field") && name.startsWith("get")) facts.actions.add("read field");
        else if (type.equals("java/lang/reflect/Field") && name.startsWith("set")) facts.actions.add("write field");
        else if (type.equals("java/lang/reflect/Constructor") && name.equals("newInstance")) facts.actions.add("new object");
        else if (type.startsWith("java/util/") && (name.equals("push") || name.equals("addLast"))) facts.pushes++;
        else if (type.startsWith("java/util/") && (name.startsWith("pop") || name.equals("removeLast"))) facts.pops++;

        MethodNode helper = helper(call);
        if (helper == null) return;
        boolean loads = false;
        boolean stores = false;
        boolean up = false;
        boolean down = false;
        boolean reads = false;
        AbstractInsnNode previous = null;
        for (AbstractInsnNode insn : helper.instructions) {
            int opcode = insn.getOpcode();
            if (opcode < 0) continue;
            if (opcode >= Opcodes.IALOAD && opcode <= Opcodes.SALOAD) loads = true;
            if (opcode >= Opcodes.IASTORE && opcode <= Opcodes.SASTORE) stores = true;
            if (previous != null && previous.getOpcode() == Opcodes.ICONST_1) {
                up |= opcode == Opcodes.IADD;
                down |= opcode == Opcodes.ISUB;
            }
            if (insn instanceof FieldInsnNode field && ("f:" + field.name).equals(codeArray)) reads = true;
            previous = insn;
        }
        if (reads && loads) facts.operands++;
        else if (stores && up) facts.pushes++;
        else if (loads && down) facts.pops++;
        else facts.calls.add("calls " + name + call.desc);
    }

    private static String suggest(Facts facts) {
        if (!facts.actions.isEmpty()) return String.join(" + ", facts.actions);
        if (facts.throwing) return "throw";
        if (facts.returns) return "return";
        if (facts.jumps) return facts.branches ? "conditional jump" : "jump";
        if (!facts.math.isEmpty()) return String.join(" + ", facts.math);
        if (facts.branches && facts.pops > 0) return "compare";
        if (facts.pushes > 0 && facts.pops == 0) return facts.operands > 0 ? "push constant" : "push / load";
        if (facts.pops > 0 && facts.pushes == 0) return "pop / store";
        if (facts.pops == 1 && facts.pushes == 2) return "duplicate";
        if (facts.pops == 2 && facts.pushes == 2) return "swap";
        return "unknown";
    }

    private int constant(int at) {
        if (at < 0) return Integer.MIN_VALUE;
        AbstractInsnNode insn = code[at];
        int opcode = insn.getOpcode();
        if (opcode >= Opcodes.ICONST_M1 && opcode <= Opcodes.ICONST_5) return opcode - Opcodes.ICONST_0;
        if (opcode == Opcodes.BIPUSH || opcode == Opcodes.SIPUSH) return ((IntInsnNode) insn).operand;
        return Integer.MIN_VALUE;
    }

    private String format(AbstractInsnNode insn) {
        String text = Printer.OPCODES[insn.getOpcode()];
        if (insn instanceof VarInsnNode variable) return text + " " + variable.var;
        if (insn instanceof IntInsnNode number) return text + " " + number.operand;
        if (insn instanceof IincInsnNode increment) return text + " " + increment.var + " " + increment.incr;
        if (insn instanceof MethodInsnNode call) return text + " " + call.owner + "." + call.name + call.desc;
        if (insn instanceof FieldInsnNode field) return text + " " + field.owner + "." + field.name + " " + field.desc;
        if (insn instanceof TypeInsnNode type) return text + " " + type.desc;
        if (insn instanceof LdcInsnNode ldc) return text + " " + ldc.cst;
        return text;
    }

    private int index(AbstractInsnNode insn) {
        return method.instructions.indexOf(insn);
    }
}
