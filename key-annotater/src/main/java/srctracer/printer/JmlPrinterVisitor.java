package srctracer.printer;

import com.github.javaparser.ast.Modifier;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.comments.BlockComment;
import com.github.javaparser.ast.comments.Comment;
import com.github.javaparser.ast.comments.JavadocComment;
import com.github.javaparser.ast.comments.LineComment;
import com.github.javaparser.ast.nodeTypes.NodeWithVariables;
import com.github.javaparser.ast.type.ArrayType;
import com.github.javaparser.printer.DefaultPrettyPrinterVisitor;
import com.github.javaparser.printer.SourcePrinter;
import com.github.javaparser.printer.configuration.PrinterConfiguration;
import com.github.javaparser.utils.LineSeparator;
import srctracer.JmlJavadocComment;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import static com.github.javaparser.utils.Utils.normalizeEolInTextBlock;
import static com.github.javaparser.utils.Utils.trimTrailingSpaces;

public class JmlPrinterVisitor extends DefaultPrettyPrinterVisitor {

    /** Compared by identity, because equal comments can occur several times. */
    private final Set<Comment> printedEarly = Collections.newSetFromMap(new IdentityHashMap<>());

    public JmlPrinterVisitor(PrinterConfiguration configuration, SourcePrinter printer) {
        super(configuration, printer);
    }

    @Override
    public void visit(JavadocComment n, Void arg) {
        if (n instanceof JmlJavadocComment) {
            printJmlJavadocComment((JmlJavadocComment) n);
        } else {
            super.visit(n, arg);
        }
    }

    // The default printer omits the comments of modifiers and array types, and prints those of fields and classes
    // behind the type, where KeY rejects them. They can be JML modifiers, e.g.
    // public /*@ pure @*/ static /*@ nullable @*/ int[] f()

    @Override
    protected void printModifiers(NodeList<Modifier> modifiers) {
        for (Modifier modifier : modifiers) {
            printCommentsBefore(modifier);
            modifier.accept(this, null);
        }
        // JavaParser attaches the comment after the modifiers to the variable or the class name
        Node declaration = modifiers.getParentNode().orElse(null);
        if (declaration instanceof NodeWithVariables<?> variables) {
            printEarly(variables.getVariable(0));
        } else if (declaration instanceof TypeDeclaration<?> type) {
            printEarly(type.getName());
        }
    }

    private void printEarly(Node node) {
        for (Comment comment : commentsBefore(node)) {
            comment.accept(this, null);
            printedEarly.add(comment);
        }
    }

    @Override
    public void visit(BlockComment n, Void arg) {
        if (!printedEarly.contains(n)) {
            super.visit(n, arg);
        }
    }

    @Override
    public void visit(LineComment n, Void arg) {
        if (!printedEarly.contains(n)) {
            super.visit(n, arg);
        }
    }

    @Override
    public void visit(ArrayType n, Void arg) {
        printCommentsBefore(n);
        super.visit(n, arg);
    }

    private void printCommentsBefore(Node node) {
        commentsBefore(node).forEach(comment -> comment.accept(this, null));
    }

    /** JavaParser only attaches the last of several comments to the node, the others are children of its parent. */
    private static List<Comment> commentsBefore(Node node) {
        List<Comment> comments = new ArrayList<>();
        List<Node> siblings = new ArrayList<>(node.getParentNode().map(Node::getChildNodes).orElse(List.of()));
        siblings.sort(Node.NODE_BY_BEGIN_POSITION);
        for (Node sibling : siblings.subList(0, indexOf(siblings, node))) {
            if (sibling instanceof Comment comment) {
                comments.add(comment);
            } else {
                comments.clear();
            }
        }
        node.getComment().ifPresent(comments::add);
        return comments;
    }

    /** List.indexOf would compare the content of the nodes. */
    private static int indexOf(List<Node> nodes, Node node) {
        for (int i = 0; i < nodes.size(); i++) {
            if (nodes.get(i) == node) {
                return i;
            }
        }
        return 0;
    }

    private void printJmlJavadocComment(JmlJavadocComment n) {
        // TODO add?
        // printOrphanCommentsBeforeThisChildNode(n);
        printer.println(n.getHeader());
        final String commentContent = normalizeEolInTextBlock(
                n.getContent(),
                LineSeparator.SYSTEM.asRawString());
        String[] lines = commentContent.split("\\R");
        List<String> strippedLines = new ArrayList<>();
        for (String line : lines) {
            final String trimmedLine = line.trim();
            if (trimmedLine.startsWith("@")) {
                line = trimmedLine.substring(1);
            }
            line = trimTrailingSpaces(line);
            strippedLines.add(line);
        }
        boolean skippingLeadingEmptyLines = true;
        boolean prependEmptyLine = false;
        boolean prependSpace = strippedLines.stream().anyMatch(line -> !line.isEmpty() && !line.startsWith(" "));
        for (String line : strippedLines) {
            if (line.isEmpty()) {
                if (!skippingLeadingEmptyLines) {
                    prependEmptyLine = true;
                }
            } else {
                skippingLeadingEmptyLines = false;
                if (prependEmptyLine) {
                    printer.println("  @");
                    prependEmptyLine = false;
                }
                printer.print("  @");
                if (prependSpace) {
                    printer.print(" ");
                }
                printer.println(line);
            }
        }
        printer.println("  " + n.getFooter());

    }

}
