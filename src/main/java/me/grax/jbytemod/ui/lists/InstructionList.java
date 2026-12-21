package me.grax.jbytemod.ui.lists;

import de.xbrowniecodez.jbytemod.Main;
import de.xbrowniecodez.jbytemod.JByteMod;
import de.xbrowniecodez.jbytemod.ui.lists.AddressList;
import me.grax.jbytemod.ui.JAnnotationEditor;
import me.grax.jbytemod.ui.JSearch;
import me.grax.jbytemod.ui.dialogue.InstructionEditorDialog;
import me.grax.jbytemod.ui.lists.entries.FieldEntry;
import me.grax.jbytemod.ui.lists.entries.InstrEntry;
import me.grax.jbytemod.ui.lists.entries.PrototypeEntry;
import me.grax.jbytemod.bookmark.BookmarkGutter;
import me.grax.jbytemod.bookmark.BookmarkManager;
import me.grax.jbytemod.undo.MethodUndoManager;
import me.grax.jbytemod.utils.ErrorDisplay;
import me.grax.jbytemod.utils.HtmlSelection;
import me.grax.jbytemod.utils.list.LazyListModel;
import me.grax.jbytemod.ui.xref.MemberXrefAction;
import me.grax.jbytemod.ui.xref.XrefViewerFrame;
import me.grax.jbytemod.xref.XrefEntry;
import me.grax.jbytemod.xref.XrefManager;
import org.objectweb.asm.tree.InsnList;
import me.lpk.util.OpUtils;
import org.objectweb.asm.tree.*;

import javax.swing.*;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import java.awt.*;
import java.awt.event.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

public class InstructionList extends JList<InstrEntry> {
    private JLabel editor;
    private AddressList adressList;
    private ErrorList errorList;
    private BookmarkGutter bookmarkGutter;
    private MethodNode currentMethod;
    private ClassNode currentClass;
    private JByteMod jbm;

    public InstructionList(JByteMod jam, JLabel editor) {
        super(new LazyListModel<InstrEntry>());
        this.jbm = jam;
        this.editor = editor;
        this.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 13));
        this.setFocusable(false);
        this.addMouseListener(new MouseAdapter() {
            public void mousePressed(MouseEvent e) {
                InstrEntry entry = InstructionList.this.getSelectedValue();
                if (entry == null) {
                    createPopupForEmptyList(jam);
                    return;
                }
                MethodNode mn = entry.getMethod();
                if (SwingUtilities.isRightMouseButton(e)) {
                    if (mn != null) {
                        AbstractInsnNode ain = entry.getInstr();
                        rightClickMethod(jam, mn, ain, InstructionList.this.getSelectedValuesList());
                    } else {
                        rightClickField(jam, (FieldEntry) entry, InstructionList.this.getSelectedValuesList());
                    }
                } else if (SwingUtilities.isLeftMouseButton(e) && e.getClickCount() == 2) {
                    if (mn != null) {
                        try {
                            if (InstructionEditorDialog.canEdit(entry.getInstr())) {
                                MethodUndoManager.get(mn).snapshot(mn);
                                new InstructionEditorDialog(mn, entry.getInstr()).open();
                            }
                        } catch (Exception e1) {
                            new ErrorDisplay(e1);
                        }
                    } else {
                        FieldEntry fe = (FieldEntry) entry;
                        try {
                            new InstructionEditorDialog(null, fe.getFn()).open();
                        } catch (Exception e1) {
                            new ErrorDisplay(e1);
                        }
                        InstructionList.this.loadFields(fe.getCn());
                    }
                }
            }
        });
        InputMap im = getInputMap(WHEN_FOCUSED);
        ActionMap am = getActionMap();

        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_F, InputEvent.CTRL_MASK), "search");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_C, InputEvent.CTRL_MASK), "copy");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_D, InputEvent.CTRL_MASK), "duplicate");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_I, InputEvent.CTRL_MASK), "insert");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_INSERT, 0), "insert");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0), "delete");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_UP, 0), "up");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_DOWN, 0), "down");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_Z, InputEvent.CTRL_MASK), "undo");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_Y, InputEvent.CTRL_MASK), "redo");
        im.put(KeyStroke.getKeyStroke(KeyEvent.VK_B, InputEvent.CTRL_MASK), "bookmark");
        am.put("search", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                new JSearch(InstructionList.this).setVisible(true);
            }
        });

        am.put("copy", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                copyToClipbord();
            }
        });

        am.put("duplicate", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                InstrEntry entry = getSelectedValue();
                if (entry != null && entry.getMethod() != null) {
                    duplicate(entry.getMethod(), entry.getInstr());
                }
            }
        });
        am.put("insert", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                InstrEntry entry = getSelectedValue();
                if (entry != null && entry.getMethod() != null) {
                    try {
                        InstructionEditorDialog.createInsertInsnDialog(entry.getMethod(), entry.getInstr(), true);
                        OpUtils.clearLabelCache();
                    } catch (Exception e1) {
                        new ErrorDisplay(e1);
                    }
                }
            }
        });
        am.put("delete", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                List<InstrEntry> entries = getSelectedValuesList();
                for (InstrEntry entry : entries) {
                    if (entry.getMethod() != null) {
                        removeNode(entry.getMethod(), entry.getInstr());
                    }
                }
            }
        });
        am.put("up", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                InstrEntry entry = getSelectedValue();
                if (entry != null && entry.getMethod() != null) {
                    int index = getSelectedIndex();
                    if (moveUp(entry.getMethod(), entry.getInstr())) {
                        setSelectedIndex(index - 1);
                    }
                }
            }
        });
        am.put("down", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                InstrEntry entry = getSelectedValue();
                if (entry != null && entry.getMethod() != null) {
                    int index = getSelectedIndex();
                    if (moveDown(entry.getMethod(), entry.getInstr())) {
                        setSelectedIndex(index + 1);
                    }
                }
            }
        });
        am.put("undo", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (currentMethod != null) {
                    MethodUndoManager mgr = MethodUndoManager.get(currentMethod);
                    if (mgr.undo(currentMethod)) {
                        OpUtils.clearLabelCache();
                        loadInstructions(currentMethod);
                        Main.INSTANCE.getLogger().log("Undo applied.");
                    } else {
                        Main.INSTANCE.getLogger().log("Nothing to undo.");
                    }
                }
            }
        });
        am.put("redo", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                if (currentMethod != null) {
                    MethodUndoManager mgr = MethodUndoManager.get(currentMethod);
                    if (mgr.redo(currentMethod)) {
                        OpUtils.clearLabelCache();
                        loadInstructions(currentMethod);
                        Main.INSTANCE.getLogger().log("Redo applied.");
                    } else {
                        Main.INSTANCE.getLogger().log("Nothing to redo.");
                    }
                }
            }
        });
        am.put("bookmark", new AbstractAction() {
            @Override
            public void actionPerformed(ActionEvent e) {
                InstrEntry entry = getSelectedValue();
                if (entry == null || entry.getMethod() == null) return;
                AbstractInsnNode ain = entry.getInstr();
                if (BookmarkManager.get().isBookmarked(ain)) {
                    BookmarkManager.get().remove(ain);
                } else {
                    String label = JOptionPane.showInputDialog(InstructionList.this, "Bookmark label (optional):", "");
                    if (label != null) {
                        BookmarkManager.get().add(currentClass != null ? currentClass : jbm.getCurrentNode(),
                                currentMethod, ain, label);
                    }
                }
                if (bookmarkGutter != null) bookmarkGutter.update();
            }
        });
        addMouseMotionListener(new MouseMotionAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                if (Main.INSTANCE.getJByteMod().getOptions().get("hints").getBoolean()) {
                    ListModel<InstrEntry> m = getModel();
                    int index = locationToIndex(e.getPoint());
                    if (index > -1) {
                        InstrEntry el = m.getElementAt(index);
                        setToolTipText(el.getHint());
                    }
                } else {
                    setToolTipText(null);
                }
            }
        });
        this.setPrototypeCellValue(new PrototypeEntry());
        this.setFixedCellWidth(-1);
    }

    protected void rightClickField(JByteMod jbm, FieldEntry fle, List<InstrEntry> selected) {
        ClassNode cn = fle.getCn();
        JPopupMenu menu = new JPopupMenu();
        if (selected.size() > 1) {
            JMenuItem remove = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("remove_all"));
            remove.addActionListener(e -> {
                for (InstrEntry sel : selected) {
                    cn.fields.remove(((FieldEntry) sel).getFn());
                }
                InstructionList.this.loadFields(cn);
            });
            menu.add(remove);
            menu.add(copyText());
            menu.show(jbm, (int) jbm.getMousePosition().getX(), (int) jbm.getMousePosition().getY());
        } else {
            JMenuItem edit = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("edit"));
            edit.addActionListener(e -> {
                try {
                    new InstructionEditorDialog(null, fle.getFn()).open();
                } catch (Exception e1) {
                    new ErrorDisplay(e1);
                }
                InstructionList.this.loadFields(cn);
            });
            menu.add(edit);
            JMenuItem remove = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("remove"));
            remove.addActionListener(new ActionListener() {
                public void actionPerformed(ActionEvent e) {
                    cn.fields.remove(fle.getFn());
                    InstructionList.this.loadFields(cn);
                }
            });
            menu.add(remove);
            JMenuItem add = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("insert"));
            add.addActionListener(new ActionListener() {
                public void actionPerformed(ActionEvent e) {
                    try {
                        FieldNode fn = new FieldNode(1, "", "", "", null);
                        if (new InstructionEditorDialog(null, fn).open()) {
                            cn.fields.add(fn);
                        }
                    } catch (Exception e1) {
                        new ErrorDisplay(e1);
                    }
                    InstructionList.this.loadFields(cn);
                }
            });
            menu.add(add);
            menu.add(copyText());
            JMenuItem annotations = new JMenuItem("Edit Annotations");
            annotations.addActionListener(new ActionListener() {
                public void actionPerformed(ActionEvent e) {
                    if (!JAnnotationEditor.isOpen("visibleAnnotations"))
                        new JAnnotationEditor("Annotations", fle.getFn(), "visibleAnnotations").setVisible(true);
                }
            });
            menu.add(annotations);
            JMenuItem invisAnnotations = new JMenuItem("Edit Invis Annotations");
            invisAnnotations.addActionListener(new ActionListener() {
                public void actionPerformed(ActionEvent e) {
                    if (!JAnnotationEditor.isOpen("invisibleAnnotations"))
                        new JAnnotationEditor("Invis Annotations", fle.getFn(), "invisibleAnnotations").setVisible(true);
                }
            });
            menu.add(invisAnnotations);
            menu.show(jbm, (int) jbm.getMousePosition().getX(), (int) jbm.getMousePosition().getY());
        }
    }

    private JMenuItem copyText() {
        JMenuItem copy = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("copy_text"));
        copy.addActionListener(new ActionListener() {
            public void actionPerformed(ActionEvent e) {
                copyToClipbord();
                 Main.INSTANCE.getLogger().log("Copied code to clipboard!");
            }
        });
        return copy;
    }

    protected void copyToClipbord() {
        StringBuilder sb = new StringBuilder();
        boolean html = Main.INSTANCE.getJByteMod().getOptions().get("copy_formatted").getBoolean();
        if (html) {
            for (InstrEntry sel : InstructionList.this.getSelectedValuesList()) {
                sb.append(sel.toString());
                sb.append("<br>");
            }
        } else {
            for (InstrEntry sel : InstructionList.this.getSelectedValuesList()) {
                sb.append(sel.toEasyString());
                sb.append("\n");
            }
        }
        if (sb.length() > 0) {
            HtmlSelection selection = new HtmlSelection(sb.toString());
            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(selection, null);
        }
    }

    protected void rightClickMethod(JByteMod jbm, MethodNode mn, AbstractInsnNode ain, List<InstrEntry> selected) {
        if (selected.size() > 1) {
            JPopupMenu menu = new JPopupMenu();
            JMenuItem remove = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("remove_all"));
            remove.addActionListener(new ActionListener() {
                public void actionPerformed(ActionEvent e) {
                    MethodUndoManager.get(mn).snapshot(mn);
                    for (InstrEntry sel : selected) {
                        mn.instructions.remove(sel.getInstr());
                    }
                    OpUtils.clearLabelCache();
                    InstructionList.this.loadInstructions(mn);
                }
            });
            menu.add(remove);
            menu.add(copyText());
            addPopupListener(menu);
            menu.show(jbm, (int) jbm.getMousePosition().getX(), (int) jbm.getMousePosition().getY());
        } else {
            JPopupMenu menu = new JPopupMenu();
            JMenuItem insertBefore = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("ins_before"));
            insertBefore.addActionListener(new ActionListener() {

                public void actionPerformed(ActionEvent e) {
                    try {
                        InstructionEditorDialog.createInsertInsnDialog(mn, ain, false);
                        OpUtils.clearLabelCache();
                    } catch (Exception e1) {
                        new ErrorDisplay(e1);
                    }
                }
            });
            menu.add(insertBefore);
            JMenuItem insert = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("ins_after"));
            insert.addActionListener(new ActionListener() {
                public void actionPerformed(ActionEvent e) {
                    try {
                        InstructionEditorDialog.createInsertInsnDialog(mn, ain, true);
                        OpUtils.clearLabelCache();
                    } catch (Exception e1) {
                        new ErrorDisplay(e1);
                    }
                }
            });
            insert.setAccelerator(KeyStroke.getKeyStroke('I', Toolkit.getDefaultToolkit().getMenuShortcutKeyMask()));
            menu.add(insert);

            if (InstructionEditorDialog.canEdit(ain)) {
                JMenuItem edit = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("edit"));
                edit.addActionListener(new ActionListener() {
                    public void actionPerformed(ActionEvent e) {
                        try {
                            MethodUndoManager.get(mn).snapshot(mn);
                            new InstructionEditorDialog(mn, ain).open();
                        } catch (Exception e1) {
                            new ErrorDisplay(e1);
                        }
                    }
                });
                menu.add(edit);
            }
            if (ain instanceof JumpInsnNode) {
                JMenuItem edit = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("jump_to_label"));
                edit.addActionListener(new ActionListener() {
                    public void actionPerformed(ActionEvent e) {
                        JumpInsnNode jin = (JumpInsnNode) ain;
                        ListModel<InstrEntry> model = getModel();
                        for (int i = 0; i < model.getSize(); i++) {
                            InstrEntry sel = model.getElementAt(i);
                            if (sel.getInstr().equals(jin.label)) {
                                setSelectedIndex(i);
                                ensureIndexIsVisible(i);
                                break;
                            }
                        }
                    }
                });
                menu.add(edit);
            }
            if (ain instanceof MethodInsnNode) {
                JMenuItem edit = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("go_to_dec"));
                JMenuItem find_usage = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("find_usage"));
                edit.addActionListener(new ActionListener() {
                    public void actionPerformed(ActionEvent e) {
                        MethodInsnNode min = (MethodInsnNode) ain;
                        for (ClassNode cn : jbm.getJarArchive().getClasses().values()) {

                            if (cn.name.equals(min.owner)) {
                                for (MethodNode mn : cn.methods) {
                                    if (min.name.equals(mn.name) && min.desc.equals(mn.desc)) {
                                        jbm.selectMethod(cn, mn);
                                        jbm.treeSelection(cn, mn);
                                        return;
                                    }
                                }
                            }
                        }
                    }
                });

                find_usage.addActionListener(new ActionListener() {
                    @Override
                    public void actionPerformed(ActionEvent e) {
                        MethodInsnNode min = (MethodInsnNode) ain;
                        jbm.getSearchList().searchForFMInsn(((MethodInsnNode) ain).owner, ((MethodInsnNode) ain).name, ((MethodInsnNode) ain).desc, true, false);
                    }
                });

                JMenuItem xrefMethod = new JMenuItem("Find Usages (Xref)");
                xrefMethod.setAccelerator(KeyStroke.getKeyStroke('U', Toolkit.getDefaultToolkit().getMenuShortcutKeyMask()));
                xrefMethod.addActionListener(new ActionListener() {
                    @Override
                    public void actionPerformed(ActionEvent e) {
                        MethodInsnNode min = (MethodInsnNode) ain;
                        java.util.List<XrefEntry> refs = XrefManager.getInstance()
                                .getMemberRefs(min.owner, min.name, min.desc);
                        if (refs.isEmpty()) {
                            JOptionPane.showMessageDialog(jbm,
                                    "No xrefs found for: " + min.owner + "." + min.name + min.desc,
                                    "No Xrefs", JOptionPane.INFORMATION_MESSAGE);
                        } else {
                            new XrefViewerFrame(jbm,
                                    min.owner + "." + min.name, refs).setVisible(true);
                        }
                    }
                });

                menu.add(edit);
                menu.add(find_usage);
                menu.add(xrefMethod);
            }
            if (ain instanceof FieldInsnNode) {
                JMenuItem edit = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("go_to_dec"));
                JMenuItem find_usage = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("find_usage"));
                edit.addActionListener(new ActionListener() {
                    public void actionPerformed(ActionEvent e) {
                        FieldInsnNode fin = (FieldInsnNode) ain;
                        for (ClassNode cn : jbm.getJarArchive().getClasses().values()) {
                            if (cn.name.equals(fin.owner)) {
                                jbm.selectClass(cn);
                                return;
                            }
                        }
                    }
                });

                find_usage.addActionListener(new ActionListener() {
                    @Override
                    public void actionPerformed(ActionEvent e) {
                        FieldInsnNode fin = (FieldInsnNode) ain;
                        jbm.getSearchList().searchForFMInsn(((FieldInsnNode) ain).owner, ((FieldInsnNode) ain).name, ((FieldInsnNode) ain).desc, true, true);
                    }
                });

                JMenuItem xrefField = new JMenuItem("Find Usages (Xref)");
                xrefField.addActionListener(new ActionListener() {
                    @Override
                    public void actionPerformed(ActionEvent e) {
                        FieldInsnNode fin = (FieldInsnNode) ain;
                        java.util.List<XrefEntry> refs = XrefManager.getInstance()
                                .getMemberRefs(fin.owner, fin.name, fin.desc);
                        if (refs.isEmpty()) {
                            JOptionPane.showMessageDialog(jbm,
                                    "No xrefs found for field: " + fin.owner + "." + fin.name,
                                    "No Xrefs", JOptionPane.INFORMATION_MESSAGE);
                        } else {
                            new XrefViewerFrame(jbm,
                                    fin.owner + "." + fin.name, refs).setVisible(true);
                        }
                    }
                });

                menu.add(edit);
                menu.add(find_usage);
                menu.add(xrefField);
            }
            JMenuItem duplicate = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("duplicate"));
            duplicate.addActionListener(new ActionListener() {
                public void actionPerformed(ActionEvent e) {
                    duplicate(mn, ain);
                }
            });
            duplicate.setAccelerator(KeyStroke.getKeyStroke('D', Toolkit.getDefaultToolkit().getMenuShortcutKeyMask()));
            menu.add(duplicate);
            JMenuItem up = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("move_up"));
            up.addActionListener(new ActionListener() {
                public void actionPerformed(ActionEvent e) {
                    moveUp(mn, ain);
                }
            });
            up.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_UP, 0));
            menu.add(up);
            JMenuItem down = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("move_down"));
            down.addActionListener(new ActionListener() {
                public void actionPerformed(ActionEvent e) {
                    moveDown(mn, ain);
                }
            });
            down.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_PAGE_DOWN, 0));
            menu.add(down);
            JMenuItem remove = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("remove"));
            remove.addActionListener(new ActionListener() {
                public void actionPerformed(ActionEvent e) {
                    removeNode(mn, ain);
                }
            });
            remove.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_DELETE, 0));
            menu.add(copyText());
            menu.add(remove);
            JMenuItem bookmarkItem;
            if (BookmarkManager.get().isBookmarked(ain)) {
                bookmarkItem = new JMenuItem("Remove Bookmark");
                bookmarkItem.addActionListener(e -> {
                    BookmarkManager.get().remove(ain);
                    if (bookmarkGutter != null) bookmarkGutter.update();
                });
            } else {
                bookmarkItem = new JMenuItem("Add Bookmark");
                bookmarkItem.addActionListener(e -> {
                    String label = JOptionPane.showInputDialog(InstructionList.this, "Bookmark label (optional):", "");
                    if (label != null) {
                        BookmarkManager.get().add(jbm.getCurrentNode(), mn, ain, label);
                        if (bookmarkGutter != null) bookmarkGutter.update();
                    }
                });
            }
            bookmarkItem.setAccelerator(KeyStroke.getKeyStroke(KeyEvent.VK_B, InputEvent.CTRL_MASK));
            menu.add(bookmarkItem);
            addPopupListener(menu);
            menu.show(jbm, (int) jbm.getMousePosition().getX(), (int) jbm.getMousePosition().getY());
        }
    }

    protected void removeNode(MethodNode mn, AbstractInsnNode ain) {
        MethodUndoManager.get(mn).snapshot(mn);
        mn.instructions.remove(ain);
        OpUtils.clearLabelCache();
        loadInstructions(mn);
    }

    protected boolean moveDown(MethodNode mn, AbstractInsnNode ain) {
        AbstractInsnNode node = ain.getNext();
        if (node != null) {
            MethodUndoManager.get(mn).snapshot(mn);
            mn.instructions.remove(node);
            mn.instructions.insertBefore(ain, node);
            OpUtils.clearLabelCache();
            loadInstructions(mn);
            return true;
        }
        return false;
    }

    protected boolean moveUp(MethodNode mn, AbstractInsnNode ain) {
        AbstractInsnNode node = ain.getPrevious();
        if (node != null) {
            MethodUndoManager.get(mn).snapshot(mn);
            mn.instructions.remove(node);
            mn.instructions.insert(ain, node);
            OpUtils.clearLabelCache();
            loadInstructions(mn);
            return true;
        }
        return false;
    }

    protected void duplicate(MethodNode mn, AbstractInsnNode ain) {
        try {
            MethodUndoManager.get(mn).snapshot(mn);
            if (ain instanceof LabelNode) {
                mn.instructions.insert(ain, new LabelNode());
                OpUtils.clearLabelCache();
            } else if (ain instanceof JumpInsnNode) {
                mn.instructions.insert(ain, new JumpInsnNode(ain.getOpcode(), ((JumpInsnNode) ain).label));
            } else {
                var labels = new HashMap<LabelNode, LabelNode>();
                for (var insn : mn.instructions)
                    if (insn instanceof LabelNode label) labels.put(label, label);
                mn.instructions.insert(ain, ain.clone(labels));
            }
            InstructionList.this.loadInstructions(mn);

        } catch (Exception e1) {
            new ErrorDisplay(e1);
        }
    }

    protected void createPopupForEmptyList(JByteMod jbm) {
        JPopupMenu menu = new JPopupMenu();
        if (currentMethod != null) {
            JMenuItem add = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("add"));
            add.addActionListener(new ActionListener() {
                public void actionPerformed(ActionEvent e) {
                    try {
                        InstructionEditorDialog.createInsertInsnDialog(currentMethod, null, true);
                    } catch (Exception e1) {
                        new ErrorDisplay(e1);
                    }

                }
            });
            menu.add(add);
        } else if (currentClass != null) {
            JMenuItem add = new JMenuItem(Main.INSTANCE.getJByteMod().getLanguageRes().getResource("add"));
            add.addActionListener(new ActionListener() {

                public void actionPerformed(ActionEvent e) {
                    try {
                        FieldNode fn = new FieldNode(1, "", "", "", null);
                        if (new InstructionEditorDialog(null, fn).open()) {
                            currentClass.fields.add(fn);
                        }
                    } catch (Exception e1) {
                        new ErrorDisplay(e1);
                    }
                    InstructionList.this.loadFields(currentClass);
                }

            });
            menu.add(add);
        }
        try {
            menu.show(jbm, (int) jbm.getMousePosition().getX(), (int) jbm.getMousePosition().getY());
        } catch (NullPointerException exception) {
             Main.INSTANCE.getLogger().println("Null mouse position, weird. :/");
        }

    }

    protected void addPopupListener(JPopupMenu menu) {
        menu.addPopupMenuListener(new PopupMenuListener() {
            public void popupMenuCanceled(PopupMenuEvent popupMenuEvent) {
                InstructionList.this.setFocusable(true);
            }

            public void popupMenuWillBecomeInvisible(PopupMenuEvent popupMenuEvent) {
                InstructionList.this.setFocusable(true);
            }

            public void popupMenuWillBecomeVisible(PopupMenuEvent popupMenuEvent) {
                InstructionList.this.setFocusable(false);
            }
        });
    }

    public boolean loadInstructions(MethodNode m) {
        if (m == null) {
            return false;
        }
        this.currentMethod = m;
        this.currentClass = null;
        LazyListModel<InstrEntry> lm = new LazyListModel<InstrEntry>();
        editor.setText(m.name + m.desc);
        ArrayList<InstrEntry> entries = new ArrayList<>();
        for (AbstractInsnNode i : m.instructions) {
            InstrEntry entry = new InstrEntry(m, i);
            lm.addElement(entry);
            entries.add(entry);
        }
        this.setModel(lm);
        //update sidebar
        if (adressList != null) {
            adressList.updateAdr();
        }
        if (errorList != null) {
            errorList.updateErrors();
        }
        if (bookmarkGutter != null) {
            bookmarkGutter.update();
        }
        return true;
    }

    public void setAddressList(AddressList adressList) {
        this.adressList = adressList;
    }

    public boolean loadFields(ClassNode cn) {
        this.currentClass = cn;
        this.currentMethod = null;
        LazyListModel<InstrEntry> lm = new LazyListModel<InstrEntry>();
        String crashFixClassName = cn.name.replace("<html>", "HTMLCrashtag");
        editor.setText(crashFixClassName + " Fields");
        ArrayList<InstrEntry> entries = new ArrayList<>();
        for (FieldNode fn : cn.fields) {
            InstrEntry entry = new FieldEntry(cn, fn);
            lm.addElement(entry);
            entries.add(entry);
        }
        this.setModel(lm);
        if (adressList != null) {
            adressList.updateAdr();
        }
        if (errorList != null) {
            errorList.updateErrors();
        }
        return true;
    }

    public void setErrorList(ErrorList errorList) {
        this.errorList = errorList;
    }

    public void setBookmarkGutter(BookmarkGutter bookmarkGutter) {
        this.bookmarkGutter = bookmarkGutter;
    }

    public void snapshotCurrentMethod() {
        if (currentMethod != null) {
            MethodUndoManager.get(currentMethod).snapshot(currentMethod);
        }
    }

    public MethodNode getCurrentMethod() {
        return currentMethod;
    }
}
