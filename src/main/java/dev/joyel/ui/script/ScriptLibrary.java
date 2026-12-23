package dev.joyel.ui.script;

import org.fife.ui.rsyntaxtextarea.RSyntaxTextArea;

import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import java.awt.FlowLayout;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

final class ScriptLibrary extends JPanel {
    private static final String EXTENSION = ".script";
    private static final String PLACEHOLDER = "-- Open saved script --";

    private final Path folder = Path.of(System.getProperty("user.home"), ".jbytemod", "scripts");
    private final JComboBox<String> saved = new JComboBox<>();
    private final RSyntaxTextArea editor;
    private String current = "";
    private boolean loading;

    ScriptLibrary(RSyntaxTextArea editor) {
        super(new FlowLayout(FlowLayout.LEFT, 6, 2));
        this.editor = editor;
        JButton save = new JButton("Save");
        JButton delete = new JButton("Delete");
        add(new JLabel("Library:"));
        add(saved);
        add(save);
        add(delete);
        saved.addActionListener(e -> open());
        save.addActionListener(e -> save());
        delete.addActionListener(e -> delete());
        refresh();
    }

    private void refresh() {
        loading = true;
        saved.removeAllItems();
        saved.addItem(PLACEHOLDER);
        if (Files.isDirectory(folder)) {
            try (Stream<Path> files = Files.list(folder)) {
                List<String> names = files.map(path -> path.getFileName().toString())
                        .filter(name -> name.endsWith(EXTENSION))
                        .map(name -> name.substring(0, name.length() - EXTENSION.length()))
                        .sorted(String.CASE_INSENSITIVE_ORDER)
                        .toList();
                names.forEach(saved::addItem);
            } catch (IOException failure) {
                error(failure.getMessage());
            }
        }
        saved.setSelectedItem(current.isEmpty() ? PLACEHOLDER : current);
        loading = false;
    }

    private void open() {
        if (loading || saved.getSelectedIndex() <= 0) return;
        String name = (String) saved.getSelectedItem();
        try {
            editor.setText(Files.readString(file(name)));
            editor.setCaretPosition(0);
            current = name;
        } catch (IOException failure) {
            error(failure.getMessage());
        }
    }

    private void save() {
        String input = (String) JOptionPane.showInputDialog(this, "Script name:", "Save script",
                JOptionPane.PLAIN_MESSAGE, null, null, current);
        if (input == null) return;
        String name = input.trim();
        if (!name.matches("[\\w -][\\w .-]*")) {
            error("Use letters, numbers, spaces, dots, dashes or underscores.");
            return;
        }
        if (!name.equals(current) && Files.exists(file(name))
                && JOptionPane.showConfirmDialog(this, "Replace " + name + "?", "Save script",
                JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
            return;
        }
        try {
            Files.createDirectories(folder);
            Files.writeString(file(name), editor.getText());
            current = name;
            refresh();
        } catch (IOException failure) {
            error(failure.getMessage());
        }
    }

    private void delete() {
        if (saved.getSelectedIndex() <= 0) return;
        String name = (String) saved.getSelectedItem();
        if (JOptionPane.showConfirmDialog(this, "Delete " + name + "?", "Delete script",
                JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) {
            return;
        }
        try {
            Files.deleteIfExists(file(name));
            current = "";
            refresh();
        } catch (IOException failure) {
            error(failure.getMessage());
        }
    }

    private Path file(String name) {
        return folder.resolve(name + EXTENSION);
    }

    private void error(String message) {
        JOptionPane.showMessageDialog(this, message, "Script library", JOptionPane.ERROR_MESSAGE);
    }
}
