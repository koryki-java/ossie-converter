package ai.koryki.ossie.converter;

import ai.koryki.catalog.domain.Entity;
import ai.koryki.catalog.domain.Link;
import ai.koryki.catalog.schema.Relation;
import ai.koryki.measure.Measures;
import ai.koryki.measure.catalog.Measure;
import ai.koryki.measure.generator.AggRewriter;
import ai.koryki.measure.generator.Rewritten;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The queries one asks of a converted catalog: every entity fetched, every link followed, every
 * measure asked for. The same set on every example and every dialect.
 */
final class ConvertedQueries {

    /** A query by name, in KQL as the engine takes it (a measure is rewritten); or why not. */
    record Query(String name, String kql, String refused) {}

    private ConvertedQueries() {}

    static List<Query> of(CatalogConversion c) {
        List<Query> queries = new ArrayList<>();
        for (Entity e : c.model().getEntities()) {
            queries.add(
                    new Query(
                            e.getName(),
                            "FIND "
                                    + e.getName()
                                    + " x FETCH "
                                    + e.getAttributes().stream()
                                            .limit(5)
                                            .map(a -> "x." + a.getName())
                                            .collect(Collectors.joining(", ")),
                            null));
        }
        for (Relation r : c.schema().getRelations()) {
            Entity from = entityOf(c, r.getStartTable());
            Entity to = entityOf(c, r.getEndTable());
            String link =
                    c.model().getLinks().stream()
                            .filter(l -> l.getRelations().contains(r.getName()))
                            .map(Link::getName)
                            .findFirst()
                            .orElseThrow();
            String join = from == to ? " b" : " b";
            queries.add(
                    new Query(
                            "link " + link,
                            "FIND "
                                    + from.getName()
                                    + " a, VIA "
                                    + link
                                    + " "
                                    + to.getName()
                                    + join
                                    + " FETCH a."
                                    + from.getAttributes().get(0).getName()
                                    + ", b."
                                    + to.getAttributes().get(0).getName(),
                            null));
        }
        AggRewriter rewriter = new AggRewriter(c.schema(), c.model(), c.measures());
        for (Entity e : c.model().getEntities()) {
            for (Measure m : Measures.of(c.measures(), e.getTable())) {
                String kql = measureQuery(c, e, m);
                Rewritten r = rewriter.rewrite(kql);
                queries.add(
                        new Query(
                                "measure " + e.getName() + "." + m.getName(),
                                r.ok() ? r.kql() : kql,
                                r.ok() ? null : "refused: " + r.violations()));
            }
        }
        return queries;
    }

    /**
     * Asks for the measure. A derived measure reads others, of other tables: the query joins each
     * of those tables to the measure's own, along the link between the two.
     */
    private static String measureQuery(CatalogConversion c, Entity home, Measure m) {
        StringBuilder from = new StringBuilder("FIND " + home.getName() + " x");
        Set<String> read = new LinkedHashSet<>();
        Matcher refs = AGG_OF.matcher(m.getExpression());
        while (refs.find()) {
            read.add(refs.group(1));
        }
        for (String name : read) {
            if (name.equals(home.getName())) {
                continue;
            }
            Entity other =
                    c.model().getEntities().stream()
                            .filter(e -> e.getName().equals(name))
                            .findFirst()
                            .orElseThrow();
            String link =
                    c.schema().getRelations().stream()
                            .filter(
                                    r ->
                                            r.getStartTable().equals(home.getTable())
                                                    && r.getEndTable().equals(other.getTable()))
                            .flatMap(
                                    r ->
                                            c.model().getLinks().stream()
                                                    .filter(
                                                            l ->
                                                                    l.getRelations()
                                                                            .contains(r.getName())))
                            .map(Link::getName)
                            .findFirst()
                            .orElseThrow();
            from.append(", VIA ").append(link).append(' ').append(name).append(' ').append(name);
        }
        return from + " FETCH agg(x." + m.getName() + ") m";
    }

    private static final Pattern AGG_OF = Pattern.compile("agg\\((\\w+)\\.");

    private static Entity entityOf(CatalogConversion c, String table) {
        return c.model().getEntities().stream()
                .filter(e -> table.equals(e.getTable()))
                .findFirst()
                .orElseThrow();
    }
}
