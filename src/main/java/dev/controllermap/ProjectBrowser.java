package dev.controllermap;

import dev.controllermap.SpringReader.Controller;

import javax.swing.*;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Project-local navigation. All model changes happen on the Swing event thread. */
final class ProjectBrowser extends JPanel {
    private static final List<String> CATEGORIES = List.of("模块结构", "业务入口", "生命周期", "隐式逻辑",
            "数据存储", "配置体系", "外部依赖", "并发与异步");
    private static final String HTTP = "HTTP 接口";
    private static final String ENTRY = "业务入口";
    private static final int MAX_GRAPHS = 10;

    private record Row(String title, String description, String badge, int depth, boolean enabled,
                       boolean expanded, Controller controller) {
        @Override public String toString() {
            return title + "  " + description + "  " + badge;
        }
    }

    private record GraphKey(Controller controller, String filter) {}

    private final String project;
    private final Runnable reload;
    private final BiConsumer<Node, Consumer<List<Node>>> loader;
    private final JTextField query = new JTextField();
    private final JLabel message = new JLabel();
    private final JPanel home = new JPanel(new BorderLayout(0, 8));
    private final DefaultListModel<Row> rows = new DefaultListModel<>();
    private final JList<Row> directory = new JList<>(rows);
    private final JScrollPane tree = new JScrollPane(directory);
    private final LinkedHashMap<GraphKey, Graph> graphs = new LinkedHashMap<>(16, .75f, true);
    private List<Controller> controllers = List.of();
    private Graph current;
    private boolean rootOpen = true;
    private boolean entryOpen;
    private boolean httpOpen;
    private boolean searching;
    private int savedIndex = 2;
    private int savedScroll;
    private Controller beforeRefresh;
    private int refreshScroll;
    private String scanMessage = "等待索引…";

    ProjectBrowser(String project, Runnable reload, BiConsumer<Node, Consumer<List<Node>>> loader) {
        super(new BorderLayout());
        this.project = project;
        this.reload = reload;
        this.loader = loader;
        setBorder(BorderFactory.createEmptyBorder(6, 14, 4, 14));
        var header = new JPanel(new BorderLayout());
        var title = new JLabel("Project Logic Map");
        title.setFont(title.getFont().deriveFont(Font.BOLD, title.getFont().getSize2D() + 2));
        header.add(title, BorderLayout.CENTER);
        header.add(button("重置", this::reset), BorderLayout.EAST);
        header.add(new JSeparator(), BorderLayout.SOUTH);
        var search = new JPanel(new BorderLayout(6, 0));
        query.putClientProperty("JTextField.placeholderText", "搜索类名、接口路径、方法或注释");
        query.setToolTipText("搜索类名、接口路径、方法或注释");
        var searchLabel = new JLabel("搜索");
        searchLabel.setLabelFor(query);
        search.add(searchLabel, BorderLayout.WEST);
        search.add(query, BorderLayout.CENTER);
        search.add(actions(button("清空", () -> query.setText("")), button("刷新", reload)), BorderLayout.EAST);
        var top = new JPanel(new BorderLayout(0, 7));
        top.add(header, BorderLayout.NORTH);
        top.add(search, BorderLayout.CENTER);
        home.add(top, BorderLayout.NORTH);
        directory.setVisibleRowCount(8);
        directory.setFixedCellHeight(Math.max(50, directory.getFont().getSize() * 3 + 12));
        directory.setCellRenderer(new DirectoryCell());
        directory.setBackground(UIManager.getColor("Panel.background"));
        tree.setBorder(null);
        tree.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        home.add(tree, BorderLayout.CENTER);
        add(home, BorderLayout.CENTER);
        message.setBorder(BorderFactory.createEmptyBorder(5, 2, 3, 2));
        add(message, BorderLayout.SOUTH);

        directory.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                int index = directory.locationToIndex(e.getPoint());
                if (SwingUtilities.isLeftMouseButton(e) && e.getClickCount() == 1 && index >= 0
                        && directory.getCellBounds(index, index).contains(e.getPoint())) {
                    activate(index);
                }
            }
        });
        directory.setSelectionModel(new DefaultListSelectionModel() {
            @Override public void setSelectionInterval(int start, int end) {
                if (end >= 0 && end < rows.size() && rows.get(end).enabled()) {
                    super.setSelectionInterval(end, end);
                }
            }
        });
        directory.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        bind(KeyEvent.VK_LEFT, () -> horizontal(false));
        bind(KeyEvent.VK_RIGHT, () -> horizontal(true));
        bind(KeyEvent.VK_ENTER, () -> activate(directory.getSelectedIndex()));
        bind(KeyEvent.VK_SPACE, () -> activate(directory.getSelectedIndex()));
        bind(KeyEvent.VK_DOWN, () -> moveSelection(1));
        bind(KeyEvent.VK_UP, () -> moveSelection(-1));
        query.addActionListener(e -> directory.requestFocusInWindow());
        query.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { searchChanged(); }
            public void removeUpdate(DocumentEvent e) { searchChanged(); }
            public void changedUpdate(DocumentEvent e) { searchChanged(); }
        });
        rebuild(2, 0);
    }

    @Override
    public void addNotify() {
        super.addNotify();
        if (current == null) directory.requestFocusInWindow();
    }

    private void horizontal(boolean right) {
        int index = directory.getSelectedIndex();
        if (index < 0) return;
        Row row = rows.get(index);
        if (row.controller() == null && row.expanded() != right) {
            activate(index);
        } else if (right && row.controller() == null && index + 1 < rows.size()
                && rows.get(index + 1).depth() > row.depth()) {
            moveSelection(1);
        } else if (!right && !searching && row.depth() > 0) {
            for (int i = index - 1; i >= 0; i--) {
                if (rows.get(i).depth() < row.depth()) {
                    directory.setSelectedIndex(i);
                    directory.ensureIndexIsVisible(i);
                    break;
                }
            }
        }
    }

    private void bind(int key, Runnable action) {
        directory.registerKeyboardAction(e -> action.run(), KeyStroke.getKeyStroke(key, 0), WHEN_FOCUSED);
    }

    private void moveSelection(int step) {
        for (int i = directory.getSelectedIndex() + step; i >= 0 && i < rows.size(); i += step) {
            if (rows.get(i).enabled()) {
                directory.setSelectedIndex(i);
                directory.ensureIndexIsVisible(i);
                return;
            }
        }
    }

    private String filter() {
        return query.getText().strip().toLowerCase(Locale.ROOT);
    }

    private void searchChanged() {
        beforeRefresh = null;
        boolean next = !filter().isEmpty();
        if (next && !searching) {
            savedIndex = directory.getSelectedIndex();
            savedScroll = tree.getVerticalScrollBar().getValue();
        }
        searching = next;
        rebuild(searching ? 0 : savedIndex, searching ? 0 : savedScroll);
    }

    private void activate(int index) {
        if (index < 0 || index >= rows.size()) return;
        Row row = rows.get(index);
        if (!row.enabled()) return;
        if (row.controller() != null) {
            enter(row.controller());
            return;
        }
        switch (row.depth()) {
            case 0 -> rootOpen = !rootOpen;
            case 1 -> entryOpen = !entryOpen;
            case 2 -> httpOpen = !httpOpen;
        }
        rebuild(index, tree.getVerticalScrollBar().getValue());
        if (!row.expanded() && index + 1 < rows.size()) directory.ensureIndexIsVisible(index + 1);
    }

    private void rebuild(int selected, int scroll) {
        rows.clear();
        if (!searching) {
            rows.addElement(new Row(project, "", "", 0, true, rootOpen, null));
            if (rootOpen) {
                for (String name : CATEGORIES) {
                    boolean enabled = name.equals(ENTRY);
                    rows.addElement(new Row(name, "", enabled ? "" : "后续版本", 1, enabled, enabled && entryOpen, null));
                    if (enabled && entryOpen) {
                        String badge = scanMessage == null ? controllers.size() + " 个类" : scanMessage;
                        rows.addElement(new Row(HTTP, "", badge, 2, true, httpOpen, null));
                        if (httpOpen) appendControllers("");
                    }
                }
            }
        } else {
            appendControllers(filter());
        }
        if (selected < 0 || selected >= rows.size() || !rows.get(selected).enabled()) {
            selected = searching || !rootOpen ? 0 : 2;
        }
        if (!rows.isEmpty()) directory.setSelectedIndex(selected);
        tree.getViewport().setViewPosition(new Point(0, scroll));
        if (scanMessage != null) status(scanMessage);
        else if (controllers.isEmpty()) status("未找到直接标注的 Java Controller，请检查源码后刷新");
        else if (searching) status(rows.isEmpty() ? "没有匹配项，请清空搜索" : "找到 " + rows.size() + " 个控制器");
        else status("业务入口  ›  HTTP 接口  ›  选择控制器查看导图");
    }

    private void appendControllers(String term) {
        if (scanMessage != null) return;
        for (Controller c : controllers) {
            Node root = c.filter(term);
            if (root == null) continue;
            int source = c.file().lastIndexOf("/src/");
            int module = source > 0 ? c.file().lastIndexOf('/', source - 1) : -1;
            String prefix = source > 0 ? c.file().substring(module + 1, source) + "  ·  " : "";
            String info = prefix + c.qualifiedName() + "  ·  " + c.file();
            String title = c.name() + (root.comment.isBlank() ? "" : "   " + root.comment);
            rows.addElement(new Row(title, info, count(c, root), searching ? 0 : 3, true, false, c));
        }
    }

    private String count(Controller c, Node root) {
        int total = c.root().children.size();
        return searching ? "匹配 " + root.children.size() + " / 共 " + total : total + " 个接口";
    }

    void status(String text) {
        message.setText(" " + text);
        message.setToolTipText(" " + text);
    }

    void scanning() {
        Row selected = directory.getSelectedValue();
        if (selected != null && selected.controller() != null) {
            beforeRefresh = selected.controller();
            refreshScroll = tree.getVerticalScrollBar().getValue();
        }
        scanMessage = "等待索引并扫描中…";
        graphs.clear();
        if (current != null) current.map.leave();
        rebuild(directory.getSelectedIndex(), tree.getVerticalScrollBar().getValue());
    }

    void scanned(List<Controller> result) {
        scanMessage = result == null ? "扫描失败，请刷新重试" : null;
        controllers = result == null ? List.of() : result;
        rebuild(directory.getSelectedIndex(), tree.getVerticalScrollBar().getValue());
        if (beforeRefresh != null) {
            selectController(beforeRefresh);
            beforeRefresh = null;
        }
        if (current == null) return;
        Controller old = current.controller;
        back();
        for (Controller c : controllers) {
            if (old.qualifiedName().equals(c.qualifiedName()) && old.file().equals(c.file()) && c.filter(filter()) != null) {
                enter(c);
                status("已刷新 " + c.qualifiedName() + "，方法已收起");
                return;
            }
        }
        if (result != null) status("刷新后当前类已消失或不再匹配，请重新选择");
    }

    private void selectController(Controller target) {
        for (int i = 0; i < rows.size(); i++) {
            Controller item = rows.get(i).controller();
            if (item != null && item.qualifiedName().equals(target.qualifiedName()) && item.file().equals(target.file())) {
                directory.setSelectedIndex(i);
                tree.getViewport().setViewPosition(new Point(0, refreshScroll));
                directory.ensureIndexIsVisible(i);
                break;
            }
        }
    }

    private void reset() {
        beforeRefresh = null;
        back();
        graphs.clear();
        rootOpen = true;
        entryOpen = httpOpen = false;
        savedIndex = 2;
        savedScroll = 0;
        query.setText("");
        rebuild(2, 0);
        directory.requestFocusInWindow();
    }

    private void back() {
        if (current == null) return;
        current.map.leave();
        remove(current);
        current = null;
        add(home, BorderLayout.CENTER);
        revalidate();
        repaint();
        directory.requestFocusInWindow();
        status(scanMessage == null ? "已返回目录" : scanMessage);
    }

    private void enter(Controller c) {
        var key = new GraphKey(c, filter());
        Node root = c.filter(key.filter());
        if (root == null || scanMessage != null) return;
        remove(home);
        current = graphs.computeIfAbsent(key, ignored -> new Graph(c, root));
        if (graphs.size() > MAX_GRAPHS) graphs.pollFirstEntry();
        add(current, BorderLayout.CENTER);
        revalidate();
        repaint();
        current.map.requestFocusInWindow();
        status(root.children.isEmpty() ? "没有直接声明的映射方法" : c.qualifiedName() + "  ·  点击 ± 展开，双击定位源码");
    }

    private static JButton button(String text, Runnable action) {
        var button = new JButton(text);
        button.putClientProperty("JButton.buttonType", "toolBarButton");
        button.addActionListener(e -> action.run());
        return button;
    }

    private static JPanel actions(JComponent... items) {
        var panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 2));
        for (var item : items) panel.add(item);
        return panel;
    }

    private final class Graph extends JPanel {
        private final Controller controller;
        private final MindMap map = new MindMap(loader, ProjectBrowser.this::status);

        Graph(Controller c, Node root) {
            super(new BorderLayout());
            controller = c;
            var bar = new JPanel(new BorderLayout());
            var path = new JLabel(c.name() + "   ·   " + count(c, root));
            path.setToolTipText(project + " › " + ENTRY + " › " + HTTP + " › " + c.qualifiedName());
            var crumbs = actions(button("‹ 返回", ProjectBrowser.this::back), button(HTTP, ProjectBrowser.this::back),
                    new JLabel("›"));
            bar.add(crumbs, BorderLayout.WEST);
            bar.add(path, BorderLayout.CENTER);
            bar.add(actions(button("刷新", reload), button("重置", ProjectBrowser.this::reset)), BorderLayout.EAST);
            var show = new JCheckBox("显示顺序语句");
            show.addActionListener(e -> map.details(show.isSelected()));
            var zoom = new JLabel("100%");
            var smaller = new JButton("−");
            var larger = new JButton("+");
            smaller.putClientProperty("JButton.buttonType", "toolBarButton");
            larger.putClientProperty("JButton.buttonType", "toolBarButton");
            Consumer<Integer> scale = delta -> {
                int percent = map.zoom(delta);
                zoom.setText(percent + "%");
                smaller.setEnabled(percent > 60);
                larger.setEnabled(percent < 160);
            };
            smaller.addActionListener(e -> scale.accept(-1));
            larger.addActionListener(e -> scale.accept(1));
            var controls = actions(button("定位源码", map::jumpToSource), show, smaller, zoom, larger);
            if (searching) {
                controls.add(button("查看全部接口", () -> {
                    if (scanMessage != null) return;
                    back();
                    rootOpen = entryOpen = httpOpen = true;
                    query.setText("");
                    refreshScroll = 0;
                    selectController(c);
                    enter(c);
                }));
            }
            var header = new JPanel(new BorderLayout());
            header.add(bar, BorderLayout.NORTH);
            header.add(controls, BorderLayout.CENTER);
            add(header, BorderLayout.NORTH);
            var scroll = new JScrollPane(map);
            scroll.setBorder(null);
            scroll.getVerticalScrollBar().setUnitIncrement(26);
            scroll.getHorizontalScrollBar().setUnitIncrement(30);
            add(scroll, BorderLayout.CENTER);
            map.showRoot(root, "");
        }
    }

    private static final class DirectoryCell extends JPanel implements ListCellRenderer<Row> {
        private Row row;
        private boolean selected;

        @Override
        public Component getListCellRendererComponent(JList<? extends Row> list, Row value, int index,
                                                      boolean isSelected, boolean focus) {
            row = value;
            selected = isSelected && value.enabled();
            setBackground(list.getBackground());
            setForeground(list.getForeground());
            setFont(list.getFont());
            setToolTipText(value.toString());
            getAccessibleContext().setAccessibleName(value.toString());
            return this;
        }

        @Override
        public Dimension getPreferredSize() {
            return new Dimension(1, 50);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            super.paintComponent(graphics);
            Graphics2D g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Color bg = getBackground();
                Color ink = getForeground();
                Color muted = new Color(ink.getRed(), ink.getGreen(), ink.getBlue(), 155);
                int x = 2 + row.depth() * 20;
                int mid = getHeight() / 2;
                g.setColor(new Color(ink.getRed(), ink.getGreen(), ink.getBlue(), 48));
                for (int i = 0; i < row.depth(); i++) {
                    g.drawLine(12 + 20 * i, 0, 12 + 20 * i, getHeight());
                }
                boolean root = row.depth() == 0 && row.controller() == null;
                boolean dark = bg.getRed() + bg.getGreen() + bg.getBlue() < 384;
                g.setColor(root ? new Color(ink.getRed(), ink.getGreen(), ink.getBlue(), 22)
                        : dark ? new Color(0, 0, 0, 75) : new Color(255, 255, 255, 190));
                g.fillRoundRect(x, 4, getWidth() - x - 3, getHeight() - 8, 14, 14);
                if (selected) {
                    g.setColor(new Color(0x218BFF));
                    g.setStroke(new BasicStroke(2));
                    g.drawRoundRect(x, 4, getWidth() - x - 3, getHeight() - 8, 14, 14);
                }
                g.setColor(row.enabled() ? ink : muted);
                g.setStroke(new BasicStroke(1.4f));
                if (row.controller() != null) {
                    g.drawLine(x + 15, mid - 4, x + 19, mid);
                    g.drawLine(x + 19, mid, x + 15, mid + 4);
                } else if (row.enabled()) {
                    g.drawOval(x + 11, mid - 6, 12, 12);
                    g.drawLine(x + 14, mid, x + 20, mid);
                    if (!row.expanded()) g.drawLine(x + 17, mid - 3, x + 17, mid + 3);
                }
                Font small = getFont().deriveFont(Math.max(11f, getFont().getSize2D() - 1));
                g.setFont(small);
                int right = getWidth() - 16 - g.getFontMetrics().stringWidth(row.badge());
                g.setColor(muted);
                g.drawString(row.badge(), right, mid + 4);
                g.clipRect(x + 34, 0, Math.max(0, right - x - 44), getHeight());
                int baseline = mid + 5;
                if (row.controller() != null) {
                    baseline -= 9;
                    g.drawString(row.description(), x + 34, mid + 14);
                }
                g.setFont(root ? getFont().deriveFont(Font.BOLD) : getFont());
                g.setColor(row.enabled() ? ink : muted);
                g.drawString(row.title(), x + 34, baseline);
            } finally {
                g.dispose();
            }
        }
    }
}
