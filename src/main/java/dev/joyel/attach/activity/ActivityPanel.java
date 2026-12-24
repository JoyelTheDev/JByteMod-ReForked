package dev.joyel.attach.activity;

import dev.joyel.attach.*;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.ListSelectionModel;
import javax.swing.RowFilter;
import javax.swing.SwingConstants;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableRowSorter;

public final class ActivityPanel extends JPanel {
    private static final int POLL_MILLIS = 1000;
    private static final String[] COLUMNS = {"Last seen", "Type", "Target", "Bytes", "Calls", "Caller", "Thread"};

    private final RemoteJarArchive archive;
    private final EntryTableModel model = new EntryTableModel();
    private final JTable table = new JTable(model);
    private final TableRowSorter<EntryTableModel> sorter = new TableRowSorter<>(model);
    private final JTextArea detail = new JTextArea();
    private final JToggleButton recordButton = new JToggleButton("Start recording");
    private final JButton clearButton = new JButton("Clear");
    private final JButton copyButton = new JButton("Copy rows");
    private final JTextField filterField = new JTextField(18);
    private final JCheckBox networkBox = new JCheckBox("Network", true);
    private final JCheckBox filesBox = new JCheckBox("Files", true);
    private final JCheckBox processBox = new JCheckBox("Processes", true);
    private final JCheckBox internalBox = new JCheckBox("Hide JVM-internal activity (no application caller)", true);
    private final JLabel statusLabel = new JLabel("Connecting...");
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm:ss.SSS");
    private final Timer timer;
    private long cursor;
    private boolean polling;
    private boolean busy;
    private boolean updatingToggle;
    private boolean closed;

    public ActivityPanel(RemoteJarArchive archive) {
        this.archive = archive;
        setLayout(new BorderLayout(0, 6));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JPanel top = new JPanel(new BorderLayout(0, 4));
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        controls.add(recordButton);
        controls.add(clearButton);
        controls.add(copyButton);
        JPanel filters = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        filters.add(new JLabel("Filter:"));
        filters.add(filterField);
        filters.add(networkBox);
        filters.add(filesBox);
        filters.add(processBox);
        filters.add(internalBox);
        top.add(controls, BorderLayout.NORTH);
        top.add(filters, BorderLayout.SOUTH);
        add(top, BorderLayout.NORTH);

        table.setRowSorter(sorter);
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.setFillsViewportHeight(true);
        int[] widths = {90, 90, 320, 80, 55, 280, 120};
        for (int column = 0; column < widths.length; column++) {
            table.getColumnModel().getColumn(column).setPreferredWidth(widths[column]);
        }
        DefaultTableCellRenderer right = new DefaultTableCellRenderer();
        right.setHorizontalAlignment(SwingConstants.RIGHT);
        table.getColumnModel().getColumn(4).setCellRenderer(right);
        DefaultTableCellRenderer sizes = new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable owner, Object value, boolean selected,
                                                           boolean focus, int row, int column) {
                return super.getTableCellRendererComponent(owner, formatSize((Long) value), selected, focus, row, column);
            }
        };
        sizes.setHorizontalAlignment(SwingConstants.RIGHT);
        table.getColumnModel().getColumn(3).setCellRenderer(sizes);

        detail.setEditable(false);
        detail.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        detail.setLineWrap(false);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(table), new JScrollPane(detail));
        split.setResizeWeight(0.65);
        add(split, BorderLayout.CENTER);
        add(statusLabel, BorderLayout.SOUTH);

        recordButton.addActionListener(event -> toggleRecording());
        clearButton.addActionListener(event -> clearAll());
        copyButton.addActionListener(event -> copyRows());
        for (JCheckBox box : new JCheckBox[]{networkBox, filesBox, processBox, internalBox}) {
            box.addActionListener(event -> applyFilter());
        }
        filterField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent event) {
                applyFilter();
            }

            @Override
            public void removeUpdate(DocumentEvent event) {
                applyFilter();
            }

            @Override
            public void changedUpdate(DocumentEvent event) {
                applyFilter();
            }
        });
        table.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting()) {
                showDetail();
            }
        });

        timer = new Timer(POLL_MILLIS, event -> poll());
        timer.setRepeats(true);
        applyFilter();
        showDetail();
        syncWithAgent();
    }

    private java.util.function.BiConsumer<Long, ActivityEntry> events = (id, entry) -> {
    };

    public void onEvent(java.util.function.BiConsumer<Long, ActivityEntry> consumer) {
        events = consumer;
    }

    public void shutdown() {
        closed = true;
        timer.stop();
    }

    private void syncWithAgent() {
        runRemote("Reading activity state...", () -> archive.activityList(0), result -> {
            merge((ActivityListing) result);
            timer.start();
        });
    }

    private void toggleRecording() {
        if (updatingToggle) {
            return;
        }
        boolean start = recordButton.isSelected();
        runRemote(start ? "Starting recording..." : "Stopping recording...",
                () -> start ? archive.activityStart() : archive.activityStop(),
                result -> applyStatus((ActivityStatus) result));
    }

    private void clearAll() {
        runRemote("Clearing...", archive::activityClear, result -> {
            ActivityStatus status = (ActivityStatus) result;
            model.clear();
            cursor = status.version();
            applyStatus(status);
            showDetail();
        });
    }

    private void poll() {
        if (closed || polling || busy) {
            return;
        }
        if (archive.isFrozen()) {
            statusLabel.setText("Target is frozen - resume it to continue recording");
            return;
        }
        polling = true;
        long since = cursor;
        new SwingWorker<ActivityListing, Void>() {
            @Override
            protected ActivityListing doInBackground() throws Exception {
                return archive.activityList(since);
            }

            @Override
            protected void done() {
                polling = false;
                if (closed) {
                    return;
                }
                try {
                    merge(get());
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException exception) {
                    timer.stop();
                    statusLabel.setText("Connection lost: " + messageOf(exception));
                    setControlsEnabled(false);
                }
            }
        }.execute();
    }

    private void merge(ActivityListing listing) {
        cursor = Math.max(cursor, listing.cursor());
        listing.entries().forEach(entry -> events.accept(entry.id(), entry));
        if (!listing.entries().isEmpty()) {
            model.merge(listing.entries());
        }
        applyStatus(listing.status());
    }

    private void applyStatus(ActivityStatus status) {
        updatingToggle = true;
        try {
            recordButton.setSelected(status.recording());
            recordButton.setText(status.recording() ? "Stop recording" : "Start recording");
        } finally {
            updatingToggle = false;
        }
        StringBuilder text = new StringBuilder();
        text.append(status.recording() ? "Recording" : "Stopped").append(" - ")
                .append(status.entries()).append(" activities");
        if (status.dropped() > 0) {
            text.append(", ").append(status.dropped()).append(" oldest dropped");
        }
        int hidden = model.getRowCount() - table.getRowCount();
        if (hidden > 0) {
            text.append(" - ").append(hidden).append(" hidden by filter");
        }
        statusLabel.setText(text.toString());
    }

    private void applyFilter() {
        String text = filterField.getText().trim().toLowerCase(Locale.ROOT);
        boolean network = networkBox.isSelected();
        boolean files = filesBox.isSelected();
        boolean processes = processBox.isSelected();
        boolean hideInternal = internalBox.isSelected();
        sorter.setRowFilter(new RowFilter<EntryTableModel, Integer>() {
            @Override
            public boolean include(Entry<? extends EntryTableModel, ? extends Integer> entry) {
                ActivityEntry info = entry.getModel().get(entry.getIdentifier());
                boolean kindShown = info.kind().startsWith("NET") ? network
                        : info.kind().startsWith("FILE") ? files : processes;
                if (!kindShown || (hideInternal && info.site().isEmpty())) {
                    return false;
                }
                return text.isEmpty()
                        || info.target().toLowerCase(Locale.ROOT).contains(text)
                        || info.site().toLowerCase(Locale.ROOT).contains(text)
                        || info.thread().toLowerCase(Locale.ROOT).contains(text);
            }
        });
    }

    private void showDetail() {
        int[] selected = table.getSelectedRows();
        if (selected.length == 0) {
            detail.setText("Select an entry to see its full target and the stack that caused it.\n\n"
                    + "Entries are grouped by type, target, thread and calling method, so repeated reads or writes "
                    + "from the same place are summed into one row.");
        } else if (selected.length > 1) {
            long total = 0;
            for (int viewRow : selected) {
                total += model.get(table.convertRowIndexToModel(viewRow)).bytes();
            }
            detail.setText(selected.length + " entries selected, " + formatSize(total));
        } else {
            ActivityEntry entry = model.get(table.convertRowIndexToModel(selected[0]));
            StringBuilder text = new StringBuilder();
            text.append(entry.kind()).append("  ").append(entry.target()).append('\n');
            if (!entry.detail().isEmpty()) {
                text.append(entry.detail()).append('\n');
            }
            text.append(formatSize(entry.bytes())).append(" in ").append(entry.count()).append(" call(s)\n");
            text.append("First: ").append(timeFormat.format(new Date(entry.firstTime())))
                    .append("   Last: ").append(timeFormat.format(new Date(entry.lastTime()))).append('\n');
            text.append("Thread: ").append(entry.thread().isEmpty() ? "(unknown)" : entry.thread()).append("\n\n");
            text.append("Stack (most recent call first):\n");
            for (String frame : entry.frames()) {
                text.append("  at ").append(frame).append('\n');
            }
            detail.setText(text.toString());
        }
        detail.setCaretPosition(0);
    }

    private void copyRows() {
        List<ActivityEntry> rows = new ArrayList<>();
        int[] selected = table.getSelectedRows();
        if (selected.length > 0) {
            for (int viewRow : selected) {
                rows.add(model.get(table.convertRowIndexToModel(viewRow)));
            }
        } else {
            for (int viewRow = 0; viewRow < table.getRowCount(); viewRow++) {
                rows.add(model.get(table.convertRowIndexToModel(viewRow)));
            }
        }
        StringBuilder text = new StringBuilder(String.join("\t", COLUMNS)).append('\n');
        for (ActivityEntry entry : rows) {
            text.append(timeFormat.format(new Date(entry.lastTime()))).append('\t')
                    .append(entry.kind()).append('\t')
                    .append(entry.target()).append('\t')
                    .append(entry.bytes()).append('\t')
                    .append(entry.count()).append('\t')
                    .append(entry.site()).append('\t')
                    .append(entry.thread()).append('\n');
        }
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text.toString()), null);
        statusLabel.setText("Copied " + rows.size() + " row(s)");
    }

    private void runRemote(String message, Callable<Object> task, Consumer<Object> onSuccess) {
        if (busy || closed) {
            return;
        }
        busy = true;
        setControlsEnabled(false);
        statusLabel.setText(message);
        new SwingWorker<Object, Void>() {
            @Override
            protected Object doInBackground() throws Exception {
                return task.call();
            }

            @Override
            protected void done() {
                busy = false;
                if (closed) {
                    return;
                }
                try {
                    onSuccess.accept(get());
                    setControlsEnabled(true);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException exception) {
                    statusLabel.setText("Failed: " + messageOf(exception));
                    updatingToggle = true;
                    recordButton.setSelected(!recordButton.isSelected());
                    updatingToggle = false;
                    JOptionPane.showMessageDialog(ActivityPanel.this, messageOf(exception), "Activity log",
                            JOptionPane.ERROR_MESSAGE);
                    setControlsEnabled(true);
                }
            }
        }.execute();
    }

    private void setControlsEnabled(boolean enabled) {
        for (Component component : new Component[]{recordButton, clearButton, copyButton}) {
            component.setEnabled(enabled);
        }
    }

    private static String messageOf(Throwable failure) {
        Throwable cause = failure;
        while (cause.getCause() != null && (cause instanceof ExecutionException)) {
            cause = cause.getCause();
        }
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        }
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private final class EntryTableModel extends AbstractTableModel {
        private final List<ActivityEntry> rows = new ArrayList<>();
        private final Map<Long, Integer> index = new HashMap<>();

        ActivityEntry get(int row) {
            return rows.get(row);
        }

        void clear() {
            rows.clear();
            index.clear();
            fireTableDataChanged();
        }

        void merge(List<ActivityEntry> entries) {
            for (ActivityEntry entry : entries) {
                Integer row = index.get(entry.id());
                if (row == null) {
                    rows.add(entry);
                    index.put(entry.id(), rows.size() - 1);
                    fireTableRowsInserted(rows.size() - 1, rows.size() - 1);
                } else {
                    rows.set(row, entry);
                    fireTableRowsUpdated(row, row);
                }
            }
        }

        @Override
        public int getRowCount() {
            return rows.size();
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
        public Class<?> getColumnClass(int column) {
            return switch (column) {
                case 3 -> Long.class;
                case 4 -> Integer.class;
                default -> String.class;
            };
        }

        @Override
        public Object getValueAt(int row, int column) {
            ActivityEntry entry = rows.get(row);
            return switch (column) {
                case 0 -> timeFormat.format(new Date(entry.lastTime()));
                case 1 -> entry.kind();
                case 2 -> entry.target();
                case 3 -> entry.bytes();
                case 4 -> entry.count();
                case 5 -> entry.site();
                default -> entry.thread();
            };
        }
    }
}
