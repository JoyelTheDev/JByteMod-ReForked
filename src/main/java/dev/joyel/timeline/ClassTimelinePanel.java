package dev.joyel.attach.timeline;

import dev.joyel.attach.CaptureListing;
import dev.joyel.attach.CaptureOptions;
import dev.joyel.attach.CaptureStatus;
import dev.joyel.attach.CapturedClassInfo;
import dev.joyel.attach.RemoteJarArchive;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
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
import javax.swing.JComponent;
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
import javax.swing.RowSorter;
import javax.swing.SortOrder;
import javax.swing.SwingConstants;
import javax.swing.SwingWorker;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableRowSorter;

public final class ClassTimelinePanel extends JPanel {
    private static final int POLL_MILLIS = 1000;
    private static final int BUCKETS = 120;
    private static final String[] COLUMNS = {"Time", "Class", "Loader", "Kind", "Origin", "Size", "Thread", "Notes"};

    public enum Kind {
        RUNTIME("Runtime-defined", new Color(0xE08A00)),
        REMOTE("Remote", new Color(0xD03030)),
        TEMP("Temp folder", new Color(0xC0A000)),
        FILE("File or jar", null),
        SCANNED("Scanned", null);

        private final String label;
        private final Color tint;

        Kind(String label, Color tint) {
            this.label = label;
            this.tint = tint;
        }

        public String label() {
            return label;
        }

        public boolean suspicious() {
            return tint != null;
        }
    }

    public static Kind classify(CapturedClassInfo info) {
        if ("scan".equals(info.source())) {
            return Kind.SCANNED;
        }
        String origin = info.origin();
        if (origin == null) {
            return Kind.RUNTIME;
        }
        String normalized = origin.replace('\\', '/').toLowerCase(Locale.ROOT);
        if (normalized.startsWith("http:") || normalized.startsWith("https:") || normalized.startsWith("ftp:")
                || normalized.startsWith("jar:http") || normalized.startsWith("jar:ftp")) {
            return Kind.REMOTE;
        }
        if (normalized.contains("/tmp/") || normalized.contains("/temp/") || normalized.contains("/var/folders/")) {
            return Kind.TEMP;
        }
        return Kind.FILE;
    }

    private final RemoteJarArchive archive;
    private final TimelineModel model = new TimelineModel();
    private final JTable table = new JTable(model);
    private final TableRowSorter<TimelineModel> sorter = new TableRowSorter<>(model);
    private final RateStrip strip = new RateStrip();
    private final JTextArea detail = new JTextArea();
    private final JToggleButton recordButton = new JToggleButton("Start recording");
    private final JButton clearButton = new JButton("Clear view");
    private final JButton copyButton = new JButton("Copy timeline");
    private final JTextField filterField = new JTextField(18);
    private final JCheckBox suspiciousBox = new JCheckBox("Suspicious only");
    private final JCheckBox scannedBox = new JCheckBox("Hide scanned classes", true);
    private final JLabel statusLabel = new JLabel("Connecting...");
    private final JCheckBox autoSaveBox = new JCheckBox("Auto-save runtime classes");
    private final java.util.Set<Long> saved = new java.util.HashSet<>();
    private java.nio.file.Path saveFolder;
    private boolean saving;
    private final SimpleDateFormat timeFormat = new SimpleDateFormat("HH:mm:ss.SSS");
    private final Timer timer;
    private long sequence;
    private boolean polling;
    private boolean busy;
    private boolean updatingToggle;
    private boolean closed;

    public ClassTimelinePanel(RemoteJarArchive archive) {
        this.archive = archive;
        setLayout(new BorderLayout(0, 6));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        controls.add(recordButton);
        controls.add(clearButton);
        controls.add(copyButton);
        controls.add(new JLabel("Filter:"));
        controls.add(filterField);
        controls.add(suspiciousBox);
        controls.add(scannedBox);
        controls.add(autoSaveBox);
        autoSaveBox.addActionListener(event -> chooseSaveFolder());
        JPanel top = new JPanel(new BorderLayout(0, 4));
        top.add(controls, BorderLayout.NORTH);
        top.add(strip, BorderLayout.SOUTH);
        add(top, BorderLayout.NORTH);

        table.setRowSorter(sorter);
        sorter.setSortKeys(List.of(new RowSorter.SortKey(0, SortOrder.ASCENDING)));
        table.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        table.setFillsViewportHeight(true);
        int[] widths = {80, 300, 140, 110, 240, 70, 110, 140};
        RowRenderer renderer = new RowRenderer();
        for (int column = 0; column < widths.length; column++) {
            table.getColumnModel().getColumn(column).setPreferredWidth(widths[column]);
            table.getColumnModel().getColumn(column).setCellRenderer(renderer);
        }

        detail.setEditable(false);
        detail.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        detail.setLineWrap(false);
        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT, new JScrollPane(table), new JScrollPane(detail));
        split.setResizeWeight(0.65);
        add(split, BorderLayout.CENTER);
        add(statusLabel, BorderLayout.SOUTH);

        recordButton.addActionListener(event -> toggleRecording());
        clearButton.addActionListener(event -> clearView());
        copyButton.addActionListener(event -> copyRows());
        suspiciousBox.addActionListener(event -> applyFilter());
        scannedBox.addActionListener(event -> applyFilter());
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

    public void shutdown() {
        closed = true;
        timer.stop();
    }

    private void syncWithAgent() {
        runRemote("Reading class loads...", () -> new Object[]{archive.captureStatus(), archive.captureList(0)},
                result -> {
                    Object[] values = (Object[]) result;
                    merge((CaptureListing) values[1]);
                    applyStatus((CaptureStatus) values[0]);
                    timer.start();
                });
    }

    private void toggleRecording() {
        if (updatingToggle) {
            return;
        }
        boolean start = recordButton.isSelected();
        runRemote(start ? "Starting recording..." : "Stopping recording...",
                () -> start ? archive.captureStart(new CaptureOptions(false, false, 256)) : archive.captureStop(),
                result -> applyStatus((CaptureStatus) result));
    }

    private void clearView() {
        model.clear();
        refreshViews();
        showDetail();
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
        long since = sequence;
        new SwingWorker<Object[], Void>() {
            @Override
            protected Object[] doInBackground() throws Exception {
                return new Object[]{archive.captureList(since), archive.captureStatus()};
            }

            @Override
            protected void done() {
                polling = false;
                if (closed) {
                    return;
                }
                try {
                    Object[] values = get();
                    merge((CaptureListing) values[0]);
                    applyStatus((CaptureStatus) values[1]);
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

    private void merge(CaptureListing listing) {
        sequence = Math.max(sequence, listing.sequence());
        if (!listing.entries().isEmpty()) {
            model.merge(listing.entries());
            refreshViews();
        }
        saveGenerated();
    }

    private void chooseSaveFolder() {
        if (!autoSaveBox.isSelected()) {
            return;
        }
        javax.swing.JFileChooser chooser = new javax.swing.JFileChooser();
        chooser.setFileSelectionMode(javax.swing.JFileChooser.DIRECTORIES_ONLY);
        if (chooser.showSaveDialog(this) != javax.swing.JFileChooser.APPROVE_OPTION) {
            autoSaveBox.setSelected(false);
            return;
        }
        saveFolder = chooser.getSelectedFile().toPath();
        saved.clear();
        saveGenerated();
    }

    private void saveGenerated() {
        if (closed || saving || !autoSaveBox.isSelected() || archive.isFrozen()) {
            return;
        }
        Map<Long, String> wanted = new HashMap<>();
        for (int row = 0; row < model.getRowCount() && wanted.size() < 100; row++) {
            CapturedClassInfo info = model.get(row);
            if (classify(info).suspicious() && !saved.contains(info.id())) {
                wanted.put(info.id(), info.name().replaceAll("[^\\w$-]", "_") + "-" + info.id() + ".class");
            }
        }
        if (wanted.isEmpty()) {
            return;
        }
        saving = true;
        saved.addAll(wanted.keySet());
        java.nio.file.Path folder = saveFolder;
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws Exception {
                java.nio.file.Files.createDirectories(folder);
                for (Map.Entry<Long, byte[]> entry : archive.captureFetch(wanted.keySet()).entrySet()) {
                    java.nio.file.Files.write(folder.resolve(wanted.get(entry.getKey())), entry.getValue());
                }
                return null;
            }

            @Override
            protected void done() {
                saving = false;
                try {
                    get();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException exception) {
                    autoSaveBox.setSelected(false);
                    saved.removeAll(wanted.keySet());
                    statusLabel.setText("Auto-save failed: " + messageOf(exception));
                }
            }
        }.execute();
    }

    private void applyStatus(CaptureStatus status) {
        updatingToggle = true;
        try {
            recordButton.setSelected(status.recording());
            recordButton.setText(status.recording() ? "Stop recording" : "Start recording");
        } finally {
            updatingToggle = false;
        }
        int suspicious = 0;
        for (int row = 0; row < model.getRowCount(); row++) {
            if (classify(model.get(row)).suspicious()) {
                suspicious++;
            }
        }
        StringBuilder text = new StringBuilder(status.recording() ? "Recording" : "Stopped");
        text.append(" - ").append(model.getRowCount()).append(" classes from ").append(model.loaderCount())
                .append(" loader(s), ").append(suspicious).append(" suspicious");
        if (status.overflow()) {
            text.append(" - memory limit reached, ").append(status.dropped()).append(" dropped");
        }
        statusLabel.setText(text.toString());
    }

    private void applyFilter() {
        String text = filterField.getText().trim().toLowerCase(Locale.ROOT);
        boolean suspiciousOnly = suspiciousBox.isSelected();
        boolean hideScanned = scannedBox.isSelected();
        sorter.setRowFilter(new RowFilter<TimelineModel, Integer>() {
            @Override
            public boolean include(Entry<? extends TimelineModel, ? extends Integer> entry) {
                CapturedClassInfo info = entry.getModel().get(entry.getIdentifier());
                Kind kind = classify(info);
                if ((hideScanned && kind == Kind.SCANNED) || (suspiciousOnly && !kind.suspicious())) {
                    return false;
                }
                return text.isEmpty()
                        || info.name().replace('/', '.').toLowerCase(Locale.ROOT).contains(text)
                        || info.loaderName().toLowerCase(Locale.ROOT).contains(text)
                        || (info.origin() != null && info.origin().toLowerCase(Locale.ROOT).contains(text))
                        || (info.thread() != null && info.thread().toLowerCase(Locale.ROOT).contains(text));
            }
        });
        strip.refresh();
    }

    private void refreshViews() {
        strip.refresh();
    }

    private void showDetail() {
        int[] selected = table.getSelectedRows();
        if (selected.length == 0) {
            detail.setText("Select a class to see who defined it and where its bytes came from.\n\n"
                    + "Orange rows were defined at runtime with no file behind them, red rows came from the network, "
                    + "yellow rows from a temp folder. The strip above shows how many classes loaded over time - "
                    + "a sudden spike is often a packed or downloaded payload being unpacked. Click a bar to jump there.");
        } else if (selected.length > 1) {
            long total = 0;
            for (int viewRow : selected) {
                total += model.get(table.convertRowIndexToModel(viewRow)).size();
            }
            detail.setText(selected.length + " classes selected, " + formatSize(total));
        } else {
            CapturedClassInfo info = model.get(table.convertRowIndexToModel(selected[0]));
            StringBuilder text = new StringBuilder();
            text.append(info.name().replace('/', '.')).append('\n');
            text.append("Kind:    ").append(classify(info).label()).append('\n');
            text.append("Origin:  ").append(info.origin() == null ? "(none - defined from bytes)" : info.origin()).append('\n');
            text.append("Loader:  ").append(info.loaderName()).append("  [").append(info.loaderType()).append("]\n");
            text.append("Loader id: ").append(info.loaderId()).append('\n');
            text.append("Loaded:  ").append(timeFormat.format(new Date(info.time()))).append("  (")
                    .append(relative(info.time())).append(")\n");
            text.append("Size:    ").append(formatSize(info.size())).append("   SHA-256 ").append(info.sha256()).append('\n');
            text.append("Thread:  ").append(info.thread() == null ? "(unknown)" : info.thread()).append('\n');
            if (info.seen() > 1) {
                text.append("Seen:    ").append(info.seen()).append(" times with identical bytes\n");
            }
            text.append("\nDefined by (most recent call first):\n");
            if (info.site().isEmpty()) {
                text.append("  (no stack recorded)\n");
            }
            for (String frame : info.site()) {
                text.append("  at ").append(frame).append('\n');
            }
            detail.setText(text.toString());
        }
        detail.setCaretPosition(0);
    }

    private void copyRows() {
        List<CapturedClassInfo> rows = new ArrayList<>();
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
        StringBuilder text = new StringBuilder("Time\tOffset\tClass\tLoader\tKind\tOrigin\tSize\tThread\tSHA-256\n");
        for (CapturedClassInfo info : rows) {
            text.append(timeFormat.format(new Date(info.time()))).append('\t')
                    .append(relative(info.time())).append('\t')
                    .append(info.name().replace('/', '.')).append('\t')
                    .append(info.loaderName()).append('\t')
                    .append(classify(info).label()).append('\t')
                    .append(info.origin() == null ? "" : info.origin()).append('\t')
                    .append(info.size()).append('\t')
                    .append(info.thread() == null ? "" : info.thread()).append('\t')
                    .append(info.sha256()).append('\n');
        }
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text.toString()), null);
        statusLabel.setText("Copied " + rows.size() + " row(s)");
    }

    private String relative(long time) {
        return String.format(Locale.ROOT, "+%.3fs", Math.max(0, time - model.baseTime()) / 1000.0);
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
                    JOptionPane.showMessageDialog(ClassTimelinePanel.this, messageOf(exception), "Class load timeline",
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
        while (cause.getCause() != null && cause instanceof ExecutionException) {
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

    private static Color blend(Color base, Color tint, float amount) {
        int red = Math.round(base.getRed() * (1 - amount) + tint.getRed() * amount);
        int green = Math.round(base.getGreen() * (1 - amount) + tint.getGreen() * amount);
        int blue = Math.round(base.getBlue() * (1 - amount) + tint.getBlue() * amount);
        return new Color(red, green, blue);
    }

    private final class RowRenderer extends DefaultTableCellRenderer {
        @Override
        public Component getTableCellRendererComponent(JTable owner, Object value, boolean selected, boolean focus,
                                                       int row, int column) {
            Object shown = value;
            if (column == 0) {
                shown = relative((Long) value);
            } else if (column == 5) {
                shown = formatSize((Integer) value);
            }
            super.getTableCellRendererComponent(owner, shown, selected, focus, row, column);
            setHorizontalAlignment(column == 0 || column == 5 ? SwingConstants.RIGHT : SwingConstants.LEFT);
            if (!selected) {
                Kind kind = classify(model.get(owner.convertRowIndexToModel(row)));
                if (kind.tint != null) {
                    setBackground(blend(owner.getBackground(), kind.tint, 0.22f));
                }
            }
            return this;
        }
    }

    private final class RateStrip extends JComponent {
        private final int[] counts = new int[BUCKETS];
        private final int[] firstRow = new int[BUCKETS];
        private long start;
        private long span = 1;
        private int peak;

        RateStrip() {
            setPreferredSize(new Dimension(200, 46));
            setToolTipText("");
            addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent event) {
                    int bucket = bucketAt(event.getX());
                    if (bucket >= 0 && firstRow[bucket] >= 0) {
                        table.getSelectionModel().setSelectionInterval(firstRow[bucket], firstRow[bucket]);
                        table.scrollRectToVisible(table.getCellRect(firstRow[bucket], 0, true));
                    }
                }
            });
        }

        void refresh() {
            java.util.Arrays.fill(counts, 0);
            java.util.Arrays.fill(firstRow, -1);
            peak = 0;
            int rows = table.getRowCount();
            long min = Long.MAX_VALUE;
            long max = Long.MIN_VALUE;
            for (int viewRow = 0; viewRow < rows; viewRow++) {
                long time = model.get(table.convertRowIndexToModel(viewRow)).time();
                min = Math.min(min, time);
                max = Math.max(max, time);
            }
            if (rows > 0) {
                start = min;
                span = Math.max(1, max - min);
                for (int viewRow = 0; viewRow < rows; viewRow++) {
                    long time = model.get(table.convertRowIndexToModel(viewRow)).time();
                    int bucket = (int) ((time - start) * (BUCKETS - 1) / span);
                    counts[bucket]++;
                    if (firstRow[bucket] < 0) {
                        firstRow[bucket] = viewRow;
                    }
                    peak = Math.max(peak, counts[bucket]);
                }
            }
            repaint();
        }

        private int bucketAt(int x) {
            int width = getWidth();
            if (width <= 0 || x < 0 || x >= width) {
                return -1;
            }
            return Math.min(BUCKETS - 1, x * BUCKETS / width);
        }

        @Override
        public String getToolTipText(MouseEvent event) {
            int bucket = bucketAt(event.getX());
            if (bucket < 0 || counts[bucket] == 0) {
                return null;
            }
            long from = start + span * bucket / (BUCKETS - 1);
            return counts[bucket] + " class(es) near " + relative(from);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            int width = getWidth();
            int height = getHeight();
            graphics.setColor(table.getBackground());
            graphics.fillRect(0, 0, width, height);
            Color bar = table.getSelectionBackground();
            graphics.setColor(bar);
            int chart = height - 14;
            for (int bucket = 0; bucket < BUCKETS && peak > 0; bucket++) {
                if (counts[bucket] == 0) {
                    continue;
                }
                int x0 = bucket * width / BUCKETS;
                int x1 = Math.max(x0 + 1, (bucket + 1) * width / BUCKETS - 1);
                int barHeight = Math.max(2, counts[bucket] * chart / peak);
                graphics.fillRect(x0, chart - barHeight, x1 - x0, barHeight);
            }
            graphics.setColor(table.getForeground());
            graphics.setFont(graphics.getFont().deriveFont(10f));
            graphics.drawLine(0, chart, width, chart);
            String left = peak == 0 ? "no classes" : relative(start);
            String right = peak == 0 ? "" : relative(start + span) + "   peak " + peak + "/bucket";
            graphics.drawString(left, 2, height - 2);
            if (!right.isEmpty()) {
                graphics.drawString(right, Math.max(2, width - graphics.getFontMetrics().stringWidth(right) - 2),
                        height - 2);
            }
        }
    }

    private final class TimelineModel extends AbstractTableModel {
        private final List<CapturedClassInfo> rows = new ArrayList<>();
        private final Map<Long, Integer> index = new HashMap<>();
        private final Map<String, CapturedClassInfo> firstByLoader = new HashMap<>();
        private long base = Long.MAX_VALUE;

        CapturedClassInfo get(int row) {
            return rows.get(row);
        }

        long baseTime() {
            return base == Long.MAX_VALUE ? 0 : base;
        }

        int loaderCount() {
            return firstByLoader.size();
        }

        void clear() {
            rows.clear();
            index.clear();
            firstByLoader.clear();
            base = Long.MAX_VALUE;
            fireTableDataChanged();
        }

        void merge(List<CapturedClassInfo> entries) {
            for (CapturedClassInfo info : entries) {
                Integer row = index.get(info.id());
                if (row == null) {
                    rows.add(info);
                    index.put(info.id(), rows.size() - 1);
                    base = Math.min(base, info.time());
                    CapturedClassInfo first = firstByLoader.get(info.loaderId());
                    if (first == null || info.time() < first.time()) {
                        firstByLoader.put(info.loaderId(), info);
                    }
                    fireTableRowsInserted(rows.size() - 1, rows.size() - 1);
                } else {
                    rows.set(row, info);
                    fireTableRowsUpdated(row, row);
                }
            }
        }

        private String notes(CapturedClassInfo info) {
            List<String> notes = new ArrayList<>();
            CapturedClassInfo first = firstByLoader.get(info.loaderId());
            if (first != null && first.id() == info.id() && !"bootstrap".equals(info.loaderId())) {
                notes.add("new loader");
            }
            if (info.seen() > 1) {
                notes.add("loaded " + info.seen() + "x");
            }
            return String.join(", ", notes);
        }

        private String loaderLabel(CapturedClassInfo info) {
            int at = info.loaderId().indexOf('@');
            return at < 0 ? info.loaderName() : info.loaderName() + " " + info.loaderId().substring(at);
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
                case 0 -> Long.class;
                case 5 -> Integer.class;
                default -> String.class;
            };
        }

        @Override
        public Object getValueAt(int row, int column) {
            CapturedClassInfo info = rows.get(row);
            return switch (column) {
                case 0 -> info.time();
                case 1 -> info.name().replace('/', '.');
                case 2 -> loaderLabel(info);
                case 3 -> classify(info).label();
                case 4 -> info.origin() == null ? "" : info.origin();
                case 5 -> info.size();
                case 6 -> info.thread() == null ? "" : info.thread();
                default -> notes(info);
            };
        }
    }
}
