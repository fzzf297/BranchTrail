package dev.controllermap;

import com.intellij.core.*;
import com.intellij.lang.LanguageExtension;
import com.intellij.lang.MetaLanguage;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.util.Disposer;
import com.intellij.psi.*;
import com.intellij.psi.augment.PsiAugmentProvider;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

public class Checks implements SpringReader.Links {
    private final SpringReader reader = new SpringReader(this);
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger jump = new AtomicInteger(-1);
    private final PsiFileFactory factory;
    private int count;

    Checks(PsiFileFactory factory) {this.factory=factory;}
    public Runnable jump(PsiElement e) {
        int offset=e.getTextOffset();
        return () -> jump.set(offset);
    }
    public Supplier<List<Node>> body(PsiMethod m) {
        return ()->{calls.incrementAndGet();return reader.logic(m);};
    }
    List<SpringReader.Controller> parse(String source) {
        var file=(PsiJavaFile)factory.createFileFromText("Demo.java", JavaLanguage.INSTANCE,source);
        return reader.read(file,"Demo.java");
    }
    private void check(boolean b, Object msg) {
        if (!b) throw new AssertionError(msg);
        count++;
    }
    private static void click(MindMap m,int x,int y,int times) {
        m.dispatchEvent(new MouseEvent(m,MouseEvent.MOUSE_CLICKED,System.currentTimeMillis(),
            0,x,y,times,false,MouseEvent.BUTTON1));
    }
    private static Point locate(MindMap map,String prefix) {
        var d=map.getPreferredSize();
        // Find the button near the actual right edge; expand changes every branch's coordinates.
        for(int y=6;y<d.height;y+=6) {
            for(int x=d.width-1;x>0;x--) {
                var at=new MouseEvent(map,MouseEvent.MOUSE_MOVED,0,0,x,y,0,false);
                String tip=map.getToolTipText(at);
                if(tip!=null && tip.startsWith(prefix)) return new Point(x-14,y+12);
            }
        }
        throw new AssertionError("Missing: "+prefix);
    }
    private static void save(MindMap map, String suffix) throws Exception {
        Dimension d=map.getPreferredSize();
        map.setSize(d);
        BufferedImage img=new BufferedImage(d.width,d.height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g=img.createGraphics();
        map.paint(g);
        g.dispose();
        ImageIO.write(img,"png",new java.io.File("map-"+suffix+".png"));
    }
    private static void dump(Node n,int indent) {
        System.out.println(" ".repeat(indent)+n.summary());
        for (Node kid:n.children) dump(kid,indent+2);
    }

    private void suite() throws Exception {
        String src=Files.readString(Path.of("examples/OrderController.java"));
        var entries=parse(src);
        check(entries.size()==1,entries);
        var order=entries.getFirst();
        Node root=order.root();
        check(root.comment.equals("订单管理"),root.comment);
        check(root.children.size()==4,root.children);
        dump(root,0);
        check(calls.get()==0,"eager expansion");
        check(root.children.get(0).title.equals("POST  /api/orders"),"empty mapping");
        check(root.children.get(1).title.equals("GET  /api/orders/{id}"),"id mapping");
        check(root.children.get(2).title.equals("POST  /api/orders/batch"),"request mapping");
        check(root.children.get(2).comment.equals("批量导入"),"line comment");
        check(root.children.get(3).title.startsWith("DELETE"),"delete mapping");
        check(order.filter("/BATCH").children.size()==1,"route filter");
        check(order.filter("creATe").children.size()==1,"method filter");
        check(order.filter("找不到")==null,"empty filter");
        Node post = root.children.getFirst();
        check(post.comment.equals("创建订单"),post.comment);
        var logic=post.readBody.get();
        for (Node n:logic) dump(n,2);
        check(logic.size()==3 && logic.getFirst().title.contains("code.isBlank()"),logic);
        check(logic.get(0).comment.equals("拒绝空订单"),logic.get(0).comment);
        check(logic.get(1).children.size()==2,"else");
        check(logic.get(1).children.get(1).children.getFirst().title.equals("service.create(code)"),"call");
        logic.getLast().jump.run();
        check(jump.get()==src.indexOf("return \"ok\""),"source offset");
        var loop=root.children.get(2).readBody.get().get(2);
        check(loop.title.equals("for (String code : codes)") && loop.children.size()==3,loop.title);
        check(loop.children.get(0).children.get(0).children.get(0).title.equals("continue"),"continue");
        check(loop.comment.equals("按输入顺序处理"),"for note");
        check(parse("import other.RestController; @RestController class Wrong {}").isEmpty(),"unrelated import");
        check(parse("import org.springframework.web.bind.annotation.*; class NotAController {void run(){}}").isEmpty(),"no marker");
        var c=parse("""
            import org.springframework.stereotype.Controller;
            import org.springframework.web.bind.annotation.*;
            @Controller @RequestMapping(path={"/v1/", "v2"})
            class Api {
                @RequestMapping(method={RequestMethod.PUT,RequestMethod.PATCH},value={"users","/items"})
                void update(){ dto.setLabel("x"); dto.setValue(load()); try { sync(); }catch(Exception ex){fail();} finally {close();} }
                @GetMapping(PATH) void byConstant(){}
                @GetMapping void noMappingPath(){}
                @PostMapping void doIt(){ do { sync(); } while(x); }
                private void noMapping(){}
            }
            """).getFirst().root();
        check(c.children.size()==4,c.children);
        check(c.children.get(0).title.equals("PUT|PATCH  /v1/users  ·  /v1/items  ·  /v2/users  ·  /v2/items"),c.children.get(0).title);
        var stmts=c.children.get(0).readBody.get();
        check(stmts.get(0).kind==Node.Kind.CODE && stmts.get(1).kind==Node.Kind.CALL,"setter");
        check(stmts.getLast().title.equals("finally") && stmts.get(3).title.contains("catch ("),"try");
        check(c.children.get(1).title.contains("⟨PATH⟩"),"constant");
        check(c.children.get(3).readBody.get().get(0).title.contains("while"),"do-while");

        var extra=parse("""
            @org.springframework.web.bind.annotation.RestController
            class Api {
                @org.springframework.web.bind.annotation.GetMapping("/x")
                void load() {
                    ping(); // previous
                    pong();
                    // first
                    // second
                    if (a) return;
                }
            }
            """).getFirst().root().children.get(0).readBody.get();
        check(extra.get(1).comment.isEmpty(),"trailing comment");
        check(extra.getLast().comment.equals("first · second"),extra.getLast().comment);
        calls.set(0);
        SwingUtilities.invokeAndWait(()->{
            try{
                MindMap m=new MindMap((n,done)->done.accept(n.readBody.get()),s->{});
                new JScrollPane(m);
                m.setBackground(new Color(248,250,252));m.setForeground(new Color(32,47,62));
                m.setFont(new Font("Noto Sans CJK SC",Font.PLAIN,13));
                m.showRoot(root,"");
                save(m,"start");
                var initial=m.getPreferredSize();
                int x=0, y=0;
                for(int i=initial.width-1;i>0;i--) {
                    MouseEvent hit=new MouseEvent(m,MouseEvent.MOUSE_MOVED,0,0,i,46,0,false);
                    String tip=m.getToolTipText(hit);
                    if(tip!=null && tip.startsWith("POST")){x=i-13;y=46;break;}
                }
                check(x>0,"route bounds");
                click(m,x,y,1);
                check(calls.get()==1 && m.getPreferredSize().width>initial.width,"expand first endpoint only");
                save(m,"open");
                var first=locate(m,"POST");
                click(m,first.x-50,first.y,2);
                check(jump.get()==src.indexOf("create("),"double click location");
                click(m,first.x,first.y,1);
                check(initial.equals(m.getPreferredSize()),"collapse");
                click(m,x,y,1);
                check(calls.get()==1,"body cache");
                Point branch=locate(m,"if (service.");
                click(m,branch.x,branch.y,1);
                Point no=locate(m,"false");
                click(m,no.x,no.y,1);
                check(locate(m,"service.create").x>no.x,"manual else branch");
                try {locate(m,"return \"duplicate");throw new AssertionError("sibling auto expanded");}
                catch(AssertionError expected){check(expected.getMessage().startsWith("Missing:"),"sibling stays closed");}
                save(m,"branch");
                m.details(true);m.zoom(-1);m.reset();
                check(initial.equals(m.getPreferredSize()),"reset");
            }catch(Exception e){throw new RuntimeException(e);}
        });
        System.out.println("PASS: "+count+" assertions (real IntelliJ PSI + Swing).");
    }

    @SuppressWarnings("unchecked")
    private static void registerCommonTokens(JavaCoreApplicationEnvironment app) throws ReflectiveOperationException {
        // Older SDKs use the legacy Java parser and have no syntax converter API.
        Class<?> converters;
        try {
            converters = Class.forName("com.intellij.platform.syntax.psi.ElementTypeConverters");
        } catch (ClassNotFoundException legacySdk) {
            return;
        }
        var extension = (LanguageExtension<Object>) converters.getMethod("getInstance").invoke(null);
        var factory = Class.forName("com.intellij.platform.syntax.psi.CommonElementTypeConverterFactory")
                .getConstructor().newInstance();
        app.addExplicitExtension(extension, JavaLanguage.INSTANCE, factory);
    }

    private static void runChecks() throws Exception {
        var parent = Disposer.newDisposable();
        try {
            var app = new JavaCoreApplicationEnvironment(parent);
            var area = app.getApplication().getExtensionArea();
            if (!area.hasExtensionPoint(MetaLanguage.EP_NAME)) {
                CoreApplicationEnvironment.registerExtensionPoint(area, MetaLanguage.EP_NAME, MetaLanguage.class);
            }
            CoreApplicationEnvironment.registerExtensionPoint(area, PsiAugmentProvider.EP_NAME, PsiAugmentProvider.class);
            registerCommonTokens(app);
            var project = new JavaCoreProjectEnvironment(parent, app).getProject();
            new Checks(PsiFileFactory.getInstance(project)).suite();
        } finally {
            Disposer.dispose(parent);
        }
    }

    public static void main(String[] args) {
        // IDEA 2025.3 leaves a non-daemon PeriodicMetricReader running after disposal.
        try {
            runChecks();
        } catch (Throwable failure) {
            failure.printStackTrace();
            System.exit(1);
        }
        System.exit(0);
    }
}
