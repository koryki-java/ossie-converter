package ai.koryki.ossie.expression;

import java.util.List;

/** An expression that the Ossie expression grammar does not accept. */
public class ExpressionSyntaxException extends RuntimeException {

    private final transient List<String> errors;

    public ExpressionSyntaxException(String expression, List<String> errors) {
        super("invalid Ossie expression '" + expression + "': " + String.join("; ", errors));
        this.errors = List.copyOf(errors);
    }

    /** The syntax errors, each as {@code line:column message}. */
    public List<String> errors() {
        return errors;
    }
}
