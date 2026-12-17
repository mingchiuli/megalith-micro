package wiki.chiu.micro;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

import org.hibernate.resource.jdbc.spi.StatementInspector;

/**
 * Captures the SQL Hibernate actually emits so integration tests can EXPLAIN the real statements.
 */
public class SqlCapture implements StatementInspector {

    private final List<String> statements = new CopyOnWriteArrayList<>();

    @Override
    public String inspect(String sql) {
        statements.add(sql);
        return sql;
    }

    public void clear() {
        statements.clear();
    }

    public List<String> statements() {
        return List.copyOf(statements);
    }

    public String lastMatching(Predicate<String> predicate) {
        return statements.stream()
            .filter(predicate)
            .reduce((first, second) -> second)
            .orElseThrow(
                () -> new AssertionError("no captured statement matched: " + statements));
    }
}
