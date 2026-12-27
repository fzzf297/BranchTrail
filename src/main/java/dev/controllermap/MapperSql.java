package dev.controllermap;

import com.intellij.openapi.progress.ProgressManager;
import com.intellij.psi.*;
import com.intellij.psi.search.FilenameIndex;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.PsiSearchHelper;
import com.intellij.psi.xml.XmlFile;
import com.intellij.psi.xml.XmlTag;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

final class MapperSql {
    private static final Set<String> STATEMENTS = Set.of("select", "insert", "update", "delete");

    static List<Node> read(PsiMethod method, SpringReader.Links links) {
        var result = new ArrayList<Node>();
        for (String name : List.of("Select", "Insert", "Update", "Delete")) {
            var annotation = method.getAnnotation("org.apache.ibatis.annotations." + name);
            if (annotation == null) continue;
            var value = annotation.findDeclaredAttributeValue("value");
            if (value == null) continue;
            String sql = value instanceof PsiArrayInitializerMemberValue parts
                    ? Arrays.stream(parts.getInitializers()).map(MapperSql::text).collect(Collectors.joining(" "))
                    : text(value);
            result.add(sqlNode("@" + name, sql, annotation, links, List.of()));
        }
        var owner = method.getContainingClass();
        if (owner == null || owner.getQualifiedName() == null || !result.isEmpty()) return result;

        var project = method.getProject();
        var scope = GlobalSearchScope.projectScope(project);
        var files = new LinkedHashSet<XmlFile>();
        var manager = PsiManager.getInstance(project);
        for (var file : FilenameIndex.getVirtualFilesByName(owner.getName() + ".xml", scope)) {
            if (manager.findFile(file) instanceof XmlFile xml) files.add(xml);
        }
        // Mapper filenames need not match the interface. Use the word index, then verify the namespace.
        PsiSearchHelper.getInstance(project).processAllFilesWithWordInText(owner.getName(), scope, file -> {
            if (file instanceof XmlFile xml) files.add(xml);
            return true;
        }, true);
        for (XmlFile file : files) {
            ProgressManager.checkCanceled();
            XmlTag root = file.getRootTag();
            if (root == null || !"mapper".equals(root.getName())
                    || !owner.getQualifiedName().equals(root.getAttributeValue("namespace"))) continue;
            for (var tag : root.getSubTags()) {
                if (STATEMENTS.contains(tag.getName()) && method.getName().equals(tag.getAttributeValue("id"))) {
                    result.add(xmlNode(root, tag, links, Set.of()));
                }
            }
        }
        return result;
    }

    private static Node xmlNode(XmlTag root, XmlTag tag, SpringReader.Links links, Set<String> ancestors) {
        String id = tag.getAttributeValue("id");
        var fragments = new ArrayList<Node>();
        var visited = new LinkedHashSet<>(ancestors);
        visited.add(id);
        var refs = new LinkedHashSet<String>();
        collectIncludes(tag, refs);
        for (String ref : refs) {
            if (visited.contains(ref)) continue;
            for (XmlTag fragment : root.findSubTags("sql")) {
                if (ref.equals(fragment.getAttributeValue("id"))) {
                    fragments.add(xmlNode(root, fragment, links, visited));
                }
            }
        }
        return sqlNode(tag.getContainingFile().getName() + " · " + id, tag.getValue().getText(), tag, links, fragments);
    }

    private static void collectIncludes(XmlTag tag, Set<String> refs) {
        ProgressManager.checkCanceled();
        for (var child : tag.getSubTags()) {
            String ref = child.getAttributeValue("refid");
            if ("include".equals(child.getName()) && ref != null) refs.add(ref);
            else collectIncludes(child, refs);
        }
    }

    private static String text(PsiAnnotationMemberValue value) {
        if (value instanceof PsiExpression expression) {
            var helper = JavaPsiFacade.getInstance(value.getProject()).getConstantEvaluationHelper();
            if (helper.computeConstantExpression(expression) instanceof String sql) return sql;
        }
        return value.getText();
    }

    private static Node sqlNode(String location, String sql, PsiElement source,
                                SpringReader.Links links, List<Node> fragments) {
        return new Node(Node.Kind.SQL, "SQL · " + location, sql.strip(),
                "", links.jump(source), fragments, null);
    }
}
