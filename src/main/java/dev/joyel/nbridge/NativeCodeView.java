package dev.joyel.nbridge;

import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.util.Textifier;
import org.objectweb.asm.util.TraceMethodVisitor;

import javax.swing.JDialog;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import java.awt.Component;
import java.awt.Dialog;
import java.awt.Font;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

final class NativeCodeView {
    private static final String SCRIPT = "JByteModDecompile.java";
    private static final int MAX_CALLERS = 20;

    private NativeCodeView() {
    }

    static List<NativeLibrary> candidates(NativeScan scan, NativeMethodInfo method) {
        if (!method.matches().isEmpty()) {
            return method.matches().stream().map(NativeMatch::library).distinct().toList();
        }
        if (method.status() != MatchStatus.DYNAMIC) {
            return List.of();
        }
        return scan.libraries().stream().filter(NativeLibrary::jniOnLoad).toList();
    }

    static String javaSide(Map<String, ClassNode> classes, NativeMethodInfo method) {
        StringBuilder text = new StringBuilder("native ").append(signature(method)).append("\n\n");
        int callers = 0;
        for (ClassNode owner : new TreeMap<>(classes).values()) {
            for (MethodNode caller : owner.methods) {
                if (!calls(caller, method)) continue;
                if (++callers > MAX_CALLERS) continue;
                Textifier printer = new Textifier();
                caller.accept(new TraceMethodVisitor(printer));
                StringWriter body = new StringWriter();
                printer.print(new PrintWriter(body));
                text.append("Called by ").append(owner.name.replace('/', '.')).append('.').append(caller.name)
                        .append(caller.desc).append('\n').append(body).append('\n');
            }
        }
        if (callers == 0) text.append("No direct Java caller found. It may be called by reflection or not at all.\n");
        if (callers > MAX_CALLERS) text.append(callers - MAX_CALLERS).append(" more callers not shown\n");
        return text.toString();
    }

    private static boolean calls(MethodNode caller, NativeMethodInfo target) {
        for (AbstractInsnNode instruction : caller.instructions) {
            if (instruction instanceof MethodInsnNode call && call.owner.equals(target.owner())
                    && call.name.equals(target.name()) && call.desc.equals(target.descriptor())) {
                return true;
            }
        }
        return false;
    }

    static String signature(NativeMethodInfo method) {
        String arguments = Arrays.stream(Type.getArgumentTypes(method.descriptor()))
                .map(Type::getClassName).collect(Collectors.joining(", "));
        return method.owner().replace('/', '.') + "." + method.name() + "(" + arguments + ") : "
                + Type.getReturnType(method.descriptor()).getClassName();
    }

    static String nativeSide(Path ghidraHome, NativeScan scan, NativeLibrary library, Map<String, byte[]> resources,
                             Path root, NativeMethodInfo method, Consumer<String> log)
            throws IOException, InterruptedException {
        byte[] data = resources.get(library.path());
        if (data == null) throw new IOException("The library data is no longer available.");
        Path directory = root.resolve(key(scan, data));
        Path code = directory.resolve("code");
        Path done = directory.resolve("done");

        if (!Files.isRegularFile(done)) {
            GhidraExporter.Result exported = GhidraExporter.export(scan, List.of(library), resources,
                    directory.resolve("export"));
            try (InputStream script = NativeCodeView.class.getResourceAsStream("/resources/ghidra/" + SCRIPT + ".txt")) {
                if (script == null) throw new IOException("The bundled decompile script is missing.");
                Files.write(exported.directory().resolve(SCRIPT), script.readAllBytes());
            }
            int exit = GhidraRunner.analyze(ghidraHome, exported, directory.resolve("project"), "JByteModView", log,
                    List.of("-postScript", SCRIPT, code.toString(), "-deleteProject"));
            if (exit != 0) throw new IOException("Ghidra exited with code " + exit + " - see the log window.");
        }

        String found = find(code, signature(method));
        if (found == null) {
            throw new IOException("Ghidra did not locate this method in " + library.fileName()
                    + ". Check the log window.");
        }
        Files.writeString(done, "");
        return found;
    }

    private static String find(Path code, String signature) throws IOException {
        if (!Files.isDirectory(code)) return null;
        try (Stream<Path> files = Files.list(code)) {
            for (Path file : files.sorted().toList()) {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                String header = text.substring(0, Math.max(0, text.indexOf("\n=====\n")));
                boolean matches = header.lines().anyMatch(line -> line.equals("Java: " + signature)
                        || line.startsWith("Also: " + signature + " ("));
                if (matches) return text.substring(header.length() + "\n=====\n".length());
            }
        }
        return null;
    }

    private static String key(NativeScan scan, byte[] library) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(library);
            for (NativeMethodInfo method : scan.methods()) {
                digest.update((method.owner() + " " + method.name() + method.descriptor() + "\n")
                        .getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(digest.digest(), 0, 12);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static void show(Component parent, String title, String javaSide, String nativeSide) {
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, area(javaSide), area(nativeSide));
        split.setResizeWeight(0.45);
        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(parent), title, Dialog.ModalityType.MODELESS);
        dialog.setContentPane(split);
        dialog.setSize(1200, 700);
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
        split.setDividerLocation(0.45);
    }

    private static JScrollPane area(String text) {
        JTextArea area = new JTextArea(text);
        area.setEditable(false);
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        area.setCaretPosition(0);
        return new JScrollPane(area);
    }
}
