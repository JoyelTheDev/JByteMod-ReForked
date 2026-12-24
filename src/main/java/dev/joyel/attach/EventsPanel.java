package dev.joyel.attach;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.RowFilter;
import javax.swing.RowSorter;
import javax.swing.SortOrder;
import javax.swing.Timer;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableRowSorter;

final class EventsPanel extends JPanel {
    record Item(long time, String type, String thread, String text) {
    }

    private static final int MAX_ROWS = 50000;
    private static final String[] COLUMNS = {"Time", "Type", "Thread", "Event"};
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("HH:mm:ss.SSS").withZone(ZoneId.systemDefault());

    private final List<Item> items = new ArrayList<>();
    private final List<Item> pending = new ArrayList<>();
    private final Model model = new Model();
    private final JTextField filterField = new JTextField(30);
    private final Timer timer;

    EventsPanel(Runnable poll) {
        setLayout(new BorderLayout(0, 6));
        setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        JButton clear = new JButton("Clear");
        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        controls.add(new JLabel("Filter:"));
        controls.add(filterField);
        controls.add(clear);
        add(controls, BorderLayout.NORTH);

        JTable table = new JTable(model);
        TableRowSorter<Model> sorter = new TableRowSorter<>(model);
        table.setRowSorter(sorter);
        sorter.setSortKeys(List.of(new RowSorter.SortKey(0, SortOrder.ASCENDING)));
        table.setFillsViewportHeight(true);
        int[] widths = {110, 90, 130, 750};
        for (int column = 0; column < widths.length; column++) {
            table.getColumnModel().getColumn(column).setPreferredWidth(widths[column]);
        }
        table.getColumnModel().getColumn(0).setCellRenderer(new DefaultTableCellRenderer() {
            @Override
            protected void setValue(Object value) {
                super.setValue(TIME.format(Instant.ofEpochMilli((Long) value)));
            }
        });
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(new JLabel("Start recording in the other tabs to see their events here."), BorderLayout.SOUTH);

        clear.addActionListener(event -> {
            items.clear();
            pending.clear();
            model.fireTableDataChanged();
        });
        filterField.getDocument().addDocumentListener(new DocumentListener() {
            @Override
            public void insertUpdate(DocumentEvent event) {
                filter(sorter);
            }

            @Override
            public void removeUpdate(DocumentEvent event) {
                filter(sorter);
            }

            @Override
            public void changedUpdate(DocumentEvent event) {
                filter(sorter);
            }
        });
        timer = new Timer(1000, event -> {
            if (isShowing()) poll.run();
            flush();
        });
        timer.start();
    }

    private void filter(TableRowSorter<Model> sorter) {
        String text = filterField.getText().trim();
        sorter.setRowFilter(text.isEmpty() ? null : RowFilter.regexFilter("(?i)" + Pattern.quote(text), 1, 2, 3));
    }

    void add(Item item) {
        pending.add(item);
    }

    private void flush() {
        if (pending.isEmpty()) return;
        items.addAll(pending);
        pending.clear();
        if (items.size() > MAX_ROWS) items.subList(0, items.size() - MAX_ROWS).clear();
        model.fireTableDataChanged();
    }

    void shutdown() {
        timer.stop();
    }

    private final class Model extends AbstractTableModel {
        @Override
        public int getRowCount() {
            return items.size();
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
            return column == 0 ? Long.class : String.class;
        }

        @Override
        public Object getValueAt(int row, int column) {
            Item item = items.get(row);
            return switch (column) {
                case 0 -> item.time();
                case 1 -> item.type();
                case 2 -> item.thread();
                default -> item.text();
            };
        }
    }
}
