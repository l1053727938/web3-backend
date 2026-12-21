# Day 3-4：Gas 水位 Job 与补充交易

> 对应 18 周计划第 6 周 Day 3-4
> 目标：热钱包 ETH 低于水位阈值时，从归集账户自动补充，落独立任务表并追踪到终态
> 产出：`GasWaterLevelJob` + `gas_refill_tx` + 独立 nonce + `GasRefillTracker` + 全局 10 QPS 发交易限流

---

## 一、为什么必须独立

补充交易和提币是两条完全不同的链上动作，但很容易踩三个坑：

| 坑 | 后果 | 本实现 |
|---|---|---|
| 复用提币 `wallet_nonce` | 补充与提币互抢 Nonce，两边都卡 | 独立表 `gas_refill_nonce` + 行锁 |
| 补充 hash 写进 `withdraw_record.transaction_hash` | 提币追踪拿补充交易收据判 SUCCESS，资损 | hash 只写 `gas_refill_tx`，补充代码不依赖 `WithdrawRecordMapper` |
| 一次连发几十笔 | 节点按 IP 限频 429，封热钱包整个出口 | 所有发送前过全局 10 QPS 令牌桶 |

---

## 二、表结构

### 2.1 `gas_refill_nonce`（独立 Nonce）

```sql
chain_id BIGINT, address VARCHAR(64), next_nonce BIGINT,
UNIQUE KEY uk_refill_chain_address (chain_id, address)
```

与 `wallet_nonce` 同款：分配走 `SELECT ... FOR UPDATE` + 1 写回，种子取链上 pending，
显式拒绝才回拨。**表是独立的**，不是往 `wallet_nonce` 里多加一行。

### 2.2 `gas_refill_tx`（独立任务表）

| 列 | 说明 |
|---|---|
| `refill_no` | GR + 时间戳 + 随机段 |
| `chain_id` / `from_address` / `to_address` | 链、归集账户、热钱包 |
| `amount_wei` / `gas_price` / `gas_limit` / `nonce` | 交易要素 |
| `raw_tx` | 已签名裸交易；网络不确定时原样重发 |
| `transaction_hash` | 链上哈希（只写本表） |
| `status` | INIT → BROADCAST → SUCCESS/FAILED |
| `error_message` | 失败原因 |

唯一键 `uk_refill_chain_from_nonce (chain_id, from_address, nonce)` 防同 nonce 重复记录；
`idx_refill_status (status, updated_at)` 支撑追踪扫描。

---

## 三、Job 执行流程

```text
GasWaterLevelJob（每 5 分钟，Spring Scheduler + XXL-Job，Redisson 锁）
  │
  ▼ GasRefillService.runOnce()
  1) 未启用/未配置归集私钥 → DISABLED / CONFIG_ERROR
  2) 先重试 INIT + raw_tx：原样重发已签名交易
       ├─ 成功 / already known → BROADCAST
       ├─ 节点明确拒绝        → FAILED + 回拨独立 nonce
       └─ 网络异常            → 保持 INIT，下一轮再发同一笔
  3) 已有 INIT/BROADCAST 在途 → IN_FLIGHT（防重复补充）
  4) GasInsightService.waterLevel()
       needsTopUp=false → NO_DEFICIT
  5) amount = min(deficit, maxTopUp, 归集余额 - gasCost)
       小于 minTopUp → SKIPPED
  6) 分配独立 nonce → buildNativeTransfer(to=热钱包, value=amount) → 签名
  7) 落 gas_refill_tx INIT（含 raw_tx）→ 限流 → eth_sendRawTransaction
       ├─ 成功 → BROADCAST
       ├─ 节点拒绝 → FAILED + 回拨 nonce
       └─ 网络异常 → 保持 INIT
```

关键点：

- **先落 INIT 再发送**：网络不确定时 raw_tx 还在库里，可原样重发，不换 nonce；
- **在途检查**：一次缺口只允许一笔补充在途；
- **归集余额校验**：`amount + gasLimit × gasPrice` 必须覆盖，避免补充交易本身失败；
- **归集账户 == 热钱包**：直接拒绝，防自转。

---

## 四、补充交易追踪

```text
GasRefillTracker（Spring Scheduler + XXL-Job + Redisson 锁）
  │
  ▼ GasRefillTrackingService.trackPendingBroadcasts()
  扫 gas_refill_tx WHERE status='BROADCAST'
    ├─ eth_getTransactionReceipt(txHash)
    ├─ 未出收据 / 节点错误 / 确认不足 → touchBroadcast 心跳
    └─ 确认达标：
         status=0x1 → SUCCESS
         status=0x0 → FAILED
```

与 `WithdrawStatusTracker` 同款“双通道 + 确认数门槛”，但：

- 只操作 `gas_refill_tx`，不碰 `withdraw_record`；
- 不做卡单诊断/RBF（补充交易是平台内部转账，失败后下一轮重新补充）；
- 失败直接 FAILED（不涉及用户资金解冻）。

---

## 五、全局发交易限流（10 QPS）

`util/TransactionSendLimiter`：一个共享 Guava `RateLimiter`，`web3.gas.send-qps`（默认 10）。

接入点（都在 `eth_sendRawTransaction` 之前）：

| 入口 | 位置 |
|---|---|
| 提币首次广播 | `Erc20WithdrawServiceImpl.broadcast` |
| 提币加速/撤销替换 | `Erc20WithdrawServiceImpl.sendReplacement` |
| Gas 补充 | `GasRefillServiceImpl.sendRefill` / `retryInitRows` |
| 后续归集 | 复用同一组件 |

为什么放在“发交易之前”而不是 Job 层：任何入口（HTTP、定时、手动补偿）进来的发送
都要被平滑；只限 Job 层挡不住接口直发。

---

## 六、配置

```yaml
web3:
  gas:
    send-qps: 10
    refill:
      enabled: false
      from-private-key: ""            # 归集账户私钥（生产切 KMS）
      interval-ms: 300000             # 5 分钟
      min-top-up-wei: 5000000000000000 # 0.005 ETH
      max-top-up-wei: 1000000000000000000 # 1 ETH
      gas-limit: 21000
      track-interval-ms: 60000
      track-batch-size: 100
      track-confirmations: 12
```

默认 `enabled=false`，且必须显式配置归集私钥；未配置时 Job 只记日志跳过。

---

## 七、手工验收（Anvil）

```bash
# 热钱包 = Anvil #0（web3.withdraw.hot-wallet-private-key 默认值）
# 归集账户 = Anvil #1（0x7099...，本地有 10000 ETH）
anvil --port 8545

WEB3_GAS_REFILL_ENABLED=true \
WEB3_GAS_REFILL_FROM_PRIVATE_KEY=0x59c6995e998f97a5a0044966f0945389dc9e86dae88c7a8412f4603b6b78690d \
WEB3_GAS_REFILL_MIN_TOP_UP_WEI=0 \
WEB3_GAS_REFILL_TRACK_CONFIRMATIONS=0 \
mvn spring-boot:run
```

```bash
# 1) 把热钱包余额调到阈值下（Anvil 专属 RPC）
cast rpc anvil_setBalance 0xf39fd6e51aad88f6f4ce6ab8827279cfffb92266 0x1

# 2) 看水位
curl -s http://localhost:8080/api/chain/gas/water-level | jq

# 3) 手动触发一轮（不等 5 分钟）
curl -s -X POST http://localhost:8080/api/chain/gas/refill/run | jq

# 4) 查补充记录
curl -s http://localhost:8080/api/chain/gas/refill/GR... | jq
mysql -e "SELECT refill_no,status,tx_hash,amount_wei,nonce FROM gas_refill_tx ORDER BY id DESC LIMIT 1;"

# 5) 等追踪（确认数 0 时收据一出即 SUCCESS）
mysql -e "SELECT status FROM gas_refill_tx ORDER BY id DESC LIMIT 1;"
```

验收要点：

- `gas_refill_tx.transaction_hash` 有值但 `withdraw_record.transaction_hash` 完全没变；
- `wallet_nonce.next_nonce` 没变，`gas_refill_nonce.next_nonce` 前进；
- 水位恢复到阈值以上后，下一轮 Job 返回 `NO_DEFICIT`。

> 没有 Anvil/MySQL 的环境只能跑离线单测；手工记录需在可用环境补。

### 7.1 演练记录（2026-12-21，本地 Anvil + MySQL）

**环境**：Anvil `chainId=31337`；MySQL 8（Docker）；应用以
`WEB3_GAS_REFILL_ENABLED=true`、归集账户 = Anvil #1、`track-confirmations=0` 启动。

**构造与结果**：

1. 热钱包（Anvil #0）余额从 10000 ETH 调到 `0.001 ETH`；
2. `GET /api/chain/gas/water-level`：
   `balanceWei=1000000000000000`、`gasPriceWei=2400000000`、
   `thresholdWei=7200000000000000`、`deficitWei=6200000000000000`、`needsTopUp=true`；
3. `POST /api/chain/gas/refill/run`：
   ```json
   {
     "outcome": "BROADCAST",
     "refillNo": "GR202612211533348466a5fe46df13f7ae6",
     "txHash": "0xda8e49fd59d65fbff772077db78113865c389a0d8d1a75a9c83ce369ef65715f",
     "amountWei": 6200000000000000,
     "deficitWei": 6200000000000000
   }
   ```
4. `GasRefillTracker`（2s 一轮、确认数 0）在数秒内把记录推进到 SUCCESS：
   `gas_refill_tx` 行：
   `status=SUCCESS`、`nonce=0`、`from=0x7099...`、`to=0xf39f...`、
   `amount_wei=6200000000000000`、`transaction_hash=0xda8e...`；
5. 热钱包余额 `0.001 → 0.0072 ETH`（补足到阈值），归集账户余额相应减少（含 gas）；
6. 隔离校验：
   - `wallet_nonce.next_nonce` 仍为 3（未被补充交易使用）；
   - `gas_refill_nonce.next_nonce` 从无到 1；
   - `withdraw_record` 共 3 条、最大 hash 未变化；
   - `SELECT COUNT(*) FROM withdraw_record WHERE transaction_hash='0xda8e...'` = 0；
7. 再把热钱包余额调到 `0.01 ETH`，`POST /refill/run` 返回 `NO_DEFICIT`，不会重复补充。

> 说明：本地把 `track-confirmations=0` 便于即时验收；生产默认 12，需等确认数达标才落 SUCCESS。

---

## 八、代码位置

| 文件 | 职责 |
|---|---|
| `sql/migration/20261221_gas_refill.sql` | 两张新表 |
| `model/entity/GasRefillNonce` / `GasRefillTx` | 实体 |
| `mapper/GasRefillNonceMapper` / `GasRefillTxMapper` | 独立 nonce / 任务表 SQL |
| `service/GasRefillNonceService` + impl | 行锁分配、回拨、链上种子 |
| `service/GasRefillService` + impl | 水位判断、补充交易、INIT 重试 |
| `service/GasRefillTrackingService` + impl | 收据/确认数追踪 |
| `scanner/GasWaterLevelJob` / `GasRefillTracker` | 双通道调度 + Redisson 锁 |
| `util/TransactionSigner.buildNativeTransfer` | 原生 ETH 转账构造 |
| `util/TransactionSendLimiter` | 全局 10 QPS 令牌桶 |
| `controller/GasController` | 手动触发/查询补充记录 |
| `config/GasProperties.Refill` | `web3.gas.refill.*` |

---

## 九、测试

| 测试 | 用例数 | 覆盖 |
|---|---|---|
| `GasRefillServiceImplTest` | 10 | 未启用/缺私钥/在途/无缺口/余额不足/同地址/成功/节点拒绝/网络不确定/INIT 重试 |
| `GasRefillTrackingServiceImplTest` | 5 | 成功/失败/确认不足/无收据/空批次 |
| `GasRefillNonceServiceImplTest` | 3 | 行锁分配/首次种子/显式拒绝回拨 |
| `TransactionSignerTest` | +1 | 原生转账 value/to/nonce/gas 解码 |

---

## 十、已知限制

1. **BROADCAST 长期无收据**会一直占“在途”，阻止新补充；当前需人工/重发 raw_tx，
   不做自动判失败（避免重复补充）。
2. 归集账户私钥仍是热私钥，生产切 KMS/HSM；
3. 补充/归集的 gas 成本不在本 Day 记账（第 7 周把 fee/gas_cost 分离）；
4. 只支持原生 ETH 补充；代币 gas station、多链配置后续扩展；
5. 归集（Day 5-6）未实现，但共享令牌桶已就位。

---

## 十一、自测

1. **补充交易为什么不能复用提币 nonce？** 两条链上动作共用计数器会互抢，双方都可能卡；
   独立表 + 行锁才能各走各的序列。
2. **补充 hash 写进 withdraw_record 会怎样？** 提币追踪会拿补充交易的收据判提币 SUCCESS，
   用户没收到币但账本/状态已成功，资损。
3. **网络不确定为什么保留 INIT 而不是 FAILED？** 交易可能已进内存池；raw_tx 原样重发是安全的，
   判失败则可能重复补充。
4. **为什么限流放在发送前？** 节点按 IP 限频，任何入口直发都会触发 429；只在 Job 层限流挡不住接口。
5. **补充交易失败后谁重试？** 下一轮 Job 重新计算水位并补发；FAILED 不占“在途”。