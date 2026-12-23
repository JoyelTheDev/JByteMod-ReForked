package me.grax.jbytemod.ui;

import de.xbrowniecodez.jbytemod.Main;
import de.xbrowniecodez.jbytemod.JByteMod;
import me.grax.jbytemod.utils.ErrorDisplay;
import dev.joyel.attach.DynamicDumpDialog;
import dev.joyel.attach.RemoteJarArchive;
import dev.joyel.nbridge.NativeBridgeDialog;
import dev.joyel.nbridge.NativeHost;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import me.grax.jbytemod.utils.gui.Icons;

import javax.swing.*;
import java.awt.event.ActionListener;
import java.util.Map;
import java.util.concurrent.ExecutionException;

public class EditorToolBar extends JToolBar {
    private static final int ICON_SIZE = 20;
    private final MainMenuBar menubar;
    private JButton reloadButton;
    private JButton applyButton;
    private JToggleButton freezeButton;

    public EditorToolBar(JByteMod jbm) {
        this.menubar = (MainMenuBar) jbm.getJMenuBar();
        this.setFloatable(false);
        if (!menubar.isAgent()) {
            this.add(makeNavigationButton(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("load"), getIcon("load"), e -> {
                menubar.openLoadDialogue();
            }));
            this.add(makeNavigationButton(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("save"), getIcon("save"), e -> {
                if (menubar.getLastFile() != null) {
                    jbm.saveFile(menubar.getLastFile());
                } else {
                    menubar.openSaveDialogue();
                }
            }));
        } else {
            reloadButton = makeNavigationButton(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("reload"), getIcon("reload"), e -> {
                jbm.refreshAgentClasses();
            });
            this.add(reloadButton);
            applyButton = makeNavigationButton(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("apply"), getIcon("apply"), e -> {
                jbm.applyChangesAgent();
            });
            this.add(applyButton);
            if (jbm.getJarArchive() instanceof RemoteJarArchive) {
                freezeButton = new JToggleButton(getIcon("freeze"));
                freezeButton.setToolTipText("Freeze connected JVM");
                freezeButton.setFocusable(false);
                freezeButton.putClientProperty("JButton.buttonType", "toolBarButton");
                freezeButton.addActionListener(e -> setFrozen(jbm));
                this.add(freezeButton);
                this.add(makeNavigationButton("Detach from connected JVM", getIcon("detach"), e -> {
                    jbm.detachAttachedJvm();
                }));
                this.add(makeNavigationButton("Terminate connected JVM", getIcon("terminate"), e -> {
                    jbm.terminateAttachedJvm();
                }));
                this.add(makeNavigationButton("Dynamic class dump", getIcon("dump"), e -> {
                    if (jbm.getJarArchive() instanceof RemoteJarArchive archive) {
                        DynamicDumpDialog.open(jbm, archive);
                    }
                }));
            }
        }
        this.addSeparator();
        this.add(makeNavigationButton(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("search"), getIcon("search"), e -> {
            menubar.searchLDC();
        }));
        this.addSeparator();
        this.add(makeNavigationButton("Bytecode VM mapper", getIcon("vmmap"), e -> new dev.joyel.vmmap.VmMapperDialog(jbm,
                jbm.getJarArchive() == null || jbm.getJarArchive().getClasses() == null
                        ? Map.of() : jbm.getJarArchive().getClasses(), jbm::selectMethod)));
        this.add(makeNavigationButton("Access Helper", getIcon("access"), e -> {
            new JAccessHelper().setVisible(true);
        }));
        this.add(makeNavigationButton("Native bridge", getIcon("native"), e -> {
            NativeBridgeDialog.open(jbm, new NativeHost() {
                @Override
                public Map<String, ClassNode> classes() {
                    return jbm.getJarArchive() == null || jbm.getJarArchive().getClasses() == null
                            ? Map.of() : jbm.getJarArchive().getClasses();
                }

                @Override
                public Map<String, byte[]> resources() {
                    return jbm.getJarArchive() == null || jbm.getJarArchive().getOutput() == null
                            ? Map.of() : jbm.getJarArchive().getOutput();
                }

                @Override
                public void goTo(ClassNode classNode, MethodNode methodNode) {
                    jbm.selectMethod(classNode, methodNode);
                }
            });
        }));
        this.add(makeNavigationButton("Attach to other process", getIcon("plug"), e -> {
            menubar.openProcessSelection();
        }));
    }

    private Icon getIcon(String name) {
        return Icons.svg(name, ICON_SIZE);
    }

    private void setFrozen(JByteMod jbm) {
        if (!(jbm.getJarArchive() instanceof RemoteJarArchive archive)) {
            freezeButton.setSelected(false);
            return;
        }
        boolean frozen = freezeButton.isSelected();
        freezeButton.setEnabled(false);
        setTargetActionsEnabled(false);
        new SwingWorker<Void, Void>() {
            @Override
            protected Void doInBackground() throws Exception {
                archive.setFrozen(frozen);
                return null;
            }

            @Override
            protected void done() {
                boolean succeeded = false;
                try {
                    get();
                    showAttachedJvmFrozen(frozen);
                    succeeded = true;
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    freezeButton.setSelected(!frozen);
                } catch (ExecutionException exception) {
                    freezeButton.setSelected(!frozen);
                    Throwable cause = exception.getCause() == null ? exception : exception.getCause();
                    new ErrorDisplay(cause);
                } finally {
                    freezeButton.setEnabled(true);
                    if (!frozen || !succeeded) {
                        setTargetActionsEnabled(true);
                    }
                }
            }
        }.execute();
    }

    public void showAttachedJvmFrozen(boolean frozen) {
        if (freezeButton == null) {
            return;
        }
        freezeButton.setSelected(frozen);
        freezeButton.setToolTipText(frozen ? "Resume connected JVM" : "Freeze connected JVM");
        freezeButton.setIcon(getIcon(frozen ? "resume" : "freeze"));
        freezeButton.setEnabled(true);
        setTargetActionsEnabled(!frozen);
    }

    private void setTargetActionsEnabled(boolean enabled) {
        if (reloadButton != null) {
            reloadButton.setEnabled(enabled);
        }
        if (applyButton != null) {
            applyButton.setEnabled(enabled);
        }
    }

    protected JButton makeNavigationButton(String action, Icon i, ActionListener a) {
        JButton button = new JButton(i);
        button.setToolTipText(action);
        button.addActionListener(a);
        button.setFocusable(false);
        button.putClientProperty("JButton.buttonType", "toolBarButton");
        return button;
    }
}
