package dev.controllermap;

import java.util.List;
import java.util.function.Supplier;

/** A snapshot of a source occurrence, not a resolved runtime target. Identity is per occurrence. */
final class Node {
    enum Kind { CLASS, ROUTE, BRANCH, CALL, EXIT, CODE, SQL }
    final Kind kind;
    final String title, subtitle, comment;
    final Runnable jump;
    final List<Node> children;
    final Supplier<List<Node>> readBody;

    Node(Kind kind, String title, String subtitle, String comment, Runnable jump,
         List<Node> children, Supplier<List<Node>> readBody) {
        this.kind = kind;
        this.title = title;
        this.subtitle = subtitle;
        this.comment = comment;
        this.jump = jump;
        this.children = List.copyOf(children);
        this.readBody = readBody;
    }

    String summary() {
        return String.join("  ·  ", java.util.stream.Stream.of(title, subtitle, comment)
                .filter(s -> !s.isBlank()).toList());
    }

    boolean matches(String query) {
        return summary().toLowerCase(java.util.Locale.ROOT).contains(query);
    }
}
