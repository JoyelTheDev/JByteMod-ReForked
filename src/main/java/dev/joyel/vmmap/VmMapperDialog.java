package dev.joyel.vmmap;

import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import javax.swing.SwingWorker;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Frame;
import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.function.BiConsumer;

public final class VmMapperDialog extends JDialog {
    private static final String[] COLUMNS = {"Opcode", "Label (editable)", "Operands", "Evidence"};

    private final Properties labels = new Properties();
    private final JList<String> list = new JList<>();
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final JTextArea code = new JTextArea();
    private final JLabel info = new JLabel("Scanning...");
    private final JButton goTo = new JButton("Go to method");
    private final JButton load = new JButton("Load labels...");
    private final JButton save = new JButton("Save labels...");
    private List<VmAnalyzer.Machine> machines = new ArrayList<>();

    public VmMapperDialog(Frame owner, Map<String, ClassNode> classes, BiConsumer<ClassNode, MethodNode> navigate) {
        super(owner, "Bytecode VM mapper", false);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        int[] widths = {80, 200, 70, 420};
        for (int i = 0; i < widths.length; i++) table.getColumnModel().getColumn(i).setPreferredWidth(widths[i]);
        code.setEditable(false);
        code.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));

        JSplitPane right = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(table), new JScrollPane(code));
        right.setResizeWeight(0.6);
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, new JScrollPane(list), right);
        split.setDividerLocation(280);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        actions.add(goTo);
        actions.add(load);
        actions.add(save);
        add(info, BorderLayout.NORTH);
        add(split, BorderLayout.CENTER);
        add(actions, BorderLayout.SOUTH);
        setSize(1180, 720);
        setLocationRelativeTo(owner);
        goTo.setEnabled(false);

        list.addListSelectionListener(event -> showMachine());
        table.getSelectionModel().addListSelectionListener(event -> showHandler());
        goTo.addActionListener(event -> {
            VmAnalyzer.Machine machine = machine();
            if (machine != null) navigate.accept(machine.owner(), machine.method());
        });
        load.addActionListener(event -> loadLabels());
        save.addActionListener(event -> saveLabels());
        scan(new HashMap<>(classes));
        setVisible(true);
    }

    private void scan(Map<String, ClassNode> classes) {
        new SwingWorker<List<VmAnalyzer.Machine>, Void>() {
            @Override
            protected List<VmAnalyzer.Machine> doInBackground() {
                return VmAnalyzer.analyze(classes);
            }

            @Override
            protected void done() {
                try {
                    machines = get();
                    list.setListData(machines.stream().map(VmAnalyzer.Machine::title).toArray(String[]::new));
                    if (machines.isEmpty()) info.setText("No switch-based interpreter loop was found.");
                    else list.setSelectedIndex(0);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    info.setText("Scan failed: " + e.getCause());
                }
            }
        }.execute();
    }

    private VmAnalyzer.Machine machine() {
        int index = list.getSelectedIndex();
        return index < 0 || index >= machines.size() ? null : machines.get(index);
    }

    private void showMachine() {
        if (table.isEditing()) table.getCellEditor().stopCellEditing();
        model.machine = machine();
        model.fireTableDataChanged();
        goTo.setEnabled(model.machine != null);
        code.setText("");
        if (model.machine != null) {
            info.setText("Program read from: " + model.machine.codeSource() + "   |   Decoding: " + model.machine.decoding());
        }
    }

    private void showHandler() {
        int row = table.getSelectedRow();
        code.setText(row < 0 || model.machine == null ? "" : model.machine.handlers().get(row).code());
        code.setCaretPosition(0);
    }

    private static String key(VmAnalyzer.Machine machine, VmAnalyzer.Handler handler) {
        return machine.owner().name + "." + machine.method().name + machine.method().desc + "#" + handler.opcodes();
    }

    private void loadLabels() {
        JFileChooser chooser = new JFileChooser();
        if (chooser.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return;
        try (Reader reader = Files.newBufferedReader(chooser.getSelectedFile().toPath(), StandardCharsets.UTF_8)) {
            labels.load(reader);
            model.fireTableDataChanged();
        } catch (IOException | IllegalArgumentException e) {
            info.setText("Could not load labels: " + e.getMessage());
        }
    }

    private void saveLabels() {
        if (table.isEditing()) table.getCellEditor().stopCellEditing();
        JFileChooser chooser = new JFileChooser();
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        for (VmAnalyzer.Machine machine : machines) {
            machine.handlers().forEach(handler -> labels.putIfAbsent(key(machine, handler), handler.suggestion()));
        }
        try (Writer writer = Files.newBufferedWriter(chooser.getSelectedFile().toPath(), StandardCharsets.UTF_8)) {
            labels.store(writer, "VM labels");
            info.setText("Labels saved.");
        } catch (IOException e) {
            info.setText("Could not save labels: " + e.getMessage());
        }
    }

    private final class Model extends AbstractTableModel {
        private VmAnalyzer.Machine machine;

        @Override
        public int getRowCount() {
            return machine == null ? 0 : machine.handlers().size();
        }

        @Override
        public int getColumnCount() {
            return COLUMNS.length;
        }

        @Override
        public String getColumnName(int column) {
            return COLUMNS[column];
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return column == 1;
        }

        @Override
        public Object getValueAt(int row, int column) {
            VmAnalyzer.Handler handler = machine.handlers().get(row);
            return switch (column) {
                case 0 -> handler.opcodes();
                case 1 -> labels.getProperty(key(machine, handler), handler.suggestion());
                case 2 -> handler.operands();
                default -> handler.evidence();
            };
        }

        @Override
        public void setValueAt(Object value, int row, int column) {
            labels.setProperty(key(machine, machine.handlers().get(row)), value.toString().trim());
            fireTableCellUpdated(row, column);
        }
    }
}
