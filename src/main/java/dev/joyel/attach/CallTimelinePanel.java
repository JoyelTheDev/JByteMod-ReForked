package dev.joyel.attach;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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

final class CallTimelinePanel extends JPanel {
    private static final int MAX_ROWS = 50000;
    private static final String[] COLUMNS = {"Started", "Thread", "Method", "Duration (ms)"};
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm:ss.SSSSSS").withZone(ZoneId.systemDefault());

    private final RemoteJarArchive archive;
    private final List<CallTimeline.Call> calls = new ArrayList<>();
    private int[] depths = new int[0];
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

    CallTimelinePanel(RemoteJarArchive archive) {
        this.archive = archive;
        setLayout(new BorderLayout(0, 6));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        JLabel label = new JLabel("Trace:");
        label.setLabelFor(filterField);
        controls.add(label);
        controls.add(filterField);
        controls.add(startButton);
        controls.add(stopButton);
        controls.add(clearButton);
        add(controls, BorderLayout.NORTH);

        JTable table = new JTable(model);
        table.setFillsViewportHeight(true);
        int[] widths = {120, 130, 650, 100};
        for (int column = 0; column < widths.length; column++) {
            table.getColumnModel().getColumn(column).setPreferredWidth(widths[column]);
        }
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(status, BorderLayout.SOUTH);

        startButton.addActionListener(event -> {
            String filter = filterField.getText().trim().replace('/', '.');
            clear();
            run(() -> archive.timelineStart(filter));
        });
        stopButton.addActionListener(event -> run(archive::timelineStop));
        clearButton.addActionListener(event -> clear());
        run(archive::timelineDrain);
        timer.start();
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
        if (!busy && !archive.isFrozen()) run(archive::timelineDrain);
    }

    private void clear() {
        calls.clear();
        depths = new int[0];
        model.fireTableDataChanged();
    }

    private void run(Callable<CallTimeline> task) {
        busy = true;
        new SwingWorker<CallTimeline, Void>() {
            @Override
            protected CallTimeline doInBackground() throws Exception {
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

    private void show(CallTimeline result) {
        result.calls().forEach(call -> events.accept(new EventsPanel.Item(call.start() / 1_000_000,
                "METHOD", call.thread(), call.method())));
        if (!result.calls().isEmpty()) {
            calls.addAll(result.calls());
            depths = CallTimeline.depths(calls);
            if (calls.size() > MAX_ROWS) {
                calls.subList(0, calls.size() - MAX_ROWS).clear();
                depths = CallTimeline.depths(calls);
            }
            model.fireTableDataChanged();
        }
        startButton.setEnabled(!result.running());
        stopButton.setEnabled(result.running());
        status.setText((result.running() ? "Recording" : "Stopped") + " - " + calls.size() + " calls"
                + (result.dropped() > 0 ? ", " + result.dropped() + " dropped (trace fewer methods)" : ""));
    }

    private final class Model extends AbstractTableModel {
        @Override
        public int getRowCount() {
            return calls.size();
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
            CallTimeline.Call call = calls.get(row);
            return switch (column) {
                case 0 -> TIME.format(Instant.ofEpochSecond(0, call.start()));
                case 1 -> call.thread();
                case 2 -> "    ".repeat(depths[row]) + call.method();
                default -> String.format(Locale.ROOT, "%.3f", call.duration() / 1_000_000.0);
            };
        }
    }
}
