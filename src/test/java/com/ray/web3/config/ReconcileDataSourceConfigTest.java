package com.ray.web3.config;

import com.ray.web3.model.entity.DepositRecord;
import com.ray.web3.reconcile.mapper.ReconcileQueryMapper;
import com.zaxxer.hikari.HikariDataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 对账只读数据源离线单测（第 5 周 Day 5-6）
 * <p>
 * 用两个 H2 库模拟“业务库 + 只读从库”：数据只放在 replica，工厂也建在 replica 上。
 * 如果 {@link ReconcileQueryMapper} 误走业务池，查询结果会是空，用例立即失败。
 */
class ReconcileDataSourceConfigTest {

    private static final LocalDateTime FROM = LocalDateTime.of(2026, 11, 24, 0, 0);
    private static final LocalDateTime TO = FROM.plusDays(1);

    @Test
    void 对账读Mapper应绑定reconcile数据源而不是业务池() throws Exception {
        JdbcDataSource business = newDataSource("reconcile_business");
        JdbcDataSource replica = newDataSource("reconcile_replica");
        createSchema(business);
        createSchema(replica);

        // 只在“从库”放一行；业务库保持为空
        new JdbcTemplate(replica).update(
                "INSERT INTO deposit_record(deposit_no, status, created_at) VALUES (?, ?, ?)",
                "REPLICA-ONLY", "CREDITED", FROM.plusHours(1));

        ReconcileDataSourceConfig config = new ReconcileDataSourceConfig();
        SqlSessionFactory factory = config.reconcileSqlSessionFactory(replica);
        // 无 Spring 容器时手动注册 Mapper（应用里由 @MapperScan 完成）
        factory.getConfiguration().addMapper(ReconcileQueryMapper.class);

        ReconcileQueryMapper mapper = new SqlSessionTemplate(factory).getMapper(ReconcileQueryMapper.class);
        List<DepositRecord> rows = mapper.selectDepositByCreatedAt(FROM, TO);

        assertThat(rows).extracting(DepositRecord::getDepositNo).containsExactly("REPLICA-ONLY");
        assertThat(new JdbcTemplate(business)
                .queryForObject("SELECT COUNT(*) FROM deposit_record", Integer.class)).isZero();
    }

    @Test
    void Spring容器应按MapperScan绑定reconcile池并应用只读配置() {
        JdbcDataSource replica = newDataSource("reconcile_wiring");
        createSchema(replica);
        new JdbcTemplate(replica).update(
                "INSERT INTO deposit_record(deposit_no, status, created_at) VALUES (?, ?, ?)",
                "REPLICA-ONLY", "CREDITED", FROM.plusHours(1));

        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
                .withUserConfiguration(ReconcileDataSourceConfig.class)
                .withPropertyValues(
                        "spring.datasource.reconcile.jdbc-url=" + replica.getURL(),
                        "spring.datasource.reconcile.driver-class-name=org.h2.Driver",
                        "spring.datasource.reconcile.username=sa",
                        "spring.datasource.reconcile.password=",
                        "spring.datasource.reconcile.read-only=true",
                        "spring.datasource.reconcile.maximum-pool-size=3",
                        "spring.datasource.reconcile.minimum-idle=0")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    HikariDataSource dataSource =
                            context.getBean("reconcileDataSource", HikariDataSource.class);
                    assertThat(dataSource.isReadOnly()).isTrue();
                    assertThat(dataSource.getMaximumPoolSize()).isEqualTo(3);

                    // 应用里由 @MapperScan 注册；这里直接按类型取，验证扫描包与工厂绑定
                    ReconcileQueryMapper mapper = context.getBean(ReconcileQueryMapper.class);
                    assertThat(mapper.selectDepositByCreatedAt(FROM, TO))
                            .extracting(DepositRecord::getDepositNo)
                            .containsExactly("REPLICA-ONLY");
                });
    }

    private static JdbcDataSource newDataSource(String name) {
        JdbcDataSource dataSource = new JdbcDataSource();
        dataSource.setURL("jdbc:h2:mem:" + name + "_" + System.nanoTime()
                + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1");
        dataSource.setUser("sa");
        dataSource.setPassword("");
        return dataSource;
    }

    private static void createSchema(JdbcDataSource dataSource) {
        new JdbcTemplate(dataSource).execute("""
                CREATE TABLE deposit_record (
                  id BIGINT AUTO_INCREMENT PRIMARY KEY,
                  deposit_no VARCHAR(64),
                  status VARCHAR(32),
                  created_at TIMESTAMP
                )
                """);
    }
}