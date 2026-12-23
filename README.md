# web3-backend

> 基于 **Web3j 6 + Infura** 的以太坊后端骨架，面向钱包 / 充值提币 / 链上数据查询场景。
> 已提供 13 个链上查询/补拉/充值配置 REST 接口、ERC-20 Transfer 事件解码入库（断点续传 + 幂等）、
> WebSocket（`eth_subscribe`）实时转账订阅引擎（断线重连 + newHeads 心跳僵尸判定 + 批量落库路由）、
> 定时自动核对（游标→链高自动追平）与手动区间补拉双入口，充值业务闭环（热钱包匹配 → 幂等入账 → 同事务 Outbox），
> 以及复式账本（借贷分录/冲正/独立连接池）与 Outbox → Kafka 消费者入账（手动 ack + consumer_biz 幂等）。

- JDK 21 + Spring Boot 4.1.2 + Spring 7.0.10 + MySQL/Redis/Kafka + MyBatis-Plus + Spring Kafka + Web3j 6.1.0 + Infura
- 技术选型详解见 [`docs/技术选型.md`](docs/技术选型.md)

---

## 一、功能特性

### 已实现
- **链上查询 REST API**：客户端版本 / 链 ID / 最新区块高度 / Gas Price / 地址余额（wei + ether）/ 分页拉取合约日志 / 按交易哈希解码转账
- **历史 Transfer 日志补拉（backfill）**：以 `block_sync_state.latest_scanned_block` 为游标**断点续传**，按页（默认 1000 块/页）拉取→解码→落库，
  每页"事件写入 + 游标推进"同事务提交，唯一键 `INSERT IGNORE` 保证重放不产生重复流水（详见 [5.6](#56-历史补拉backfill与游标断点续传)）
- **Transfer 事件精确过滤与解码**：`eth_getLogs` 只带 `topic[0] = Transfer(address,address,uint256)`，非 Transfer 日志丢弃；
  金额按各合约 `decimals()` 动态换算（USDT 6 / ETH 18），`displayValue` 与 Etherscan 展示一致
- **节点限制自适应**：单段命中 Infura `more than 10000 results` 时自动缩小跨度续拉（优先采纳节点建议区间，否则二分，16 块护栏）
- **WebSocket 实时订阅**（`web3.websocket.enabled=true` 时生效）
  - `newHeads`：新区块头推送（高度、hash、gasUsed、时间）
  - `logs`：按合约 + `Transfer` topic 过滤的转账事件推送
  - 两者都走 `eth_subscribe`，回调在 WebSocket 读线程执行，`CompositeDisposable` 统一退订
- **Transfer 实时订阅引擎（模块三，`TransferStreamEngine`）**：自建可重连 wss 连接订阅目标合约 Transfer，回调只解码入队、
  独立工作线程批量落库（幂等 `INSERT IGNORE`）并在事务提交后接充值路由；断线按指数退避重建整套连接重连；
  `newHeads` 心跳辅助判定“连接活着但节点不推数据”的僵尸态（详见 [5.12](#512-transfer-实时订阅引擎与心跳僵尸判定模块三)）
- **定时自动核对（`AutoBackfillScanner`）**：周期性把各关注合约从游标自动补拉到链上最新高度，兜底实时链路丢弃/漏看的事件，
  与手动区间补拉同一口径（游标断点续传 + 幂等落库 + 事务提交后充值路由；详见 [5.13](#513-定时自动核对autobackfillscanner)）
- **RPC 容错**：Resilience4j 两套实例——查询接口 `rpc`，分页拉日志 `rpc-segment`（按单段粒度重试 + 指数退避 + 限流 5 QPS）
- **代理可配置**：HTTP RPC 经 OkHttp 代理；wss 经自建 HTTP CONNECT 隧道（详见 [5.4](#54-代理穿透http-rpc--wss)）
- **统一响应与异常处理**：`ApiResponse` 封装 + `GlobalExceptionHandler`（RPC 类异常统一转 `502`）
- **API 文档**：SpringDoc OpenAPI 3.1（`/swagger-ui.html`、`/v3/api-docs`）
- **可观测性**：Actuator + Micrometer Prometheus
- **离线单元测试**：255 个 JUnit 5（含 Mockito/H2）用例（不依赖真实节点/DB/Redis，覆盖充值路由、Outbox 投递/消费幂等、账本分录、RPC 主备切换、对账数据源隔离、提币冻结/结算/解冻、Gas 水位/EIP-1559/补充交易/归集、提币三件事分离与手续费分录/gas_cost、参数校验与第 2 周 JWT/限流行为），`mvn test` 全绿
- **充值业务路由与落库（模块四）**：实时/补拉解出的 Transfer 事件按 `to` 地址比对平台热钱包与用户充值地址（配置中心 + `deposit_wallet` 表），
  命中则以 `(chain_id, txHash, logIndex)` 唯一键幂等写入 `deposit_record`（状态**待确认**），并在同一事务写 `outbox_message`（详见 [5.10](#510-充值业务路由与落库模块四)、[5.16](#516-outbox-消息投递与-kafka-消费者第-3-周)）
- **复式账本（第 2 周）**：`account` 余额物化 + `ledger_entry`/`ledger_posting` 只增不改；借贷平衡、按 account_id 升序加锁、
  乐观锁回写、同事务落库；支持充值/冻结/清算/解冻/冲正，场景分录由 `LedgerGroupFactory` 纯函数生成（详见 [5.15](#515-复式账本第-2-周)）
- **Outbox 消息投递（第 3 周）**：业务表与 `outbox_message` 同事务，投递器用 `FOR UPDATE SKIP LOCKED` 多实例扫描；
  成功置 `SENT`，失败累计次数并按指数退避，超限置 `FAILED`；通道可在 Redis（默认）与 Kafka 间切换（详见 [5.16](#516-outbox-消息投递与-kafka-消费者第-3-周)）
- **Kafka 消费者与账本入账（第 3 周 Day 5-6）**：`enable.auto.commit=false` + 手动 ack；`consumer_biz` 主键幂等，
  重复消息直接 ack 跳过；按 userId/currency 解析账户后调用 `LedgerService.deposit()`，账本 `uk_biz` 兜底幂等
- **RPC 供应商容灾（第 4 周 Day 5-6 余量）**：`RpcProviderManager` 在 `Web3jService` 传输层做主备切换；
  429/5xx/超时自动切备用并重试同一请求，每 30s 半开探活主节点；默认关闭（`web3.infura.failover.enabled`）
- **三方对账模型（第 4 周 Day 5-6）**：`transfer_event_log` → `deposit_record` → `ledger_entry/ledger_posting` → `account` 关联；
  `sql/reconcile_three_way.sql` 提供链上 vs 账本、账本 vs 余额、总额 vs 平台负债三条核对线与差异分类；
  完整 ReconcileJob/差异表留到第 5 周（详见 [file/第四阶段/Day5-6对账三方模型.md](file/第四阶段/Day5-6对账三方模型.md)）
- **对账 Job 与只读从库（第 5 周 Day 3-6）**：`ReconcileServiceImpl` 按日窗口关联三方数据、分类六类差异并重建
  `reconcile_diff`；`ReconcileShardExecutor` 按 userId 8 分片 + 全局 50 QPS；读 Mapper 绑定独立
  `reconcileDataSource`（生产指向只读从库，本地默认同库），读阶段不包事务，写差异表仍走业务池
- **提币冻结链路（第 5 周补）**：`POST /api/chain/withdraw/erc20/apply` 按“落 INIT → 账本冻结 → 广播”执行；
  SUCCESS 由 `WithdrawSettlementScanner` 记 `WITHDRAW` 分录（用户 frozen ↓ / 平台负债 ↑），
  FAILED/REPLACED 由 `WithdrawRefundScanner` 解冻；不确定的 INIT/BROADCAST 保持冻结，不自动动钱
- **三件事分离与手续费分录（第 7 周 Day 1-2）**：`withdraw_record` 新增 `fee`（平台手续费收入）与
  `gas_cost`（链上真实 gas 支出 ETH）两列，迁移 `sql/migration/20261223_withdraw_fee_gas_cost.sql` 可回滚；
  申请接口支持可选 `feeRaw`：申请总额 `rawValue` → 链上净额 `rawValue - feeRaw` → 冻结净额 →
  单独记 `FEE` 分录（用户 available ↓ / 平台手续费账户 ↑，与本金 `WITHDRAW` 分录分开）→ 广播；
  失败/REPLACED 同时解冻净额并冲正手续费；收据确认后按 `gasUsed × effectiveGasPrice` 回填 `gas_cost`
- **Gas 水位与 EIP-1559（第 6 周 Day 1-2）**：`GET /api/chain/gas/water-level` 按
  `N × 平均 gas × gasPrice` 计算热钱包目标水位与缺口；`GET /api/chain/gas/eip1559` 返回
  `baseFee + priorityFee` 与 `maxFee = 2×baseFee + priorityFee`；计算器为纯函数并有单测
- **Gas 水位补充（第 6 周 Day 3-4）**：`GasWaterLevelJob` 每 5 分钟检查热钱包；低于阈值时从归集账户补 ETH，
  独立 `gas_refill_nonce` + `gas_refill_tx`（hash 与 `withdraw_record` 完全隔离，网络不确定时原样重发 raw_tx）；
  `GasRefillTracker` 按收据/确认数推进 SUCCESS/FAILED；提币与补充的发交易统一过 10 QPS 令牌桶
- **归集（第 6 周 Day 5-6）**：扫描 USER 充值地址 ERC-20 余额，按“金额下限 / token 白名单 / 单地址币种数上限”
  三条件生成 `sweep_batch` + `sweep_item`，用来源地址私钥逐笔 `transfer` 到归集目标；
  独立 `sweep_nonce`；`SweepTracker` 追踪收据并回算批次 SUCCESS/PARTIAL/FAILED
- **对外 API 安全（第 2 周打底，默认关闭）**：`/api/chain/**` 与 `/api/ledger/**` 可选挂 JWT（HS256）鉴权拦截器（无/过期 Token→401、scope 不足→403，健康检查放行）；
  `eth_getLogs` 类日志/区块查询入口可选挂 Guava 令牌桶限流（超速率→429）；HMAC 请求签名先出设计文档（详见 [5.14](#514-对外-api-安全jwt-鉴权--入口令牌桶第-2-周打底)）

### 规划中
- 多链扩展、托管钱包；充值确认推进（`PENDING_CONFIRM → CREDITED`）与 `consumer_biz`/`outbox_message` 历史数据归档

---

## 二、技术栈

| 层面 | 选型 | 版本 | 职责 |
|---|---|---|---|
| 语言/运行时 | JDK | 21 (LTS) | Boot 4 基线为 Java 17，本项目锁 21 |
| 应用框架 | Spring Boot | 4.1.2 | Web 容器、DI、配置管理（Spring 7.0.10 / Tomcat 11.0.27） |
| 链交互库 | Web3j | 6.1.0 | JSON-RPC 调用、ABI、事件订阅 |
| JSON | Jackson 3（`tools.jackson`）+ Jackson 2 双栈 | 3.1.7 / 2.21.7 | Boot 4 默认 Jackson 3；web3j 6 亦基于 Jackson 3，二者共享 `jackson-annotations` 2.21 |
| 链节点接入 | Infura | — | 托管 RPC 节点（HTTP + WebSocket） |
| 构建工具 | Maven | 3.9.x | 依赖管理与打包 |
| ORM | MyBatis-Plus | 3.5.18（`spring-boot4-starter`） | 游标/流水/充值/账本/Outbox 持久化 |
| 数据库 | MySQL | 8.x | `block_sync_state`、流水、充值、账本、Outbox 等表 |
| 缓存 | Redis | 7.x | 热点缓存、分布式协调 |
| 分布式锁 | Redisson | 4.8.0 | 自动核对互斥、提币防重 |
| 消息队列 | Spring Kafka / Apache Kafka | 4.1.2 / 3.9.0（KRaft） | Outbox 异步投递与充值消费者入账（第 3 周） |
| RPC 容错 | Resilience4j | 2.4.0（`resilience4j-spring-boot4`） | 重试 + 熔断，需配合 `spring-boot-starter-aspectj` |
| 任务调度 | Spring Scheduler + XXL-Job | 3.5.0（可选） | 定时核对触发 |
| API 文档 | SpringDoc OpenAPI | 3.2.0 | Swagger UI |
| API 鉴权 | JJWT | 0.13.0 | HS256/HMAC 对称签名的 JWT 签发与校验（对外 API 安全打底） |
| 入口限流 | Guava `RateLimiter` | 33.4.8-jre | 令牌桶实现，守 `eth_getLogs` 类高消耗查询入口 |
| 监控 | Actuator + Micrometer + Prometheus | Boot BOM | 指标暴露 |
| 编码简化 | Lombok | Boot BOM | `@Data`/`@Slf4j`/`@RequiredArgsConstructor` |

> **Boot 4 迁移注意**：`spring-boot-starter-aop` 已被移除，切面依赖改用 `spring-boot-starter-aspectj`；
> MyBatis-Plus 与 Resilience4j 必须换成 `-spring-boot4` 系列 starter，否则 parent 里找不到版本坐标。

---

## 三、架构与目录结构

### 3.1 分层架构

```
┌──────────────────────────────────────────────────────────┐
│  Controller 层  /api/chain/**（SpringDoc 注解）             │
├──────────────────────────────────────────────────────────┤
│  Service 层   ChainService（rpc 重试/熔断）                 │
│              EventLogService + RpcCallService（rpc-segment）│
│              HistoryBackfillService（补拉编排 + Redisson 互斥）│
│              SyncCursorService / TransferEventStoreService  │
│              DepositWalletService + DepositRoutingService（模块四）│
├───────────┬──────────────────┬───────────────────────────┤
│ web3j     │ wsWeb3j          │ 定时核对（Scheduler/XXL-Job │
│ (HTTP RPC │ (WebSocket 长连接 │  + Redisson 锁)            │
│  OkHttp)  │  newHeads/logs)  │  游标 → 链高 自动补拉        │
├───────────┴──────────────────┴───────────────────────────┤
│  持久层  MyBatis-Plus → MySQL（block_sync_state /          │
│         transfer_event_log；deposit_record / outbox；     │
│         account / ledger_entry / ledger_posting）         │
│  缓存/锁 → Redis；Outbox → Redis/Kafka；账本独立连接池      │
├──────────────────────────────────────────────────────────┤
│  可观测  Actuator + Prometheus     文档  Swagger UI         │
└──────────────────────────────────────────────────────────┘
```

两个 `Web3j` 实例并存：`web3j`（HTTP，`Web3jConfig`）与 `wsWeb3j`（WebSocket，`WebSocketConfig`），
注入 WS 实例时需用 `@Qualifier("wsWeb3j")` 区分。

### 3.2 目录结构

```
web3-backend
├── pom.xml
├── docker-compose.yml                        # 本地 KRaft 单节点 Kafka（第 3 周）
├── sql/schema.sql                            # MySQL 初始化脚本（全部表）
├── sql/ledger_test_data.sql                  # 复式账本联调账户（可选）
├── sql/kafka_demo_data.sql                   # Kafka 端到端演示充值地址（可选）
├── sql/reconcile_three_way.sql               # 第 4 周：三方对账关联/差异 SQL（只读）
├── scripts/ledger-api-demo.sh / .http        # 账本四场景 + 冲正一键联调
├── file/第三阶段/Day5-6消费者与本地跑通.md    # Kafka 端到端联调步骤与关键日志
├── docs/技术选型.md                            # 技术选型详解
├── docs/实时充值业务流程.md                     # 纯业务视角的充值流程说明（不含技术实现）
├── docs/HMAC签名方案设计.md                    # 第 2 周：外部调用方/Webhook 的 HMAC 请求签名设计（不含代码）
├── docs/限流方案设计.md                        # 第 2 周：入口限流四道闸（全局/每用户速率、日配额、并发槽位）+ LOCAL/DISTRIBUTED + 有界排队设计
└── src/main/java/com/ray/web3
    ├── Web3BackendApplication.java           # 启动类（@EnableScheduling + @MapperScan）
    ├── config/
    │   ├── InfuraProperties.java             # web3.infura.* 配置绑定（含代理项、log-chunk-size）
    │   ├── BackfillProperties.java           # web3.backfill.*（开关/单页跨度/单次上限/游标缓存/自动核对）
    │   ├── WebSocketProperties.java          # web3.websocket.* 配置绑定（url/代理/订阅开关/合约列表/重连/心跳）
    │   ├── DepositProperties.java            # web3.deposit.*（开关/频道/配置侧热钱包/缓存 TTL/确认阈值）
    │   ├── DepositConsumerProperties.java    # web3.deposit.consumer.*（平台负债账户/用户账户类型）
    │   ├── OutboxProperties.java             # web3.outbox.*（通道/批量/重试/Kafka topic）
    │   ├── Web3jConfig.java                  # HTTP Web3j Bean（OkHttp 可选代理）
    │   ├── WebSocketConfig.java              # WebSocketService + wsWeb3j Bean（CONNECT 隧道注入）
    │   ├── WebSocketServiceFactory.java      # service/web3j 工厂（代理隧道收敛点，供断线重连整套重建）
    │   ├── RedisConfig.java                  # RedisTemplate 序列化（Jackson 3）
    │   ├── DepositConfig.java                # 注册 DepositProperties + DepositConsumerProperties
    │   ├── OutboxConfig.java                 # 注册 OutboxProperties
    │   ├── KafkaOutboxConfig.java            # transport=kafka 时创建 topic
    │   ├── DataSourceConfig.java             # 业务连接池/事务管理器（@Primary）
    │   ├── LedgerDataSourceConfig.java       # 账本独立连接池 + ledgerTransactionManager
    │   ├── ReconcileDataSourceConfig.java    # 对账只读池 + reconcileSqlSessionFactory（生产指向从库）
    │   ├── GasProperties.java                # web3.gas.*（水位目标笔数 / 单笔平均 gas）
    │   ├── MybatisFactorySupport.java        # 三套 SqlSessionFactory 的统一构造
    │   ├── AuthProperties.java               # security.*（JWT 鉴权 / 入口限流：模式、洪峰策略、四道闸参数）
    │   ├── SecurityConfig.java               # 对外 API 安全装配（enabled=true 才条件注册拦截器，按 mode 选守卫）
    │   ├── OpenApiConfig.java                # Swagger 文档增强（bearerAuth 方案，让 UI 出现 Authorize 按钮）
    │   └── XxlJobConfig.java                 # XXL-Job 执行器（xxl.job.enabled=true 才加载）
    ├── interceptor/
    │   ├── JwtAuthInterceptor.java           # JWT 鉴权：拦 /api/chain/**，验签/时效/scope（401/403），通过后存 claims 供限流分 key
    │   └── RateLimitInterceptor.java         # 入口限流总闸：委托 RateLimitGuard 过四道闸，afterCompletion 归还并发槽位
    ├── ratelimit/
    │   ├── RateLimitGuard.java               # 限流守卫接口：屏蔽 LOCAL/DISTRIBUTED 差异的统一判定契约
    │   ├── RateLimitDecision.java            # 判定结果（放行携带槽位归还凭据 / 拒绝带原因与 Retry-After）
    │   ├── LocalRateLimitGuard.java          # 单机守卫（Guava 桶 + JDK 信号量，进程内存口径，零外部依赖）
    │   └── DistributedRateLimitGuard.java    # 分布式守卫（Redisson，多实例全集群 OVERALL 口径）
    ├── consts/EventConsts.java               # ERC-20 Transfer 事件定义（ABI 编码用）
    ├── consts/PatternConsts.java             # 地址/交易哈希校验正则（各 Service 共用）
    ├── consts/DbConsts.java                  # 批量入库行数常量（全项目单一口径）
    ├── consts/DepositConsts.java             # 充值地址类型/状态/来源/通知状态
    ├── consts/LedgerConsts.java              # 账本 bizType/status/accountType
    ├── consts/OutboxConsts.java              # Outbox bizType/status
    ├── enums/Direction.java                  # CREDIT=余额增加 / DEBIT=余额减少
    ├── enums/BalanceType.java                # AVAILABLE/FROZEN 子账
    ├── controller/ChainController.java       # 链上查询 + 历史补拉 + 充值地址配置 REST API（13 个端点）
    ├── controller/GasController.java         # Gas 水位 / EIP-1559 费用查询
    ├── controller/AuthController.java        # POST /api/auth/token 签发接口（受 issuer-access-key 保护，仅 enabled=true 注册）
    ├── controller/LedgerController.java      # /api/ledger/** 六端点（post/deposit/freeze/settle/unfreeze/reverse）
    ├── ledger/
    │   ├── LedgerGroupFactory.java           # 四场景 + 冲正分录纯函数
    │   └── mapper/
    │       ├── AccountMapper.java            # 账本池；行锁 + 乐观锁回写
    │       ├── LedgerEntryMapper.java        # 分录组只增不改
    │       └── LedgerPostingMapper.java      # 批量写分录明细
    ├── listener/ChainEventListener.java      # WS 实时订阅（newHeads + logs，观测用）
    ├── listener/TransferStreamEngine.java    # 模块三：实时订阅引擎（解码入队 + 批量落库路由 + 断线重连 + newHeads 心跳）
    ├── listener/DepositOutboxConsumer.java   # Kafka 消费者：手动 ack + consumer_biz 幂等 + 调账本
    ├── service/
    │   ├── ChainService.java                 # 链上查询接口
    │   ├── EventLogService.java              # eth_getLogs 分页拉取 + 单页拉取接口
    │   ├── RpcCallService.java               # 单段 RPC 调用（承载重试/熔断/限流注解）
    │   ├── TokenMetadataService.java         # 代币精度 decimals() 读取与缓存
    │   ├── SyncCursorService.java            # 补拉游标读写（MySQL 事实 + Redis 缓存）
    │   ├── TransferEventStoreService.java    # 分页事件落库 + 游标同事务推进
    │   ├── DepositWalletService.java         # 热钱包/用户充值地址匹配（内存索引 + TTL 回源）
    │   ├── DepositRoutingService.java        # 充值路由：匹配 → 幂等入账 → 同事务写 Outbox
    │   ├── HistoryBackfillService.java       # 历史补拉编排入口
    │   ├── LedgerService.java                # 账本写入口 + 冲正/四场景
    │   ├── OutboxPublisher.java              # 投递通道接口（Redis/Kafka）
    │   └── impl/
    │       ├── ChainServiceImpl.java         # Web3j 调用 + @Retry/@CircuitBreaker("rpc")
    │       ├── EventLogServiceImpl.java      # 分段循环 + 自适应缩跨度 + 日志解码
    │       ├── RpcCallServiceImpl.java       # @Retry/@CircuitBreaker/@RateLimiter("rpc-segment")
    │       ├── TokenMetadataServiceImpl.java # 链上读精度并缓存
    │       ├── SyncCursorServiceImpl.java    # 游标 upsert/回源 + 缓存降级
    │       ├── TransferEventStoreServiceImpl.java # INSERT IGNORE 分批写入
    │       ├── DepositWalletServiceImpl.java     # 配置+DB 并集的小写地址索引
    │       ├── DepositRoutingServiceImpl.java    # 待确认入账 + 同事务写 Outbox
    │       ├── LedgerServiceImpl.java            # 借贷平衡/加锁/落库/乐观锁/冲正
    │       ├── OutboxDispatcher.java             # SKIP LOCKED 扫描 + SENT/FAILED/退避
    │       ├── RedisOutboxPublisher.java         # transport=redis（默认）
    │       ├── KafkaOutboxPublisher.java         # transport=kafka
    │       ├── DepositCreditService.java         # consumer_biz 幂等 + 账户解析 + 调账本
    │       ├── WithdrawApplyServiceImpl.java     # 提币申请：落 INIT → 冻结净额 → 扣手续费 → 广播
    │       ├── WithdrawSettlementServiceImpl.java # SUCCESS 结算：FROZEN ↓ / 平台负债 ↑
    │       ├── GasInsightServiceImpl.java         # 热钱包水位 / EIP-1559 费用查询
    │       ├── GasRefillServiceImpl.java          # 水位补充：归集账户 → 热钱包（独立 nonce）
    │       ├── GasRefillTrackingServiceImpl.java  # 补充交易收据/确认数追踪
    │       ├── GasRefillNonceServiceImpl.java     # 补充账户独立 nonce 行锁分配
    │       ├── SweepServiceImpl.java              # 归集扫描/dust 判定/逐笔 ERC-20 transfer
    │       ├── SweepTrackingServiceImpl.java      # 归集明细收据追踪 + 批次状态回算
    │       ├── SweepNonceServiceImpl.java         # 来源地址独立 nonce 行锁分配
    │       └── HistoryBackfillServiceImpl.java   # 逐页推进 + Redisson 互斥
    ├── scanner/AutoBackfillScanner.java      # 定时自动核对（游标→链高补拉，双触发 + 全局锁）
    ├── scanner/OutboxDispatchScheduler.java  # 定时触发 OutboxDispatcher（多实例靠 SKIP LOCKED）
    ├── scanner/WithdrawSettlementScanner.java # SUCCESS 提币结算（FROZEN 扣减 + 平台负债恢复）
    ├── scanner/GasWaterLevelJob.java          # 每 5 分钟水位检查 + 补充交易
    ├── scanner/GasRefillTracker.java          # 补充交易收据追踪（独立任务表）
    ├── scanner/SweepJob.java                  # 定时归集扫描（默认 1 小时）
    ├── scanner/SweepTracker.java              # 归集明细收据追踪 + 批次状态回算
    ├── scanner/RpcProviderProbeScheduler.java # 每 30s 探活 RPC 主节点
    ├── rpc/RpcProviderManager.java           # RPC 主备切换（实现 Web3jService，业务无感知）
    ├── reconcile/mapper/ReconcileQueryMapper.java # 对账取数（只读从库池）
    ├── mapper/
    │   ├── BlockSyncStateMapper.java         # 游标 upsert（GREATEST 单调前移）/ 回读
    │   ├── TransferEventLogMapper.java       # INSERT IGNORE 批量写 + 对账计数
    │   ├── DepositWalletMapper.java          # 启用充值地址全量加载（供缓存）
    │   ├── DepositRecordMapper.java          # 充值记录 INSERT IGNORE + 幂等回读 + 通知状态更新
    │   ├── GasRefillTxMapper.java            # 补充任务表：INIT/BROADCAST/SUCCESS/FAILED
    │   ├── GasRefillNonceMapper.java         # 补充账户独立 nonce 行锁游标
    │   ├── SweepBatchMapper.java             # 归集批次
    │   ├── SweepItemMapper.java              # 归集明细（独立任务表）
    │   ├── SweepNonceMapper.java             # 来源地址独立 nonce 行锁游标
    │   ├── ConsumerBizMapper.java            # INSERT IGNORE consumer_biz（消费幂等）
    │   └── OutboxMessageMapper.java          # 插入 / SKIP LOCKED 扫描 / SENT / 退避
    ├── model/
    │   ├── entity/BlockSyncState.java        # 补拉游标实体（唯一键 chain+contract）
    │   ├── entity/TransferEventLog.java      # Transfer 流水实体
    │   ├── entity/DepositWallet.java         # 充值地址配置实体
    │   ├── entity/DepositRecord.java         # 充值记录实体（状态待确认）
    │   ├── entity/OutboxMessage.java         # Outbox 消息实体
    │   ├── entity/Account.java               # 余额物化实体（含 version）
    │   ├── entity/LedgerEntry.java           # 分录组实体（只增不改）
    │   ├── entity/LedgerPosting.java         # 分录明细实体
    │   ├── ledger/LedgerGroup.java           # 分录组值对象（bizType/bizNo/postings/reverseOf）
    │   ├── ledger/Posting.java               # 单条分录值对象（方向/金额/币种/子账）
    │   ├── dto/TransferEventDTO.java         # 解码后的 Transfer 事件
    │   └── vo/                               # ApiResponse / ChainStatusVO / BalanceVO / TransferLogVO / BackfillResultVO / DepositEventVO
    ├── util/
    │   ├── ChainParams.java                  # 入参校验（合约地址/交易哈希/区块区间，统一抛 IllegalArgumentException）
    │   ├── ChainQueryUtils.java              # 无状态链上查询封装（最新区块高度 + 异常转译）
    │   ├── GasWaterLevelCalculator.java      # 水位阈值 = N × 平均 gas × gasPrice（纯函数）
    │   ├── Eip1559FeeCalculator.java         # maxFee = 2×baseFee + priorityFee + 发送前校验
    │   ├── TransactionSendLimiter.java       # 全局 10 QPS 发交易令牌桶（提币/补充/归集共用）
    │   ├── GasCostUtils.java                 # 链上真实 gas 成本 gasUsed×effectiveGasPrice → ETH
    │   ├── ProxyTunnel.java                  # HTTP CONNECT 隧道 + TLS 升级（wss 代理穿透）
    │   ├── JwtTokenProvider.java             # JWT 签发/校验（HS256）+ scope 与路径→权限映射
    │   ├── ClientIdentityResolver.java       # 限流分 key 身份解析：JWT sub → X-Forwarded-For → 对端地址
    │   ├── BoundedQueueRateLimiter.java      # 有界排队原语（处理槽 + 排队预算双约束，洪峰策略 BOUNDED_QUEUE）
    │   ├── LeakyBucketRateLimiter.java       # 自研漏桶（匀速不放大突发，供限流对比实验）
    │   ├── OutboxBackoff.java                # 指数退避纯函数（base 翻倍、封顶）
    │   ├── HttpResponseUtil.java             # 拦截器层直写统一 ApiResponse JSON（绕过全局异常处理器）
    │   └── TransferEventDecoder.java         # topic[0] 计算 + 日志→TransferEventDTO 解码
    └── exception/GlobalExceptionHandler.java # 校验/参数/RPC/交易异常统一响应
```

---

## 四、REST API

基础路径：`/api/chain` 与 `/api/ledger`，统一响应结构 `ApiResponse<T>{ code, message, data }`（`code=0` 表示成功）。

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/api/chain/status` | 链上状态：客户端版本 / 链 ID / 最新区块高度 / Gas Price |
| GET | `/api/chain/block-number` | 最新区块高度 |
| GET | `/api/chain/balance/{address}` | 地址余额，返回 wei 与 ether 两种单位 |
| GET | `/api/chain/logs/transfer/{contract}` | 分段拉取指定合约区间内的 Transfer 日志，`fromBlock` / `toBlock` 为必填 query 参数 |
| GET | `/api/chain/logs/transfer/decoded/{contract}` | 同上但按事件蓝图解码，返回 `from`/`to`/`rawValue`/`displayValue`（精度取合约 `decimals()`） |
| GET | `/api/chain/tx/{txHash}/transfers` | 按交易收据解码本笔交易内全部 Transfer（多币种逐个取精度） |
| POST | `/api/chain/logs/transfer/backfill/{contract}` | **历史补拉（断点续传）**：游标之后分页拉取并落库，可选 `chunkSize` query 参数临时调小单页跨度 |
| GET | `/api/chain/logs/cursor/{contract}` | 查询该合约补拉游标 `lastProcessedBlock`（Redis 命中优先，未命中回源 MySQL，无记录返回 null） |
| GET | `/api/chain/logs/transfer/saved-count/{contract}` | 对账：统计区间内已入库 Transfer 条数，与链上拉取条数比对确认不漏单 |
| GET | `/api/chain/deposit/wallets` | 当前路由生效中的充值地址配置（配置中心热钱包 + `deposit_wallet` 表的并集） |
| POST | `/api/chain/deposit/wallets` | 新增/更新充值地址（JSON 体），按 `(chainId, 小写地址)` upsert，写完立即失效地址缓存 |
| DELETE | `/api/chain/deposit/wallets/{address}` | 停用充值地址（`status=0`，历史充值记录保留）；`chainId` 为空取当前链 |
| POST | `/api/chain/deposit/wallets/refresh` | 强制回源重建地址内存索引（新增/停用后无需等 TTL），返回生效地址数 |
| POST | `/api/auth/token` | **签发 JWT（本地/联调用）**：需头 `X-Issuer-Key`=`security.jwt.issuer-access-key`；`sub` 必填、`scope` 可选（留空默认 `chain:read log:query deposit:read`）。仅 `security.jwt.enabled=true` 时注册；不在 `/api/chain/**` 拦截范围内（避免自拦）；详见 [5.14](#514-对外-api-安全jwt-鉴权--入口令牌桶第-2-周打底) |
| POST | `/api/ledger/post` | 通用分录组入口：借贷平衡校验 → 落 `ledger_entry`/`ledger_posting` → 乐观锁回写 `account`；需 scope `ledger:write` |
| POST | `/api/ledger/deposit` | ① 充值落账：用户 available ↑ / 平台代收负债 ↓ |
| POST | `/api/ledger/freeze` | ② 下单冻结：available ↓ / frozen ↑，总额不变 |
| POST | `/api/ledger/settle` | ③ 成交清算：本金 + 可选手续费两组分录，同一事务 |
| POST | `/api/ledger/unfreeze` | ④ 提币失败解冻：frozen ↓ / available ↑ |
| POST | `/api/ledger/reverse` | 冲正：按 `(bizType, bizNo)` 写反向分录，原分录不改；幂等且允许负余额 |

账本接口统一返回 `ApiResponse<LedgerEntry>`（`settle` 返回 `{principal, fee}`），金额用十进制字符串；
请求 DTO 与 Bean Validation 见 `model/dto/Ledger*Request`，联调数据见 `sql/ledger_test_data.sql`、
`scripts/ledger-api-demo.sh` / `.http`。

**示例**

```bash
curl http://localhost:8080/api/chain/block-number

curl http://localhost:8080/api/chain/balance/0x你的地址

# 拉取 USDT 合约两个区块之间的 Transfer 日志（单段跨度受 web3.infura.log-chunk-size 控制）
curl "http://localhost:8080/api/chain/logs/transfer/0xdac17f958d2ee523a2206206994597c13d831ec7?fromBlock=26297100&toBlock=26297101"

# 历史补拉：18000000 → 18001000（已跑过则从游标续拉，全量覆盖则直接返回 skipped=true）
curl -X POST "http://localhost:8080/api/chain/logs/transfer/backfill/0xdac17f958d2ee523a2206206994597c13d831ec7?fromBlock=18000000&toBlock=18001000"

# 对账：已入库条数与游标
curl "http://localhost:8080/api/chain/logs/transfer/saved-count/0xdac17f958d2ee523a2206206994597c13d831ec7?fromBlock=18000000&toBlock=18001000"
curl  "http://localhost:8080/api/chain/logs/cursor/0xdac17f958d2ee523a2206206994597c13d831ec7"

# 充值地址：登记一个限定 USDT 合约的平台热钱包，然后查看生效配置
# contract 留空则任意代币到账均计为该地址充值；walletType=USER 时必须带 userId
curl -X POST http://localhost:8080/api/chain/deposit/wallets \
  -H "Content-Type: application/json" \
  -d '{"address":"0x0fD04a68d3c3A692d6Fa30384D1A87Ef93554eE6","walletType":"HOT","currency":"USDT","contract":"0xdac17f958d2ee523a2206206994597c13d831ec7"}'
curl http://localhost:8080/api/chain/deposit/wallets

# 下游订阅验证：另一个终端先 SUBSCRIBE，命中热钱包的转账入库后会收到一条 PENDING_CONFIRM 消息
redis-cli SUBSCRIBE deposit_channel
```

**响应示例**

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "clientVersion": "Geth/v1.17.8-stable/linux-arm64/go1.27.1",
    "chainId": 1,
    "latestBlock": 26297151,
    "gasPrice": 42289376
  }
}
```

`TransferLogVO` 字段：`blockNumber`、`transactionHash`、`logIndex`、`contractAddress`、`from`、`to`、`value`。

`TransferEventDTO` 字段：`transactionHash`、`blockNumber`、`logIndex`、`from`、`to`、`rawValue`（最小单位整数）、`displayValue`（按精度换算）。

`BackfillResultVO` 字段：`chainId`、`contractAddress`、`requestFrom`/`requestTo`（原始入参）、`fromBlock`/`toBlock`（实际执行区间，`skipped=true` 时为 null）、
`cursorBefore`/`cursorAfter`、`chunkSize`、`pages`、`transferCount`（本页链上事件总数）、`savedCount`（本次新入库数，重放时为 0）、
`truncated`（`toBlock` 是否被链高截断）、`limited`（是否被 `max-blocks-per-run` 限幅）、`skipped`（游标已覆盖请求区间）、`elapsedMs`。

**补拉响应示例**（主网 USDT 实跑结果）

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "chainId": 1,
    "contractAddress": "0xdac17f958d2ee523a2206206994597c13d831ec7",
    "requestFrom": 18000000, "requestTo": 18001000,
    "fromBlock": 18000000, "toBlock": 18001000,
    "cursorBefore": 17999999, "cursorAfter": 18001000,
    "chunkSize": 1000, "pages": 2,
    "transferCount": 16027, "savedCount": 16027,
    "truncated": false, "limited": false, "skipped": false, "elapsedMs": 7166
  }
}
```

在线文档：`http://localhost:8080/swagger-ui.html`，OpenAPI 描述：`http://localhost:8080/v3/api-docs`

---

## 五、核心模块说明

### 5.1 链上交互（Web3j + Infura）
- `Web3jConfig` 基于 `HttpService(infura.http-url)` 构建 HTTP 单例 `web3j`，`destroyMethod = "shutdown"` 保证退出时释放 OkHttp 连接池；连接在首次请求时才建立，无 `projectId` 不阻塞启动。
- `WebSocketConfig` 构建 `WebSocketService` + `wsWeb3j`，供 `ChainEventListener` 做实时订阅。
  `new WebSocketService(client, true)` 的 `includeRawValues=true` 表示事件参数为**原始 hex**（与 HTTP `eth_getLogs` 结构一致），需要自行 `Numeric` 解码。
- Infura Project ID 通过环境变量 `INFURA_PROJECT_ID` 注入，**不写入代码库**。
- 默认对接主网（`chainId=1`）；切测试网改 `web3.infura.*` 与 `web3.websocket.url` 即可（配置文件中已给出 Sepolia / 本地 Anvil 的注释行）。
- `web3.infura.ws-url` 已从配置文件移除：WS 地址统一由 `web3.websocket.url` 提供，`InfuraProperties.wsUrl` 为暂无消费方的遗留字段。

### 5.2 RPC 容错（Resilience4j）
- `ChainServiceImpl` 各方法标注 `@Retry(name = "rpc")` + `@CircuitBreaker(name = "rpc")`；
  `RpcCallServiceImpl.ethGetLogs` 标注 `@Retry/@CircuitBreaker/@RateLimiter(name = "rpc-segment")`，使分页拉取**按单段粒度重试**，不重跑整个拉取过程。
- `rpc`：最多 3 次（间隔 500ms）；`rpc-segment`：最多 5 次 + 指数退避（×2）+ 随机抖动（因子 0.5），
  并用 `RateLimiter` 主动平滑为 5 次/秒（等待上限 5s）避免打爆 Infura 配额拿 429。
- 熔断策略：滑动窗口 20、最小调用数 5、失败率 ≥ 50% 熔断 30s、半开放行 5 次。
- 兜底由 `GlobalExceptionHandler` 完成：`IllegalStateException`（RPC/节点错误）→ `502`，`TransactionException` → `500`，参数非法 → `400`。

### 5.3 WebSocket 实时订阅（ChainEventListener）
- `web3.websocket.enabled=true` 时加载；`ApplicationReadyEvent` 后启动订阅，`subscribe-new-heads` 控制是否订 `newHeads`。
- 用的是 **`newHeadsNotifications()` / `logsNotifications(addresses, topics)`**，即 `eth_subscribe` 服务端推送；
  **不要**混用 `ethLogFlowable(filter)`——后者是 `eth_newFilter` + 每 15s 轮询 `eth_getFilterChanges`，与 WebSocket 无关。
- `logsNotifications` 内部 `createLogsParams` 会对入参直接调 `isEmpty()`，**传 null 会 NPE**，因此 `watch-contracts` 为空时传空集合（表示监听全部合约，量大慎用）。
- `websocket.events.Log` 的字段是原始 hex 字符串（不同于 `core.methods.response.Log` 已转 `BigInteger`），块高需 `Numeric.toBigInt` 解码。
- 资源释放顺序：`@PreDestroy` 先 `disposables.dispose()`（发 `eth_unsubscribe`）→ `webSocketService.close()`；`wsWeb3j.shutdown()` 由 Bean `destroyMethod` 在这之后执行。
- 局限：`eth_subscribe("logs")` 只按 address + topics 过滤，无区块区间概念，也不回报链重组，故监听只做"提前发现"，落库仍以区间重扫为准。

### 5.4 代理穿透（HTTP RPC + wss）
Java 客户端默认不读系统代理，本机开 Clash/v2ray 时会出现"curl 能连、Java 超时"。两条通道分别处理：

**HTTP RPC**（`Web3jConfig`）：OkHttp 显式设 `Proxy(HTTP)`。

```yaml
web3:
  infura:
    proxy-host: ${WEB3_PROXY_HOST:127.0.0.1}
    proxy-port: ${WEB3_PROXY_PORT:7890}
```

**WebSocket**（`WebSocketConfig` + `util/ProxyTunnel`）：web3j 的 WS 底层是 **Java-WebSocket**（不是 OkHttp），
其 `WebSocketClient` 默认 `Proxy.NO_PROXY`，既不读系统代理也不读 `-Dhttp.proxyHost/-Dhttps.proxyHost`，
`setProxy(Proxy.Type.HTTP)` 也不会真的发 CONNECT，因此必须自建隧道：

1. 向代理 socket 写 `CONNECT mainnet.infura.io:443 HTTP/1.1`，逐字节读到 `\r\n\r\n` 校验 `200`；
2. 用 `SSLSocketFactory.createSocket(plain, host, port, true)` 升级为 TLS 并做 SNI/主机名校验；
3. `WebSocketClient#setSocket(sslSocket)`（已废弃但为复用已连 socket 的唯一入口）注入后再 `service.connect()`。

```yaml
web3:
  websocket:
    proxy-host: ${WEB3_PROXY_HOST:127.0.0.1}   # 与 HTTP RPC 共用同一对环境变量
    proxy-port: ${WEB3_PROXY_PORT:7890}
```

- `ws://`（本地 Anvil 等）或未配代理 → 直连，`wss` 未配代理时打 WARN 提醒。
- 生产海外服务器通常两项都留空直连；建议用环境变量注入，避免把 `127.0.0.1:7890` 写死。

### 5.5 eth_getLogs 分页与节点上限自适应（EventLogServiceImpl）
- 校验合约地址格式与区块区间 → 用 `ethBlockNumber` 截断超出链上高度的 `toBlock` → 按 `web3.infura.log-chunk-size` 分段循环调用 `eth_getLogs`。
- **topic 精确过滤**：`buildFilter` 用 `addSingleTopic(TransferEventDecoder.transferEventTopic())`，只拉 `Transfer` 日志；
  topic[0] 由 `EventEncoder.encode(EventConsts.TRANSFER_EVENT)` 算出，与 `ChainEventListener` 共用同一个方法（单一来源，避免监听与补拉过滤条件漂移）。
- **自适应缩跨度**（`fetchLogsAdaptive`）：单段命中节点上限时，正则解析错误里的建议区间
  （`query returned more than 10000 results. Try with this block range [0x.., 0x..]`）并优先采纳，建议不合理（不小于本段）则退化为二分；
  跨度已 ≤ `MIN_CHUNK_SPAN`（16 块）仍被拒则原样抛出，不无限递归。非上限类错误（`header not found` 等）不缩跨度，直接交给 `rpc-segment` 重试与熔断。
- 缩跨度只改变请求切分方式、不改变结果集合：各子段日志按区块升序合并后仍是本段完整日志，因此调用方可以安全地把游标推进到本段末尾。
- 两种对外能力：`fetchDecodedTransferLogs`（整区间，内部按 chunk 分段 + 链高截断）与 `fetchTransferLogPage`（**单页**，供补拉逐页推游标，不做链高截断）。
- 解码：`topic[1]` = from、`topic[2]` = to（各取 32 字节 topic 末 20 字节）、`data` = 金额，按 `TokenMetadataService.decimals(contract)` 换算为 `displayValue`；
  精度优先取缓存→`eth_call decimals()` 动态读取→失败时回退已知精度表（USDT/USDC 6、WBTC 8、DAI 18）→仍未知则按 18 处理，
  不因元数据读不到而阻断整页落库（仅记 WARN）。
- 验收数据（主网 USDT 18000000→18001000）：整段 1000 块一次请求命中上限（实际 16027 条 > 10000），
  自适应按节点建议切成 587 + 413 两段续拉，一次补拉全部取回，`savedCount` 与 `transferCount` 一致。

### 5.6 历史补拉（backfill）与游标断点续传
监听器启动前要把停机期间的状态补齐，靠 `HistoryBackfillService` 完成：以游标（`lastProcessedBlock`）为起点按页拉取，不做一次性全量重扫。

**逐页固定顺序**：`fetchTransferLogPage`（拉取+解码）→ `savePageWithCursor`（事件落库 + 游标推进，同事务）→ `refreshCache`（刷 Redis）。
任何一步崩溃都停在“上一个已提交页”，重启后从游标下一页续拉即可补齐；已落库页若被重放由唯一键去重，**既不丢单也不重复入账**。

| 组件 | 职责 | 关键点 |
|---|---|---|
| `SyncCursorService` | 游标读写 | MySQL 为事实来源，Redis（`web3:sync:cursor:{chainId}:{addr}`）只作读加速；地址统一小写归一；Redis 不可用自动降级直读 DB；`upsertCursor` 用 `ON DUPLICATE KEY UPDATE` + `GREATEST` 保证游标**单调前移** |
| `TransferEventStoreService` | 分页落库 | `@Transactional(rollbackFor = Exception.class)`；每 1000 行（`DbConsts.INSERT_BATCH_SIZE`）一批 `INSERT IGNORE`；**空页不发 SQL 但照常推进游标**（否则补齐会卡在没有日志的区间） |
| `HistoryBackfillService` | 编排 | Redisson `tryLock`（`web3:backfill:lock:{chainId}:{addr}`）同合约互斥；`toBlock` 超链高截断；`from = max(startBlock, cursor + 1)`；`max-blocks-per-run` 限幅后下次从游标自动续拉 |

**不变量与失败语义**
- 不漏单：事件与游标同事务，不存在“游标前移了但事件没入库”。
- 不重复：`uk_chain_tx_log (chain_id, transaction_hash, log_index)` + `INSERT IGNORE`，重放时 `savedCount=0`。
- 空日志区间不卡住：无 Transfer 的页也推进游标。
- 某页抛错：事务回滚，游标不前进，整区间重试时从本页重来（已提交的前序页由唯一键去重）。
- 金额列用 `VARCHAR` 而非 `DECIMAL`：MySQL `DECIMAL` 最大精度 65 位，容不下 `uint256`（最多 78 位）；
  监听任意合约时若碰到超大规模金额，`DECIMAL` 写入会整页回滚、游标永久卡住，而字符串写入不会失败。

**验收记录**（主网 USDT，Infura + 本地 MySQL/Redis）

| 场景 | 结果 |
|---|---|
| 首次补拉 18000000→18001000 | `pages=2 transferCount=16027 savedCount=16027 cursorAfter=18001000`；库内 16027 行，DB/Redis 游标均为 18001000 |
| 回退游标到 17999999 重跑同一区间（模拟崩溃后重放） | `fromBlock=18000000 transferCount=16027 savedCount=0`，总数仍 16027，重复组数 0 |
| 请求 18000000→18001050（游标已在 18001000） | 实际从 `fromBlock=18001001` 续拉，新增 783 条，累计 16810 = 16027 + 783 |
| 与独立 RPC 对账 | `eth_getLogs` 直查 18001001..18001050 与 18000000 单块分别得 783 / 45 条，与库内一致 |
| 重复请求已覆盖区间 | `skipped=true`，`pages=0`，游标不变 |

### 5.7 Redis 与序列化
- `RedisConfig` 为 `RedisTemplate<String, Object>` 配置 key=String、value=JSON。
  Boot 4（Spring Data Redis 4）下基于 Jackson 2 的 `GenericJackson2JsonRedisSerializer` 已 `@Deprecated(forRemoval = true)`，现改用 Jackson 3 的 **`GenericJacksonJsonRedisSerializer`**。
- mapper 用 `JsonMapper.builder()` 构建（Jackson 3 的 `ObjectMapper` 不可变）；`WRITE_DATES_AS_TIMESTAMPS` 已从 `SerializationFeature` 移到 `DateTimeFeature`，且 java.time 支持内置于 databind，**不再需要注册 `JavaTimeModule`**。
- 单参构造不启用 default typing（与 Jackson 2 版行为一致），即不写 `@class`，`deserialize` 返回 `LinkedHashMap`；需要具体类型回读时改用 `builder().enableDefaultTyping(ptv)`。
- `RedisTemplate<String, Object>` 这个 Bean 目前仍未被业务代码调用（缓存对象类需求再用）；游标缓存走 Boot 自动配置的 **`StringRedisTemplate`**（游标是纯数字，不需要 JSON 序列化）。
- Redisson 独立使用自己的编解码。

### 5.8 数据模型

`BlockSyncState`（表 `block_sync_state`）按 `(chain_id, contract_address)` 记录各合约的**补拉游标**（`latest_scanned_block` 即 `lastProcessedBlock`，下一轮从 +1 续拉）：

| 列 | 说明 |
|---|---|
| `chain_id` | 扫描的链 ID |
| `contract_address` | 合约地址，空串表示原生链 |
| `latest_scanned_block` | 已处理区块高度（= 补拉 `lastProcessedBlock`，下一轮从 +1 开始） |
| `updated_at` | DB 层 `ON UPDATE CURRENT_TIMESTAMP` |
| `uk_chain_contract` | `(chain_id, contract_address)` 唯一键（`upsertCursor` 的冲突键） |

`TransferEventLog`（表 `transfer_event_log`）记录 ERC-20 Transfer 流水：

| 列 | 说明 |
|---|---|
| `chain_id` / `contract_address` | 链 ID 与代币合约地址（统一小写） |
| `block_number` / `log_index` | 区块高度与日志在区块内的序号 |
| `transaction_hash` | 交易哈希 |
| `from_address` / `to_address` | 转出 / 转入地址 |
| `raw_value` | `VARCHAR(78)`，最小单位整数字符串，容纳 `uint256` 全量 |
| `display_value` | `VARCHAR(80)`，按精度换算后的十进制字符串（保留尾零） |
| `decimals` | 换算所用代币精度（落库时的快照值，事后查链不准） |
| `uk_chain_tx_log` | `(chain_id, transaction_hash, log_index)` 唯一键，`INSERT IGNORE` 的幂等根据 |
| `idx_contract_block` | `(contract_address, block_number)`，对账计数走这个索引 |

`DepositWallet`（表 `deposit_wallet`）是充值路由的地址配置：

| 列 | 说明 |
|---|---|
| `address` | 充值地址（小写），匹配按 `to_address` 等值命中 |
| `wallet_type` | `HOT`=平台热钱包，`USER`=用户专属充值地址 |
| `user_id` | 归属用户，`wallet_type=USER` 时必填 |
| `contract` | 限定代币合约；NULL=任意代币到账均计充值（防币种串账） |
| `status` | 1=启用，0=停用（不再路由新充值，历史记录保留） |
| `uk_chain_address` | `(chain_id, address)` 唯一键，`saveWallet` 的 upsert 冲突键 |

`DepositRecord`（表 `deposit_record`）是充值入账记录（验收口径：命中平台地址即新增一条 `PENDING_CONFIRM`）：

| 列 | 说明 |
|---|---|
| `deposit_no` | 充值单号（`DP` + 时间戳 + 64bit 随机），对外业务主键 |
| `uk_chain_tx_log` | `(chain_id, transaction_hash, log_index)`，**幂等根据**：重连重放/分页重叠/实时与补拉双写只入账一次 |
| `wallet_type` / `user_id` / `currency` | 命中地址的类型、归属与币种 |
| `block_number` | 入账区块高度，确认数 = 链上最新高度 - 此值 |
| `raw_value` / `display_value` / `decimals` | 金额与精度快照（同流水表用 `VARCHAR`，容纳 `uint256`） |
| `status` | `PENDING_CONFIRM`（待确认）/ `CREDITED`（已入账）/ `INVALID`（重组作废） |
| `notify_status` / `notify_at` | Outbox 投递结果：`INIT`（待投递）/`SENT`（已投递）/`FAILED`（投递失败，等待退避重试或已超限）；`notify_at` 为最近一次成功投递时间 |
| `event_source` | `STREAM`=WebSocket 实时订阅，`BACKFILL`=历史补拉 |

### 5.9 安全与密钥
- 私钥严禁硬编码：本地用环境变量/`.env`（勿提交），生产建议 Vault 或托管钱包（Fireblocks/Turnkey）。
- keystore 文件已在 `.gitignore` 排除（`wallet/`、`*.keystore`）。

### 5.10 充值业务路由与落库（模块四）
把“链上解析出的 Transfer 事件”变成“平台充值记录”，`DepositRoutingService.route(events, source)` 三步一体；
实时链路（`TransferStreamEngine` 工作线程）与补拉链路（`HistoryBackfillServiceImpl` 逐页）均在**事件流水落库事务提交后**调用它。
`route()` 自己开事务，把“充值记录 + Outbox 消息”写成同生共死的一组。

**1. 热钱包匹配**（`DepositWalletService`）
- 地址两个来源取并集：配置中心 `web3.deposit.hot-wallets`（少量平台归集地址）+ `deposit_wallet` 表（用户地址量大/频变）；
  **同地址以 DB 为准**，否则运维在库里停用地址会被配置文件兜底“复活”。
- 全量启用地址按小写地址建 **内存 HashMap**，按 `wallet-cache-refresh-ms`（默认 30s）TTL 懒回源；
  匹配不能逐事件打 DB，否则实时链路落库线程会被 SELECT 拖垮。`POST /api/chain/deposit/wallets/refresh` 可强制回源。
- `contract` 非空时额外限定代币合约（大小写不敏感等值），避免一个地址多币种串账。
- 回源失败沿用上一份缓存并退避重试，缓存层故障不拖垮充值链路；首启就失败则为空索引（不产生充值，而不是错配）。

**2. 幂等保证**
- 写入以 `INSERT IGNORE` + 唯一键 `(chain_id, transaction_hash, log_index)` 进 `deposit_record`：重连重放、
  补拉分页重叠、实时与补拉双写都只新增一行；`deposit_no` 另有唯一键，而 `INSERT IGNORE` 会把“单号重复”也当作重复行静默丢弃，
  所以单号必须用 64bit 随机量保证结构上不可能碰撞。
- 新增行统一按幂等键回读一次：既拿到自增 id（下游消息需要业务主键），也过滤掉被 IGNORE 的重复行。
- 整片 `INSERT IGNORE` 0 行新增（纯重放/重叠）时不补 Outbox：首次入账事务已经把消息同事务写好，避免重复通知。
- 多实例并发路由同一笔事件时 `INSERT IGNORE` 仍可能抛唯一键冲突：逐行回读，金额/地址一致则当正常入账，
  不一致则 ERROR 告警等人工裁决（**不自动覆盖**，同一幂等键不同金额属链上异常）。

**3. 入账触发（Outbox 同事务）**
- `deposit_record` 与 `outbox_message(status=NEW)` 在同一个 `@Transactional` 里写入：业务成功消息必在，业务回滚消息必不在。
- 消息体在事务内序列化为 `DepositEventVO` 快照；序列化或 Outbox 插入失败都会让整笔事务回滚。
- `notify_status` 落库时固定 `INIT`，由 Outbox 投递器发送成功/失败后回填 `SENT`/`FAILED`。
  Redis 只是 `transport=redis` 时的临时通道，`transport=kafka` 时改发 Kafka 并启用消费者（见 [5.16](#516-outbox-消息投递与-kafka-消费者第-3-周)）。
- 新记录状态固定 `PENDING_CONFIRM`（待确认）；`confirm-threshold`（默认 12 块）随消息下发供下游判断最终确定性，
  确认推进（`CREDITED`）属后续任务，不在路由环节做链上高度回查。
- 路由异常在两条链路上都单独兜住（只记 ERROR）：账务侧故障不能中断实时订阅入队，也不能打断整段补拉留下游标空洞；
  缺失部分由补拉重跑区间自然补齐（幂等）。

### 5.11 重复口径收拢（`PatternConsts` / `ChainParams` / `ChainQueryUtils`）
地址正则、区块区间校验、取最新块高原先在 3~4 个 Service 里各写一份，现已集中；新增接口直接复用，不再复制粘贴：

| 位置 | 提供 | 说明 |
|---|---|---|
| `consts/PatternConsts` | `ADDRESS_PATTERN` / `LOOSE_ADDRESS_PATTERN` / `TX_HASH_PATTERN` 与 `isAddress` / `isLooseAddress` / `isTxHash` | 地址刻意分两口径：严格 `^0x` 给直透节点的入参（`0X` 会被节点当非法 hex，本地早拦省一次 RPC）；`^0[xX]` 容错版给“先 `toLowerCase` 再入库/匹配”的充值地址录入（运维手写常见 `0X`） |
| `util/ChainParams` | `requireContract` / `requireTxHash` / `requireRange` | 取代之前的 `validateContract` / `validateRange` 私有重复方法；校验失败统一抛 `IllegalArgumentException` → `GlobalExceptionHandler` 转 400 |
| `util/ChainQueryUtils` | `latestBlockNumber(Web3j)` | 取代之前的 `queryLatestBlock` 与四处重写的 `ethBlockNumber().send()` 样板；异常统一转 `IllegalStateException`（→ 502） |
| `consts/DbConsts` | `INSERT_BATCH_SIZE = 1000` | 单条 `INSERT IGNORE` 的最大行数，流水表与充值表共用；同时用作充值路由的分片大小。**已从配置移除**（`web3.deposit.route-batch-size` 不再存在）：批大小只受 `max_allowed_packet` 与单行宽度约束，属于容量参数而非业务开关，放进配置只会让各环境取值漂移、排查时多一个变量 |

> 弹性注解仍不能下放到工具类：静态方法上的 `@Retry/@CircuitBreaker` 不会被 AOP 拦截，
> 所以 `ChainServiceImpl.latestBlockNumber()` 依旧靠方法上的 `@Retry("rpc")` 重试，复用工具方法不影响策略生效。

未收拢：`EventLogServiceImpl` 里的 `RESULT_LIMIT_ERROR_PATTERN` / `RANGE_LIMIT_ERROR_PATTERN`（解析节点报错文案里的建议区间）
只服务“自适应缩跨度”一处，搬到公共类会把节点报错格式这个实现细节外泄，所以留在本地。

### 5.12 Transfer 实时订阅引擎与心跳僵尸判定（模块三）
`TransferStreamEngine`（`web3.websocket.enabled=true` 时加载）是业务化的实时链路，与观测用的 `ChainEventListener` 互不依赖：

**主链路**：自建 wss 连接（`WebSocketServiceFactory`）→ `ethLogFlowable(EthFilter)` 订阅目标合约 Transfer →
回调内只做 `isRemoved()` 校验 + 解码 + 入队（有界队列，满则丢弃告警）→ 独立工作线程攒批落库（复用模块二幂等写入）→
事务提交后接充值路由（`source=STREAM`）。耗时 DB 写绝不碰 web3j 轮询线程；丢弃的缺口由自动核对兜底。

**断线重连**：`ethLogFlowable` 内部吞轮询异常，断线信号取自 `WebSocketService` 的 onClose/onError 回调；
隧道 socket 关闭后无法复用，故每次重连都经工厂**重建**整套 service/web3j 并重新订阅；
所有连接/重连/心跳检查串行跑在同一单线程调度器上，`reconnectScheduled` CAS 去重，指数退避（initial ×2ⁿ，封顶 max）。

**newHeads 心跳辅助判定**：onClose/onError 只能探测“socket 已断”，看不到“连接活着但节点不推数据”的僵尸态：
- 引擎在**自身** WS 连接上另订阅 `newHeadsNotifications()`（挂共享 `wsWeb3j` 探测不到本引擎的连接），每次推送记录链高与时间戳；
- 看门狗（同一调度器周期任务）发现超过 `heartbeat-timeout-ms` 无推送时，用 **HTTP 主通道复核链上高度**：
  链在前进而 WS 没推到 → 判僵尸，走既有重连流程重建；高度没变 → 链本身空闲（如 Anvil 按需出块），只重置计时不误伤；
  复核 RPC 也异常 → 整条链路不通，同样触发重连；
- 重连成功后重置心跳基准并重新挂上订阅；心跳只是辅助信号，订阅失败不影响 Transfer 主链路。

### 5.13 定时自动核对（AutoBackfillScanner）
实时链路定位“尽早发现”，“一笔不漏”由本扫描器保证：周期性把每个关注合约从**游标 +1** 补拉到链上最新高度，
直接复用 `HistoryBackfillService.backfill`，因此与手动区间核对共享全部保障（分页拉取、幂等落库、游标同事务推进、
事务提交后充值路由 `source=BACKFILL`）。

- **合约清单**：`web3.backfill.auto-contracts` 优先，留空回退 `web3.websocket.watch-contracts`（实时盯的合约与核对的合约口径一致）；
- **双触发通道**：`@Scheduled(auto-interval-ms)` + `@XxlJob("autoBackfillHandler")`；
- **全局互斥**：Redisson `tryLock`（`web3:backfill:lock:auto`）多实例仅一节点执行，抢不到让位下一轮；
  单合约异常只记日志不中断其余合约，失败下一轮自动重试（游标未推进即自然续拉）；
- **首次起点保护**：无游标的合约从 `auto-from-block` 起步，默认 `-1`=跳过并告警——主网代币从创世块扫到当前高度是十万级分页，
  绝不应由定时任务擅自发起；先手动补拉建立游标（或显式配置起点）后定时任务自动接管；
- **已追平不空转**：游标 +1 超过链高直接返回；`web3.backfill.enabled=false` 时补拉 Bean 不存在，本扫描器空转不报错。

### 5.14 对外 API 安全：JWT 鉴权 + 入口令牌桶（第 2 周打底）
链上读接口一旦被封装成服务暴露，需回答“谁可以调用（鉴权）”与“调用太快怎么办（限流）”。此能力为后续资产网关
“监听器不应被外部随意触发”“提币接口鉴权”做前置，**默认全关**（`security.jwt.enabled` / `security.rate-limit.enabled`），
关闭时拦截器完全不挂到 MVC 链，对现有调用零影响。

**1. JWT 鉴权**（`JwtAuthInterceptor` + `JwtTokenProvider`，HS256/HMAC 对称签名）
- 拦 `/api/chain/**` 与 `/api/ledger/**`；`/actuator/health`、`/swagger-ui/**`、`/v3/api-docs` 不在拦截范围，即健康检查始终放行。
- 流程：提取 `Authorization: Bearer <token>` → HS256 验签（容忍 `clock-skew-seconds` 时钟偏差）→ 过期判 401 → 按路径推所需 scope 匹配判 403。
- claims：`sub`（服务/用户标识）、`scope`（空格分隔权限）、`iat/exp`（内部服务间建议 5-15 分钟短时效）、`jti`（为后续吊销留扩展点）。
- scope 口径（粗粒度，提币接口第 8 周再细化）：日志/补拉/游标类 → `log:query`；充值地址类 → `deposit:read`；账本 POST → `ledger:write`、账本 GET → `ledger:read`；其余链上查询 → `chain:read`。
- 密钥：`security.jwt.secret` 为 Base64 编码、原始字节 ≥ 32B（HS256 强校验），生产经环境变量注入；本地可用 `JwtTokenProvider.generateSecret()` 生成临时密钥。
- **签发接口** `POST /api/auth/token`（`AuthController`，仅 `enabled=true` 时注册）：带请求头 `X-Issuer-Key`=`security.jwt.issuer-access-key` 调用，返回 `TokenVO{token,scope,expiresInSecond}`；
  放在 `/api/chain/**` 之外避免“签发接口自己也要 token”的自拦；未配口令返回 503（安全默认，防任意铸造），仅供本地/联调，生产应关闭。
- **Swagger 调试**：`OpenApiConfig` 注册了 `bearerAuth` 安全方案，Swagger UI 右上角 **Authorize** 按钮粘上接口返回的 `token`（不含 `Bearer ` 前缀），后续请求自动带头。

**2. 入口限流：四道闸 + 可切换模式与洪峰策略**（`RateLimitInterceptor` 编排，判定委托 `RateLimitGuard`）
- 拦 `/api/chain/logs/**`、`/api/chain/block/**`（`eth_getLogs` 类高配额消耗接口）；请求需**依次通过全部闸门**才放行，任一挡住即 429：
  ① 全局速率 → ② 每用户速率 → ③ 每用户日总量配额 → ④ 并发槽位。并发槽位放最后：前三道纯检查不占资源，最后一道才占用处理槽位并要求归还。
- **两种模式**（`security.rate-limit.mode`）：`LOCAL`=进程内存桶（Guava 令牌桶 + JDK 公平信号量，单实例口径，多副本各限各的，零外部依赖）；
  `DISTRIBUTED`=Redisson 分布式原语（`RRateLimiter` 的 `RateType.OVERALL` + `RPermitExpirableSemaphore`，**多实例部署所有副本合计同一口径**，需 Redis 就绪）。
- **两种洪峰策略**（`security.rate-limit.queue-policy`）：`FAST_FAIL`=抢不到令牌/许可立即 429（默认，配 `timeout-ms=0`，洪峰快速打回不堆线程）；
  `BOUNDED_QUEUE`=最多 `queue-capacity` 个请求排队、每队最长 `timeout-ms`，超预算才 429（`BoundedQueueRateLimiter`：公平信号量管处理槽 + 等待计数器管排队预算，双约束）。
- **每用户维度**（闸门②③）：key 由 `ClientIdentityResolver` 解析——优先 JWT `sub`（`JwtAuthInterceptor` 验签通过后写入请求属性），无 JWT 回退 `X-Forwarded-For`/对端 IP；
  速率桶闲置自动回收、日配额按天分键自动重置，被拒请求不消耗配额（与分布式 Lua 同口径）。开关 `per-user-enabled` / `quota-enabled`，默认关。
- **并发槽位生命周期**：`preHandle` 占用、`afterCompletion` 归还（异常路径也必定执行，不能用 `postHandle`）；`DISTRIBUTED` 下许可带 `concurrency-lease-ms` 租期，实例崩溃未归还时到期自愈防泄漏。
- **为何入口用令牌桶而非漏桶**：运营后台批量拉历史日志是合法突发，令牌桶允许把闲置时段积累的令牌瞬间消耗；速率上限按 Infura 日配额反推。
- 与 RPC 侧漏桶互补：Resilience4j `ratelimiter`（`rpc-segment`，见 5.2）垫在监听器与节点之间做下游平滑，本入口限流守在对外侧做突发放行与洪峰防护。
- `LeakyBucketRateLimiter`（自研漏桶）与令牌桶行为对比见离线单测 `RateLimiterComparisonTest`；四道闸与有界排队的行为由 `LocalRateLimitGuardTest` / `BoundedQueueRateLimiterTest` 覆盖。
- 完整设计权衡（需求拆解、LOCAL/DISTRIBUTED 口径对比、有界排队原语实现取舍、并发槽位泄漏防护）见 [docs/限流方案设计.md](docs/限流方案设计.md)。

**3. HMAC 请求签名**（外部调用方/Webhook 验源）：本周仅出设计文档 [docs/HMAC签名方案设计.md](docs/HMAC签名方案设计.md)，
代码实现排期第 8 周提币接口安全部分；签名串规则与 nonce 防重放思路需本周理解到位（第 5.5 周“接口结果不确定”会复用请求唯一标识概念）。

### 5.15 复式账本（第 2 周）

把“余额”从业务代码里的随手加减，收敛为“分录是事实、余额是物化视图”：

- **表结构**：`account`（用户 × 类型 × 币种，`available/frozen/version`）、`ledger_entry`（一笔业务一组，`uk_biz(biz_type,biz_no)` 幂等）、
  `ledger_posting`（一账户一行，`balance_after` 审计）。账本两表只 INSERT，不 UPDATE/DELETE；冲正写反向组，`reverse_of` 指向原 entry。
- **记账五步**（`LedgerServiceImpl.post`）：按币种校验借贷平衡 → 按 account_id 升序 `SELECT ... FOR UPDATE` → 同事务写 entry/posting →
  逐账户乐观锁 `WHERE id=? AND version=?` 回写 → `@Transactional(rollbackFor=Exception.class)` 全组回滚。
- **四类业务 + 冲正**：`LedgerGroupFactory` 纯函数生成分录（充值 / 冻结 / 成交本金+手续费 / 解冻），`LedgerService` 的场景方法各自开事务；
  冲正允许负余额（更正既成事实优先于余额非负），并禁止对 REVERSE 再冲正。
- **连接池隔离**：`com.ray.web3.ledger.mapper` 走 `ledgerDataSource` + `ledgerTransactionManager`，业务池被打满时记账仍能拿到连接。
- **HTTP 入口**：`LedgerController` 暴露 `/api/ledger/{post,deposit,freeze,settle,unfreeze,reverse}`，POST 需要 `ledger:write`；
  请求形状由 DTO Bean Validation 校验，余额/账户等业务不变量仍在服务层。
- **联调**：`sql/ledger_test_data.sql` 提供固定账户 ID（900001/900101 等）；`scripts/ledger-api-demo.sh` / `.http` 一键跑完四场景 + 冲正 + 幂等。

### 5.16 Outbox 消息投递与 Kafka 消费者（第 3 周）

**问题**：充值落库后直接发 MQ 是双写——先发消息后落库，库回滚会让下游凭空入账；先落库后发消息，进程在发送前挂掉消息永久丢。
Outbox 把“业务写入 + 消息写入”压进同一个本地事务，再把发送拆成可重试的独立环节。

**链路**：

```text
Transfer 事件（WS / 补拉）
  → DepositRoutingServiceImpl.route()  ── 同一本地事务 ──┐
        ├─ INSERT deposit_record                         │
        └─ INSERT outbox_message(status=NEW)             │
                                                         ▼
              OutboxDispatcher（@Scheduled，SELECT ... FOR UPDATE SKIP LOCKED）
                ├─ 成功：status=SENT，回填 deposit_record.notify_status=SENT
                └─ 失败：retry_count+1 + 指数退避，超限 status=FAILED
                                                         │
                              OutboxPublisher（redis 默认 / kafka）
                                                         ▼
                              DepositOutboxConsumer（enable.auto.commit=false）
                                ├─ INSERT IGNORE consumer_biz(biz_no) → 0 则 ack 跳过
                                └─ 首次：解析 userId/currency → LedgerService.deposit()
```

- **投递器**：`OutboxDispatcher` 用 `FOR UPDATE SKIP LOCKED` 多实例抢批次；扫描、发送、改状态在同一事务内。
  状态机 `NEW → SENT`（成功）/ `NEW → NEW`（失败重试，`retry_count+1`、`next_retry_at` 指数退避）/ `NEW → FAILED`（超限）。
  `next_retry_at` 全部用数据库时钟（`NOW(3)`、`TIMESTAMPADD`），避免 JVM/MySQL 时区不一致。
- **通道切换**：`web3.outbox.transport=redis`（默认，发 `deposit_channel`，兼容旧行为）或 `kafka`（发 `deposit-outbox`，并启用消费者）。
  两个 Publisher 用 `@ConditionalOnProperty` 互斥；`transport` 为空/未知值时两个都不加载，启动会因缺 `OutboxPublisher` 失败。
- **Kafka 消费者**：`spring.kafka.consumer.enable-auto-commit=false` + `listener.ack-mode=manual_immediate`，
  只有 `ack.acknowledge()` 才提交 offset；处理失败不 ack，重启/rebalance 后重投。
- **幂等三层**：Outbox 以 `(biz_type, biz_no)` 标识业务消息，充值路由对纯重放不再补消息（并发冲突回读仍可能补，宁重不漏）；
  消费端 `consumer_biz.biz_no` 主键挡住重复投递；账本 `ledger_entry.uk_biz(DEPOSIT, deposit_no)` 挡住重复入账。
- **账户解析**：消费者按 payload 的 `userId + currency` 查 `account`（默认 SPOT），平台代收负债账户由
  `web3.deposit.consumer.platform-liability-account-id` 配置；HOT 钱包没有 `userId`，不直接入用户账本。
- **本地跑通**：`docker compose up -d kafka`（KRaft 单节点）→ 执行 `schema.sql` / `ledger_test_data.sql` / `kafka_demo_data.sql` →
  应用设置 `WEB3_OUTBOX_TRANSPORT=kafka`、`KAFKA_BOOTSTRAP_SERVERS`、`WEB3_PLATFORM_LIABILITY_ACCOUNT_ID`；
  关键三行日志与断线重连/幂等验证见 [file/第三阶段/Day5-6消费者与本地跑通.md](file/第三阶段/Day5-6消费者与本地跑通.md)。
- **至少一次**：投递器发成功但改状态前宕机 → 重启重发；消费端 `consumer_biz` + 账本 `uk_biz` 保证重复无害。

---

## 六、快速开始

### 6.1 环境要求
| 组件 | 要求 |
|---|---|
| JDK | 21（`JAVA_HOME` 需指向 JDK 21，IDEA 中 Project SDK 同步切换；Boot 4 最低 Java 17） |
| Maven | 3.9.x |
| MySQL | 8.x，执行 `sql/schema.sql` |
| Redis | 7.x（本地无密码时勿配置 `password` 行，含空串，否则 Redisson 仍发 AUTH 报错） |
| Kafka | 3.x（本地 `docker compose up -d kafka`，KRaft 单节点，无 ZooKeeper） |
| Infura 账号 | 创建 Project 获取 `projectId` |

### 6.2 数据库初始化
```bash
mysql -u root -p < sql/schema.sql
# 可选：账本/消费者演示账户（固定 account.id）
mysql -u root -p < sql/ledger_test_data.sql
# 可选：Kafka 端到端演示充值地址（USER 钱包，映射 user_id=10001）
mysql -u root -p < sql/kafka_demo_data.sql
```
脚本会建 `web3_backend` 库与全部表：`block_sync_state`、`transfer_event_log`、`deposit_wallet`、`deposit_record`、
`withdraw_record`、`wallet_nonce`、`account`、`account_transfer`、`perp_position`、`ledger_entry`、`ledger_posting`、
`outbox_message`、`consumer_biz`。`schema.sql` 使用 `CREATE TABLE IF NOT EXISTS`，已存在的库重跑只会补建缺失的新表。

### 6.3 启动本地 Kafka（第 3 周，可选）
```bash
docker compose up -d kafka
docker compose ps                 # 等待 STATUS 变为 healthy
docker compose logs -f kafka      # 看到 Kafka Server started
```
宿主机应用连 `localhost:9092`；如果应用也跑在 compose 网络里，把 `KAFKA_BOOTSTRAP_SERVERS` 改成 `kafka:9092`。
默认 `web3.outbox.transport=redis`，不会启动 Kafka 消费者；验证 Kafka 链路时设置 `WEB3_OUTBOX_TRANSPORT=kafka`。

### 6.4 编译打包（PowerShell）
```powershell
# 注入 Infura 项目 ID
$env:INFURA_PROJECT_ID = "你的projectId"

# 如需经本地代理访问 Infura（HTTP RPC 与 wss 共用这两个变量；本机开 Clash 时需要）
$env:WEB3_PROXY_HOST = "127.0.0.1"
$env:WEB3_PROXY_PORT = "7890"

# 第 3 周 Kafka 链路（默认 redis 通道不需要这三项）
$env:WEB3_OUTBOX_TRANSPORT = "kafka"
$env:KAFKA_BOOTSTRAP_SERVERS = "localhost:9092"
$env:WEB3_PLATFORM_LIABILITY_ACCOUNT_ID = "900101"

# 离线单测（不依赖真实节点/DB/Redis）
mvn test

# 打包 / 启动
mvn clean package -DskipTests
java -jar target/web3-backend-1.0.0-SNAPSHOT.jar
```

### 6.5 验证入口
| 入口 | 地址 |
|---|---|
| 链上状态 | `GET http://localhost:8080/api/chain/status` |
| 最新区块 | `GET http://localhost:8080/api/chain/block-number` |
| 地址余额 | `GET http://localhost:8080/api/chain/balance/{address}` |
| 合约日志 | `GET http://localhost:8080/api/chain/logs/transfer/{contract}?fromBlock=&toBlock=` |
| 解码后事件 | `GET http://localhost:8080/api/chain/logs/transfer/decoded/{contract}?fromBlock=&toBlock=` |
| 历史补拉 | `POST http://localhost:8080/api/chain/logs/transfer/backfill/{contract}?fromBlock=&toBlock=` |
| 补拉游标 | `GET http://localhost:8080/api/chain/logs/cursor/{contract}` |
| 入库对账 | `GET http://localhost:8080/api/chain/logs/transfer/saved-count/{contract}?fromBlock=&toBlock=` |
| 充值地址配置 | `GET` / `POST http://localhost:8080/api/chain/deposit/wallets`（停用：`DELETE /deposit/wallets/{address}`） |
| 充值地址刷新 | `POST http://localhost:8080/api/chain/deposit/wallets/refresh` |
| 下游充值消息（redis 通道） | `redis-cli SUBSCRIBE deposit_channel`（Outbox 投递后收到 `PENDING_CONFIRM` 消息） |
| Kafka 投递（kafka 通道） | `docker exec -it web3-kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic deposit-outbox --from-beginning` |
| Outbox 状态 | SQL：`SELECT id, biz_no, status, retry_count, next_retry_at FROM outbox_message ORDER BY id DESC LIMIT 5;` |
| 消费幂等 | SQL：`SELECT * FROM consumer_biz ORDER BY consumed_at DESC LIMIT 5;` |
| Swagger UI | `http://localhost:8080/swagger-ui.html` |
| OpenAPI 描述 | `http://localhost:8080/v3/api-docs` |
| 健康检查 | `http://localhost:8080/actuator/health` |
| Prometheus 指标 | `http://localhost:8080/actuator/prometheus` |

启动成功的标志：日志出现 `Tomcat started on port 8080`、（启用 WS 时）`WebSocket 连接成功` 与
`已订阅 newHeads` / `已订阅 Transfer 日志（eth_subscribe logs）`，之后持续输出 `[newHeads]`、`[logs]` 推送。

实时链路与自动核对跑通的标志：`Transfer 实时订阅引擎已启动 … heartbeat=90000ms` → `WebSocket 已连接并订阅 Transfer 事件` →
转账发生时 `[stream] 事件入队` / `批量落库` / `[deposit] 充值路由`；每轮核对输出 `[auto-backfill] contract=…`（已追平时无此日志，
僵尸判定/空闲链识别见 `[heartbeat]` 日志）。

补拉跑通的标志（以主网 USDT 18000000→18001000 为例）：
`WARN … 分段 [18000000,18000999] 命中节点上限，跨度 1000 → 587 后续拉` → `INFO 补拉分页 …` → `INFO 历史补拉完成 … pages=2`，
且 `SELECT latest_scanned_block FROM block_sync_state WHERE chain_id=1 AND contract_address='0xdac1…'` 与
`redis-cli get web3:sync:cursor:1:0xdac1…` 均等于请求的 `toBlock`。

Kafka 链路跑通的标志（`WEB3_OUTBOX_TRANSPORT=kafka`）：

```text
[deposit] 充值路由 source=STREAM events=1 matched=1 inserted=1 outbox=1
[outbox] 投递成功 id=1 bizType=DEPOSIT bizNo=DP... retry=0
[consumer] 账本入账成功 depositNo=DP... entryNo=LE... userAccountId=900001 amount=100.000000 USDT
[consumer] 已 ack depositNo=DP... entryNo=LE... partition=0 offset=0
```

对应 `deposit_record.notify_status=SENT`、`consumer_biz` 有一行、`ledger_entry` 有一笔 `DEPOSIT`。
完整步骤、幂等重投与 WS 断线重连验证见 [file/第三阶段/Day5-6消费者与本地跑通.md](file/第三阶段/Day5-6消费者与本地跑通.md)。

开启鉴权与入口限流后的验证（PowerShell，默认关需先置 `API_JWT_ENABLED=true` / `API_RATE_LIMIT_ENABLED=true` 并配好密钥）：
```powershell
# 1) 无 Token 访问受保护接口 → 401
Invoke-RestMethod http://localhost:8080/api/chain/status   # 预期 HTTP 401、body.code=401

# 2) 健康检查不在拦截范围 → 始终 200
Invoke-RestMethod http://localhost:8080/actuator/health

# 3) 取 token：调签发接口（带 X-Issuer-Key 口令，默认 local-dev-issuer），拿返回的 data.token
$issuer = "local-dev-issuer"
$resp = Invoke-RestMethod -Method Post -Headers @{ "X-Issuer-Key" = $issuer } `
  "http://localhost:8080/api/auth/token?sub=swagger-client"
$env:TOKEN = $resp.data.token

# 4) 携带有效 JWT 访受保护接口 → 200
Invoke-RestMethod -Headers @{ Authorization = "Bearer $env:TOKEN" } http://localhost:8080/api/chain/status

# 5) scope 不足（只给 chain:read 的 token 访 /api/chain/logs/**）→ 403；有效 token 下高频打 logs 接口→超速率部分 429
```

---

## 七、配置项一览（`application.yml`）

| 配置 | 环境变量 | 默认值 | 说明 |
|---|---|---|---|
| `spring.datasource.url` | `MYSQL_HOST` / `MYSQL_PORT` / `MYSQL_DATABASE` | `localhost:3306/web3_backend` | MySQL 连接 |
| `spring.datasource.username/password` | `MYSQL_USERNAME` / `MYSQL_PASSWORD` | `root` / `root` | 账号密码 |
| `spring.data.redis.host/port/database` | `REDIS_HOST` / `REDIS_PORT` / `REDIS_DATABASE` | `localhost:6379:0` | Redis 连接 |
| `spring.datasource.ledger.*` | `MYSQL_LEDGER_*` | 与业务库相同 | 账本独立连接池（`ledgerDataSource` + `ledgerTransactionManager`），见 [5.15](#515-复式账本第-2-周) |
| `spring.datasource.reconcile.*` | `MYSQL_RECONCILE_*` / `RECONCILE_POOL_*` | 与业务库相同 | 对账只读连接池（`reconcileDataSource`），生产指向从库；`read-only` 默认 true |
| `mybatis-plus.*` | — | 下划线转驼峰、`id-type: auto` | ORM 行为 |
| `web3.infura.project-id` | `INFURA_PROJECT_ID` | 空 | Infura Project ID |
| `web3.infura.http-url` | — | 主网 URL | HTTP RPC 地址 |
| `web3.infura.chain-id` | — | 1 | 链 ID（主网=1，Sepolia=11155111） |
| `web3.infura.proxy-host` | `WEB3_PROXY_HOST` | `127.0.0.1` | HTTP RPC 代理主机，留空直连 |
| `web3.infura.proxy-port` | `WEB3_PROXY_PORT` | `7890` | HTTP RPC 代理端口 |
| `web3.infura.log-chunk-size` | `WEB3_LOG_CHUNK_SIZE` | 50 | `eth_getLogs` 单段最大区块跨度（节点限制严时调小到 50/10） |
| `web3.infura.failover.enabled` | `WEB3_RPC_FAILOVER_ENABLED` | false | 是否启用 RPC 主备切换；关闭时只用 `http-url` |
| `web3.infura.failover.backup-urls` | `WEB3_RPC_FAILOVER_BACKUP_URLS` | 空 | 逗号分隔的备用 RPC 地址；空项自动跳过 |
| `web3.infura.failover.failure-threshold` | `WEB3_RPC_FAILOVER_THRESHOLD` | 1 | 连续失败达到该次数后记录永久切换；当前请求始终会尝试备用 |
| `web3.infura.failover.probe-interval-ms` | `WEB3_RPC_FAILOVER_PROBE_INTERVAL_MS` | 30000 | 主节点半开探活间隔（ms） |
| `web3.withdraw.platform-fee-account-id` | `WEB3_WITHDRAW_PLATFORM_FEE_ACCOUNT_ID` | 0（yml 本地为 900102） | 平台手续费收入账户 ID（同币种 PLATFORM 账户；仅带手续费提币使用，生产必须覆盖） |
| `web3.withdraw.settle-scan-interval-ms` | `WEB3_WITHDRAW_SETTLE_INTERVAL_MS` | 60000 | SUCCESS 提币结算扫描间隔（ms） |
| `web3.withdraw.settle-batch-size` | `WEB3_WITHDRAW_SETTLE_BATCH_SIZE` | 100 | 单轮最多结算的 SUCCESS 提币数 |
| `spring.task.scheduling.pool.size` | `SPRING_TASK_SCHEDULING_POOL_SIZE` | 8 | 多个 `@Scheduled` 扫描器共享的线程数（防提币 RPC 拖住 Outbox/对账） |
| `web3.gas.water-level.target-withdrawals` | `WEB3_GAS_WATER_LEVEL_TARGET` | 50 | 水位目标：可支撑的提币笔数 N |
| `web3.gas.water-level.avg-withdraw-gas` | `WEB3_GAS_AVG_WITHDRAW_GAS` | 60000 | 单笔提币平均 gas（ERC-20 transfer） |
| `web3.gas.send-qps` | `WEB3_GAS_SEND_QPS` | 10 | 提币/补充/归集共用的发交易令牌桶（QPS） |
| `web3.gas.refill.enabled` | `WEB3_GAS_REFILL_ENABLED` | false | 是否启用 Gas 水位补充 Job |
| `web3.gas.refill.from-private-key` | `WEB3_GAS_REFILL_FROM_PRIVATE_KEY` | 空 | 归集/补充账户私钥（生产切 KMS） |
| `web3.gas.refill.interval-ms` | `WEB3_GAS_REFILL_INTERVAL_MS` | 300000 | 水位检查间隔（默认 5 分钟） |
| `web3.gas.refill.min-top-up-wei` | `WEB3_GAS_REFILL_MIN_TOP_UP_WEI` | 5000000000000000 | 最小补充额（0.005 ETH），低于则跳过 |
| `web3.gas.refill.max-top-up-wei` | `WEB3_GAS_REFILL_MAX_TOP_UP_WEI` | 1000000000000000000 | 单次补充封顶（1 ETH） |
| `web3.gas.refill.track-confirmations` | `WEB3_GAS_REFILL_TRACK_CONFIRMATIONS` | 12 | 补充交易成功确认数；0=收据出现即成功 |
| `web3.sweep.enabled` | `WEB3_SWEEP_ENABLED` | false | 是否启用归集 |
| `web3.sweep.to-address` | `WEB3_SWEEP_TO_ADDRESS` | 空 | 归集目标地址（平台热钱包/归集账户） |
| `web3.sweep.min-amount` | `WEB3_SWEEP_MIN_AMOUNT` | 10 | 归集下限（展示精度） |
| `web3.sweep.max-currencies-per-address` | `WEB3_SWEEP_MAX_CURRENCIES_PER_ADDRESS` | 3 | 单地址待归集币种数上限 |
| `web3.sweep.max-addresses-per-run` | `WEB3_SWEEP_MAX_ADDRESSES_PER_RUN` | 100 | 单轮最多扫描的充值地址数 |
| `web3.sweep.token-whitelist` | — | 空 | 归集 token 合约白名单；留空回退 `web3.deposit.token-symbols` |
| `web3.sweep.track-confirmations` | `WEB3_SWEEP_TRACK_CONFIRMATIONS` | 12 | 归集成功确认数；0=收据出现即成功 |
| `web3.backfill.enabled` | `WEB3_BACKFILL_ENABLED` | true | 是否加载历史补拉服务与 REST 端点（关闭后调补拉接口报“未启用”） |
| `web3.backfill.chunk-size` | `WEB3_BACKFILL_CHUNK_SIZE` | 1000 | 补拉单页区块跨度；命中节点上限时由 `EventLogService` 自动缩跨度，无需手工调小 |
| `web3.backfill.max-blocks-per-run` | `WEB3_BACKFILL_MAX_BLOCKS` | 0（没有单次上限） | 单次请求最多推进区块数，设正数可把大区间拆成多次调用（下次从游标自动续拉，响应 `limited=true`） |
| `web3.backfill.cursor-cache-enabled` | `WEB3_BACKFILL_CURSOR_CACHE` | true | 游标读是否优先走 Redis（关闭后直读 MySQL；Redis 不可用时也自动降级） |
| `web3.backfill.auto-enabled` | `WEB3_BACKFILL_AUTO_ENABLED` | true | 是否启用定时自动核对（`AutoBackfillScanner`，见 [5.13](#513-定时自动核对autobackfillscanner)） |
| `web3.backfill.auto-interval-ms` | `WEB3_BACKFILL_AUTO_INTERVAL_MS` | 30000 | 自动核对轮询间隔 |
| `web3.backfill.auto-contracts` | `WEB3_BACKFILL_AUTO_CONTRACTS` | 空 | 自动核对的合约清单；留空回退 `web3.websocket.watch-contracts` |
| `web3.backfill.auto-from-block` | `WEB3_BACKFILL_AUTO_FROM_BLOCK` | -1 | 无游标合约的首次起步区块；-1=跳过（先手动补拉建立游标，防定时任务误发全链历史扫描） |
| `web3.websocket.enabled` | `WEB3_WS_ENABLED` | true | 是否建立 WS 连接与订阅 |
| `web3.websocket.url` | — | `wss://mainnet.infura.io/ws/v3/{projectId}` | WS 端点（本地节点用 `ws://127.0.0.1:8545`） |
| `web3.websocket.proxy-host` | `WEB3_PROXY_HOST` | `127.0.0.1` | wss 的 CONNECT 隧道代理主机，留空直连 |
| `web3.websocket.proxy-port` | `WEB3_PROXY_PORT` | `7890` | wss 的 CONNECT 隧道代理端口 |
| `web3.websocket.subscribe-new-heads` | — | true（当前 yml 设为 false） | `ChainEventListener` 是否订阅 `newHeads`（引擎心跳不受此项控制，见 heartbeat-enabled） |
| `web3.websocket.watch-contracts` | `WEB3_WATCH_CONTRACTS` | USDT 合约 | 监听 Transfer 的合约列表，逗号分隔；留空=全部合约 |
| `web3.websocket.heartbeat-enabled` | `WEB3_WS_HEARTBEAT_ENABLED` | true | 是否在引擎自身 WS 连接上启用 newHeads 心跳僵尸判定（见 [5.12](#512-transfer-实时订阅引擎与心跳僵尸判定模块三)） |
| `web3.websocket.heartbeat-timeout-ms` | `WEB3_WS_HEARTBEAT_TIMEOUT_MS` | 90000 | 无 newHeads 推送多久后进入僵尸判定（需大于链的正常出块间隔） |
| `web3.websocket.heartbeat-check-interval-ms` | `WEB3_WS_HEARTBEAT_CHECK_MS` | 15000 | 心跳看门狗轮询周期 |
| `web3.deposit.enabled` | `WEB3_DEPOSIT_ENABLED` | true | 是否启用充值路由与落库（关闭后只写流水表，不产生充值记录） |
| `web3.deposit.deposit-channel` | `WEB3_DEPOSIT_CHANNEL` | `deposit_channel` | 下游账务通知的 Redis 频道 |
| `web3.deposit.hot-wallets` | — | 空（示例注释一个地址） | 配置中心热钱包：key=地址，value=币种符号（留空=不限合约）；与 `deposit_wallet` 表取并集，同地址以 DB 为准 |
| `web3.deposit.wallet-cache-refresh-ms` | `WEB3_DEPOSIT_WALLET_TTL_MS` | 30000 | 充值地址缓存回源间隔（路由按内存索引匹配，避免每事件一次 SELECT） |
| `web3.deposit.confirm-threshold` | `WEB3_DEPOSIT_CONFIRM_THRESHOLD` | 12 | 确认阈值（区块数），随消息下发供下游判断最终确定性；0=不设置 |
| `web3.deposit.consumer.platform-liability-account-id` | `WEB3_PLATFORM_LIABILITY_ACCOUNT_ID` | 0（yml 本地为 900101） | 消费者记账用的平台代收负债账户 ID；生产必须覆盖 |
| `web3.deposit.consumer.user-account-type` | `WEB3_DEPOSIT_USER_ACCOUNT_TYPE` | SPOT | 充值入账的用户账户类型 |
| `web3.outbox.enabled` | `WEB3_OUTBOX_ENABLED` | true | 是否启用 Outbox 定时投递器 |
| `web3.outbox.transport` | `WEB3_OUTBOX_TRANSPORT` | redis | 投递通道：`redis`（默认）/`kafka`；为空或未知值会导致缺 `OutboxPublisher` 启动失败 |
| `web3.outbox.dispatch-interval-ms` | `WEB3_OUTBOX_DISPATCH_INTERVAL_MS` | 1000 | 投递轮询间隔（ms） |
| `web3.outbox.batch-size` | `WEB3_OUTBOX_BATCH_SIZE` | 200 | 单轮扫描条数（`LIMIT ? FOR UPDATE SKIP LOCKED`） |
| `web3.outbox.max-retries` | `WEB3_OUTBOX_MAX_RETRIES` | 8 | 最大重试次数，达到后置 `FAILED` |
| `web3.outbox.retry-base-seconds` | `WEB3_OUTBOX_RETRY_BASE_SECONDS` | 5 | 首次失败等待秒数，之后翻倍 |
| `web3.outbox.retry-max-seconds` | `WEB3_OUTBOX_RETRY_MAX_SECONDS` | 300 | 退避封顶秒数 |
| `web3.outbox.kafka.topic` | `WEB3_OUTBOX_KAFKA_TOPIC` | deposit-outbox | Kafka 投递 topic |
| `web3.outbox.kafka.partitions/replicas` | `WEB3_OUTBOX_KAFKA_PARTITIONS` / `WEB3_OUTBOX_KAFKA_REPLICAS` | 1/1 | topic 分区/副本（本地单节点） |
| `web3.outbox.kafka.send-timeout-seconds` | `WEB3_OUTBOX_KAFKA_SEND_TIMEOUT_SECONDS` | 5 | 等待 broker ack 的超时（秒） |
| `spring.kafka.bootstrap-servers` | `KAFKA_BOOTSTRAP_SERVERS` | localhost:9092 | Kafka 地址 |
| `spring.kafka.consumer.group-id` | `KAFKA_CONSUMER_GROUP` | web3-outbox | 消费组 |
| `spring.kafka.consumer.enable-auto-commit` | — | false | 手动 ack 的前提 |
| `spring.kafka.listener.ack-mode` | — | manual_immediate | `ack.acknowledge()` 后立即提交 offset |
| `spring.kafka.producer.acks` | — | all | 等待所有 ISR 确认 |
| `resilience4j.retry/circuitbreaker.instances.rpc` | — | 3 次 / 500ms，窗口 20、阈值 50%、开路 30s | 链上查询容错 |
| `resilience4j.retry/circuitbreaker.instances.rpc-segment` | — | 5 次 / 指数退避 ×2 + 抖动 0.5，熔断同上 | 单段 `eth_getLogs` 容错 |
| `resilience4j.ratelimiter.instances.rpc-segment` | — | 5 次/秒，等待上限 5s | 主动平滑 RPC 吞吐，避免 Infura 429 |
| `security.jwt.enabled` | `API_JWT_ENABLED` | false | 是否给 `/api/chain/**` 与 `/api/ledger/**` 挂 JWT 鉴权拦截器（见 [5.14](#514-对外-api-安全jwt-鉴权--入口令牌桶第-2-周打底)） |
| `security.jwt.secret` | `API_JWT_SECRET` | 空 | Base64 HS256 密钥（原始字节 ≥32B），enabled=true 时必填；生产走环境变量 |
| `security.jwt.ttl-seconds` | `API_JWT_TTL` | 600 | 签发 JWT 有效期（秒），内部服务间建议 5-15 分钟短时效 |
| `security.jwt.clock-skew-seconds` | `API_JWT_SKEW` | 30 | 校验允许的时钟偏差（秒），多机部署防轻微 clock skew 误杀 |
| `security.jwt.issuer-access-key` | `API_JWT_ISSUER_KEY` | `local-dev-issuer` | 签发接口 `POST /api/auth/token` 的访问口令（需头 `X-Issuer-Key` 一致）；置空=关闭签发接口(503)，生产必须覆盖或置空 |
| `security.rate-limit.enabled` | `API_RATE_LIMIT_ENABLED` | false | 是否给日志/区块查询入口挂限流拦截器 |
| `security.rate-limit.mode` | `API_RATE_LIMIT_MODE` | LOCAL | 限流模式：LOCAL=进程内存桶（单实例口径）；DISTRIBUTED=Redisson 分布式桶（全集群合计口径，多实例部署用） |
| `security.rate-limit.queue-policy` | `API_RATE_LIMIT_QUEUE_POLICY` | FAST_FAIL | 洪峰策略：FAST_FAIL=抢不到立即 429；BOUNDED_QUEUE=有界排队（最多 queue-capacity 人、每队最长 timeout-ms） |
| `security.rate-limit.permits-per-second` | `API_RATE_LIMIT_QPS` | 5 | ① 全局入口桶填充速率（许可/秒，DISTRIBUTED 为全集群口径）；0/负=关闭此闸门 |
| `security.rate-limit.timeout-ms` | `API_RATE_LIMIT_TIMEOUT_MS` | 0 | 等令牌/许可超时（ms）：0=立即 429；>0=最多阻塞排队该时长（BOUNDED_QUEUE 下必填且 >0） |
| `security.rate-limit.max-concurrent` | `API_RATE_LIMIT_MAX_CONCURRENT` | 20 | ④ 并发槽位上限（同时在处理数），与下游容量对齐；0/负=关闭；DISTRIBUTED 为全集群口径 |
| `security.rate-limit.queue-capacity` | `API_RATE_LIMIT_QUEUE_CAPACITY` | 50 | 排队区容量（BOUNDED_QUEUE 生效）：队满即 429，防洪峰无限排队耗尽线程内存 |
| `security.rate-limit.concurrency-lease-ms` | `API_RATE_LIMIT_CONCURRENCY_LEASE_MS` | 60000 | 并发许可租期（ms，仅 DISTRIBUTED）：实例崩溃未归还时到期自动释放，防许可泄漏 |
| `security.rate-limit.per-user-enabled` | `API_RATE_LIMIT_PER_USER_ENABLED` | false | ② 每用户速率闸门开关（key 优先 JWT sub，无 JWT 回退 IP） |
| `security.rate-limit.user-permits-per-second` | `API_RATE_LIMIT_USER_QPS` | 2 | 每用户速率（许可/秒），per-user-enabled=true 时生效 |
| `security.rate-limit.quota-enabled` | `API_RATE_LIMIT_QUOTA_ENABLED` | false | ③ 每用户每日总量配额闸门开关（与速率无关的累计上限） |
| `security.rate-limit.user-daily-quota` | `API_RATE_LIMIT_USER_DAILY_QUOTA` | 1000 | 每用户每日总量上限（次/天），quota-enabled=true 时生效；0/负=不限 |
| `management.endpoints.web.exposure.include` | — | `health,info,prometheus,metrics` | Actuator 暴露端点 |
| `xxl.job.enabled` | `XXL_JOB_ENABLED` | false | 是否启用 XXL-Job 执行器 |
| `xxl.job.admin.addresses` | `XXL_JOB_ADMIN_ADDRESSES` | `http://localhost:8088/xxl-job-admin` | 调度中心地址 |
| `xxl.job.accessToken` | `XXL_JOB_ACCESS_TOKEN` | 空 | 调度中心通信令牌 |
| `xxl.job.executor.appname/port/logpath` | — | `web3-backend` / `9999` / `./logs/xxl-job` | 执行器信息 |
| `logging.level.com.ray.web3` | — | debug | 业务日志级别（含 MyBatis SQL） |

---

## 八、常见问题

**Q：启动报 `java.net.ConnectException: Failed to connect to WebSocket`？**
A：wss 需要走代理但没配置。底层 Java-WebSocket 不认系统代理与 JVM 代理参数，必须配 `web3.websocket.proxy-host/proxy-port`（本项目已用 `ProxyTunnel` 建 CONNECT 隧道）。若直连可达（海外服务器）则留空即可。

**Q：启动即崩，`NoClassDefFoundError: com/fasterxml/jackson/annotation/JsonSerializeAs`？**
A：web3j 6 依赖 Jackson 3，而 Jackson 3 databind 需要 `jackson-annotations ≥ 2.21`（`JsonSerializeAs` 在 2.18~2.19 被移除）。Spring Boot 3.5.x 的 BOM 把它压到 2.19.2 就会报这个错——升到 Boot 4.1.x（BOM 给 2.21）即消解，这也是本项目 Boot 与 web3j 必须同升的原因。

**Q：`/api/chain/logs/transfer/...` 返回 502，日志里是 `query returned more than 10000 results`？**
A：已不再需要手工调小跨度——`EventLogServiceImpl` 会解析节点建议区间并自动缩小跨度续拉。若仍然 502，先确认日志里反复出现的“命中节点上限，跨度 … → … 后续拉”最细分到多少块：
一旦跨度已缩到 `MIN_CHUNK_SPAN`（16 块）护栏仍被拒，就不再重试而直接抛出（避免无限递归），说明单块日志量就超限，应拉窄过滤条件（加 address/topic）或缩小请求区间；
非上限类错误（`header not found` 等）不进入自适应分支，按 `rpc-segment` 重试/熔断排查。

**Q：补拉接口反复调用会重复入账吗？**
A：不会。事件写入用 `INSERT IGNORE` + 唯一键 `(chain_id, transaction_hash, log_index)`，重放时 `savedCount=0`；
同时游标由 `upsertCursor` 的 `GREATEST` 保护不会回退。验证方式：把 `latest_scanned_block` 手动调回区间内重跑同一区间，
`transferCount` 不变、`savedCount=0`、`SELECT COUNT(*)` 与重复组数均不变。

**Q：补拉报“合约 … 的补拉任务正在执行中”？**
A：同一 `(chainId, contract)` 的补拉由 Redisson `tryLock` 互斥（不排队、直接失败），避免两个任务重复消耗 RPC 配额。等上一轮结束重试即可。

**Q：补拉报“历史补拉服务未启用（web3.backfill.enabled=false）”？**
A：`web3.backfill.enabled=false` 时服务 Bean 不加载，Controller 用 `ObjectProvider` 延迟取用并抛此错（不影响应用启动），置 `true` 后重启。

**Q：几千上万块的大区间一次跑不完怎么办？**
A：把 `WEB3_BACKFILL_MAX_BLOCKS` 设为正数（如 10000）限幅，单次只推进到上限并在响应里返回 `limited=true`、`cursorAfter=…`，
下次用同一 `fromBlock` 重新调用会从游标自动接着跑，无需人工记位。

**Q：充值会重复入账吗？下游会不会收到两条同样消息？**
A：入账不会重复，通知可能重复。`deposit_record` 唯一键 + `INSERT IGNORE` 保证重放/重叠只落一条；
新增行在同一事务写 `outbox_message`，投递器是“至少一次”（发成功但改状态前宕机 = 重发），
消费端 `consumer_biz.biz_no` 主键和账本 `uk_biz(DEPOSIT, deposit_no)` 兜底，重复消息直接 ack 或返回原分录。
验证：重跑同一补拉区间 `inserted=0` 且不新增 outbox；重复消费日志出现 `[consumer] 幂等命中，跳过`。

**Q：Redis/Kafka 挂了会不会丢充值？**
A：不会丢。`deposit_record` 与 `outbox_message` 同事务落库，投递器发送失败只累计 `retry_count` 并按指数退避，
恢复后自动续投；`notify_status` 只是投递结果观测字段。投递器停掉时业务照常落库，消息留在 outbox 等恢复。

**Q：热钱包地址加了却不生成充值记录？**
A：先看路由索引里有没有它：`curl http://localhost:8080/api/chain/deposit/wallets`（或先调 `POST /deposit/wallets/refresh`）。
常见原因是地址写了大写、`status=0`，或配了 `contract` 但事件来自另一个代币（串账隔离是有意行为）。
配置中心 `web3.deposit.hot-wallets` 与 DB 同地址时以 DB 为准，库里停用不会被配置文件“兜底复活”。

**Q：为什么全部充值都是 `PENDING_CONFIRM`？**
A：本期只负责“发现即入账”，确认推进（`CREDITED`）属于确认任务的范围，`confirm-threshold` 已随消息下发供下游自行判断；
链重组则置 `INVALID`（需额外的回退机制，见“规划中”）。

**Q：为什么有的接口接受 `0X...` 地址、有的却报参数非法？**
A：设两口径（见 [5.11](#511-重复口径收拢patternconsts--chainparams--chainqueryutils)）。日志/补拉类接口的合约地址会原样拼进 `eth_getLogs` 发给节点，
所以只收严格 `^0x`；充值地址配置（`POST /api/chain/deposit/wallets` 与 `web3.deposit.hot-wallets`）会先归一小写再入库/匹配，
因此 `0X` 前缀也接受。大写十六进制字母（EIP-55 校验和地址）两边都能识别。

**Q：配置好 Infura URL 后接口/扫描超时，但浏览器/curl 能访问？**
A：本机开了系统代理（如 Clash `127.0.0.1:7890`），OkHttp 不读系统代理。设置 `WEB3_PROXY_HOST` / `WEB3_PROXY_PORT` 让 web3j 经代理访问。生产海外服务器通常直连即可。

**Q：Redisson 启动报 AUTH 错误？**
A：本地 Redis 无密码时，`application.yml` 不要写 `password` 行（即便空串），否则 Redisson 仍会发送 AUTH 导致连接失败。

**Q：`chain-id` 和扫描的链不一致？**
A：`web3.infura.chain-id` 必须与 `http-url`、`web3.websocket.url` 指向同一网络（主网 `1`，Sepolia `11155111`）。

**Q：实时订阅看着连着，但好久没有新事件进来？**
A：可能是“连接活着但节点不推数据”的僵尸态。引擎的 newHeads 心跳会自动处理：超时未出块时先用 HTTP 通道复核链高，
链确实在前进才判僵尸重建重连；链本身空闲（如本地 Anvil 按需出块）只重置计时不重连。排查时看日志
`[heartbeat]`前缀；需关闭该机制置 `WEB3_WS_HEARTBEAT_ENABLED=false`。

**Q：定时自动核对对新合约一声不吹地跳过了？**
A：设计如此。无游标的合约默认不自动从创世块开扫（`auto-from-block=-1`），日志会告警提示先手动补拉建立游标；
想直接接管就把 `WEB3_BACKFILL_AUTO_FROM_BLOCK` 设为该代币部署块号（或 0）。

**Q：启动报找不到 `OutboxPublisher` Bean？**
A：`web3.outbox.transport` 只接受 `redis` 或 `kafka`。属性缺失时默认 Redis；写成空串或其它值会导致
`RedisOutboxPublisher`（`havingValue=redis, matchIfMissing=true`）和 `KafkaOutboxPublisher`（`havingValue=kafka`）都不匹配。

**Q：Kafka 消费者一直重投 / 没有账本入账？**
A：看 `[consumer] 充值入账失败，不 ack 等待重投` 的异常。常见原因：`web3.deposit.consumer.platform-liability-account-id`
未配置或账户不存在；用户账户不存在（payload 的 `userId/currency` 与 `account` 表不匹配）；HOT 钱包没有 `userId`，不能直接入用户账本。
修好后重启应用或等待 rebalance 重投；账本按 `depositNo` 幂等，不会重复加钱。

**Q：Kafka 容器报 `advertised.listeners cannot use the nonroutable meta-address 0.0.0.0`？**
A：KRaft 合并模式下 `KAFKA_ADVERTISED_LISTENERS` 必须同时声明 `CONTROLLER://...`（本项目的 `docker-compose.yml` 已包含），
且单节点内部 topic 副本数必须为 1。

**Q：`docker compose ps` 一直显示 `health: starting`？**
A：健康检查每次都会起一个 `kafka-topics.sh` JVM，5s 容易超时；compose 已把 `timeout` 调到 15s，等 20~30s 再看。
