package me.grax.jbytemod.undo;

import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import java.util.ArrayDeque;
import java.util.WeakHashMap;

public final class MethodUndoManager {
    private static final int MAX_HISTORY = 20;
    private static final WeakHashMap<MethodNode, MethodUndoManager> REGISTRY = new WeakHashMap<>();
    private final ArrayDeque<MethodNode> undo = new ArrayDeque<>();
    private final ArrayDeque<MethodNode> redo = new ArrayDeque<>();

    public static synchronized MethodUndoManager get(MethodNode method) {
        return REGISTRY.computeIfAbsent(method, ignored -> new MethodUndoManager());
    }

    public static synchronized void evict(MethodNode method) {
        REGISTRY.remove(method);
    }

    public void snapshot(MethodNode method) {
        push(undo, method);
        redo.clear();
    }

    public boolean canUndo() { 
        return !undo.isEmpty(); 
    }
    public boolean canRedo() { 
        return !redo.isEmpty(); 
    }
    public boolean undo(MethodNode method) { 
        return restore(method, undo, redo); 
    }
    public boolean redo(MethodNode method) { 
        return restore(method, redo, undo); 
    }

    private static void push(ArrayDeque<MethodNode> stack, MethodNode method) {
        MethodNode copy = new MethodNode(method.access, method.name, method.desc, method.signature,
                method.exceptions == null ? null : method.exceptions.toArray(String[]::new));
        method.instructions.resetLabels();
        method.accept(copy);
        for (var insn : copy.instructions) {
            if (insn instanceof InvokeDynamicInsnNode dyn) dyn.bsmArgs = dyn.bsmArgs.clone();
        }
        if (stack.size() >= MAX_HISTORY) stack.removeLast();
        stack.push(copy);
    }

    private static boolean restore(MethodNode target, ArrayDeque<MethodNode> from, ArrayDeque<MethodNode> to) {
        if (from.isEmpty()) return false;
        push(to, target);
        MethodNode saved = from.pop();
        target.access = saved.access;
        target.name = saved.name;
        target.desc = saved.desc;
        target.signature = saved.signature;
        target.exceptions = saved.exceptions;
        target.parameters = saved.parameters;
        target.visibleAnnotations = saved.visibleAnnotations;
        target.invisibleAnnotations = saved.invisibleAnnotations;
        target.visibleTypeAnnotations = saved.visibleTypeAnnotations;
        target.invisibleTypeAnnotations = saved.invisibleTypeAnnotations;
        target.attrs = saved.attrs;
        target.annotationDefault = saved.annotationDefault;
        target.visibleAnnotableParameterCount = saved.visibleAnnotableParameterCount;
        target.invisibleAnnotableParameterCount = saved.invisibleAnnotableParameterCount;
        target.visibleParameterAnnotations = saved.visibleParameterAnnotations;
        target.invisibleParameterAnnotations = saved.invisibleParameterAnnotations;
        target.instructions = saved.instructions;
        target.tryCatchBlocks = saved.tryCatchBlocks;
        target.maxStack = saved.maxStack;
        target.maxLocals = saved.maxLocals;
        target.localVariables = saved.localVariables;
        target.visibleLocalVariableAnnotations = saved.visibleLocalVariableAnnotations;
        target.invisibleLocalVariableAnnotations = saved.invisibleLocalVariableAnnotations;
        return true;
    }
}
