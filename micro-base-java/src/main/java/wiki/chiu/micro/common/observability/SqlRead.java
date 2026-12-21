package wiki.chiu.micro.common.observability;

import io.micrometer.core.instrument.Metrics;
import io.micrometer.core.instrument.Timer;

import java.util.Locale;
import java.util.function.Supplier;

/** One measured operation is one SQL projection including JDBC result consumption, not a transaction. */
public enum SqlRead {
    LOGIN, AUTHORIZATION, USER_ACCESS, ROLE_GRANTS, USERS, ROLES, AUTHORITIES,
    ARTICLE, EDITOR, RENEWAL, VERSIONS, VERSION_DETAIL, WRITE_SNAPSHOT, ADMIN_PREVIEW;

    private final Timer timer = Metrics.timer("megalith.sql.read.duration", "projection", name().toLowerCase(Locale.ROOT));

    public <T> T measure(Supplier<T> query) {
        return timer.record(query);
    }
}
