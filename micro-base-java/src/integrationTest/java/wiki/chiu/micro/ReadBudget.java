package wiki.chiu.micro;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.function.Supplier;

import javax.sql.DataSource;

import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Hibernate's StatementInspector does not see JdbcClient. Count reads on the test connection instead. */
public final class ReadBudget {
    private ReadBudget() {
    }

    public static <T> T oneSelect(ApplicationContext context, Supplier<T> query) {
        var jdbc = new JdbcTemplate(context.getBean(DataSource.class));
        var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        transaction.setIsolationLevel(TransactionTemplate.ISOLATION_REPEATABLE_READ);
        transaction.setReadOnly(true);
        return transaction.execute(ignored -> {
            long before = selects(jdbc);
            T result = query.get();
            assertThat(selects(jdbc) - before).as("MariaDB SELECT statements").isOne();
            return result;
        });
    }

    private static long selects(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SHOW SESSION STATUS LIKE 'Com_select'", (row, index) -> row.getLong(2));
    }
}
