package dev.joyel.attach;

import dev.joyel.attach.activity.*;
import dev.joyel.attach.timeline.ClassTimelinePanel;

import javax.swing.JDialog;
import javax.swing.JTabbedPane;
import java.awt.Dimension;
import java.awt.Frame;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;

public final class DynamicDumpDialog extends JDialog {
   
    private static DynamicDumpDialog current;
    private final DumpPanel panel;
    private final ActivityPanel activityPanel;
    private final ClassTimelinePanel timelinePanel;
    private final CallTimelinePanel callPanel;
    private final HttpPanel httpPanel;
    private final ArgLogPanel argPanel;
    private final EventsPanel eventsPanel;
    private final RemoteJarArchive archive;

    private DynamicDumpDialog(Frame owner, RemoteJarArchive archive) {
        super(owner, "Dynamic analysis - PID " + archive.getProcessId(), false);
        this.archive = archive;
        this.panel = new DumpPanel(archive);
        this.activityPanel = new ActivityPanel(archive);
        this.timelinePanel = new ClassTimelinePanel(archive);
        this.callPanel = new CallTimelinePanel(archive);
        this.httpPanel = new HttpPanel(archive);
        this.argPanel = new ArgLogPanel(archive);
        this.eventsPanel = new EventsPanel(() -> {
            if (!archive.isFrozen()) {
                callPanel.refresh();
                httpPanel.refresh();
                argPanel.refresh();
            }
        });
        argPanel.onEvent(eventsPanel::add);
        callPanel.onEvent(eventsPanel::add);
        httpPanel.onEvent(eventsPanel::add);
        java.util.Set<Long> seenActivity = new java.util.HashSet<>();
        activityPanel.onEvent((id, entry) -> {
            if (seenActivity.add(id)) {
                eventsPanel.add(new EventsPanel.Item(entry.firstTime(), entry.kind(), entry.thread(), entry.target()));
            }
        });
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("Classes", panel);
        tabs.addTab("Class loads", timelinePanel);
        tabs.addTab("Network and files", activityPanel);
        tabs.addTab("Call timeline", callPanel);
        tabs.addTab("HTTP", httpPanel);
        tabs.addTab("Arguments", argPanel);
        tabs.addTab("All events", eventsPanel);
        setContentPane(tabs);
        setMinimumSize(new Dimension(760, 460));
        setSize(1100, 680);
        setLocationRelativeTo(owner);
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
                panel.shutdown();
                activityPanel.shutdown();
                timelinePanel.shutdown();
                callPanel.shutdown();
                httpPanel.shutdown();
                argPanel.shutdown();
                eventsPanel.shutdown();
                synchronized (DynamicDumpDialog.class) {
                    if (current == DynamicDumpDialog.this) {
                        current = null;
                    }
                }
            }
        });
    }

    public static synchronized void logArguments(Frame owner, RemoteJarArchive archive, String target) {
        open(owner, archive);
        ((JTabbedPane) current.getContentPane()).setSelectedComponent(current.argPanel);
        current.argPanel.log(target);
    }

    public static synchronized void open(Frame owner, RemoteJarArchive archive) {
        if (current != null && current.isDisplayable() && current.archive == archive) {
            current.toFront();
            current.requestFocus();
            return;
        }
        if (current != null) {
            current.dispose();
        }
        current = new DynamicDumpDialog(owner, archive);
        current.setVisible(true);
    }
}
