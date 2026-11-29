package ai.koryki.ossie.converter;

import ai.koryki.ossie.converter.Issue.Severity;
import ai.koryki.ossie.expression.ExpressionSyntaxException;
import ai.koryki.ossie.expression.OssieExpressions;
import ai.koryki.ossie.model.Dataset;
import ai.koryki.ossie.model.Expression;
import ai.koryki.ossie.model.Field;
import ai.koryki.ossie.model.Metric;
import ai.koryki.ossie.model.OssieModel;
import ai.koryki.ossie.model.Relationship;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Checks what the Layer 1 specification requires of a model document that the JSON schema cannot:
 * unique names, keys and relationships that name existing fields, and expressions that the grammar
 * accepts.
 */
public final class OssieValidator {

    private OssieValidator() {}

    public static List<Issue> validate(OssieModel model) {
        List<Issue> issues = new ArrayList<>();
        if (blank(model.version())) {
            error(issues, "version", "is required");
        }
        if (blank(model.name())) {
            error(issues, "name", "is required");
        }
        if (model.datasets().isEmpty()) {
            error(issues, "datasets", "must not be empty");
        }
        Set<String> datasetNames = new HashSet<>();
        for (Dataset d : model.datasets()) {
            String path = "datasets[" + d.name() + "]";
            if (blank(d.name())) {
                error(issues, "datasets", "a dataset without a name");
                continue;
            }
            if (!datasetNames.add(key(d.name()))) {
                error(issues, path, "duplicate dataset name");
            }
            if (blank(d.source())) {
                error(issues, path + ".source", "is required");
            }
            dataset(d, path, issues);
        }
        Set<String> relationshipNames = new HashSet<>();
        for (Relationship r : model.relationships()) {
            relationship(model, r, relationshipNames, issues);
        }
        Set<String> metricNames = new HashSet<>();
        for (Metric m : model.metrics()) {
            String path = "metrics[" + m.name() + "]";
            if (!blank(m.name()) && !metricNames.add(key(m.name()))) {
                error(issues, path, "duplicate metric name");
            }
            metric(m, path, issues);
        }
        return issues;
    }

    public static boolean hasErrors(List<Issue> issues) {
        return issues.stream().anyMatch(i -> i.severity() == Severity.ERROR);
    }

    private static void dataset(Dataset d, String path, List<Issue> issues) {
        Set<String> names = new HashSet<>();
        Set<String> fieldNames = new HashSet<>();
        for (Field f : d.fields()) {
            String fp = path + ".fields[" + f.name() + "]";
            if (blank(f.name())) {
                error(issues, path + ".fields", "a field without a name");
                continue;
            }
            if (!names.add(key(f.name()))) {
                error(issues, fp, "duplicate field name");
            }
            fieldNames.add(key(f.name()));
            expression(f.expression(), fp + ".expression", issues);
        }
        for (Metric m : d.metrics()) {
            String mp = path + ".metrics[" + m.name() + "]";
            if (!blank(m.name()) && !names.add(key(m.name()))) {
                error(issues, mp, "a metric name must not collide with a field or metric name");
            }
            metric(m, mp, issues);
        }
        fieldsExist(d.primaryKey(), fieldNames, path + ".primary_key", issues);
        if (new HashSet<>(d.primaryKey().stream().map(OssieValidator::key).toList()).size()
                != d.primaryKey().size()) {
            error(issues, path + ".primary_key", "names a field twice");
        }
        Set<Set<String>> seen = new HashSet<>();
        int i = 0;
        for (List<String> uk : d.uniqueKeys()) {
            String up = path + ".unique_keys[" + i++ + "]";
            fieldsExist(uk, fieldNames, up, issues);
            Set<String> k = new HashSet<>(uk.stream().map(OssieValidator::key).toList());
            if (k.size() != uk.size()) {
                error(issues, up, "names a field twice");
            } else if (!seen.add(k)) {
                issues.add(new Issue(Severity.WARNING, up, "declares a key twice"));
            }
        }
    }

    private static void relationship(
            OssieModel model, Relationship r, Set<String> names, List<Issue> issues) {
        String path = "relationships[" + r.name() + "]";
        if (blank(r.name())) {
            error(issues, "relationships", "a relationship without a name");
        } else if (!names.add(key(r.name()))) {
            error(issues, path, "duplicate relationship name");
        }
        Dataset from = model.dataset(String.valueOf(r.from())).orElse(null);
        Dataset to = model.dataset(String.valueOf(r.to())).orElse(null);
        if (from == null) {
            error(issues, path + ".from", "unknown dataset '" + r.from() + "'");
        }
        if (to == null) {
            error(issues, path + ".to", "unknown dataset '" + r.to() + "'");
        }
        if (r.fromColumns().isEmpty() || r.fromColumns().size() != r.toColumns().size()) {
            error(issues, path, "from_columns and to_columns must be non-empty and equally long");
        }
        if (from != null) {
            fieldsExist(r.fromColumns(), fieldNames(from), path + ".from_columns", issues);
        }
        if (to != null) {
            fieldsExist(r.toColumns(), fieldNames(to), path + ".to_columns", issues);
        }
    }

    private static Set<String> fieldNames(Dataset d) {
        Set<String> names = new HashSet<>();
        d.fields().forEach(f -> names.add(key(f.name())));
        return names;
    }

    private static void fieldsExist(
            List<String> fields, Set<String> known, String path, List<Issue> issues) {
        for (String f : fields) {
            if (!known.contains(key(f))) {
                error(issues, path, "'" + f + "' is not a field of the dataset");
            }
        }
    }

    private static void metric(Metric m, String path, List<Issue> issues) {
        if (blank(m.name())) {
            error(issues, path, "a metric without a name");
        }
        expression(m.expression(), path + ".expression", issues);
    }

    private static void expression(Expression e, String path, List<Issue> issues) {
        if (e == null) {
            error(issues, path, "is required");
            return;
        }
        if (blank(e.sql()) && e.dialects().isEmpty()) {
            error(issues, path, "needs sql or dialects");
            return;
        }
        // only the portable form is ours to judge; other dialects are opaque
        e.portable()
                .ifPresent(
                        sql -> {
                            try {
                                OssieExpressions.parse(sql);
                            } catch (ExpressionSyntaxException ex) {
                                error(issues, path, ex.getMessage());
                            }
                        });
    }

    private static void error(List<Issue> issues, String path, String message) {
        issues.add(new Issue(Severity.ERROR, path, message));
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String key(String name) {
        return name == null ? "" : name.toLowerCase(Locale.ROOT);
    }
}
