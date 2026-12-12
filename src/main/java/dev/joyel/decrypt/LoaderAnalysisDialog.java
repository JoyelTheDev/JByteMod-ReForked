package dev.joyel.decrypt;

import dev.joyel.nbridge.NativeHost;

import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import javax.swing.SwingWorker;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Frame;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;

public final class LoaderAnalysisDialog extends JDialog {
    private final DefaultListModel<String> titles = new DefaultListModel<>();
    private final JList<String> list = new JList<>(titles);
    private final JTextArea report = new JTextArea("Scanning...");
    private final JButton goTo = new JButton("Go to method");
    private LoaderAnalyzer.Result result = new LoaderAnalyzer.Result(List.of(), List.of());

    private LoaderAnalysisDialog(Frame owner, NativeHost host) {
        super(owner, "Class decryptor analysis", false);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        report.setEditable(false);
        report.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,
                new JScrollPane(list), new JScrollPane(report));
        split.setDividerLocation(300);
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        actions.add(goTo);
        add(split, BorderLayout.CENTER);
        add(actions, BorderLayout.SOUTH);
        setSize(1150, 700);
        setLocationRelativeTo(owner);

        goTo.setEnabled(false);
        list.addListSelectionListener(event -> showSelected());
        goTo.addActionListener(event -> {
            int index = list.getSelectedIndex();
            if (index >= 0 && index < result.sites().size()) {
                LoaderAnalyzer.Site site = result.sites().get(index);
                host.goTo(site.owner(), site.method());
            }
        });
        scan(host);
    }

    public static void open(Frame owner, NativeHost host) {
        new LoaderAnalysisDialog(owner, host).setVisible(true);
    }

    private void scan(NativeHost host) {
        Map<String, org.objectweb.asm.tree.ClassNode> classes = new HashMap<>(host.classes());
        Map<String, byte[]> resources = new HashMap<>(host.resources());
        new SwingWorker<LoaderAnalyzer.Result, Void>() {
            @Override
            protected LoaderAnalyzer.Result doInBackground() {
                return LoaderAnalyzer.analyze(classes, resources);
            }

            @Override
            protected void done() {
                try {
                    result = get();
                    result.sites().forEach(site -> titles.addElement(site.title()));
                    if (!result.payloads().isEmpty()) titles.addElement("Possible encrypted files");
                    if (titles.isEmpty()) {
                        report.setText("No class loading from bytes and no suspicious files were found.");
                    } else {
                        list.setSelectedIndex(0);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (ExecutionException e) {
                    report.setText("Scan failed: " + e.getCause());
                }
            }
        }.execute();
    }

    private void showSelected() {
        int index = list.getSelectedIndex();
        if (index < 0) return;
        boolean site = index < result.sites().size();
        report.setText(site ? result.sites().get(index).report()
                : "These files look random, so they may be encrypted or compressed.\n\n"
                + String.join("\n", result.payloads()));
        report.setCaretPosition(0);
        goTo.setEnabled(site);
    }
}
