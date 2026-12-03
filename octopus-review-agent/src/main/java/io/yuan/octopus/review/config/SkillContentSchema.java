package io.yuan.octopus.review.config;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import javax.sql.DataSource;

/**
 * Additive migration for installations whose EntityManager disables schema updates, plus a one-off cleanup:
 * workspace tasks are defined in code (BuiltinCapabilities), so rows, columns and the revision table that an
 * unreleased build used to store them are removed. Every step is guarded and safe to repeat.
 */
@Component("skillContentSchema")
public class SkillContentSchema {
    public SkillContentSchema(DataSource dataSource) {
        var jdbc = new JdbcTemplate(dataSource);
        if (!exists(jdbc, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?", "agent_skill")) return;
        for (String column : new String[]{"instructions", "references_json"}) {
            if (!column(jdbc, column)) jdbc.execute("ALTER TABLE agent_skill ADD COLUMN " + column + " LONGTEXT NULL");
        }
        if (column(jdbc, "execution_json")) {
            jdbc.update("DELETE FROM agent_skill WHERE execution_json IS NOT NULL");
            jdbc.execute("ALTER TABLE agent_skill DROP COLUMN execution_json");
        }
        for (String column : new String[]{"revision", "lock_version"}) {
            if (column(jdbc, column)) jdbc.execute("ALTER TABLE agent_skill DROP COLUMN " + column);
        }
        jdbc.execute("DROP TABLE IF EXISTS agent_skill_revision");
        if (exists(jdbc, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name=?", "agent_prompt"))
            jdbc.update("DELETE FROM agent_prompt WHERE id=?", "agent.workspace");
    }
    private static boolean column(JdbcTemplate jdbc, String column) {
        return exists(jdbc, "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='agent_skill' AND column_name=?", column);
    }
    private static boolean exists(JdbcTemplate jdbc, String sql, String argument) {
        Integer count = jdbc.queryForObject(sql, Integer.class, argument);
        return count != null && count > 0;
    }
}
