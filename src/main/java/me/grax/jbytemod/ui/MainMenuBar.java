package me.grax.jbytemod.ui;

import dev.joyel.editor.EditorExtras;
import android.util.Patterns;
import com.sun.tools.attach.VirtualMachine;
import com.sun.tools.attach.VirtualMachineDescriptor;
import de.xbrowniecodez.jbytemod.Main;
import de.xbrowniecodez.jbytemod.JByteMod;
import de.xbrowniecodez.jbytemod.plugin.Plugin;
import de.xbrowniecodez.jbytemod.ui.StringDecryptorDialog;
import dev.joyel.ui.VMSandboxDialog;
import dev.joyel.constpool.ConstantPoolMenuIntegration;
import dev.joyel.hierarchy.HierarchyMenuIntegration;
import dev.joyel.methodgraph.MethodGraphMenuIntegration;
import dev.joyel.pattern.ui.PatternMenuIntegration;
import dev.joyel.theme.ui.ThemeMenuIntegration;
import dev.joyel.mapping.ui.MappingMenuIntegration;
import me.grax.jbytemod.undo.MethodUndoManager;
import me.grax.jbytemod.res.LanguageRes;
import me.grax.jbytemod.res.Option;
import me.grax.jbytemod.res.Options;
import me.grax.jbytemod.ui.dialogue.ClassEditorDialog;
import me.grax.jbytemod.ui.lists.entries.SearchEntry;
import me.grax.jbytemod.utils.BytecodeCleanup;
import me.grax.jbytemod.utils.ErrorDisplay;
import me.grax.jbytemod.utils.TextUtils;
import me.grax.jbytemod.utils.attach.AttachUtils;
import me.grax.jbytemod.utils.gui.LookUtils;
import me.grax.jbytemod.utils.list.LazyListModel;
import me.grax.jbytemod.ui.xref.XrefStatsFrame;
import me.grax.jbytemod.xref.XrefManager;
import dev.joyel.tutorial.TutorialMenuIntegration;
import org.apache.commons.io.IOUtils;
import org.objectweb.asm.tree.*;

import javax.swing.*;
import dev.joyel.search.GlobalSearchPanel;
import dev.joyel.ui.metrics.MetricsPanel;
import dev.joyel.ui.script.ScriptConsolePanel;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.awt.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.io.File;
import java.util.*;
import java.util.List;

public class MainMenuBar extends JMenuBar {

    private static final Icon searchIcon = new ImageIcon(MainMenuBar.class.getResource("/resources/search.png"));
    private JByteMod jbm;
    private File lastFile;
    private JMenu settingsMenu;
    private java.lang.ref.WeakReference<me.grax.jbytemod.JarArchive> lastSaveArchive = new java.lang.ref.WeakReference<>(null);
    private boolean agent;

    public MainMenuBar(JByteMod jam, boolean agent) {
        this.jbm = jam;
        this.agent = agent;
        this.initFileMenu();
        this.initEditMenu();
        PatternMenuIntegration.installInto(this, jam);
        File themeDir = new File(System.getProperty("user.home"), ".jbytemod" + File.separator + "themes");
        ThemeMenuIntegration.installInto(this, jam, themeDir);
        MethodGraphMenuIntegration.installInto(this, jam);
        HierarchyMenuIntegration.installInto(this, jam);
        ConstantPoolMenuIntegration.installInto(this, jam);
        TutorialMenuIntegration.installInto(this, jam);
        groupMenus();
    }

    private void groupMenus() {
        Map<String, JMenu> menus = new HashMap<>();
        for (int i = 0; i < getMenuCount(); i++) {
            menus.put(getMenu(i).getText(), getMenu(i));
        }
        JMenu analyze = new JMenu("Analyze");
        for (String name : new String[]{"Xreference", "Pattern", "Graph", "Hierarchy", "Constants"}) {
            analyze.add(menus.get(name));
        }
        add(analyze, 3);
        settingsMenu.addSeparator();
        settingsMenu.add(menus.get("Themes"));
    }

    private void initEditMenu() {
        JMenu edit = new JMenu("Edit");

        JMenuItem undo = new JMenuItem("Undo");
        undo.setAccelerator(KeyStroke.getKeyStroke('Z', Toolkit.getDefaultToolkit().getMenuShortcutKeyMask()));
        undo.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                me.grax.jbytemod.ui.lists.InstructionList cl = jbm.getCodeList();
                if (cl != null) {
                    org.objectweb.asm.tree.MethodNode mn = cl.getCurrentMethod();
                    if (mn != null) {
                        if (MethodUndoManager.get(mn).undo(mn)) {
                            me.lpk.util.OpUtils.clearLabelCache();
                            cl.loadInstructions(mn);
                            Main.INSTANCE.getLogger().log("Undo applied.");
                        } else {
                            Main.INSTANCE.getLogger().log("Nothing to undo.");
                        }
                    }
                }
            }
        });
        edit.add(undo);

        JMenuItem redo = new JMenuItem("Redo");
        redo.setAccelerator(KeyStroke.getKeyStroke('Y', Toolkit.getDefaultToolkit().getMenuShortcutKeyMask()));
        redo.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                me.grax.jbytemod.ui.lists.InstructionList cl = jbm.getCodeList();
                if (cl != null) {
                    org.objectweb.asm.tree.MethodNode mn = cl.getCurrentMethod();
                    if (mn != null) {
                        if (MethodUndoManager.get(mn).redo(mn)) {
                            me.lpk.util.OpUtils.clearLabelCache();
                            cl.loadInstructions(mn);
                            Main.INSTANCE.getLogger().log("Redo applied.");
                        } else {
                            Main.INSTANCE.getLogger().log("Nothing to redo.");
                        }
                    }
                }
            }
        });
        edit.add(redo);

        this.add(edit);
    }

    private void initFileMenu() {
        JMenu file = new JMenu(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("file"));
        if (!agent) {
            JMenuItem save = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("save"));
            JMenuItem saveas = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("save_as"));
            JMenuItem load = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("load"));
            load.addActionListener(new ActionListener() {
                public void actionPerformed(ActionEvent e) {
                    openLoadDialogue();
                }
            });
            save.addActionListener(new ActionListener() {
                public void actionPerformed(ActionEvent e) {
                    if (lastFile != null && lastSaveArchive.get() == jbm.getJarArchive()) {
                        jbm.saveFile(lastFile);
                    } else {
                        openSaveDialogue();
                    }
                }
            });
            saveas.addActionListener(new ActionListener() {
                public void actionPerformed(ActionEvent e) {
                    openSaveDialogue();
                }
            });
            save.setAccelerator(KeyStroke.getKeyStroke('S', Toolkit.getDefaultToolkit().getMenuShortcutKeyMask()));
            load.setAccelerator(KeyStroke.getKeyStroke('N', Toolkit.getDefaultToolkit().getMenuShortcutKeyMask()));
            file.add(save);
            file.add(saveas);
            file.add(load);
        } else {
            JMenuItem refresh = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("refresh"));
            refresh.addActionListener(new ActionListener() {
                public void actionPerformed(ActionEvent e) {
                    jbm.refreshAgentClasses();
                }
            });
            file.add(refresh);
            JMenuItem apply = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("apply"));
            apply.addActionListener(new ActionListener() {
                public void actionPerformed(ActionEvent e) {
                    jbm.applyChangesAgent();
                }
            });
            file.add(apply);
        }
        this.add(file);

        JMenu search = new JMenu(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("search"));
        JMenuItem metricsItem = new JMenuItem("Metrics Panel");
        metricsItem.setAccelerator(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_F8, 0));
        metricsItem.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                openMetricsPanel();
            }
        });
        search.add(metricsItem);
        JMenuItem scriptConsole = new JMenuItem("Script Console");
        scriptConsole.setAccelerator(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_F9, 0));
        scriptConsole.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                openScriptConsole();
            }
        });
        search.add(scriptConsole);
        JMenuItem globalSearch = new JMenuItem("Global Search (Regex)");
        globalSearch.setAccelerator(KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_F, java.awt.event.InputEvent.CTRL_DOWN_MASK | java.awt.event.InputEvent.SHIFT_DOWN_MASK));
        globalSearch.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                openGlobalSearch();
            }
        });
        search.add(globalSearch);
        search.addSeparator();
        JMenuItem ldc = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("search_ldc"));
        ldc.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                searchLDC();
            }
        });

        search.add(ldc);
        JMenuItem field = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("search_field"));
        field.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                searchField();
            }
        });

        search.add(field);
        JMenuItem method = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("search_method"));
        method.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                searchMethod();
            }
        });

        search.add(method);
        JMenuItem replace = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("replace_ldc"));
        replace.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                replaceLDC();
            }
        });

        search.add(replace);
        this.add(search);
        JMenu utils = new JMenu(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("utils"));
        JMenuItem accman = new JMenuItem("Access Helper");
        accman.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                new JAccessHelper().setVisible(true);
            }
        });
        utils.add(accman);
        JMenuItem attach = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("attach"));
        attach.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                openProcessSelection();
            }
        });
        utils.add(attach);
        JMenu obf = new JMenu("Obfuscation Analysis");
        utils.add(obf);
        JMenuItem nameobf = new JMenuItem("Name Obfuscation");
        nameobf.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (jbm.getJarArchive() != null)
                    new JNameObfAnalysis(jbm.getJarArchive().getClasses()).setVisible(true);
            }
        });
        obf.add(nameobf);
        JMenuItem methodobf = new JMenuItem("Method Obfuscation");
        methodobf.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (jbm.getJarArchive() != null)
                    new JMethodObfAnalysis(jbm.getJarArchive().getClasses()).setVisible(true);
            }
        });
        obf.add(methodobf);
        this.add(utils);
        JMenu tree = new JMenu("Tree");
        utils.add(tree);
        JMenuItem rltree = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("tree_reload"));
        rltree.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                jbm.getJarTree().refreshTree(jbm.getJarArchive());
            }
        });
        tree.add(rltree);
        JMenuItem collapse = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("collapse_all"));
        collapse.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                jbm.getJarTree().collapseAll();
            }
        });
        tree.add(collapse);
        JMenu searchUtils = new JMenu(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("search"));
        utils.add(searchUtils);
        JMenuItem url = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("url_search"));
        url.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                jbm.getSearchList().searchForPatternRegex(Patterns.AUTOLINK_WEB_URL);
            }
        });
        searchUtils.add(url);
        JMenuItem email = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("email_search"));
        email.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                jbm.getSearchList().searchForPatternRegex(Patterns.EMAIL_ADDRESS);
            }
        });
        searchUtils.add(email);

        JMenu deobfTools = new JMenu(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("deobf_tools"));
        utils.add(deobfTools);

        JMenuItem findSF = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("find_sourcefiles"));
        findSF.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(final ActionEvent e) {
                if (jbm.getJarArchive() == null) return;
                final JPanel panel = new JPanel(new BorderLayout(5, 5));
                final JPanel input = new JPanel(new GridLayout(0, 1));
                final JPanel labels = new JPanel(new GridLayout(0, 1));
                panel.add(labels, "West");
                panel.add(input, "Center");
                labels.add(new JLabel(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("find_sourcefiles_input_name")));
                final JTextField sf = new JTextField();
                input.add(sf);
                if (JOptionPane.showConfirmDialog(Main.INSTANCE.getJByteMod(), panel, Main.INSTANCE.getJByteMod().getLanguageRes().getResource("find_sourcefiles"), 2) == 0 && !sf.getText().isEmpty()) {
                    jbm.getSearchList().searchForSF(sf.getText());
                }
            }
        });
        search.add(findSF);

        JMenuItem findClass = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("find_class_by_name"));
        findClass.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(final ActionEvent e) {
                if (jbm.getJarArchive().getClasses() == null) return;
                final JPanel panel = new JPanel(new BorderLayout(5, 5));
                final JPanel input = new JPanel(new GridLayout(0, 1));
                final JPanel labels = new JPanel(new GridLayout(0, 1));
                panel.add(labels, "West");
                panel.add(input, "Center");
                labels.add(new JLabel(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("find_class_input_name")));
                final JTextField cst = new JTextField();
                input.add(cst);
                if (JOptionPane.showConfirmDialog(Main.INSTANCE.getJByteMod(), panel, Main.INSTANCE.getJByteMod().getLanguageRes().getResource("find_class_by_name"), 2) == 0 && !cst.getText().isEmpty()) {
                    LazyListModel<SearchEntry> model = new LazyListModel<SearchEntry>();
                    for (final ClassNode cn : jbm.getJarArchive().getClasses().values()) {
                        if (cn.name != null && cn.name.contains(cst.getText())) {
                            SearchEntry se = new SearchEntry(cn, cn.methods.get(0), TextUtils.escape(TextUtils.max(cn.name, 100)));
                            se.setText(TextUtils.toHtml(TextUtils.escape(TextUtils.max(cn.name, 100))));
                            model.addElement(se);
                        }
                    }
                    jbm.getSearchList().setModel(model);
                }
            }
        });
        search.add(findClass);

        JMenuItem clazz_main = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("find_main_class"));
        clazz_main.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(final ActionEvent e) {
                if (jbm.getJarArchive().getClasses() == null) return;
                LazyListModel<SearchEntry> model = new LazyListModel<SearchEntry>();
                for (final ClassNode c : jbm.getJarArchive().getClasses().values()) {
                    for (final MethodNode m : c.methods) {
                        if (m.name.equals("main") && m.desc.equals("([Ljava/lang/String;)V")) {
                            model.addElement(new SearchEntry(c, m, TextUtils.escape(TextUtils.max(c.name, 100))));
                        }
                    }
                }
                jbm.getSearchList().setModel(model);
            }
        });
        searchUtils.add(clazz_main);

        JMenuItem optimize_peephole = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("optimize_peephole"));
        optimize_peephole.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(final ActionEvent e) {
                if (jbm.getJarArchive() != null && jbm.getJarArchive().getClasses() != null) {
                    int count = BytecodeCleanup.mergeTrapHandler(jbm.getJarArchive().getClasses()) + BytecodeCleanup.rearrangeGoto(jbm.getJarArchive().getClasses()) + BytecodeCleanup.foldConstant(jbm.getJarArchive().getClasses()) + BytecodeCleanup.removeUnconditionalSwitch(jbm.getJarArchive().getClasses());
                    JOptionPane.showMessageDialog(null, "Optimized " + count + " places.", Main.INSTANCE.getJByteMod().getLanguageRes().getResource("optimize_peephole"), JOptionPane.INFORMATION_MESSAGE);
                } else { canNotFindFile(); }
            }
        });
        deobfTools.add(optimize_peephole);

        JMenuItem show_code = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("show_code"));
        show_code.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(final ActionEvent e) {
                if (jbm.getJarArchive() != null && jbm.getJarArchive().getClasses() != null) {
                    BytecodeCleanup.fixSignature(jbm.getJarArchive().getClasses());
                    BytecodeCleanup.removeSyntheticBridge(jbm.getJarArchive().getClasses());
                    BytecodeCleanup.removeLineNumber(jbm.getJarArchive().getClasses());
                    BytecodeCleanup.removeLocalVariable(jbm.getJarArchive().getClasses());
                    BytecodeCleanup.removeIllegalVarargs(jbm.getJarArchive().getClasses());
                    JOptionPane.showMessageDialog(null, "Finished showing codes.", Main.INSTANCE.getJByteMod().getLanguageRes().getResource("show_code"), JOptionPane.INFORMATION_MESSAGE);
                } else { canNotFindFile(); }
            }
        });
        deobfTools.add(show_code);

        JMenuItem signatureFix = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("signaturefix"));
        signatureFix.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(final ActionEvent e) {
                if (jbm.getJarArchive() != null && jbm.getJarArchive().getClasses() != null) {
                    BytecodeCleanup.fixSignature(jbm.getJarArchive().getClasses());
                    JOptionPane.showMessageDialog(null, Main.INSTANCE.getJByteMod().getLanguageRes().getResource("finish_tip"), Main.INSTANCE.getJByteMod().getLanguageRes().getResource("signaturefix"), JOptionPane.INFORMATION_MESSAGE);
                } else { canNotFindFile(); }
            }
        });
        deobfTools.add(signatureFix);

        JMenuItem access_fix = new JMenuItem("Synthetic Bridge Fixer");
        access_fix.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(final ActionEvent e) {
                if (jbm.getJarArchive() != null && jbm.getJarArchive().getClasses() != null) {
                    BytecodeCleanup.removeSyntheticBridge(jbm.getJarArchive().getClasses());
                    JOptionPane.showMessageDialog(null, Main.INSTANCE.getJByteMod().getLanguageRes().getResource("finish_tip"), "Synthetic Bridge Fixer", JOptionPane.INFORMATION_MESSAGE);
                } else { canNotFindFile(); }
            }
        });
        deobfTools.add(access_fix);

        JMenuItem linenumber_remove = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("line_number_remove"));
        linenumber_remove.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(final ActionEvent e) {
                if (jbm.getJarArchive() != null && jbm.getJarArchive().getClasses() != null) {
                    BytecodeCleanup.removeLineNumber(jbm.getJarArchive().getClasses());
                    JOptionPane.showMessageDialog(null, Main.INSTANCE.getJByteMod().getLanguageRes().getResource("finish_tip"), Main.INSTANCE.getJByteMod().getLanguageRes().getResource("line_number_remove"), JOptionPane.INFORMATION_MESSAGE);
                } else { canNotFindFile(); }
            }
        });
        deobfTools.add(linenumber_remove);

        JMenuItem local_variable_remove = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("local_variable_remove"));
        local_variable_remove.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(final ActionEvent e) {
                if (jbm.getJarArchive() != null && jbm.getJarArchive().getClasses() != null) {
                    BytecodeCleanup.removeLocalVariable(jbm.getJarArchive().getClasses());
                    JOptionPane.showMessageDialog(null, Main.INSTANCE.getJByteMod().getLanguageRes().getResource("finish_tip"), Main.INSTANCE.getJByteMod().getLanguageRes().getResource("local_variable_remove"), JOptionPane.INFORMATION_MESSAGE);
                } else { canNotFindFile(); }
            }
        });
        deobfTools.add(local_variable_remove);

        JMenuItem illegal_varargs_remove = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("illegal_varargs_remove"));
        illegal_varargs_remove.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(final ActionEvent e) {
                if (jbm.getJarArchive() != null && jbm.getJarArchive().getClasses() != null) {
                    BytecodeCleanup.removeIllegalVarargs(jbm.getJarArchive().getClasses());
                    JOptionPane.showMessageDialog(null, Main.INSTANCE.getJByteMod().getLanguageRes().getResource("finish_tip"), Main.INSTANCE.getJByteMod().getLanguageRes().getResource("illegal_varargs_remove"), JOptionPane.INFORMATION_MESSAGE);
                } else { canNotFindFile(); }
            }
        });
        deobfTools.add(illegal_varargs_remove);

        JMenuItem illegal_invisible_annotations = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("illegal_invisible_annotations"));
        illegal_invisible_annotations.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(final ActionEvent e) {
                if (jbm.getJarArchive() != null && jbm.getJarArchive().getClasses() != null) {
                    BytecodeCleanup.removeIllegalInvisibleAnnotations(jbm.getJarArchive().getClasses());
                    JOptionPane.showMessageDialog(null, Main.INSTANCE.getJByteMod().getLanguageRes().getResource("finish_tip"), Main.INSTANCE.getJByteMod().getLanguageRes().getResource("illegal_invisible_annotations"), JOptionPane.INFORMATION_MESSAGE);
                } else { canNotFindFile(); }
            }
        });
        deobfTools.add(illegal_invisible_annotations);

        JMenuItem fold_constant = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("fold_constant"));
        fold_constant.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(final ActionEvent e) {
                if (jbm.getJarArchive() != null && jbm.getJarArchive().getClasses() != null) {
                    JOptionPane.showMessageDialog(null, "Folded " + BytecodeCleanup.foldConstant(jbm.getJarArchive().getClasses()) + " constants.", Main.INSTANCE.getJByteMod().getLanguageRes().getResource("fold_constant"), JOptionPane.INFORMATION_MESSAGE);
                } else { canNotFindFile(); }
            }
        });
        deobfTools.add(fold_constant);

        JMenuItem rearrange_goto = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("rearrange_goto"));
        rearrange_goto.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(final ActionEvent e) {
                if (jbm.getJarArchive() != null && jbm.getJarArchive().getClasses() != null) {
                    JOptionPane.showMessageDialog(null, "Rearranged " + BytecodeCleanup.rearrangeGoto(jbm.getJarArchive().getClasses()) + " goto blocks.", Main.INSTANCE.getJByteMod().getLanguageRes().getResource("rearrange_goto"), JOptionPane.INFORMATION_MESSAGE);
                } else { canNotFindFile(); }
            }
        });
        deobfTools.add(rearrange_goto);

        JMenuItem merge_trap_handler = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("merge_trap_handler"));
        merge_trap_handler.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(final ActionEvent e) {
                if (jbm.getJarArchive() != null && jbm.getJarArchive().getClasses() != null) {
                    JOptionPane.showMessageDialog(null, "Removed " + BytecodeCleanup.mergeTrapHandler(jbm.getJarArchive().getClasses()) + " duplicate handlers.", Main.INSTANCE.getJByteMod().getLanguageRes().getResource("merge_trap_handler"), JOptionPane.INFORMATION_MESSAGE);
                } else { canNotFindFile(); }
            }
        });
        deobfTools.add(merge_trap_handler);

        JMenuItem remove_unconditional_switch = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("remove_unconditional_switch"));
        remove_unconditional_switch.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(final ActionEvent e) {
                if (jbm.getJarArchive() != null && jbm.getJarArchive().getClasses() != null) {
                    JOptionPane.showMessageDialog(null, "Removed " + BytecodeCleanup.removeUnconditionalSwitch(jbm.getJarArchive().getClasses()) + " unconditional switch(es).", Main.INSTANCE.getJByteMod().getLanguageRes().getResource("remove_unconditional_switch"), JOptionPane.INFORMATION_MESSAGE);
                } else { canNotFindFile(); }
            }
        });
        deobfTools.add(remove_unconditional_switch);

        JMenuItem sourceRename = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("rename_sourcefiles"));
        sourceRename.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(final ActionEvent e) {
                if (jbm.getJarArchive().getClasses() == null) return;
                if (JOptionPane.showConfirmDialog(null, Main.INSTANCE.getJByteMod().getLanguageRes().getResource("rename_sourcefiles_warnning"), Main.INSTANCE.getJByteMod().getLanguageRes().getResource("confirm"), 0) == 0) {
                    int i = 0;
                    for (final ClassNode c : jbm.getJarArchive().getClasses().values()) {
                        c.sourceFile = "Class" + i++ + ".java";
                    }
                }
            }
        });
        deobfTools.add(sourceRename);

        JMenuItem stringDecryptor = new JMenuItem("String Decryptor...");
        stringDecryptor.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (jbm.getJarArchive() != null && jbm.getJarArchive().getClasses() != null) {
                    StringDecryptorDialog.open(jbm);
                } else { canNotFindFile(); }
            }
        });
        deobfTools.add(stringDecryptor);

        JMenuItem vmSandbox = new JMenuItem("VM Sandbox...");
        vmSandbox.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (jbm.getJarArchive() != null && jbm.getJarArchive().getClasses() != null) {
                    VMSandboxDialog.open(jbm);
                } else { canNotFindFile(); }
            }
        });
        deobfTools.add(vmSandbox);

        settingsMenu = getSettings();
        this.add(settingsMenu);
        JMenu help = new JMenu(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("help"));
        JMenuItem about = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("about"));
        about.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                try {
                    new JAboutFrame(jbm).setVisible(true);
                } catch (Exception ex) {
                    new ErrorDisplay(ex);
                }
            }
        });
        help.add(about);
        JMenuItem licenses = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("licenses"));
        licenses.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                try {
                    JFrame jf = new JFrame();
                    jf.setBounds(100, 100, 700, 800);
                    jf.add(new JScrollPane(new JTextArea(IOUtils.toString(MainMenuBar.class.getResourceAsStream("/resources/LICENSES")))));
                    jf.setTitle(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("licenses"));
                    jf.setVisible(true);
                } catch (Exception ex) {
                    new ErrorDisplay(ex);
                }
            }
        });
        help.add(licenses);
        this.add(help);

        JMenu debugMenu = new JMenu("Debugger");
        JMenuItem jdwpConnect = new JMenuItem("JDWP Debugger...");
        jdwpConnect.setAccelerator(KeyStroke.getKeyStroke('D', Toolkit.getDefaultToolkit().getMenuShortcutKeyMask()));
        jdwpConnect.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                de.xbrowniecodez.jbytemod.jdwp.ui.JdwpPanel panel =
                        de.xbrowniecodez.jbytemod.jdwp.ui.JdwpPanel.getInstance(jbm);
                panel.setVisible(true);
                panel.toFront();
            }
        });
        debugMenu.add(jdwpConnect);

        JMenuItem jdwpDisconnect = new JMenuItem("Disconnect JDWP");
        jdwpDisconnect.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                de.xbrowniecodez.jbytemod.jdwp.JdwpSessionManager.getInstance().disconnect();
                JOptionPane.showMessageDialog(jbm, "JDWP session disconnected.", "Debugger", JOptionPane.INFORMATION_MESSAGE);
            }
        });
        debugMenu.add(jdwpDisconnect);
        this.add(debugMenu);

        JMenu xrefMenu = new JMenu("Xreference");
        JMenuItem xrefStats = new JMenuItem("Xref Statistics...");
        xrefStats.setAccelerator(KeyStroke.getKeyStroke('X', Toolkit.getDefaultToolkit().getMenuShortcutKeyMask()));
        xrefStats.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                new XrefStatsFrame(jbm).setVisible(true);
            }
        });
        xrefMenu.add(xrefStats);

        JMenuItem rebuildXref = new JMenuItem("Rebuild Xref Index");
        rebuildXref.addActionListener(new ActionListener() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (jbm.getJarArchive() == null) {
                    JOptionPane.showMessageDialog(jbm, "No file loaded.", "Xref", JOptionPane.WARNING_MESSAGE);
                    return;
                }
                rebuildXref.setEnabled(false);
                rebuildXref.setText("Building...");
                XrefManager.getInstance().buildAsync(jbm.getJarArchive(), () -> {
                        rebuildXref.setText("Rebuild Xref Index");
                        rebuildXref.setEnabled(true);
                        me.grax.jbytemod.xref.XrefMap map = XrefManager.getInstance().getCurrentMap();
                        if (map == null) {
                            JOptionPane.showMessageDialog(jbm, "The xref index could not be built.",
                                    "Xref Index", JOptionPane.WARNING_MESSAGE);
                            return;
                        }
                        JOptionPane.showMessageDialog(jbm,
                                "Xref index rebuilt.\n" +
                                        map.getAllMemberRefs().size() + " member refs\n" +
                                        map.getAllClassRefs().size() + " class refs",
                                "Xref Index Ready", JOptionPane.INFORMATION_MESSAGE);
                    });
            }
        });
        xrefMenu.add(rebuildXref);
        this.add(xrefMenu);
    }

    protected void canNotFindFile() {
        JOptionPane.showMessageDialog(null, "Can't find the target file, are you sure you have loaded the file already?", "Warn", JOptionPane.ERROR_MESSAGE);
    }

    public void openProcessSelection() {
        try {
            List<VirtualMachineDescriptor> list = new ArrayList<>(VirtualMachine.list());
            String currentPid = Long.toString(ProcessHandle.current().pid());
            list.removeIf(descriptor -> descriptor.id().equals(currentPid));
            VirtualMachine vm = null;
            if (list.isEmpty()) {
                String pid = JOptionPane.showInputDialog(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("no_vm_found"));
                if (pid != null && !pid.isEmpty()) {
                    vm = AttachUtils.getVirtualMachine(Integer.parseInt(pid.trim()));
                }
            } else {
                JProcessSelection gui = new JProcessSelection(list);
                gui.setVisible(true);
                if (gui.getPid() != 0) {
                    vm = AttachUtils.getVirtualMachine(gui.getPid());
                }
            }
            if (vm != null) {
                jbm.attachTo(vm);
            }
        } catch (UnsatisfiedLinkError exception) {
            JOptionPane.showMessageDialog(null, "Failed to attach. Please use JDK as runtime.");
        } catch (Throwable t) {
            Throwable cause = t;
            while (cause.getCause() != null && cause.getCause() != cause) {
                cause = cause.getCause();
            }
            if (cause.getMessage() != null) {
                JOptionPane.showMessageDialog(null, "Failed to attach: " + cause.getMessage());
            } else {
                new ErrorDisplay(t);
            }
        }
    }

    private JMenu getSettings() {
        JMenu settings = new JMenu(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("settings"));
        LanguageRes lr = Main.INSTANCE.getJByteMod().getLanguageRes();
        Options o = Main.INSTANCE.getJByteMod().getOptions();
        HashMap<String, JMenu> menus = new LinkedHashMap<String, JMenu>();
        HashMap<String, JMenu> roots = new LinkedHashMap<String, JMenu>();
        for (Option op : o.bools) {
            String group = op.getGroup();
            String[] groups = group.split("_");
            JMenu menu = null;
            if (menus.containsKey(group)) {
                menu = menus.get(group);
            } else {
                String full = "";
                for (String g : groups) {
                    if (!full.isEmpty()) full += "_";
                    full += g;
                    if (menus.containsKey(full)) { menu = menus.get(full); continue; }
                    if (menu == null) {
                        menu = new JMenu(lr.getResource(g + "_group"));
                        roots.put(full, menu);
                        menus.put(full, menu);
                    } else {
                        JMenu subMenu = new JMenu(lr.getResource(g + "_group"));
                        menu.add(subMenu);
                        menu = subMenu;
                        menus.put(full, menu);
                    }
                }
            }
            switch (op.getType()) {
                case BOOLEAN:
                    JCheckBoxMenuItem jmi = new JCheckBoxMenuItem(lr.getResource(op.getName()), op.getBoolean());
                    jmi.addActionListener(new ActionListener() {
                        @Override
                        public void actionPerformed(ActionEvent e) {
                            op.setValue(jmi.isSelected());
                            o.save();
                            if (op.getName().equals("use_dark_theme")) LookUtils.changeTheme();
                            if (op.getName().equals("show_minimap") || op.getName().equals("show_breadcrumbs")) EditorExtras.fireChanged();
                        }
                    });
                    menu.add(jmi);
                    break;
                case STRING:
                    JMenu jm = new JMenu(lr.getResource(op.getName()));
                    JTextField jtf = new JTextField(op.getString());
                    jtf.setPreferredSize(new Dimension(Math.max((int) jtf.getPreferredSize().getWidth(), 128), (int) jtf.getPreferredSize().getHeight()));
                    jm.add(Box.createHorizontalGlue());
                    jm.add(jtf);
                    jtf.addFocusListener(new FocusAdapter() {
                        public void focusLost(FocusEvent e) { op.setValue(jtf.getText()); o.save(); }
                    });
                    menu.add(jm);
                    break;
                case INT:
                    jm = new JMenu(lr.getResource(op.getName()));
                    JFormattedTextField jnf = ClassEditorDialog.createNumberField(Integer.class, 0, Integer.MAX_VALUE);
                    jnf.setValue(op.getInteger());
                    jnf.setPreferredSize(new Dimension(Math.max((int) jnf.getPreferredSize().getWidth(), 64), (int) jnf.getPreferredSize().getHeight()));
                    jm.add(jnf);
                    jnf.addFocusListener(new FocusAdapter() {
                        public void focusLost(FocusEvent e) { op.setValue((int) jnf.getValue()); o.save(); }
                    });
                    menu.add(jm);
                    break;
                default:
                    break;
            }
        }
        for (JMenu m : roots.values()) settings.add(m);
        return settings;
    }

    protected void openMetricsPanel() {
        if (jbm.getTabbedPane() == null) return;
        JTabbedPane tp = jbm.getTabbedPane();
        for (int i = 0; i < tp.getTabCount(); i++) {
            if ("Metrics".equals(tp.getTitleAt(i))) {
                tp.setSelectedIndex(i);
                return;
            }
        }
    }

    protected void openScriptConsole() {
        if (jbm.getTabbedPane() == null) return;
        JTabbedPane tp = jbm.getTabbedPane();
        for (int i = 0; i < tp.getTabCount(); i++) {
            if ("Script Console".equals(tp.getTitleAt(i))) {
                tp.setSelectedIndex(i);
                Component comp = tp.getComponentAt(i);
                if (comp instanceof ScriptConsolePanel) {
                    ((ScriptConsolePanel) comp).focusEditor();
                }
                return;
            }
        }
    }

    protected void openGlobalSearch() {
        if (jbm.getTabbedPane() == null) return;
        JTabbedPane tp = jbm.getTabbedPane();
        for (int i = 0; i < tp.getTabCount(); i++) {
            if ("Global Search".equals(tp.getTitleAt(i))) {
                tp.setSelectedIndex(i);
                Component comp = tp.getComponentAt(i);
                if (comp instanceof GlobalSearchPanel) {
                    ((GlobalSearchPanel) comp).focusQuery();
                }
                return;
            }
        }
    }

    protected void searchLDC() {
        final JPanel panel = new JPanel(new BorderLayout(5, 5));
        final JPanel input = new JPanel(new GridLayout(0, 1));
        final JPanel labels = new JPanel(new GridLayout(0, 1));
        panel.add(labels, "West"); panel.add(input, "Center");
        panel.add(new JLabel(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("big_string_warn")), "South");
        labels.add(new JLabel(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("find")));
        JTextField cst = new JTextField(); input.add(cst);
        JCheckBox exact = new JCheckBox(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("exact"));
        JCheckBox regex = new JCheckBox("Regex");
        JCheckBox snstv = new JCheckBox(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("case_sens"));
        labels.add(exact); labels.add(regex); input.add(snstv); input.add(new JPanel());
        if (JOptionPane.showConfirmDialog(this.jbm, panel, "Search LDC", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE, searchIcon) == JOptionPane.OK_OPTION && !cst.getText().isEmpty()) {
            jbm.getSearchList().searchForConstant(cst.getText(), exact.isSelected(), snstv.isSelected(), regex.isSelected());
        }
    }

    protected void replaceLDC() {
        final JPanel panel = new JPanel(new BorderLayout(5, 5));
        final JPanel input = new JPanel(new GridLayout(0, 1));
        final JPanel labels = new JPanel(new GridLayout(0, 1));
        panel.add(labels, "West"); panel.add(input, "Center");
        panel.add(new JLabel(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("big_string_warn")), "South");
        labels.add(new JLabel("Find: ")); JTextField find = new JTextField(); input.add(find);
        labels.add(new JLabel("Replace with: ")); JTextField with = new JTextField(); input.add(with);
        JComboBox<String> ldctype = new JComboBox<String>(new String[]{"String", "float", "double", "int", "long"});
        ldctype.setSelectedIndex(0); labels.add(new JLabel("Ldc Type: ")); input.add(ldctype);
        JCheckBox exact = new JCheckBox(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("exact"));
        JCheckBox cases = new JCheckBox(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("case_sens"));
        labels.add(exact); input.add(cases);
        if (JOptionPane.showConfirmDialog(this.jbm, panel, "Replace LDC", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE, searchIcon) == JOptionPane.OK_OPTION && !find.getText().isEmpty()) {
            int expectedType = ldctype.getSelectedIndex();
            boolean equal = exact.isSelected(); boolean ignoreCase = !cases.isSelected();
            String findCst = find.getText();
            if (ignoreCase) findCst = findCst.toLowerCase();
            String replaceWith = with.getText(); int i = 0;
            for (ClassNode cn : jbm.getJarArchive().getClasses().values()) {
                for (MethodNode mn : cn.methods) {
                    for (AbstractInsnNode ain : mn.instructions) {
                        if (ain.getType() == AbstractInsnNode.LDC_INSN) {
                            LdcInsnNode lin = (LdcInsnNode) ain; Object cstObj = lin.cst; int type;
                            if (cstObj instanceof String) type = 0;
                            else if (cstObj instanceof Float) type = 1;
                            else if (cstObj instanceof Double) type = 2;
                            else if (cstObj instanceof Long) type = 3;
                            else if (cstObj instanceof Integer) type = 4;
                            else type = -1;
                            String cstStr = cstObj.toString();
                            if (ignoreCase) cstStr = cstStr.toLowerCase();
                            if (type == expectedType && (equal ? cstStr.equals(findCst) : cstStr.contains(findCst))) {
                                switch (type) {
                                    case 0: lin.cst = replaceWith; break;
                                    case 1: lin.cst = Float.parseFloat(replaceWith); break;
                                    case 2: lin.cst = Double.parseDouble(replaceWith); break;
                                    case 3: lin.cst = Long.parseLong(replaceWith); break;
                                    case 4: lin.cst = Integer.parseInt(replaceWith); break;
                                }
                                i++;
                            }
                        }
                    }
                }
            }
            Main.INSTANCE.getLogger().log(i + " ldc's replaced");
        }
    }

    protected void searchField() {
        final JPanel panel = new JPanel(new BorderLayout(5, 5));
        final JPanel input = new JPanel(new GridLayout(0, 1));
        final JPanel labels = new JPanel(new GridLayout(0, 1));
        panel.add(labels, "West"); panel.add(input, "Center");
        panel.add(new JLabel(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("big_jar_warn")), "South");
        labels.add(new JLabel("Owner:")); JTextField owner = new JTextField(); input.add(owner);
        labels.add(new JLabel("Name:")); JTextField name = new JTextField(); input.add(name);
        labels.add(new JLabel("Desc:")); JTextField desc = new JTextField(); input.add(desc);
        JCheckBox exact = new JCheckBox(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("exact"));
        labels.add(exact); input.add(new JPanel());
        if (JOptionPane.showConfirmDialog(Main.INSTANCE.getJByteMod(), panel, "Search FieldInsnNode", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE, searchIcon) == JOptionPane.OK_OPTION && !(name.getText().isEmpty() && owner.getText().isEmpty() && desc.getText().isEmpty())) {
            jbm.getSearchList().searchForFMInsn(owner.getText(), name.getText(), desc.getText(), exact.isSelected(), true);
        }
    }

    protected void searchMethod() {
        final JPanel panel = new JPanel(new BorderLayout(5, 5));
        final JPanel input = new JPanel(new GridLayout(0, 1));
        final JPanel labels = new JPanel(new GridLayout(0, 1));
        panel.add(labels, "West"); panel.add(input, "Center");
        panel.add(new JLabel(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("big_jar_warn")), "South");
        labels.add(new JLabel("Owner:")); JTextField owner = new JTextField(); input.add(owner);
        labels.add(new JLabel("Name:")); JTextField name = new JTextField(); input.add(name);
        labels.add(new JLabel("Desc:")); JTextField desc = new JTextField(); input.add(desc);
        JCheckBox exact = new JCheckBox(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("exact"));
        labels.add(exact); input.add(new JPanel());
        if (JOptionPane.showConfirmDialog(Main.INSTANCE.getJByteMod(), panel, "Search MethodInsnNode", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE, searchIcon) == JOptionPane.OK_OPTION && !(name.getText().isEmpty() && owner.getText().isEmpty() && desc.getText().isEmpty())) {
            jbm.getSearchList().searchForFMInsn(owner.getText(), name.getText(), desc.getText(), exact.isSelected(), false);
        }
    }

    protected void openSaveDialogue() {
        if (jbm.getJarArchive() != null) {
            boolean isClass = jbm.getJarArchive().isSingleEntry();
            JFileChooser jfc = new JFileChooser(new File(System.getProperty("user.home") + File.separator + "Desktop"));
            jfc.setAcceptAllFileFilterUsed(false); jfc.setDialogTitle(jbm.getJarArchive().isApkSource() ? "Export converted APK as JAR (no DEX rebuild)" : "Save");
            jfc.setFileFilter(new FileNameExtensionFilter(isClass ? "Java Class (*.class)" : "Java Package (*.jar)", isClass ? "class" : "jar"));
            int result = jfc.showSaveDialog(this);
            if (result == JFileChooser.APPROVE_OPTION) {
                File output = jfc.getSelectedFile();
                String suffix = isClass ? ".class" : ".jar";
                if (!output.getName().toLowerCase(java.util.Locale.ROOT).endsWith(suffix))
                    output = new File(output.getAbsolutePath() + suffix);
                if (output.exists() && JOptionPane.showConfirmDialog(this, "Replace " + output + "?",
                        "Confirm overwrite", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
                lastSaveArchive = new java.lang.ref.WeakReference<>(jbm.getJarArchive());
                this.lastFile = output;
                Main.INSTANCE.getLogger().log("Selected output file: " + output.getAbsolutePath());
                jbm.saveFile(output);
            }
        }
    }

    public void openLoadDialogue() {
        JFileChooser jfc = new JFileChooser(new File(System.getProperty("user.home") + File.separator + "Desktop"));
        jfc.setAcceptAllFileFilterUsed(false);
        jfc.setFileFilter(new FileNameExtensionFilter("Java Package (*.jar), Java Class (*.class) or Android Package (*.apk)", "jar", "class", "apk"));
        int result = jfc.showOpenDialog(this);
        if (result == JFileChooser.APPROVE_OPTION) {
            File input = jfc.getSelectedFile();
            Main.INSTANCE.getLogger().log("Selected input file: " + input.getAbsolutePath());
            jbm.loadFile(input);
        }
    }

    private JMenu pluginMenu;
    private ArrayList<Plugin> lastPlugins = new ArrayList<>();
    private int pluginUpdates;

    public void setPluginUpdateCount(int count) {
        pluginUpdates = count;
        addPluginMenu(lastPlugins);
    }

    public void addPluginMenu(ArrayList<Plugin> plugins) {
        lastPlugins = plugins;
        if (pluginMenu != null) {
            this.remove(pluginMenu);
        }
        pluginMenu = new JMenu(pluginUpdates > 0 ? "Plugins (" + pluginUpdates + ")" : "Plugins");
        if (pluginUpdates > 0) {
            JMenuItem updates = new JMenuItem(pluginUpdates + " plugin update" + (pluginUpdates == 1 ? "" : "s") + " available...");
            updates.addActionListener(e -> jbm.openPluginManager(true));
            pluginMenu.add(updates);
            pluginMenu.addSeparator();
        }
        for (final Plugin p : plugins) {
            JMenuItem jmi = new JMenuItem(p.getName() + " " + p.getVersion());
            jmi.setEnabled(p.isClickable());
            jmi.addActionListener(new ActionListener() {
                public void actionPerformed(ActionEvent e) { p.menuClick(); }
            });
            pluginMenu.add(jmi);
        }
        if (!plugins.isEmpty()) {
            pluginMenu.addSeparator();
        }
        JMenuItem manage = new JMenuItem("Manage plugins...");
        manage.addActionListener(e -> jbm.openPluginManager(false));
        pluginMenu.add(manage);
        JMenuItem browse = new JMenuItem("Browse plugins...");
        browse.addActionListener(e -> jbm.openPluginManager(true));
        pluginMenu.add(browse);
        this.add(pluginMenu);
        this.revalidate();
        this.repaint();
    }

    public boolean isAgent() { 
        return agent; 
    }
    
    public File getLastFile() { 
        return lastFile; 
    }
    
    public void setLastFile(File lastFile) { 
        this.lastFile = lastFile; 
    }
}
