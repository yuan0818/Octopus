package io.yuan.octopus.review.config;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import javax.sql.DataSource;
import java.util.Map;

/** Additive, repeatable migration; original reports and model verdicts remain unchanged. */
@Component("reviewFindingSchema")
public class ReviewFindingSchema {
    public ReviewFindingSchema(DataSource dataSource) {
        var jdbc = new JdbcTemplate(dataSource);
        Integer table = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='review_finding'", Integer.class);
        if (table == null || table == 0) return;
        var columns = Map.of("decision", "VARCHAR(20) NULL", "decision_reason", "VARCHAR(2000) NULL",
                "decided_at", "DATETIME(6) NULL", "decision_version", "BIGINT NOT NULL DEFAULT 0");
        columns.forEach((column, definition) -> {
            Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='review_finding' AND column_name=?", Integer.class, column);
            if (count != null && count == 0) jdbc.execute("ALTER TABLE review_finding ADD COLUMN " + column + " " + definition);
        });
    }
}
