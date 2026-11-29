package ai.koryki.ossie.expression;

import java.util.List;

/** An Ossie expression that KQL cannot say: see {@link OssieToKql}. */
public class NotExpressibleException extends RuntimeException {

    private final transient List<String> problems;

    public NotExpressibleException(String expression, List<String> problems) {
        super("'" + expression + "' is not an expression of KQL: " + String.join("; ", problems));
        this.problems = List.copyOf(problems);
    }

    /** What KQL cannot say about the expression. */
    public List<String> problems() {
        return problems;
    }
}
