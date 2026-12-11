package com.ray.web3.config;

import com.zaxxer.hikari.HikariDataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;

/**
 * 对账只读数据源（连接池隔离的「从库池」，第 5 周 Day 5-6）
 * <p>
 * <b>为什么隔离</b>：日终对账要一次性关联 {@code transfer_event_log}、{@code deposit_record}、
 * {@code ledger_entry/ledger_posting}、{@code account}，单日几十万到几百万条。即使有分片和
 * 50 QPS 限流，大范围扫描仍会占满业务池的 CPU/IO，拖慢在线充值、提现。把只读查询放到
 * 独立池、生产指向只读从库，主库就不参与对账取数。
 * <p>
 * <b>只读保证</b>：{@code spring.datasource.reconcile.read-only=true}（默认）让 Hikari
 * 对每条连接调用 {@code setReadOnly(true)}；MySQL Connector/J 默认把它下发为
 * {@code SET SESSION TRANSACTION READ ONLY}，误写会被数据库拒绝。生产仍应给从库账号
 * 只授 SELECT 权限。
 * <p>
 * <b>路由靠包名</b>：{@code com.ray.web3.reconcile.mapper} 下的 Mapper 绑定本工厂；
 * {@code ReconcileDiffMapper} 仍留在 {@code com.ray.web3.mapper} 走业务池——差异表要写，
 * 不能跟读查询一起指向只读连接。
 * <p>
 * {@code ReconcileServiceImpl.run()} 的读阶段不包事务：每条 SELECT 自动提交，查询连接随
 * SqlSession 归还；只有“删旧差异 + 插新差异”这一小段通过业务 {@code TransactionTemplate}
 * 开主库事务，保持重建的原子性。因此不要给本池定义 {@code TransactionTemplate} Bean，
 * 以免覆盖 Spring Boot 自动配置的业务模板（{@code NonceManagerServiceImpl} 也按类型注入它）。
 */
@Configuration
@MapperScan(basePackages = "com.ray.web3.reconcile.mapper", sqlSessionFactoryRef = "reconcileSqlSessionFactory")
public class ReconcileDataSourceConfig {

    /** 对账池：绑定 {@code spring.datasource.reconcile.*}，默认同业务库，生产填从库地址 */
    @Bean
    @ConfigurationProperties("spring.datasource.reconcile")
    public HikariDataSource reconcileDataSource() {
        return new HikariDataSource();
    }

    @Bean
    public SqlSessionFactory reconcileSqlSessionFactory(
            @Qualifier("reconcileDataSource") DataSource reconcileDataSource) throws Exception {
        return MybatisFactorySupport.build(reconcileDataSource);
    }

    @Bean
    public SqlSessionTemplate reconcileSqlSessionTemplate(
            @Qualifier("reconcileSqlSessionFactory") SqlSessionFactory reconcileSqlSessionFactory) {
        return new SqlSessionTemplate(reconcileSqlSessionFactory);
    }
}