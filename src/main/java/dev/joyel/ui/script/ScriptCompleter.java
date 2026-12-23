package dev.joyel.ui.script;

import de.xbrowniecodez.jbytemod.JByteMod;
import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import javax.swing.AbstractAction;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.KeyStroke;
import javax.swing.text.BadLocationException;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.geom.Rectangle2D;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ScriptCompleter {
    private static final int LIMIT = 15;
    private static final Pattern CODE = Pattern.compile("(?:(\\w+)\\.)?(\\w*)$");
    private static final Pattern NAME = Pattern.compile("[\\w$/]*$");
    private static final List<String> WORDS = List.of("classes", "jbm", "asm", "println", "def", "each",
            "import", "return", "for", "if", "else", "values()", "keySet()");

    private ScriptCompleter() {
    }

    static void install(RSyntaxTextArea editor, JByteMod jbm) {
        editor.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_SPACE, InputEvent.CTRL_DOWN_MASK), "complete");
        editor.getActionMap().put("complete", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                show(editor, jbm);
            }
        });
    }

    static void show(RSyntaxTextArea editor, JByteMod jbm) {
        try {
            int caret = editor.getCaretPosition();
            int lineStart = editor.getLineStartOffset(editor.getCaretLineNumber());
            String line = editor.getText(lineStart, caret - lineStart);
            Set<String> found = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            String prefix;
            if (inString(line)) {
                Matcher matcher = NAME.matcher(line);
                prefix = matcher.find() ? matcher.group() : "";
                if (jbm.getJarArchive() != null) found.addAll(jbm.getJarArchive().getClasses().keySet());
            } else {
                Matcher matcher = CODE.matcher(line);
                if (!matcher.find()) return;
                prefix = matcher.group(2);
                String receiver = matcher.group(1);
                if (receiver == null) {
                    found.addAll(WORDS);
                    for (String word : editor.getText().split("\\W+")) {
                        if (word.length() > 2 && !word.equals(prefix)) found.add(word);
                    }
                } else {
                    switch (receiver) {
                        case "jbm" -> members(JByteMod.class, found);
                        case "asm" -> members(Opcodes.class, found);
                        case "cn" -> members(ClassNode.class, found);
                        case "mn" -> members(MethodNode.class, found);
                        case "classes" -> members(Map.class, found);
                        default -> {
                        }
                    }
                }
            }
            popup(editor, prefix, found);
        } catch (BadLocationException ignored) {
        }
    }

    private static boolean inString(String line) {
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\\') i++;
            else if (quote == 0 && (c == '"' || c == '\'')) quote = c;
            else if (c == quote) quote = 0;
        }
        return quote != 0;
    }

    private static void members(Class<?> type, Set<String> found) {
        for (Field field : type.getFields()) found.add(field.getName());
        for (Method method : type.getMethods()) {
            found.add(method.getName() + (method.getParameterCount() == 0 ? "()" : "("));
        }
    }

    private static void popup(RSyntaxTextArea editor, String prefix, Set<String> found)
            throws BadLocationException {
        String typed = prefix.toLowerCase();
        List<String> matches = found.stream()
                .filter(word -> word.toLowerCase().startsWith(typed))
                .limit(LIMIT)
                .toList();
        if (matches.isEmpty()) return;
        JPopupMenu menu = new JPopupMenu();
        for (String match : matches) {
            JMenuItem item = new JMenuItem(match);
            item.addActionListener(e -> {
                int caret = editor.getCaretPosition();
                editor.replaceRange(match, caret - prefix.length(), caret);
                editor.requestFocusInWindow();
            });
            menu.add(item);
        }
        Rectangle2D position = editor.modelToView2D(editor.getCaretPosition());
        menu.show(editor, (int) position.getX(), (int) position.getMaxY());
    }
}
