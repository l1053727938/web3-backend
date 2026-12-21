# Day 5-6：INIT 锚点与分片并发（含 Reorg 回滚演练）

> 对应 18 周计划第 5 周 Day 5-6
> 目标：INIT 提币能被链上真相接管；对账按 user_id 分片并发；已入库充值能被重组回滚
> 产出：状态转换表 + 并发骨架 + Reorg 演练记录

---

## 零、这些能力解决什么问题

三个能力看似无关（INIT 接管、分片并发、重组回滚），其实解决的是同一类问题：
**链上事实与本地状态不一致时，系统怎么安全地收敛。**

### 0.1 场景一：提币卡在 INIT，不知道该不该退钱

```
10:00:00  用户申请提币 100 USDT，资金已冻结，withdraw_record 落库 status=INIT
10:00:01  签名完成，调用 eth_sendRawTransaction
10:00:02  网络超时 / 应用重启 → 没拿到 txHash，也没有回执
```

此时系统不知道：钱已经发出去了（用户会到账），还是根本没发出去（用户没到账）。

原来的代码只扫 `BROADCAST`，INIT 没有任何任务接管，资金会一直冻结，只能人工上链查。
两种“顺手处理”都会造成资损：

- **直接判失败并解冻**：万一交易其实上链了，用户链上收到 100、平台又退 100 → 双花；
- **直接补发一笔**：两笔都上链，用户收到 200。

本日实现的三态判定：

| 查到什么 | 结论 | 钱怎么处理 |
|---|---|---|
| 本笔交易在链上且成功 | SUCCESS | 不解冻，落终态 |
| 本笔交易在链上但执行失败 | FAILED | 解冻退款 |
| 同 nonce 被另一笔交易占用 | FAILED（被顶替） | 解冻退款 |
| 查不到，但 nonce 仍被占着 | PENDING | 保持 INIT，下一轮再查 |
| 查不到，nonce 仍空闲 | PENDING | 保持 INIT |

核心：**只有“可证明失败”才动钱**；回拨 nonce 也不自动做——回拨错位置会覆盖在途交易，
比卡单更危险。

### 0.2 场景二：对账把主库打挂

日终对账要关联链上流水、`deposit_record`、`ledger_entry/posting`、`account`，
一天几十万到几百万条。单线程全表扫的结果是：

- 一条大 SQL 占满主库 CPU/IO；
- 线上充值、提现、下单全部变慢；
- 对账跑两小时，主库抖动两小时。

分片并发把压力钳住：

- 按 `user_id` 哈希分 8 片，同一用户固定同一片；
- 每片独立线程池 core=2，一片卡住不拖累其他片；
- 所有分片共享 **50 QPS 令牌桶**，总量封顶；
- 计划中查询走只读从库，主库不参与。

本质：**对账是批处理，不能和在线业务抢同一个数据库。**

> 分片 + 限流 + 只读从库均已接入：对账读走 `reconcileDataSource`（生产指向从库），
> 写差异表仍在业务库（见 2.3）。

### 0.3 场景三：链重组把已入账的充值抹掉

```
10:00  用户充值 100 USDT，够确认数，deposit_record=CREDITED，账本给用户 +100
10:05  链发生浅块重组，那个块被丢弃，交易消失
```

结果：用户账上多了 100，可以交易/提现；链上平台其实没收到这笔钱，平台凭空多一笔负债。

实时链路虽然有 `isRemoved()`，但它只能丢弃**新到的**撤销日志，
对“昨天已经入库、已经入账”的记录没有任何回退能力——本日补的正是后者。

回滚机制：

```
扫描最近 N 块内 CREDITED 的充值
  → 查交易回执：回执没了 / 对应 logIndex 没了 → 判定被重组
  → 先写冲正分录（原分录不动）
  → 再把 deposit_record 置 INVALID
```

顺序不能反：先置 INVALID 再冲正，一旦冲正失败就再也扫描不到，账永远更正不了。

对账侧配合：**重组差异归“在途”，不归“短款”。** 账上 100、链上 0 看起来是长款，
但它会随冲正自动收敛；若按长短款触发熔断，平台可能直接停提币。

### 0.4 三条线共同的判断原则

1. **不确定不动钱**：INIT 看不出来就保持 INIT，重组没确认就不动账；
2. **可证明才落终态**：receipt、同 nonce 占用这类硬证据才转 SUCCESS/FAILED；
3. **原事实只增不改**：冲正是新分录，差异落 `reconcile_diff`，不改历史账；
4. **自动只做能判定的部分**，剩下的留给人工，而不是猜。

一句话：**链上系统最怕的不是状态不一致，而是在不确定的时候自作聪明地改钱。**

---

## 一、INIT 三态判定

### 1.1 背景

`WithdrawStatusTracker` 只扫 `BROADCAST`，`INIT` 从第 3 周起从未被接管：

```
INIT（已落库，广播结果不确定）
  ├─ 网络超时：可能已进内存池，也可能没发出去
  ├─ 广播成功但回填 txHash 前宕机
  └─ 一直停在 INIT，永远没有下一步
```

现在由 `WithdrawInitRecoveryService` 按“扫链真相”接管。

### 1.2 状态转换表（本日核心产出）

| # | 链上事实 | 判定 | 处置 | 回拨 nonce | 是否解冻 |
|---|---|---|---|---|---|
| 1 | 本地 txHash 有 receipt，`status=0x1` | **SUCCESS** | `markInitSuccess` | 否 | 否 |
| 2 | 本地 txHash 有 receipt，`status=0x0` | **FAILED** | `markInitFailed` | 否 | 是（refund scanner） |
| 3 | 本地有 hash，链上同 `(from,nonce)` 是**另一笔**交易 | **FAILED（被顶替）** | `markInitFailed`，记录占用 hash | **否（红线）** | 是 |
| 4 | 本地无 hash，链上同 nonce 有交易 | **PENDING** | `touchInit` | 否 | 否 |
| 5 | nonce 已消耗但扫不到交易 | **PENDING** | `touchInit` | 否 | 否 |
| 6 | 池内未见、nonce 仍空闲 | **PENDING** | `touchInit` | 否 | 否 |

**为什么第 4 行不判失败**：本地没有 hash，无法证明链上那笔不是“广播成功但回填失败”的本笔；
判失败会触发解冻，形成重复退款。宁可保持 INIT 等人工确认。

### 1.3 取数顺序

```
1. 本地有 txHash → eth_getTransactionReceipt
     有 receipt → 已上链，status 决定成功/失败
2. 没有 receipt / 没有 hash
     → 回扫最近 N 个区块（eth_getBlockByNumber fullTx=true）
       按 (from, nonce) 找占用交易
3. eth_getTransactionCount(from, PENDING)
     区分“nonce 仍空闲”和“已消耗但看不到交易”
```

配置（`web3.withdraw.*`）：

```yaml
init-recovery-enabled: true
init-recovery-interval-ms: 60000
init-recovery-batch-size: 20
init-recovery-lookback-blocks: 100
```

### 1.4 红线

**自动任务永不回拨 nonce。** 回拨只能人工做，且只能回拨到“确认无人使用”的位置；
回拨错位会覆盖在途交易，比卡单更危险。

判定逻辑落在纯函数 `InitRecoveryPolicy`，RPC 取数在 Service，便于单测锁死分支。

---

## 二、分片并发（对账）

### 2.1 骨架

```
ReconcileService.run(date)
   │
   ├─ 取充值记录 / 账本聚合 / 链上孤儿（同一窗口）
   │
   ├─ ReconcileShardExecutor
   │     ├─ shard = floorMod(userId.hashCode(), 8)     ← N=8
   │     ├─ 每个 shard 独立线程池 core=2                ← 16 线程上限
   │     └─ 全局 Guava RateLimiter 50 QPS               ← 所有 shard 共享
   │
   ├─ CompletableFuture 并发分类（纯计算，不写库）
   │
   └─ 主线程统一 DELETE + INSERT reconcile_diff
```

配置：

```yaml
web3:
  reconcile:
    shards: 8
    shard-threads: 2
    qps: 50
```

### 2.2 为什么这样分

- **按 user_id 分片**：同一用户永远落在同一片，天然避免同一用户的记录被两个线程同时处理；
- **每片独立线程池**：某一片阻塞不影响其他片；
- **全局限流**：50 QPS 是对从库的总压力上限，不是每片 50；
- **分类与落库分离**：并发只做纯计算，`reconcile_diff` 由主线程顺序重建，避免并发写同一张表。

### 2.3 只读从库（已完成）

计划要求“数据源指向只读从库”。对账读查询现在走独立的 `reconcileDataSource`，
写差异表仍在业务池：

| 数据源 | Bean | 绑定的 Mapper | 用途 |
|---|---|---|---|
| 业务池（`@Primary`） | `dataSource` | `com.ray.web3.mapper.*`（含 `ReconcileDiffMapper`） | 在线业务 + 写 `reconcile_diff` |
| 账本池 | `ledgerDataSource` | `com.ray.web3.ledger.mapper.*` | 记账 |
| 对账只读池 | `reconcileDataSource` | `com.ray.web3.reconcile.mapper.*`（`ReconcileQueryMapper`） | 对账取数（生产指向从库） |

配置（`application.yml`，默认回退到业务库，生产用环境变量切从库）：

```yaml
spring:
  datasource:
    reconcile:
      jdbc-url: jdbc:mysql://${MYSQL_RECONCILE_HOST:${MYSQL_HOST:localhost}}:${MYSQL_RECONCILE_PORT:${MYSQL_PORT:3306}}/${MYSQL_RECONCILE_DATABASE:${MYSQL_DATABASE:web3_backend}}?...
      username: ${MYSQL_RECONCILE_USERNAME:${MYSQL_USERNAME:root}}
      password: ${MYSQL_RECONCILE_PASSWORD:${MYSQL_PASSWORD:123456}}
      read-only: ${MYSQL_RECONCILE_READ_ONLY:true}
      maximum-pool-size: ${RECONCILE_POOL_MAX_SIZE:4}
      minimum-idle: ${RECONCILE_POOL_MIN_IDLE:1}
```

实现要点：

1. `config/ReconcileDataSourceConfig` 用
   `@MapperScan(basePackages = "com.ray.web3.reconcile.mapper",
   sqlSessionFactoryRef = "reconcileSqlSessionFactory")` 把读 Mapper 绑到独立工厂；
   工厂复用 `MybatisFactorySupport.build(...)`，与业务池/账本池行为一致。
2. `ReconcileQueryMapper` 从 `com.ray.web3.mapper` 迁到 `com.ray.web3.reconcile.mapper`；
   `ReconcileDiffMapper` 留在业务池——它要写差异表，不能指向只读连接。
3. **只读双保险**：`read-only=true` 让 Hikari 对连接调用 `setReadOnly(true)`，
   MySQL Connector/J 默认下发 `SET SESSION TRANSACTION READ ONLY`，误写会被数据库拒绝；
   生产从库账号仍应只授 SELECT 权限。
4. **事务边界**：`run()` 不再整轮包 `@Transactional`。读阶段三条查询自动提交，查询连接
   随 SqlSession 归还；只有 `deleteByDate + insertBatch` 这一小段通过 Spring Boot 自动配置的
   业务 `TransactionTemplate` 开事务，保持“先删后插”的原子性。整轮对账（含分片 join、
   链上 decimals RPC）不会长时间占住业务/从库连接。
5. **从库延迟**：对账按 T+1 跑的是已关闭窗口，仍需保证窗口结束时间早于“从库已追平”的
   时间点；生产应监控 `Seconds_Behind_Master`，必要时把 cron 推后。
6. **只读的边界**：`read-only=true` 依赖 MySQL ≥5.6.5 与 Connector/J 默认的
   `readOnlyPropagatesToServer=true`；若代理不支持该会话语句，真正兜底的是“从库账号只有
   SELECT 权限”。H2 的 `setReadOnly` 是空操作，单测只验证数据源路由。

验证：

- 单测 `ReconcileDataSourceConfigTest`：两个 H2 库，数据只放 replica，
  用 `reconcileSqlSessionFactory` 构建的 Mapper 能查到，业务库为空；
- 手工：把 `spring.datasource.reconcile.jdbc-url` 指向错误端口，触发
  `POST /api/reconcile/run`，预期对账读失败、其他业务接口不受影响。

---

## 三、Reorg 回滚

### 3.1 两条路径必须区分

| 路径 | 现状 | 本日补的是什么 |
|---|---|---|
| 实时链路 `isRemoved()` | 已有：撤销日志直接丢弃，不写库 | —— |
| **已入库行回退** | **原本没有** | `DepositReorgService` + `DepositReorgScanner` |

实时链路只能阻止“新到的撤销日志”，挡不住“昨天已入账、今天被重组掉”的行。

### 3.2 机制

```
DepositReorgScanner（默认关闭，reorg-enabled=true 时启用）
   │
   ├─ 取最近 N 块内 status=CREDITED 的充值
   ├─ 按 txHash 查 receipt：
   │     receipt 为空            → 日志已消失
   │     receipt 存在但无该 logIndex → 日志被重组
   ├─ markReorged(depositNo)
   │     ① 先写冲正分录（REVERSE，原分录不动）
   │     ② 再把 deposit_record 置 INVALID
   └─ RPC 异常 → 跳过本轮，不判重组（宁可晚回滚，不可误回滚）
```

顺序不能反：先冲正再置 INVALID。冲正失败时状态保留 CREDITED，下一轮还能重试；
若先置 INVALID，冲正失败就再也不会被扫描到。

### 3.3 演练记录（2026-11-24）

**环境**：Anvil（本地链，head=0）+ MySQL + 应用（`deposit.reorg-enabled=true`，扫描间隔 10s）。

> 说明：本轮没有部署 ERC-20 合约，无法走真实的链上 Transfer → 充值链路。
> 采用“已确认充值 + 链上查不到 receipt（伪造 txHash）”的方式模拟“交易被重组掉”，
> 对 scanner 而言与真实重组等价：receipt 不存在 → 判定日志消失。

**构造**：

- `REORG-1`：status=CREDITED、block=50、txHash 不存在于链上、账本已入账 0.5 USDT；
- `REORG-2`：status=INVALID、账本已入账 0.5、**未冲正**（用于验证对账归类）；
- `PREC-20261124-1`：之前的精度差样例（伪造 txHash），会被同一轮扫描一并回滚，属预期副作用。

**结果 ①：已确认充值被回滚 → INVALID + 冲正**

```sql
SELECT deposit_no,status,block_number FROM deposit_record WHERE deposit_no='REORG-1';
-- REORG-1 | INVALID | 50

SELECT biz_no,biz_type,entry_no,reverse_of FROM ledger_entry
WHERE biz_no='REORG-1' OR reverse_of=31;
-- REORG-1          | DEPOSIT | LE20261124215806823000000 | NULL
-- REV:LE2026112... | REVERSE | LE20261124215831323000006 | 31
```

**结果 ②：对账归“重组回滚/在途”，不是短款**

```sql
SELECT biz_no,diff_type,report_group,direction,delta
FROM reconcile_diff WHERE report_date='2026-11-24';
-- REORG-2 | REORG | IN_TRANSIT | NULL | +0.500000000000000000
```

注意：`delta` 是正的（账上比链上多），如果按长短款口径会被判“长款”；
但 `report_group=IN_TRANSIT`、`direction=NULL`，**不进入长短款报表，不触发熔断**。

**结果 ③：下一轮对账自动收敛**

`REORG-1` 已冲正，重新对账时不再出现在 `reconcile_diff`：

```
POST /api/reconcile/run?date=2026-11-24
→ total=1（只剩未冲正的 REORG-2）
```

**结果 ④：两条路径区分**

- 实时链路：`isRemoved()` 仍然只负责丢弃新到的撤销日志，不碰库；
- 本次新增：scanner 负责“已入库行”的回滚，补上了原来的缺口。

### 3.4 完整 Anvil 合约级演练（未执行，步骤留存）

本轮缺少合约部署链路，以下是完整演练步骤，部署好 MTK 后按此执行：

```bash
# 0) 启动 Anvil，部署 MTK 到 0x5FbDB...（默认账号 0 的第一笔交易）
anvil --port 8545
forge create ... --rpc-url http://127.0.0.1:8545 \
  --private-key 0xac0974...ff80

# 1) 记录快照，制造一笔充值
SNAP=$(cast rpc evm_snapshot --rpc-url http://127.0.0.1:8545)
cast send 0x5FbDB... "transfer(address,uint256)" <用户地址> 1000000 \
  --rpc-url http://127.0.0.1:8545 --private-key 0xac0974...ff80
cast rpc evm_mine --rpc-url http://127.0.0.1:8545

# 2) 触发补拉/实时链路，确认 deposit_record=CREDITED 且账本已入账
curl -X POST "http://127.0.0.1:8080/api/chain/logs/transfer/backfill/0x5FbDB..." ...

# 3) 回到快照（交易消失 = 浅块重组）
cast rpc evm_revert $SNAP --rpc-url http://127.0.0.1:8545

# 4) 等 reorg scanner（默认 60s）→ 校验：INVALID + 冲正 + 对账归在途
```

新版 Anvil 支持 `anvil_reorg`，可直接指定重组深度；旧版用 `evm_snapshot/evm_revert`。
两种方式验证的四件事与本轮模拟一致。

---

## 四、代码位置

| 文件 | 职责 |
|---|---|
| `withdraw/InitRecoveryPolicy` | INIT 三态纯函数判定 |
| `service/WithdrawInitRecoveryService` + `impl` | 取链上事实、回填状态 |
| `scanner/WithdrawInitRecoveryScanner` | INIT 周期接管（默认 60s） |
| `mapper/WithdrawRecordMapper` | `markInitSuccess/markInitFailed/touchInit` |
| `service/DepositReorgService` + `impl` | 回滚：冲正 + INVALID |
| `scanner/DepositReorgScanner` | 最近窗口重组检测（默认关闭） |
| `mapper/DepositRecordMapper` | `selectByDepositNo/selectCreditedSince/markInvalid` |
| `service/impl/ReconcileShardExecutor` | 8 分片 × core2 + 50 QPS |
| `service/impl/ReconcileServiceImpl` | 分类并发化，落库保持单线程 |
| `config/ReconcileDataSourceConfig` | 对账只读池 + `reconcileSqlSessionFactory` |
| `reconcile/mapper/ReconcileQueryMapper` | 对账取数（只读从库） |

---

## 五、测试

| 测试 | 用例数 | 覆盖 |
|---|---|---|
| `InitRecoveryPolicyTest` | 6 | 上链成功/失败、被顶替、无 hash 占用、nonce 消耗、池内未见 |
| `DepositReorgServiceImplTest` | 3 | 先冲正再 INVALID、无分录仍回滚、终态不处理 |
| `ReconcileServiceImplTest` | 2 | 分片并发下六类分类与净差不变、重跑幂等 |
| `ReconcileDataSourceConfigTest` | 2 | 读 Mapper 绑定 reconcile 数据源；Spring 容器下 `@MapperScan`/只读属性绑定 |

全部通过。

---

## 六、遗留

1. **INIT 自动接管未做真实链上演练**：逻辑与单测完成，需在 Anvil/测试网造一笔广播超时验证；
2. **Reorg 完整合约级演练未执行**：本轮用伪造 txHash 模拟 receipt 消失，scanner 侧等价；
3. **毒消息 DLQ**（上一日遗留）：消费端仍是无限重试，会阻塞分区；
4. **差异处置闭环**：`reconcile_diff.status` 目前只有 OPEN，补记/冲正/核销的动作未接。

---

## 七、附：提币冻结链路（第 5 周补）

### 7.1 背景

在补这条链路之前，`submitWithdraw` 只做 Gas 估算、Nonce、落 `INIT`、签名广播，
参数没有 `userId`，也不调用账本——**不会冻结任何用户资产**。所以本文 0.1 的
“资金已冻结”只是完整 CEX 提币编排的假设前提。现在把账本侧补齐。

### 7.2 完整流程

```text
POST /api/chain/withdraw/erc20/apply
  │  userId / tokenContract / recipient / rawValue / currency
  ▼
WithdrawApplyService
  1) 校验收款账户、币种白名单、平台负债账户币种
  2) prepareWithdraw：Gas 估算 → 分配 Nonce → 落 INIT
  3) ledger.freeze(withdrawNo)：AVAILABLE → FROZEN
  4) broadcastPrepared：签名 + 广播
       ├─ 成功       → BROADCAST → 追踪确认 → SUCCESS
       ├─ 节点拒绝   → FAILED   → 退款扫描器解冻
       └─ 网络不确定 → 保持 INIT → INIT 接管按链上事实判定
```

关键顺序：**先落 INIT、再冻结、最后广播**。冻结失败会 `abortPrepared`（标记 FAILED +
回拨 Nonce）且绝不广播；这样不会出现“链上已转出、账本没扣钱”，也不会出现
“有冻结、无提币记录”的孤儿资金。

### 7.3 账本分录

| 业务类型 | biz_no | 用户侧 | 平台侧 | 触发 |
|---|---|---|---|---|
| `FREEZE` | `withdrawNo` | AVAILABLE DEBIT | FROZEN CREDIT（同账户） | 申请冻结 |
| `WITHDRAW` | `withdrawNo` | FROZEN DEBIT | AVAILABLE CREDIT（代收负债） | SUCCESS 结算 |
| `UNFREEZE` | `withdrawNo_REFUND` | FROZEN DEBIT | AVAILABLE CREDIT（同账户） | FAILED / REPLACED 解冻 |

结算与解冻都从原 `(FREEZE, withdrawNo)` 分录反查账户/金额/币种，避免提币表与账本
两处口径不一致；幂等键分别是 `(WITHDRAW, withdrawNo)` 与
`(UNFREEZE, withdrawNo_REFUND)`。

### 7.4 状态与扫描器

| 状态 | 资金动作 | 驱动 |
|---|---|---|
| `INIT` | 已冻结，等待链上事实 | `WithdrawInitRecoveryScanner`（默认 60s） |
| `BROADCAST` | 已冻结，等待确认 | `WithdrawStatusTracker`（默认 60s，`@Scheduled` 已恢复） |
| `SUCCESS` | 扣减冻结、恢复平台负债 | `WithdrawSettlementScanner`（`settle_status` NONE→SETTLED） |
| `FAILED` / `REPLACED` | 解冻回可用 | `WithdrawRefundScanner`（`refund_status` NONE→REFUNDED） |

- 结算/解冻都是“先调账本、成功后才回写状态”，账本失败下轮重试；
- 账本调用前会先查 `(UNFREEZE, withdrawNo)`，人工已解冻的记录不会再自动释放；
- `INIT` 无法证明是否上链时仍保持冻结（不确定不动钱）；`BROADCAST` 无收据时由
  追踪/加速/人工处理，不自动判失败。

### 7.5 配置

```yaml
web3:
  withdraw:
    settle-scan-interval-ms: 60000
    settle-batch-size: 100
    # 追踪/加速的 @Scheduled 已恢复，默认 60s；XXL-Job 仍可并行触发（Redisson 锁去重）
spring:
  task:
    scheduling:
      pool:
        size: 8   # 多扫描器共享线程池，避免提币/补充 RPC 拖住 Outbox/对账
```

平台负债账户复用 `web3.deposit.consumer.platform-liability-account-id`；
申请时会校验该账户币种与请求币种一致，避免“链上成功、结算永远失败”。

### 7.6 已知限制

1. **崩溃窗口**：冻结成功后、广播前进程崩溃，会留下“INIT + 已冻结”，INIT 接管
   无法证明交易未发出，只能人工处理；这是“不确定不动钱”的代价。
2. **REPLACED 竞态**：撤销交易进池后原交易仍可能先被打包；退款扫描器目前按状态
   直接解冻，生产应增加原交易 receipt/确认数校验或人工复核。
3. **鉴权**：当前 `JwtAuthInterceptor` 的校验逻辑被注释，`userId` 由请求体传入，
   该接口按内部/运维接口使用；对外开放前必须改为从认证主体取 userId。
4. **申请幂等**：没有 `clientRequestId`，客户端超时重试会生成新 `withdrawNo` 并再次
   冻结；当前约束“不要自动重试，按返回单号查询”。
5. **多币种**：平台负债账户是单一配置 id，非该币种会被申请阶段拒绝；扩展多币种时
   需要按币种配置账户。

### 7.7 测试

`WithdrawApplyServiceTest`（5）、`WithdrawSettlementServiceImplTest`（4）、
`WithdrawRefundServiceImplTest`（4，含 REPLACED）、`LedgerGroupFactoryTest` 的
`withdrawSettle` 用例、`LedgerServiceImplTest` 的结算/手工解冻用例。
