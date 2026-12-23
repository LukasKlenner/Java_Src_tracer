package srctracer;

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.visitor.VoidVisitorAdapter;
import srctracer.printer.JmlPrinter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static srctracer.util.JavaParserUtil.hasJmlContract;
import static srctracer.util.JavaParserUtil.isMainMethod;

public class KeySourceTransformer extends SourceTransformer {

    private final String targetMethodName;
    private MethodDeclaration tracedMethod;

    public KeySourceTransformer() {
        this(null);
    }

    public KeySourceTransformer(String targetMethodName) {
        this.targetMethodName = targetMethodName;
    }

    @Override
    public String transformToString(Path input) throws IOException {
        String result = super.transformToString(input);
        for (String lost : findLostJml(Files.readString(input), result)) {
            System.err.println("Warning: this JML comment of " + input + " is missing in the source for KeY: " + lost);
        }
        return result;
    }

    /** JML comments of the source that were lost by parsing and printing it. */
    static List<String> findLostJml(String source, String printed) {
        List<String> lost = jmlComments(source);
        jmlComments(printed).forEach(lost::remove);
        return lost;
    }

    private static List<String> jmlComments(String source) {
        return StaticJavaParser.parse(source).getAllComments().stream()
                .map(c -> c.getContent().strip().replaceAll("\\s+", " "))
                .filter(content -> content.startsWith("@"))
                .collect(Collectors.toCollection(ArrayList::new));
    }

    @Override
    protected void performTransformation(CompilationUnit compilationUnit) {
        setJmlPrinter(compilationUnit);
        KeyAnnotaterVisitor visitor = new KeyAnnotaterVisitor();
        visitor.visit(compilationUnit, null);
    }

    public MethodDeclaration getTracedMethod() {
        return tracedMethod;
    }

    private void setJmlPrinter(CompilationUnit compilationUnit) {
        compilationUnit.printer(new JmlPrinter());
    }

    private boolean isTargetMethod(MethodDeclaration md) {
        if (targetMethodName != null) {
            return md.getNameAsString().equals(targetMethodName);
        }
        return isMainMethod(md);
    }

    private class KeyAnnotaterVisitor extends VoidVisitorAdapter<Void> {

        @Override
        public void visit(MethodDeclaration md, Void arg) {
            super.visit(md, arg);

            if (!isTargetMethod(md)) {
                return;
            }

            tracedMethod = md;

            // a user-written contract is the bug specification and is verified as it is
            if (hasJmlContract(md)) {
                String contract = md.getComment().get().getContent();
                if (!contract.contains("normal_behavior") && !contract.contains("normal_behaviour")) {
                    throw new IllegalArgumentException("The JML contract of " + md.getNameAsString()
                            + " must be a normal_behavior contract (the proof obligation verifies it)");
                }
                return;
            }

            // no contract: only verify that the method terminates normally (no uncaught exception)
            JmlJavadocCommentBuilder builder = new JmlJavadocCommentBuilder();
            builder.setIsNormalBehaviour(true);

            builder.addAssignable("\\everything");


//            builder.addEnsures("(\\forall int j; 0<=j && j < array.length;" +
//                    "             (\\num_of int i; 0<=i && i < array.length; \\old(array[i]) == array[j])" +
//                    "          == (\\num_of int i; 0<=i && i < array.length;      array[i]  == array[j]))");
//
//            builder.addEnsures("(\\forall int i; 0<=i && i<array.length-1; array[i] <= array[i+1])");

            md.setJavadocComment(builder.build());
        }
    }

}
