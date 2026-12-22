# Day 5-6：归集与实测

> 对应 18 周计划第 6 周 Day 5-6
> 目标：把用户充值地址上的 ERC-20 dust 逐笔归集到平台地址，记录批次/明细与 gas 实测
> 产出：`sweep_batch` + `sweep_item` + 独立 `sweep_nonce` + 逐笔归集跑通 + gas 对比表

---

## 一、表结构

### 1.1 `sweep_batch`（批次）

| 列 | 说明 |
|---|---|
| `batch_no` | `SW` + 时间戳 + 随机段 |
| `currency` / `contract_address` | 单批次单币种 |
| `to_address` | 归集目标（平台热钱包/归集账户） |
| `total_amount` / `total_raw_amount` | 展示精度 / 最小单位总额 |
| `item_count` | 明细数 |
| `status` | `INIT` / `SENT` / `SUCCESS` / `PARTIAL` / `FAILED` |

### 1.2 `sweep_item`（明细）

一笔明细 = 一个充值地址向归集目标发送一次 ERC-20 `transfer`。
除 `batch_no / from_address / amount / tx_hash / status` 外，还保存
`raw_amount`、`nonce`、`gas_price`、`gas_limit`、`raw_tx`，网络不确定时可原样重发。

唯一键 `(batch_no, from_address, contract_address)` 防同批次重复明细。

### 1.3 `sweep_nonce`（独立 nonce）

每个来源地址一条游标，`SELECT ... FOR UPDATE` + 1 写回；
与提币 `wallet_nonce`、补充 `gas_refill_nonce` 完全隔离。

---

## 二、dust 三条件

同时满足才归集：

```text
1. amount >= 归集下限（web3.sweep.min-amount，按 decimals 换算 raw）
2. token 在白名单（web3.sweep.token-whitelist，留空回退 deposit.token-symbols）
3. 该地址待归集币种数 < 上限（web3.sweep.max-currencies-per-address）
```

第三条的原因：一个地址持有多种 token 时，逐币种归集需要多笔交易；币种数达到上限的地址
本轮直接跳过，等人工或后续归并，避免“为了几美元 dust 付多笔 gas”。

纯函数 `SweepDustPolicy` 锁死三条件，便于单测；RPC 扫描在 `SweepServiceImpl`。

---

## 三、归集流程

```text
SweepJob（每 1 小时，Spring Scheduler + XXL-Job + Redisson 锁）
  │
  ▼ SweepService.runOnce()
  1) 重试 INIT + raw_tx（原样重发，不换 nonce）
  2) 有 INIT/BROADCAST 在途 → IN_FLIGHT，防重复归集
  3) 扫启用 USER 充值地址（derivation_index 非空，LIMIT max-addresses-per-run）
  4) 对每个地址 × 白名单 token：
       - balanceOf 查余额
       - 余额 >= minAmount 则进入候选
       - 候选币种数 >= maxCurrenciesPerAddress 则跳过该地址
  5) 按币种创建 sweep_batch + 逐条 sweep_item
  6) 每条：
       - 分配来源地址独立 nonce
       - 构造 ERC-20 transfer(to, rawAmount)
       - 估算 gas、检查来源地址 ETH 是否够 gas
       - 签名 → 落 INIT（含 raw_tx）→ 限流发送
       - 成功 BROADCAST；节点拒绝 FAILED + 回拨 nonce；网络异常保留 INIT
  7) 重算批次状态
```

追踪：`SweepTracker` 扫 `sweep_item.status='BROADCAST'`，收据 + 确认数达标后
SUCCESS/FAILED，并重算批次 `SUCCESS/PARTIAL/FAILED`。

**ERC-20 用 `transfer`，不用 `transferFrom`**：私钥在平台手上，直接由来源地址签名转账；
`transferFrom` 是给第三方授权场景用的，归集不需要 allowance。

---

## 四、Anvil 实测（2026-12-21）

### 4.1 环境构造

- Anvil `chainId=31337`，MySQL 8（Docker）
- 部署最小 ERC-20 `file/solidity/SweepToken.sol`（SWT，18 decimals）到
  `0x5FbDB2315678afecb367f032d93F642f64180aa3`
- 用 HD 助记词派生 10 个用户充值地址（`m/44'/60'/0'/0/{1001..1010}`），
  每个地址：
  - 100 SWT（从部署者转入）
  - 0.01 ETH（`anvil_setBalance`，用于支付归集 gas）
- 写入 `deposit_wallet`：`wallet_type=USER`、`derivation_index=1001..1010`、`status=1`
- 归集目标：`0x70997970c51812dc3a010c7d01b50e0d17dc79c8`（平台侧）
- 应用参数：`WEB3_SWEEP_ENABLED=true`、`WEB3_SWEEP_MIN_AMOUNT=10`、
  `WEB3_SWEEP_MAX_CURRENCIES_PER_ADDRESS=3`、`track-confirmations=0`

### 4.2 执行结果

```text
POST /api/chain/sweep/run
→ {"outcome":"SENT","batchNos":["SW20261221161728415a1ebbf63721a1514"],"itemCount":10}
```

批次（数秒后由 `SweepTracker` 推进）：

```text
batch_no  = SW20261221161728415a1ebbf63721a1514
currency  = SWT
total     = 1000.000000000000000000
item_count= 10
status    = SUCCESS
```

10 条明细全部 `SUCCESS`，目标地址 SWT 余额：

```text
1000000000000000000000  (1000 SWT)
```

### 4.3 gas 实测

| 指标 | 数值 |
|---|---|
| 交易笔数 | 10 |
| 总 gas | 321,960 |
| 平均每地址 gas | 32,196 |
| 首笔 gas | 47,586（目标地址余额存储从 0 → 非 0，SSTORE 更贵） |
| 其余 9 笔 | 30,486 / 笔 |

### 4.4 逐笔 vs 攒批对比

| 方式 | 交易笔数 | 总 gas | 说明 |
|---|---|---|---|
| 逐笔 ERC-20 `transfer` | 10 | 321,960（实测） | 一笔一个收款人 |
| ERC-20 攒批 | 1（需 disperse/multicall 合约） | 未实测 | 标准 ERC-20 一次只能转一个地址；攒批必须部署聚合合约 |
| 原生 ETH 攒批 | 1（需 disperse 合约） | 未实测 | EOA 一笔只能一个输出；多输出同样需要合约 |

结论：**标准 ERC-20 没有“一笔多输出”**；要攒批必须引入可信的 disperse/multicall 合约，
本 Day 不实现。逐笔归集 10 笔实测总 gas 约 32 万，平均每地址约 3.2 万。

### 4.5 隔离校验

```text
sweep_nonce        : 10 行，每个来源地址 next_nonce 0 → 1
wallet_nonce       : 热钱包 next_nonce=3，未变
gas_refill_nonce   : 归集账户 next_nonce=1，未变
第二次 run         : NO_CANDIDATES（余额已归零）
```

---

## 五、配置

```yaml
web3:
  sweep:
    enabled: false                  # 默认关闭，避免误转用户地址资产
    to-address: ""                  # 归集目标，必须显式配置
    min-amount: 10                  # 展示精度下限
    max-currencies-per-address: 3
    max-addresses-per-run: 100
    token-whitelist: []             # 留空回退 deposit.token-symbols
    interval-ms: 3600000
    track-interval-ms: 60000
    track-batch-size: 100
    track-confirmations: 12
```

---

## 六、代码位置

| 文件 | 职责 |
|---|---|
| `sql/migration/20261221_sweep.sql` | `sweep_nonce` / `sweep_batch` / `sweep_item` |
| `model/entity/SweepNonce` / `SweepBatch` / `SweepItem` | 实体 |
| `mapper/SweepNonceMapper` / `SweepBatchMapper` / `SweepItemMapper` | SQL |
| `service/SweepNonceService` + impl | 来源地址独立 nonce |
| `service/SweepService` + impl | 扫描、dust 判定、逐笔发送 |
| `service/SweepTrackingService` + impl | 收据/确认数追踪、批次状态回算 |
| `scanner/SweepJob` / `SweepTracker` | 双通道调度 + Redisson 锁 |
| `service/TokenBalanceService` + impl | `balanceOf` 只读查询 |
| `service/TokenMetadataService.symbol` | 币种符号（批次展示） |
| `wallet/HdAddressDeriver.credentialsByIndex` | 由派生序号重建签名凭证（仅内存） |
| `util/SweepDustPolicy` | 三条件纯函数 |
| `controller/SweepController` | 手动触发/批次查询 |

---

## 七、测试

| 测试 | 用例数 | 覆盖 |
|---|---|---|
| `SweepDustPolicyTest` | 5 | 三条件、金额不足、非白名单、币种数达上限、非法参数 |
| `SweepNonceServiceImplTest` | 3 | 行锁分配、首次种子、显式拒绝回拨 |
| `SweepServiceImplTest` | 8 | 未启用/无目标/无地址/币种数超限/成功/节点拒绝/网络不确定/来源 ETH 不足 |
| `SweepTrackingServiceImplTest` | 5 | 成功/失败/确认不足/无收据/空批次 |

真实链路：10 个地址 × 100 SWT → 10 笔归集 → 批次 SUCCESS，gas 实测见第四节。

---

## 八、已知限制

1. **来源地址必须有 ETH 支付 gas**：本实现直接检查余额并标记 FAILED；生产需要
   gas station/relayer 给用户充值地址补 gas，或改用聚合/代付合约。
2. **只做 ERC-20 逐笔归集**：没有 disperse/multicall 合约，也没有原生 ETH 多输出。
3. **地址扫描是 `LIMIT`**：大表时前面的无余额地址会占扫描名额；生产应加分页游标/只扫有余额的地址。
4. 来源地址私钥由 HD 助记词在内存派生，生产应切 KMS/HSM；私钥不得日志/落库。
5. 归集 gas 成本不在账本记账（第 7 周把 fee/gas_cost 分离）。
6. 本 Day 未实现按地址的多币种合并归集；币种数达到上限的地址直接跳过。