# Day 7：自测与提交

> 对应 18 周计划第 6 周 Day 7
> 目标：用三个自测题收口本周的 Gas 水位、补充交易与归集设计

---

## 一、水位阈值为何按笔数不按绝对值？

### 1.1 公式

```text
threshold = N × 单笔平均 gas × 当前 gasPrice
N = 50（目标可支撑的提币笔数）
单笔平均 gas ≈ 60,000（ERC-20 transfer 实测约 5-6 万）
```

### 1.2 同一个 0.1 ETH，行情不同能支撑的笔数差很多

| gasPrice | 单笔提币 gas 成本 | 0.1 ETH 可支撑笔数 | 按 N=50 算出的阈值 |
|---|---|---|---|
| 2.4 gwei | 60,000 × 2.4 gwei = 0.000144 ETH | ≈ 694 笔 | 0.0072 ETH |
| 20 gwei | 60,000 × 20 gwei = 0.0012 ETH | ≈ 83 笔 | 0.06 ETH |
| 100 gwei | 60,000 × 100 gwei = 0.006 ETH | ≈ 16 笔 | 0.3 ETH |

如果阈值写死“0.1 ETH”：

- 低 gas 时余额早就该补了，但 0.1 ETH 显得“还很多”，补充被推迟；
- 高 gas 时余额已经只能撑十几笔，却刚好卡在阈值附近，一次拥堵就可能发不出提币。

按笔数折算后，阈值随 gasPrice 自动变化，表达的是同一个业务口径：
**“热钱包里的 ETH 还能支撑多少笔提币”**，而不是“账上有多少 ETH”。

### 1.3 为什么用平均值而不是逐笔估算

水位是容量预警，不是账单：

- 用 `avgWithdrawGas=60,000` 估算容量足够，且不需要对每笔提币做 `eth_estimateGas`；
- `gasPrice` 用 `GasEstimateService.currentGasPrice()`（含 1.2 倍安全系数），阈值偏保守；
- 实际 gas 会因冷/热存储、代币合约实现而波动，所以 `N=50` 是缓冲，不是精确承诺。

`min-top-up-wei` 再挡一层：缺口太小时不发补充交易，避免补充交易自身的 gas 比补进去的钱还贵。

---

## 二、补充交易抢用提币 nonce 会怎样？

### 2.1 先明确：nonce 是“每个发送地址各自一条序列”

```text
热钱包地址 A：nonce 0, 1, 2, ...
归集账户地址 B：nonce 0, 1, 2, ...
```

链上只认 `(from, nonce)`。A 的 nonce 1 和 B 的 nonce 1 互不相干。

### 2.2 如果共用一个计数器

假设提币（热钱包）和补充（归集账户）共用一个 `wallet_nonce`，按单号交替分配：

```text
提币  → 分到 nonce 0（热钱包用 0）
补充  → 分到 nonce 1（归集账户用 1）
提币  → 分到 nonce 2（热钱包用 2）
```

结果是：

```text
热钱包链上：nonce 0 已用，nonce 1 缺失，nonce 2 排队
归集账户链上：nonce 0 缺失，nonce 1 排队
```

两边的 nonce 2 / nonce 1 都因为「前一个 nonce 没填」卡在 queued：

- 热钱包的提币收不到收据，追踪保持 `BROADCAST`，冻结资金没有出口；
- 归集账户的补充也卡住，热钱包 ETH 水位持续下降，最后提币连 gas 都付不起；
- 后续所有分配都在更高 nonce 上继续排队，整条出口被一个空洞堵死。

### 2.3 更危险的复用/覆盖

如果两个发送方错误地拿到同一个 `(from, nonce)`：

- 后广播的交易会以“同 nonce 替换”覆盖前一笔（RBF 语义），前一笔提币可能永远不上链；
- 或者节点直接返回 `nonce too low` / `replacement transaction underpriced`，状态机若误判 FAILED，就可能触发解冻/退款，而链上另一笔已经执行 → 资损；
- `reallocateAfterReject` 回拨共享游标时，还可能把在途交易已经占用的 nonce 再发出去。

### 2.4 本项目怎么隔离

| 交易类型 | 发送方 | nonce 表 | 分配方式 |
|---|---|---|---|
| 提币 | 热钱包 | `wallet_nonce` | 事务内 `SELECT ... FOR UPDATE` +1 |
| Gas 补充 | 归集账户 | `gas_refill_nonce` | 同上，独立表 |
| 归集 | 每个用户充值地址 | `sweep_nonce` | 每个来源地址一行，独立表 |
| 链上 pending | — | 仅作种子/校准 | `eth_getTransactionCount(PENDING)`，不直接用于并发分配 |

另外，`GasRefillServiceImpl` 会拒绝“归集账户 == 热钱包”的配置，防止同一地址自己和自己抢 nonce。

一句话：**nonce 是发送地址的序列，不是全局计数器；共享计数器会把两条独立序列交错成空洞，严重时覆盖在途交易。**

---

## 三、归集 gas 能否转嫁用户？

### 3.1 结论：不能静默转嫁

本项目归集时：

- 归集来源是用户的充值地址，gas 用**该地址上的原生 ETH** 支付；
- 归集金额是代币的**全部余额**（`sweep_item.raw_amount`），不从用户代币或账本余额里扣 gas；
- 来源地址没有 ETH 时，`SweepServiceImpl` 直接把明细标 FAILED（`来源地址 ETH 不足支付 gas`），不会去动用户资产；
- 平台账本也没有为归集 gas 记用户扣款分录。

### 3.2 为什么不能转嫁

1. **技术口径不同**：归集 gas 用原生 ETH 支付，用户被归集的是 ERC-20；两种资产无法直接“抵扣”，要转嫁必须先换成同一计价币种，并产生兑付/价格问题。
2. **资金归属**：用户充值地址里的代币是用户资产/平台负债，平台未经约定不能从本金里静默扣一笔 gas。
3. **会计口径**：gas 是平台真实支出，用户提币手续费是平台收入；把 gas 混进用户手续费或提币金额，会让毛利、对账和用户账单永远算不清（第 7 周会把 `fee` 和 `gas_cost` 分开）。
4. **用户体验**：如果用户充值 100 USDT，归集后只剩 99.2 USDT，用户会认为平台“吞币”，且没有对应账单。

### 3.3 正确的成本回收方式

- **平台承担**：归集是平台资金管理动作，gas 记平台运营成本（`gas_cost`），不向单个用户静默收取；
- **明示收费**：若要把成本转嫁，必须作为公开的费率（如提币手续费、服务费）单独计价、
  单独记手续费分录（`USER.available ↓ / PLATFORM_FEE ↑`），并在用户协议/界面明示；
- **代付/中继**：使用 gas station、relayer 或 meta-transaction，由平台/第三方付 gas，
  同样走明示费率，不做隐式扣减；
- **归集门槛**：用 `min-amount` 避免为极小额 dust 付高额 gas，这是控制成本，不是转嫁。

一句话：**归集 gas 是平台成本，可以定价回收，不能静默从用户本金里扣；gas 与手续费必须分账。**

---

## 四、第 6 周交付核对

| Day | 交付 | 验证 |
|---|---|---|
| Day 1-2 | EIP-1559 计算、Gas 水位计算与只读接口 | `GasWaterLevelCalculatorTest` / `Eip1559FeeCalculatorTest` / `GasInsightServiceImplTest` |
| Day 3-4 | 水位补充 Job、`gas_refill_tx`、独立 nonce、追踪、10 QPS 限流 | 单测 22 个；本地 Anvil 真实补充记录 `GR202612211533348466a5fe46df13f7ae6`，状态 SUCCESS |
| Day 5-6 | `sweep_batch/item`、dust 三条件、逐笔归集、追踪、独立 nonce | 单测 21 个；本地 Anvil 10 地址 × 100 SWT 归集，批次 SUCCESS，总 gas 321,960 / 平均 32,196 |
| Day 7 | 本自测文档 | 三个问题 + 核对表 |

全量测试：**238 tests, 0 failures, 0 errors, 1 skipped**。

---

## 五、下一步（第 7 周）

- `withdraw_record` 增加 `fee` / `gas_cost` 两列，手续费与链上 gas 分开记；
- type-2（EIP-1559）交易签名重载与 priority 提价单测；
- M1 资金流 + gas 流大图与口述。