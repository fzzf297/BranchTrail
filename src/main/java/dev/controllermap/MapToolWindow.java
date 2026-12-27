package dev.controllermap;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowFactory;
import com.intellij.psi.*;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.PsiSearchHelper;
import com.intellij.ui.content.ContentManager;
import com.intellij.util.concurrency.AppExecutorUtil;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.util.List;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class MapToolWindow implements ToolWindowFactory {
    @Override public void createToolWindowContent(Project project, ToolWindow window) {
        ContentManager cm = window.getContentManager();
        View view = new View(project);
        var content = cm.getFactory().createContent(view.panel, "", false);
        content.setDisposer(view);
        cm.addContent(content);
        view.reload();
    }

    private static final class View implements Disposable, SpringReader.Links {
        private static final Logger LOG = Logger.getInstance(MapToolWindow.class);
        private final Project project;
        private final JPanel panel = new JPanel(new BorderLayout());
        private final JLabel message = new JLabel();
        private final JTextField query = new JTextField();
        private final DefaultListModel<SpringReader.Controller> model = new DefaultListModel<>();
        private final JList<SpringReader.Controller> list = new JList<>(model);
        private final MindMap map;
        private final JScrollPane scroll;
        private List<SpringReader.Controller> all = List.of();
        private final Map<SpringReader.Controller, Node> filtered = new IdentityHashMap<>();
        private final SpringReader reader = new SpringReader(this);
        private volatile boolean disposed;
        private int revision;
        private String preferredFile;

        View(Project project) {
            this.project = project;
            map = new MindMap((n, done) -> background(n.readBody::get,done),this::status);
            scroll = new JScrollPane(map);
            scroll.getVerticalScrollBar().setUnitIncrement(26);
            scroll.getHorizontalScrollBar().setUnitIncrement(30);
            scroll.setBorder(null);

            JPanel left = new JPanel(new BorderLayout(0,6));
            left.setBorder(BorderFactory.createEmptyBorder(8,8,4,8));
            left.setPreferredSize(new Dimension(250,300));
            JPanel search = new JPanel(new BorderLayout(5,0));
            query.putClientProperty("JTextField.placeholderText","类名、路径或方法名");
            query.setToolTipText("在项目中筛选 Controller、路径、方法或注释");
            search.add(query,BorderLayout.CENTER);
            search.add(button("刷新",this::reload),BorderLayout.EAST);
            left.add(search,BorderLayout.NORTH);
            list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
            list.setCellRenderer(new DefaultListCellRenderer() {
                @Override public Component getListCellRendererComponent(JList<?> l, Object value, int i,
                                                                        boolean selected, boolean focus) {
                    JLabel label=(JLabel)super.getListCellRendererComponent(l,value,i,selected,focus);
                    if (value instanceof SpringReader.Controller c) {
                        String name = c.name();
                        if (name.length()>27) name = name.substring(0,26)+"…";
                        Node root=filtered.get(c);
                        label.setText(name+"   ·   "+(root==null?0:root.children.size()));
                        label.setToolTipText(c.qualifiedName()+"  ·  "+c.file());
                        label.setBorder(BorderFactory.createEmptyBorder(7,9,7,9));
                    }
                    return label;
                }
            });
            left.add(new JScrollPane(list),BorderLayout.CENTER);
            JPanel bar = new JPanel(new BorderLayout());
            JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT,4,3));
            actions.add(button("定位源码",map::jumpToSource));
            var show = new JCheckBox("显示顺序语句");
            show.addActionListener(e -> map.details(show.isSelected()));
            actions.add(show);
            actions.add(button("−",()->map.zoom(-1)));
            actions.add(button("+",()->map.zoom(1)));
            actions.add(button("复位",map::reset));
            var count = new JLabel("  Controller");
            bar.add(count,BorderLayout.CENTER);
            bar.add(actions,BorderLayout.EAST);
            JPanel right=new JPanel(new BorderLayout());
            right.add(bar,BorderLayout.NORTH);
            right.add(scroll,BorderLayout.CENTER);
            var split=new JSplitPane(JSplitPane.HORIZONTAL_SPLIT,left,right);
            split.setDividerLocation(250);
            panel.add(split,BorderLayout.CENTER);
            message.setBorder(BorderFactory.createEmptyBorder(5,10,5,10));
            panel.add(message,BorderLayout.SOUTH);
            list.addListSelectionListener(e->{
                if (e.getValueIsAdjusting() || list.getSelectedValue()==null) return;
                var current = list.getSelectedValue();
                var root = filtered.get(current);
                map.showRoot(root,"");
                count.setText("  " +root.children.size()+" 个映射方法");
                count.setToolTipText(current.qualifiedName());
                status(root.children.isEmpty() ? "此类没有直接声明的映射方法" :
                        current.qualifiedName()+"    |    ± 逐层展开，双击节点打开源码，拖动空白平移。");
            });
            query.getDocument().addDocumentListener(new DocumentListener(){
                public void insertUpdate(DocumentEvent e) { filter(); }
                public void removeUpdate(DocumentEvent e) { filter(); }
                public void changedUpdate(DocumentEvent e) { filter(); }
            });
        }

        private static JButton button(String text,Runnable action) {
            JButton b = new JButton(text);
            b.addActionListener(e->action.run());
            return b;
        }

        private void status(String s) {
            message.setText(" "+s);
            message.setToolTipText(" "+s);
        }

        @Override public void dispose() {
            disposed = true;
            revision++;
        }

        private void reload() {
            var files=FileEditorManager.getInstance(project).getSelectedFiles();
            preferredFile=files.length==0 ? "" : files[0].getPath();
            int requested = ++revision;
            status("等待索引并扫描项目中的 Java 控制器…");
            background(this::scan, controllers -> {
                if (requested!=revision) return;
                if (controllers==null) {status("扫描失败，请刷新或查看 IDEA 日志");return;}
                all=controllers;
                filter();
            });
        }

        private void filter() {
            String old = list.getSelectedValue()==null ? "" : list.getSelectedValue().qualifiedName();
            filtered.clear();
            model.clear();
            int active=-1, same=-1;
            for (var c: all) {
                Node root=c.filter(query.getText());
                if (root==null) continue;
                if (c.qualifiedName().equals(old)) same=model.getSize();
                if (active<0 && c.file().equals(preferredFile)) active=model.getSize();
                filtered.put(c,root);
                model.addElement(c);
            }
            if (model.isEmpty()) {
                String msg=all.isEmpty()?"没有找到直接标注 @RestController / @Controller 的 Java 类":"没有匹配的接口或控制器";
                map.showRoot(null,msg);
                status(msg);
                return;
            }
            int index = same>=0 ? same : Math.max(0,active);
            list.setSelectedIndex(index);
            list.ensureIndexIsVisible(index);
        }

        private List<SpringReader.Controller> scan() {
            var helper = PsiSearchHelper.getInstance(project);
            var scope = GlobalSearchScope.projectScope(project);
            Set<VirtualFile> files = new LinkedHashSet<>();
            for (String word : List.of("Controller","RestController")) {
                helper.processAllFilesWithWord(word,scope,file -> {
                    ProgressManager.checkCanceled();
                    if (file instanceof PsiJavaFile && file.getVirtualFile()!=null) files.add(file.getVirtualFile());
                    return true;
                },true);
            }
            var result=new ArrayList<SpringReader.Controller>();
            var manager=PsiManager.getInstance(project);
            for (var file: files) {
                ProgressManager.checkCanceled();
                if (file.isValid() && manager.findFile(file) instanceof PsiJavaFile f)
                    result.addAll(reader.read(f,file.getPath()));
            }
            result.sort(Comparator.comparing(SpringReader.Controller::name)
                    .thenComparing(SpringReader.Controller::qualifiedName));
            return result;
        }

        private <T> void background(Callable<T> work, Consumer<T> done) {
            int job = revision;
            ReadAction.nonBlocking(work).inSmartMode(project).withDocumentsCommitted(project)
                    .expireWith(this).expireWhen(()->job!=revision)
                    .finishOnUiThread(ModalityState.defaultModalityState(), result -> {
                        if (!disposed && job==revision) done.accept(result);
                    }).submit(AppExecutorUtil.getAppExecutorService()).onError(error -> {
                        if (!disposed && !project.isDisposed()) SwingUtilities.invokeLater(()->{
                            if (!disposed && job==revision && !project.isDisposed()) {
                                LOG.warn("Controller Map: could not read source",error);
                                done.accept(null);
                            }
                        });
                    });
        }

        @Override public Runnable jump(PsiElement element) {
            var ptr = SmartPointerManager.createPointer(element);
            return () -> {
                if (disposed || project.isDisposed()) return;
                PsiElement current = ptr.getElement();
                if (current==null || !current.isValid() || current.getContainingFile()==null) {
                    status("节点已变更，请点击刷新"); return;
                }
                VirtualFile file = current.getContainingFile().getVirtualFile();
                if (file!=null && file.isValid())
                    new OpenFileDescriptor(project,file,current.getTextOffset()).navigate(true);
            };
        }

        @Override public Supplier<List<Node>> body(PsiMethod method) {
            var ptr = SmartPointerManager.createPointer(method);
            return () -> {
                PsiMethod current = ptr.getElement();
                return current==null ? List.of() : reader.logic(current);
            };
        }
    }
}
