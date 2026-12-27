package dev.controllermap;

import com.intellij.openapi.progress.ProgressManager;
import com.intellij.psi.*;

import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static dev.controllermap.Node.Kind.*;

/** All PSI access belongs to a read action. Only smart references escape to the UI. */
final class SpringReader {
    interface Links {
        Runnable jump(PsiElement element);
        Supplier<List<Node>> body(PsiMethod method);
    }

    record Controller(String name, String qualifiedName, String file, Node root) {
        @Override public String toString() { return name; }
        Node filter(String query) {
            String q = query.strip().toLowerCase(Locale.ROOT);
            if (q.isEmpty() || root.matches(q) || qualifiedName.toLowerCase(Locale.ROOT).contains(q)) return root;
            List<Node> routes = root.children.stream().filter(n -> n.matches(q)).toList();
            return routes.isEmpty() ? null : new Node(CLASS, name, root.subtitle, root.comment,
                    root.jump, routes, null);
        }
    }

    private static final Set<String> MAPPINGS = Set.of("GetMapping", "PostMapping", "PutMapping",
            "DeleteMapping", "PatchMapping", "RequestMapping");
    private final Links links;
    private final CallTree calls;

    SpringReader(Links links) {
        this(links, null);
    }

    SpringReader(Links links, CallTree calls) {
        this.links = links;
        this.calls = calls;
    }

    List<Controller> read(PsiJavaFile file, String path) {
        List<Controller> result = new ArrayList<>();
        for (PsiClass c : file.getClasses()) readClass(c, path, result);
        return result;
    }

    private void readClass(PsiClass c, String file, List<Controller> result) {
        ProgressManager.checkCanceled();
        if (c.getName() == null) return;
        boolean controller = annotation(c, Set.of("RestController", "Controller")) != null;
        if (controller && !c.isInterface()) {
            PsiAnnotation base = annotation(c, Set.of("RequestMapping"));
            var routes = new ArrayList<Node>();
            for (PsiMethod m : c.getMethods()) {
                PsiAnnotation mapping = annotation(m, MAPPINGS);
                if (mapping == null) continue;
                String params = Arrays.stream(m.getParameterList().getParameters())
                        .map(p -> p.getTypeElement() == null ? "?" : p.getTypeElement().getText())
                        .collect(Collectors.joining(", "));
                routes.add(new Node(ROUTE, route(base, mapping), m.getName() + "(" + params + ")",
                        comment(m), links.jump(m), List.of(), links.body(m)));
            }
            String fqn = Objects.requireNonNullElse(c.getQualifiedName(), c.getName());
            Node root = new Node(CLASS, c.getName(), "", comment(c), links.jump(c), routes, null);
            result.add(new Controller(c.getName(), fqn, file, root));
        }
        for (PsiClass inner : c.getInnerClasses()) readClass(inner, file, result);
    }

    // Direct Spring annotations only. Match imports even if the Maven dependencies aren't loaded.
    private static PsiAnnotation annotation(PsiModifierListOwner owner, Set<String> accepted) {
        for (PsiAnnotation a : owner.getAnnotations()) {
            var r = a.getNameReferenceElement();
            if (r == null || !accepted.contains(r.getReferenceName())) continue;
            String name = r.getReferenceName();
            String pkg = name.equals("Controller") ? "org.springframework.stereotype" :
                    "org.springframework.web.bind.annotation";
            if (r.isQualified()) {
                if (r.getText().equals(pkg + "." + name)) return a;
                continue;
            }
            var file = (PsiJavaFile) owner.getContainingFile();
            boolean imported = file.getPackageName().equals(pkg);
            PsiImportList imports = file.getImportList();
            if (imports != null) {
                for (PsiImportStatement s : imports.getImportStatements()) {
                    String q = s.getQualifiedName();
                    if (q == null) continue;
                    if (s.isOnDemand()) imported |= q.equals(pkg);
                    else if (q.endsWith("." + name)) {
                        imported = q.equals(pkg + "." + name);
                        break;
                    }
                }
            }
            if (imported) return a;
        }
        return null;
    }

    private static List<PsiAnnotationMemberValue> values(PsiAnnotation a, String... names) {
        if (a == null) return List.of();
        for (String name : names) {
            for (PsiNameValuePair pair : a.getParameterList().getAttributes()) {
                if (!name.equals(Objects.requireNonNullElse(pair.getName(), "value"))) continue;
                PsiAnnotationMemberValue v = pair.getValue();
                if (v instanceof PsiArrayInitializerMemberValue array) return List.of(array.getInitializers());
                if (v != null) return List.of(v);
            }
        }
        return List.of();
    }

    private static List<String> paths(PsiAnnotation a) {
        List<String> paths = new ArrayList<>();
        for (var v : values(a, "path", "value")) {
            if (v instanceof PsiLiteralExpression l && l.getValue() instanceof String s) paths.add(s);
            else paths.add("⟨" + v.getText() + "⟩");
        }
        return paths.isEmpty() ? List.of("") : paths;
    }

    private static Set<String> verbs(PsiAnnotation a) {
        if (a == null) return Set.of();
        String name = a.getNameReferenceElement().getReferenceName();
        if (!"RequestMapping".equals(name)) return Set.of(name.replace("Mapping", "").toUpperCase(Locale.ROOT));
        Set<String> result = new LinkedHashSet<>();
        for (var v : values(a, "method")) result.add(v.getText().replace("RequestMethod.", ""));
        return result;
    }

    private static String route(PsiAnnotation base, PsiAnnotation method) {
        var verbs = new LinkedHashSet<>(verbs(base));
        verbs.addAll(verbs(method));
        String prefix = verbs.isEmpty() ? "ANY" : String.join("|", verbs);
        List<String> items = new ArrayList<>();
        for (String p : paths(base)) for (String s : paths(method)) {
            String part = p.isEmpty() || s.isEmpty() ? p + s :
                    p.replaceFirst("/$", "") + "/" + s.replaceFirst("^/", "");
            items.add(part.startsWith("/") || part.startsWith("⟨") ? part : "/" + part);
        }
        return prefix + "  " + String.join("  ·  ", items);
    }

    static String comment(PsiElement node) {
        if (node instanceof PsiDocCommentOwner d && d.getDocComment() != null)
            return clean(d.getDocComment());
        // Skip whitespace, but not blank lines or end-of-line notes of the previous statement.
        Deque<String> lines = new ArrayDeque<>();
        // The Java parser can bind // or /* */ to the declaration as its first children.
        for (PsiElement c=node.getFirstChild(); c instanceof PsiComment; ) {
            lines.addLast(clean((PsiComment)c));
            c=c.getNextSibling();
            if (c instanceof PsiWhiteSpace) c=c.getNextSibling();
        }
        PsiElement previous = node.getPrevSibling();
        while (previous instanceof PsiWhiteSpace w && w.getText().chars().filter(c -> c == '\n').count() <= 1) {
            if (!(w.getPrevSibling() instanceof PsiComment c)) break;
            PsiElement left = c.getPrevSibling();
            if (left != null && (!(left instanceof PsiWhiteSpace) || !left.getText().contains("\n"))) break;
            lines.addFirst(clean(c));
            previous = left;
        }
        return String.join(" · ", lines);
    }

    private static String clean(PsiComment c) {
        String raw = c.getText().replaceFirst("^//|^/\\*+", "").replaceFirst("\\*/$", "");
        return raw.lines().map(s -> s.strip().replaceFirst("^\\*\\s?", ""))
                .filter(s -> !s.isBlank() && !s.startsWith("@")).collect(Collectors.joining(" "));
    }

    List<Node> logic(PsiMethod method) {
        return block(method.getBody());
    }

    private List<Node> block(PsiCodeBlock body) {
        if (body == null) return List.of();
        var out = new ArrayList<Node>();
        for (var s : body.getStatements()) out.addAll(statement(s));
        return out;
    }

    private Node node(Node.Kind kind, String label, PsiElement source, List<Node> children) {
        if (calls != null && source instanceof PsiStatement statement && !(statement instanceof PsiBlockStatement)) {
            var targets = calls.targets(statement);
            if (!targets.isEmpty()) {
                targets.addAll(children);
                children = targets;
            }
        }
        return snapshot(kind, label, source, children);
    }

    private Node snapshot(Node.Kind kind, String label, PsiElement source, List<Node> children) {
        return new Node(kind, label, "", comment(source), links.jump(source), children, null);
    }

    private List<Node> statement(PsiStatement s) {
        ProgressManager.checkCanceled();
        if (s == null) return List.of();
        if (s instanceof PsiBlockStatement b) return block(b.getCodeBlock());
        if (s instanceof PsiIfStatement branch) {
            var items = new ArrayList<Node>();
            PsiStatement yes = branch.getThenBranch(), no = branch.getElseBranch();
            if (yes != null) items.add(snapshot(BRANCH, "true", yes, statement(yes)));
            if (no != null) items.add(snapshot(BRANCH, "false · else", no, statement(no)));
            return List.of(node(BRANCH, "if (" + text(branch.getCondition()) + ")", branch, items));
        }
        if (s instanceof PsiLoopStatement l) {
            String header = l instanceof PsiDoWhileStatement d ? "do … while (" + text(d.getCondition()) + ")" :
                    l.getBody() == null ? s.getText() :
                            s.getText().substring(0, l.getBody().getStartOffsetInParent()).strip();
            return List.of(node(BRANCH, header, s, statement(l.getBody())));
        }
        if (s instanceof PsiTryStatement t) {
            var groups = new ArrayList<Node>();
            String resources = t.getResourceList() == null ? "" : " " + t.getResourceList().getText();
            groups.add(node(BRANCH, "try" + resources, s, block(t.getTryBlock())));
            for (PsiCatchSection c : t.getCatchSections()) {
                groups.add(node(BRANCH, "catch (" + text(c.getParameter()) + ")", c, block(c.getCatchBlock())));
            }
            String title = groups.size() > 1 ? "try / catch" : "try";
            PsiCodeBlock cleanup = t.getFinallyBlock();
            if (cleanup != null) {
                title += " / finally";
                groups.add(node(BRANCH, "finally", cleanup, block(cleanup)));
            }
            return List.of(snapshot(BRANCH, title, t, groups));
        }
        if (s instanceof PsiSwitchStatement sw)
            return List.of(node(BRANCH, "switch (" + text(sw.getExpression()) + ")", s, block(sw.getBody())));
        if (s instanceof PsiSwitchLabeledRuleStatement rule) {
            String label = rule.getBody() == null ? s.getText() :
                    s.getText().substring(0, rule.getBody().getStartOffsetInParent()).strip();
            return List.of(node(BRANCH, label, s, statement(rule.getBody())));
        }
        if (s instanceof PsiSynchronizedStatement lock)
            return List.of(node(BRANCH, "synchronized (" + text(lock.getLockExpression()) + ")", s, block(lock.getBody())));
        boolean exit = s instanceof PsiReturnStatement || s instanceof PsiThrowStatement ||
                s instanceof PsiBreakStatement || s instanceof PsiContinueStatement || s instanceof PsiYieldStatement;
        String label = s.getText().strip().replaceFirst(";$", "");
        if (s instanceof PsiExpressionStatement e && e.getExpression() instanceof PsiMethodCallExpression call) {
            String name = call.getMethodExpression().getReferenceName();
            if (name != null && name.matches("set[A-Z].*") && call.getArgumentList().getExpressionCount()==1
                    && !nestedCall(call) && comment(s).isEmpty())
                return List.of(node(CODE, label, s, List.of()));
            return List.of(node(CALL, label, s, List.of()));
        }
        if (s instanceof PsiDeclarationStatement || s instanceof PsiExpressionStatement) {
            if (nestedCall(s) || !comment(s).isBlank()) return List.of(node(CALL, label, s, List.of()));
            return List.of(node(CODE, label, s, List.of()));
        }
        return List.of(node(exit ? EXIT : BRANCH, label, s, List.of()));
    }

    private static boolean nestedCall(PsiElement e) {
        for (var child : e.getChildren()) {
            if (child instanceof PsiMethodCallExpression || child instanceof PsiNewExpression ||
                    child instanceof PsiConditionalExpression || child instanceof PsiSwitchExpression ||
                    child instanceof PsiLambdaExpression || nestedCall(child)) return true;
        }
        return false;
    }

    private static String text(PsiElement e) { return e == null ? "?" : e.getText(); }
}
