package dev.joyel.attach;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.table.AbstractTableModel;

final class ArgLogPanel extends JPanel {
    private static final int MAX_ROWS = 50000;
    private static final String[] COLUMNS = {"Thread", "Method", "Event", "Values"};

    private final RemoteJarArchive archive;
    private final List<ArgLog.Entry> entries = new ArrayList<>();
    private final Model model = new Model();
    private final JTextField filterField = new JTextField(40);
    private final JButton startButton = new JButton("Start");
    private final JButton stopButton = new JButton("Stop");
    private final JButton clearButton = new JButton("Clear");
    private final JLabel status = new JLabel("Enter classes, for example: com.example.Main;com.example.Net::send");
    private final Timer timer = new Timer(1000, event -> poll());
    private boolean busy;
    private java.util.function.Consumer<EventsPanel.Item> events = item -> {
    };

    ArgLogPanel(RemoteJarArchive archive) {
        this.archive = archive;
        setLayout(new BorderLayout(0, 6));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        JLabel label = new JLabel("Log:");
        label.setLabelFor(filterField);
        controls.add(label);
        controls.add(filterField);
        controls.add(startButton);
        controls.add(stopButton);
        controls.add(clearButton);
        add(controls, BorderLayout.NORTH);

        JTable table = new JTable(model);
        table.setFillsViewportHeight(true);
        int[] widths = {130, 400, 80, 450};
        for (int column = 0; column < widths.length; column++) {
            table.getColumnModel().getColumn(column).setPreferredWidth(widths[column]);
        }
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(status, BorderLayout.SOUTH);

        startButton.addActionListener(event -> {
            String filter = filterField.getText().trim().replace('/', '.');
            clear();
            run(() -> archive.argLog(AgentArgLog.OP_START, filter));
        });
        stopButton.addActionListener(event -> run(() -> archive.argLog(AgentArgLog.OP_STOP, "")));
        clearButton.addActionListener(event -> clear());
        run(() -> archive.argLog(AgentArgLog.OP_DRAIN, ""));
        timer.start();
    }

    void log(String target) {
        String filter = filterField.getText().trim();
        if (!java.util.Arrays.asList(filter.split(";")).contains(target)) {
            filterField.setText(filter.isEmpty() ? target : filter + ";" + target);
        }
        clear();
        String targets = filterField.getText();
        run(() -> archive.argLog(AgentArgLog.OP_START, targets));
    }

    void onEvent(java.util.function.Consumer<EventsPanel.Item> consumer) {
        events = consumer;
    }

    void shutdown() {
        timer.stop();
    }

    private void poll() {
        if (isShowing()) refresh();
    }

    void refresh() {
        if (!busy && !archive.isFrozen()) run(() -> archive.argLog(AgentArgLog.OP_DRAIN, ""));
    }

    private void clear() {
        entries.clear();
        model.fireTableDataChanged();
    }

    private void run(Callable<ArgLog> task) {
        busy = true;
        new SwingWorker<ArgLog, Void>() {
            @Override
            protected ArgLog doInBackground() throws Exception {
                return task.call();
            }

            @Override
            protected void done() {
                busy = false;
                try {
                    show(get());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    status.setText(e.getCause().getMessage());
                }
            }
        }.execute();
    }

    private void show(ArgLog result) {
        result.entries().forEach(entry -> events.accept(new EventsPanel.Item(entry.time(), entry.event(),
                entry.thread(), entry.method() + " " + entry.values())));
        if (!result.entries().isEmpty()) {
            entries.addAll(result.entries());
            if (entries.size() > MAX_ROWS) entries.subList(0, entries.size() - MAX_ROWS).clear();
            model.fireTableDataChanged();
        }
        startButton.setEnabled(!result.running());
        stopButton.setEnabled(result.running());
        status.setText((result.running() ? "Logging" : "Stopped") + " - " + entries.size() + " events"
                + (result.dropped() > 0 ? ", " + result.dropped() + " dropped (log fewer methods)" : ""));
    }

    private final class Model extends AbstractTableModel {
        @Override
        public int getRowCount() {
            return entries.size();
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
        public Object getValueAt(int row, int column) {
            ArgLog.Entry entry = entries.get(row);
            return switch (column) {
                case 0 -> entry.thread();
                case 1 -> entry.method();
                case 2 -> entry.event();
                default -> entry.values();
            };
        }
    }
}
