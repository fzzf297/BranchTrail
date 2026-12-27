package dev.controllermap;

import javax.swing.*;
import java.awt.*;
import java.awt.event.*;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.util.List;
import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static dev.controllermap.Node.Kind.*;

/** Left-to-right, source-ordered, lazily expandable tree. All mutations run on the EDT. */
final class MindMap extends JPanel {
    private static final int PAD = 28, GAP = 44, ROW_GAP = 15;
    private final IdentityHashMap<Node, List<Node>> loaded = new IdentityHashMap<>();
    private final Set<Node> open = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Node, Boolean> pending = new IdentityHashMap<>();
    private final List<Tile> tiles = new ArrayList<>();
    private final BiConsumer<Node,Consumer<List<Node>>> loader;
    private final Consumer<String> status;
    private Node root, selected;
    private boolean details;
    private double zoom = 1.0;
    private int generation;
    private String placeholder = "正在查找 Controller…";
    private record Tile(Node node, Rectangle rect, Tile parent) {}
    private record Plan(Node node, int width, int height, int span, List<Plan> kids) {}

    MindMap(BiConsumer<Node,Consumer<List<Node>>> loader, Consumer<String> status) {
        this.loader = loader;
        this.status = status;
        setFont(UIManager.getFont("Label.font").deriveFont(Font.PLAIN, 13f));
        setFocusable(true);
        setToolTipText("");
        MouseAdapter mouse = new MouseAdapter() {
            private Point drag;
            @Override public void mousePressed(MouseEvent e) {
                requestFocusInWindow();
                drag = SwingUtilities.convertPoint(MindMap.this, e.getPoint(), getParent());
            }
            @Override public void mouseDragged(MouseEvent e) {
                if (drag == null) return;
                Point p = SwingUtilities.convertPoint(MindMap.this, e.getPoint(), getParent());
                Rectangle v = getVisibleRect();
                v.translate(drag.x-p.x, drag.y-p.y);
                scrollRectToVisible(v);
                drag = p;
            }
            @Override public void mouseReleased(MouseEvent e) { drag=null; }
            @Override public void mouseMoved(MouseEvent e) {
                setCursor(Cursor.getPredefinedCursor(hit(e.getPoint()) == null ? Cursor.DEFAULT_CURSOR : Cursor.HAND_CURSOR));
            }
            @Override public void mouseClicked(MouseEvent e) {
                if (!SwingUtilities.isLeftMouseButton(e)) return;
                Tile tile = hit(e.getPoint());
                if (tile == null) return;
                Node n = tile.node;
                boolean toggle = e.getX()/zoom > tile.rect.getMaxX() - 24 && canOpen(n);
                selected = n;
                if (e.getClickCount() == 1) {
                    if (toggle) toggle(n);
                    else { status.accept(n.summary()); repaint(); }
                } else if (e.getClickCount() == 2 && !toggle) jump();
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        addKeyListener(new KeyAdapter() {
            @Override public void keyPressed(KeyEvent e) {
                if (selected == null) return;
                int i = 0;
                while (i < tiles.size() && tiles.get(i).node != selected) i++;
                if (i == tiles.size()) return;
                Tile here = tiles.get(i);
                switch (e.getKeyCode()) {
                    case KeyEvent.VK_ENTER -> jump();
                    case KeyEvent.VK_SPACE -> toggle(selected);
                    case KeyEvent.VK_RIGHT -> {
                        if (!open.contains(selected)) toggle(selected);
                        else if (i+1 < tiles.size() && tiles.get(i+1).parent == here) focus(tiles.get(i+1));
                    }
                    case KeyEvent.VK_LEFT -> {
                        if (open.contains(selected)) toggle(selected);
                        else if (here.parent != null) focus(here.parent);
                    }
                    case KeyEvent.VK_UP -> focus(tiles.get(Math.max(i-1,0)));
                    case KeyEvent.VK_DOWN -> focus(tiles.get(Math.min(i+1,tiles.size()-1)));
                    default -> {return;}
                }
                e.consume();
            }
        });
    }

    private void jump() { if (selected != null) selected.jump.run(); }
    void jumpToSource() { jump(); }
    void showRoot(Node next, String message) {
        generation++;
        grouped.clear();
        root = selected = next;
        placeholder = message;
        open.clear(); loaded.clear(); pending.clear();
        if (root != null) open.add(root);
        rebuild();
        scrollRectToVisible(new Rectangle(0,0,1,1));
    }
    void details(boolean value) {
        details = value;
        selected = root;
        rebuild();
    }
    int zoom(int delta) {
        zoom = Math.max(.6, Math.min(1.6, Math.round((zoom+delta*.1)*10)/10.0));
        rebuild();
        return (int) Math.round(zoom * 100);
    }
    void reset() { zoom = 1; showRoot(root,placeholder); }

    void leave() {
        generation++;
        pending.clear();
    }

    private boolean canOpen(Node n) {
        if (loaded.containsKey(n)) return !loaded.get(n).isEmpty();
        return n.readBody != null || !n.children.isEmpty();
    }

    private void toggle(Node n) {
        if (!canOpen(n)) return;
        if (pending.containsKey(n)) {
            boolean expand = !pending.get(n);
            pending.put(n, expand);
            status.accept(expand ? "正在读取 " + n.title : "已取消展开");
            repaint();
            return;
        }
        if (n.readBody != null && !loaded.containsKey(n)) {
            int requested = generation;
            pending.put(n, true);
            status.accept("正在读取 " + n.title);
            repaint();
            loader.accept(n, body -> {
                if (requested != generation) return;
                boolean wanted = Boolean.TRUE.equals(pending.remove(n));
                if (body != null) loaded.put(n, body);
                if (!wanted || body == null || body.isEmpty()) {
                    if (wanted && selected == n) {
                        status.accept(body == null ? "读取失败，请重试或刷新" : "没有可显示的方法体");
                    }
                    repaint();
                } else if (selected == n) {
                    expand(n);
                } else {
                    open.add(n);
                    rebuild();
                }
            });
            return;
        }
        if (open.remove(n)) {
            selected = n;
            rebuild();
            reveal(n, false);
        } else expand(n);
    }

    private void expand(Node n) {
        open.add(n);
        selected = n;
        rebuild();
        reveal(n, true);
        status.accept(n.summary());
    }

    private void reveal(Node n, boolean children) {
        int requested = generation;
        SwingUtilities.invokeLater(() -> {
            if (requested != generation || selected != n) return;
            Tile tile = tiles.stream().filter(t -> t.node == n).findFirst().orElse(null);
            if (tile == null) return;
            Rectangle r = new Rectangle(tile.rect);
            if (children) for (Tile child : tiles) if (child.parent == tile) r.add(child.rect);
            Rectangle v = getVisibleRect();
            int w = Math.min((int)(r.width*zoom)+32, v.width);
            int h = Math.min((int)(r.height*zoom)+24, v.height);
            int y = (int)Math.round(r.y*zoom)-12;
            if (h == v.height && n.kind != CLASS) y = (int)(tile.rect.getCenterY()*zoom) - h/2;
            scrollRectToVisible(new Rectangle((int)(r.x*zoom)-16,y,w,h));
        });
    }
    private void focus(Tile tile) {
        selected = tile.node;
        status.accept(selected.summary());
        reveal(selected,false);
        repaint();
    }

    @Override public String getToolTipText(MouseEvent e) {
        Tile t = hit(e.getPoint());
        if (t == null) return null;
        if (t.node.kind == SQL) {
            String sql = t.node.subtitle.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                    .replace("\n", "<br>");
            return "<html><body width='480'>" + sql + "</body></html>";
        }
        return t.node.summary();
    }
    private Tile hit(Point p) {
        for (Tile t : tiles) if (t.rect.contains(p.x/zoom,p.y/zoom)) return t;
        return null;
    }

    private List<Node> children(Node parent) {
        var all = loaded.getOrDefault(parent,parent.children);
        if (details) return all;
        // Group only contiguous runs, so they stay in the correct source position.
        var result = new ArrayList<Node>();
        for (int i=0; i<all.size();) {
            Node n = all.get(i++);
            if (n.kind != CODE) {result.add(n); continue;}
            int start = i-1;
            while (i<all.size() && all.get(i).kind == CODE) i++;
            var group = all.subList(start,i);
            result.add(new Node(CODE,"… "+group.size()+" 条顺序语句","","",n.jump,group,null));
        }
        return result;
    }
    private final Map<Node,List<Node>> grouped = new IdentityHashMap<>();
    private Font headline(Node n) {
        return getFont().deriveFont(n.kind == CLASS || n.kind == ROUTE ? Font.BOLD : Font.PLAIN,
                n.kind == CLASS ? 15f : 13f);
    }
    private Font small() { return getFont().deriveFont(12f); }
    private Plan measure(Node n) {
        var kids = open.contains(n) ? (details ? children(n) : grouped.computeIfAbsent(n,this::children))
                .stream().map(this::measure).toList() : List.<Plan>of();
        int text = Math.max(getFontMetrics(headline(n)).stringWidth(n.title),
                Math.max(getFontMetrics(small()).stringWidth(n.subtitle),getFontMetrics(small()).stringWidth(n.comment)));
        int limit = n.kind == SQL || (n.kind == CALL && !n.subtitle.isEmpty()) ? 460 : n.kind == ROUTE ? 350 : 305;
        int w = Math.clamp(text + 30 + (canOpen(n) ? 26 : 0), 110, limit);
        int h = 38 + (n.subtitle.isBlank()?0:18) + (n.comment.isBlank()?0:19);
        int span = Math.max(h,kids.stream().mapToInt(Plan::span).sum()+Math.max(0,kids.size()-1)*ROW_GAP);
        return new Plan(n,w,h,span,kids);
    }
    private void place(Plan plan,int x,int top,Tile parent) {
        var box = new Rectangle(x,top+(plan.span-plan.height)/2,plan.width,plan.height);
        var t = new Tile(plan.node,box,parent);
        tiles.add(t);
        if (plan.kids.size()==1) top += (plan.span-plan.kids.getFirst().span)/2;
        for (Plan kid : plan.kids) {
            place(kid,x+plan.width+GAP,top,t);
            top += kid.span+ROW_GAP;
        }
    }

    private void rebuild() {
        tiles.clear();
        if (root != null) {
            place(measure(root),PAD,PAD,null);
        }
        int x=1,y=1;
        for (Tile t: tiles) {
            x = Math.max(x,t.rect.x+t.rect.width+PAD);
            y = Math.max(y,t.rect.y+t.rect.height+PAD);
        }
        setPreferredSize(new Dimension((int)Math.ceil(x*zoom),(int)Math.ceil(y*zoom)));
        revalidate();
        repaint();
    }

    private static Color mix(Color bg, Color fg, double percent) {
        return new Color((int)(bg.getRed()*(1-percent)+fg.getRed()*percent),
                (int)(bg.getGreen()*(1-percent)+fg.getGreen()*percent),
                (int)(bg.getBlue()*(1-percent)+fg.getBlue()*percent));
    }

    @Override protected void paintComponent(Graphics graphics) {
        super.paintComponent(graphics);
        Graphics2D g=(Graphics2D)graphics.create();
        try {
            var bg=getBackground();
            var fg=getForeground();
            var accent=bg.getRed()<130? new Color(97,202,185) : new Color(0,116,104);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING,RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            if (root==null) {g.setColor(fg);g.drawString(placeholder,24,46);return;}
            g.scale(zoom,zoom);
            g.setColor(mix(bg,fg,.32));
            g.setStroke(new BasicStroke(1.25f));
            for (Tile t: tiles) if (t.parent!=null) {
                var a=t.parent.rect;
                var b=t.rect;
                var edge=new Path2D.Double();
                edge.moveTo(a.getMaxX(),a.getCenterY());
                edge.curveTo(a.getMaxX()+GAP*.55,a.getCenterY(),b.x-GAP*.55,b.getCenterY(),b.x,b.getCenterY());
                g.draw(edge);
            }
            for (Tile t : tiles) {
                var r=t.rect;
                if (g.getClip()!=null && !g.getClip().intersects(r.x-2,r.y-2,r.width+4,r.height+4)) continue;
                Node n=t.node;
                Color c=switch(n.kind) {
                    case CLASS,ROUTE -> accent;
                    case EXIT -> new Color(197,100,114);
                    case BRANCH -> new Color(210,140,54);
                    case CALL -> new Color(78,137,207);
                    case SQL -> new Color(66, 168, 126);
                    case CODE -> mix(bg,fg,.45);
                };
                boolean active=n==selected;
                var outline=new RoundRectangle2D.Double(r.x,r.y,r.width,r.height,13,13);
                g.setColor(mix(bg,c,active?.14:.046));g.fill(outline);
                g.setStroke(new BasicStroke(active?1.8f:1f));
                g.setColor(active?c:mix(bg,c,.51));g.draw(outline);
                int span=r.width-26-(canOpen(n)?22:0);
                g.setFont(headline(n));g.setColor(fg);
                line(g,n.title,r.x+13,r.y+23,span);
                g.setFont(small());
                int baseline=r.y+23;
                if (!n.subtitle.isEmpty()) {
                    g.setColor(mix(bg, fg, .78));
                    String preview = n.kind == SQL ? n.subtitle.replace('\n', ' ') : n.subtitle;
                    line(g, preview, r.x + 13, baseline += 18, span);
                }
                if (!n.comment.isEmpty()) {
                    g.setColor(accent);line(g,n.comment,r.x+13,baseline+19,span);
                }
                if (canOpen(n)) {
                    int x=r.x+r.width-15, y=(int)r.getCenterY();
                    g.setColor(mix(bg,c,.18));g.fillOval(x-9,y-9,18,18);
                    g.setColor(fg);g.setStroke(new BasicStroke(1.25f));
                    if (Boolean.TRUE.equals(pending.get(n))) g.drawString("…",x-6,y+2);
                    else {
                        g.drawLine(x-4,y,x+4,y);
                        if (!open.contains(n)) g.drawLine(x,y-4,x,y+4);
                    }
                }
            }
        } finally {g.dispose();}
    }

    private static void line(Graphics2D g,String s,int x,int y,int width) {
        var fm=g.getFontMetrics();
        if (fm.stringWidth(s)<=width) {g.drawString(s,x,y); return;}
        int end=0,space=width-fm.stringWidth("…");
        while(end<s.length()) {
            int cp=s.codePointAt(end);
            space-=fm.charWidth(cp);
            if (space<0) break;
            end+=Character.charCount(cp);
        }
        g.drawString(s.substring(0,end)+"…",x,y);
    }
}
