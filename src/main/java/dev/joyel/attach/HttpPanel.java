package dev.joyel.attach;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.table.AbstractTableModel;

final class HttpPanel extends JPanel {
    private static final int MAX_ROWS = 5000;
    private static final String[] COLUMNS = {"Time", "Method", "URL", "Caller", "Thread", "Client"};
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault());

    private final RemoteJarArchive archive;
    private final List<HttpTrace.Request> requests = new ArrayList<>();
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private final JTextArea detail = new JTextArea();
    private final JButton startButton = new JButton("Start");
    private final JButton stopButton = new JButton("Stop");
    private final JButton clearButton = new JButton("Clear");
    private final JCheckBox secretsBox = new JCheckBox("Show secrets");
    private final JLabel status = new JLabel("Press Start, then use the program");
    private final Timer timer = new Timer(1000, event -> poll());
    private boolean busy;
    private java.util.function.Consumer<EventsPanel.Item> events = item -> {
    };

    HttpPanel(RemoteJarArchive archive) {
        this.archive = archive;
        setLayout(new BorderLayout(0, 6));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        controls.add(startButton);
        controls.add(stopButton);
        controls.add(clearButton);
        controls.add(secretsBox);
        add(controls, BorderLayout.NORTH);

        table.setFillsViewportHeight(true);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        int[] widths = {90, 60, 450, 260, 120, 100};
        for (int column = 0; column < widths.length; column++) {
            table.getColumnModel().getColumn(column).setPreferredWidth(widths[column]);
        }
        detail.setEditable(false);
        detail.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                new JScrollPane(table), new JScrollPane(detail));
        split.setResizeWeight(0.65);
        add(split, BorderLayout.CENTER);
        add(status, BorderLayout.SOUTH);

        table.getSelectionModel().addListSelectionListener(event -> showDetail());
        startButton.addActionListener(event -> run(AgentHttp.OP_START));
        stopButton.addActionListener(event -> run(AgentHttp.OP_STOP));
        clearButton.addActionListener(event -> {
            requests.clear();
            model.fireTableDataChanged();
        });
        secretsBox.addActionListener(event -> {
            if (!requests.isEmpty()) model.fireTableRowsUpdated(0, requests.size() - 1);
            showDetail();
        });
        run(AgentHttp.OP_DRAIN);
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
        if (!busy && !archive.isFrozen()) run(AgentHttp.OP_DRAIN);
    }

    private void showDetail() {
        int row = table.getSelectedRow();
        if (row < 0) {
            detail.setText("");
            return;
        }
        HttpTrace.Request request = requests.get(row);
        boolean secrets = secretsBox.isSelected();
        detail.setText(request.method() + " " + (secrets ? request.url() : request.maskedUrl()) + "\n\n"
                + (secrets ? request.headers() : request.maskedHeaders()));
        detail.setCaretPosition(0);
    }

    private void run(int operation) {
        busy = true;
        new SwingWorker<HttpTrace, Void>() {
            @Override
            protected HttpTrace doInBackground() throws Exception {
                return archive.http(operation);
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

    private void show(HttpTrace trace) {
        trace.requests().forEach(request -> events.accept(new EventsPanel.Item(request.time(), "HTTP",
                request.thread(), request.method() + " " + request.maskedUrl())));
        if (!trace.requests().isEmpty()) {
            int first = requests.size();
            requests.addAll(trace.requests());
            model.fireTableRowsInserted(first, requests.size() - 1);
            int extra = requests.size() - MAX_ROWS;
            if (extra > 0) {
                requests.subList(0, extra).clear();
                model.fireTableRowsDeleted(0, extra - 1);
            }
        }
        startButton.setEnabled(!trace.running());
        stopButton.setEnabled(trace.running());
        status.setText((trace.running() ? "Recording" : "Stopped") + " - " + requests.size() + " requests"
                + (trace.dropped() > 0 ? ", " + trace.dropped() + " dropped" : ""));
    }

    private final class Model extends AbstractTableModel {
        @Override
        public int getRowCount() {
            return requests.size();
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
            HttpTrace.Request request = requests.get(row);
            return switch (column) {
                case 0 -> TIME.format(Instant.ofEpochMilli(request.time()));
                case 1 -> request.method();
                case 2 -> secretsBox.isSelected() ? request.url() : request.maskedUrl();
                case 3 -> request.caller();
                case 4 -> request.thread();
                default -> request.client();
            };
        }
    }
}
