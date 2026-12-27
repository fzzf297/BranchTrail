package dev.controllermap;

import com.intellij.openapi.progress.ProgressManager;
import com.intellij.psi.*;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.searches.OverridingMethodsSearch;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/** Resolve one method at a time inside the tool window's background read action. */
final class CallTree {
    private final SpringReader.Links links;
    private final Set<String> path;

    private CallTree(SpringReader.Links links, Set<String> ancestors, PsiMethod method) {
        this.links = links;
        path = new HashSet<>(ancestors);
        path.add(key(method));
    }

    static List<Node> read(PsiMethod method, SpringReader.Links links, Set<String> ancestors) {
        if (method.getBody() == null) {
            return MapperSql.read(method, links);
        }
        return new SpringReader(links, new CallTree(links, ancestors, method)).logic(method);
    }

    private static String key(PsiMethod method) {
        return method.getContainingFile().getVirtualFile().getPath() + ":" + method.getTextOffset();
    }

    List<Node> targets(PsiStatement statement) {
        var scope = GlobalSearchScope.projectScope(statement.getProject());
        var methods = new LinkedHashSet<PsiMethod>();
        statement.accept(new JavaRecursiveElementVisitor() {
            private boolean inLambda;

            @Override
            public void visitLambdaExpression(PsiLambdaExpression expression) {
                boolean previous = inLambda;
                inLambda = true;
                super.visitLambdaExpression(expression);
                inLambda = previous;
            }

            @Override
            public void visitStatement(PsiStatement nested) {
                // Java control-flow bodies already have their own nodes.
                if (nested == statement || inLambda || (statement instanceof PsiForStatement loop
                        && (nested == loop.getInitialization() || nested == loop.getUpdate()))) {
                    super.visitStatement(nested);
                }
            }

            @Override
            public void visitClass(PsiClass nested) {
                // A local class declaration is not an invocation.
            }

            @Override
            public void visitMethodCallExpression(PsiMethodCallExpression call) {
                super.visitMethodCallExpression(call);
                ProgressManager.checkCanceled();
                PsiMethod resolved = call.resolveMethod();
                if (resolved == null || !(resolved.getNavigationElement() instanceof PsiMethod method)
                        || !inProject(method, scope)) {
                    return;
                }
                if (method.getBody() == null) {
                    var implementations = OverridingMethodsSearch.search(method, scope, true).findAll().stream()
                            .filter(m -> m.getBody() != null && inProject(m, scope)).toList();
                    if (!implementations.isEmpty()) {
                        methods.addAll(implementations);
                        return;
                    }
                }
                methods.add(method);
            }
        });
        var result = new ArrayList<Node>();
        for (PsiMethod method : methods) {
            result.add(target(method));
        }
        return result;
    }

    private static boolean inProject(PsiMethod method, GlobalSearchScope scope) {
        var file = method.getContainingFile();
        return method.getContainingClass() != null && file != null && file.getVirtualFile() != null
                && scope.contains(file.getVirtualFile()) && !(method instanceof PsiCompiledElement);
    }

    private Node target(PsiMethod method) {
        var owner = method.getContainingClass();
        String title = owner.getName() + "." + method.getName();
        String params = Stream.of(method.getParameterList().getParameters())
                .map(p -> p.getType().getPresentableText()).collect(Collectors.joining(", ", "(", ")"));
        boolean recursive = path.contains(key(method));
        var pointer = SmartPointerManager.createPointer(method);
        return new Node(Node.Kind.CALL, title, params, recursive ? "循环调用，停止展开" : SpringReader.comment(method),
                links.jump(method), List.of(), recursive ? null : () -> {
                    var current = pointer.getElement();
                    return current == null ? List.of() : read(current, links, path);
                });
    }
}
