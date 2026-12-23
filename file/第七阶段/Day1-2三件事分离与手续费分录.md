# Day 1-2：三件事分离 + 手续费分录

> 对应 18 周计划第 7 周 Day 1-2
> 目标：把“用户提 100、手续费 1、链上实转 99”拆成三个独立数字；`withdraw_record` 增加
> `fee` / `gas_cost` 两列；手续费用独立 `FEE` 分录记账，老数据默认 0。
> 产出：可回滚迁移 SQL + 手续费分录 + 单测。

---

## 一、三个数字必须分开

例：用户申请提 100 USDT，平台手续费 1 USDT，链上实际转给收款地址 99 USDT。

| 数字 | 含义 | 落点 | 是否发生链上交易 |
|---|---|---|---|
| 100 USDT | 用户视角的申请总额（`gross`） | 请求体 `rawValue`；凭证 = `raw_value + fee` | 否 |
| 1 USDT | 平台收取的手续费（收入） | `withdraw_record.fee` + 账本 `(FEE, withdrawNo)` | **否**，平台内部权益转移 |
| 99 USDT | 链上实际转出的净额（`net`） | 请求 `netRaw = rawValue - feeRaw` → `withdraw_record.raw_value` → 交易 calldata | 是，`transfer(to, 99e6)` |
| （另计） | 链上真实 gas 消耗（支出，ETH） | `withdraw_record.gas_cost` | 是，由热钱包 ETH 支付 |

### 1.1 为什么必须分开

- **手续费不发生链上交易**：它只是用户可用余额 → 平台手续费账户的内部权益转移；链上转账金额
  从 100 变成 99，差额 1 必须由账本单独记一组 `FEE` 分录，否则平台收入凭空消失。
- **gas 是平台真实支出**：热钱包用原生 ETH 付给验证者/节点，金额 = `gasUsed × effectiveGasPrice`，
  随拥堵浮动；与面向用户收取的代币手续费是两种资产、两个方向（一个收入、一个支出）。
- **毛利才能算清**：单笔提币毛利 ≈ `fee`（平台收入）− `gas_cost`（平台支出，按 ETH 计价再折算），
  混在一列或混进 `raw_value`，收入、成本、对账口径全部失真。

---

## 二、表结构变更（可回滚迁移）

迁移文件：`sql/migration/20261223_withdraw_fee_gas_cost.sql`（`sql/schema.sql` 同步）

```sql
ALTER TABLE `withdraw_record`
    ADD COLUMN `fee` DECIMAL(38,18) NOT NULL DEFAULT 0
        COMMENT '用户提币手续费（代币展示精度，平台收入；链下账本 FEE 分录，老数据默认 0）'
        AFTER `raw_value`,
    ADD COLUMN `gas_cost` DECIMAL(38,18) NOT NULL DEFAULT 0
        COMMENT '链上真实 gas 消耗（ETH 展示精度，平台支出；终态确认后按 gasUsed×effectiveGasPrice 回填，老数据默认 0）'
        AFTER `fee`,
    MODIFY COLUMN `raw_value` VARCHAR(78) NOT NULL
        COMMENT '链上实际转出净额（申请总额 - fee，最小单位整数字符串，容纳 uint256 全量）';
```

回滚（写在迁移文件头部注释里）：

```sql
ALTER TABLE `withdraw_record`
    MODIFY COLUMN `raw_value` VARCHAR(78) NOT NULL
        COMMENT '提币金额（最小单位整数字符串，容纳 uint256 全量）',
    DROP COLUMN `gas_cost`,
    DROP COLUMN `fee`;
```

- 老数据两列均为 `0`，老提币记录没有手续费分录时，退款冲正自动 no-op。
- `raw_value` 语义明确为**链上净额**：所有既有链路（签名、加速重签、撤销、INIT 接管）仍直接用它
  重建 calldata，不需要任何额外扣减逻辑，不会出现“legacy 调用方被静默改金额”。

配置新增：`web3.withdraw.platform-fee-account-id`（环境变量
`WEB3_WITHDRAW_PLATFORM_FEE_ACCOUNT_ID`，本地默认 `900102`，对应 `sql/ledger_test_data.sql`
的平台手续费收入账户；仅 `feeRaw > 0` 时校验必须是同币种 `PLATFORM` 账户）。

---

## 三、手续费分录

`LedgerGroupFactory.withdrawFee(withdrawNo, userAccountId, platformFeeAccountId, fee, currency)`：

```text
biz_type = FEE, biz_no = withdrawNo
  USER.<currency>.AVAILABLE          DEBIT   fee   (available ↓ 1)
  PLATFORM_FEE.<currency>.AVAILABLE  CREDIT  fee   (available ↑ 1)
```

与提币本金分录的关系（同一个 `withdrawNo`，不同 `biz_type`）：

| 阶段 | biz_type | biz_no | 分录 | 说明 |
|---|---|---|---|---|
| 申请：冻结净额 | `FREEZE` | `withdrawNo` | 用户 AVAILABLE ↓ 99 / 用户 FROZEN ↑ 99 | 本金部分，总额不变 |
| 申请：扣手续费 | `FEE` | `withdrawNo` | 用户 AVAILABLE ↓ 1 / 平台手续费 AVAILABLE ↑ 1 | **链下**，不发生链上交易 |
| 成功：结算净额 | `WITHDRAW` | `withdrawNo` | 用户 FROZEN ↓ 99 / 平台代收负债 AVAILABLE ↑ 99 | 链上 99 已转出 |
| 失败/撤销：退净额 | `UNFREEZE` | `withdrawNo + "_REFUND"` | 用户 FROZEN ↓ 99 / 用户 AVAILABLE ↑ 99 | 本金退回 |
| 失败/撤销：退手续费 | `REVERSE` | `REV:<FEE entry_no>` | 用户 AVAILABLE ↑ 1 / 平台手续费 AVAILABLE ↓ 1 | 冲正 `FEE` 分录，与退净额一起退回 100 |

说明：

- `FEE` 与 `WITHDRAW` / `FREEZE` 共用 `withdrawNo` 不会撞 `uk_biz(biz_type, biz_no)`；
  每组各自幂等（重复调用直接返回首次分录）。
- `fee = 0` 时**不写** `FEE` 分录，保持第 5 周无手续费链路完全兼容。
- 失败/REPLACED 时退款扫描器先解冻净额、再冲正手续费，两步都幂等；任一步失败保持
  `refund_status='NONE'` 下轮重试，不会重复退也不会漏退。
- 平台手续费账户是 `PLATFORM` 账户，冲正时允许扣成负数（账本对平台账户放行负余额）。

---

## 四、申请编排顺序与补偿

```text
POST /api/chain/withdraw/erc20/apply
  body: { userId, tokenContract, recipient, rawValue: "100000000", feeRaw: "1000000", currency: "USDT" }
        （USDT decimals=6：rawValue=100 USDT 申请总额，feeRaw=1 USDT 手续费，netRaw=99 USDT）

WithdrawApplyServiceImpl.apply(userId, contract, recipient, rawValue, feeRaw, currency)
  1) 校验：rawValue > 0；feeRaw ∈ [0, rawValue)；netRaw = rawValue - feeRaw > 0
  2) 合约白名单/币种一致；平台代收负债账户币种校验；feeRaw>0 时校验平台手续费账户（同币种 PLATFORM）
  3) decimals → 展示金额：gross=100, fee=1, net=99
  4) resolveAccountId(userId, currency)
  5) prepareWithdraw(contract, recipient, netRaw, feeAmount)
       → Gas 估算、分配 nonce、落库 INIT：raw_value=99..., fee=1...
  6) ledgerService.freeze(withdrawNo, accountId, netAmount=99, currency)
       失败 → abortPrepared（FAILED + 回拨 nonce），不广播
  7) fee > 0: ledgerService.chargeWithdrawFee(withdrawNo, accountId, feeAccountId, feeAmount, currency)
       失败 → refundWithdrawFreeze(withdrawNo) 释放 99 → abortPrepared → 不广播
  8) broadcastPrepared(record)（签名并广播 transfer(recipient, netRaw=99)）
```

失败口径：

| 失败点 | 记录状态 | 资金结果 |
|---|---|---|
| 校验失败 / 手续费账户不可用 | 未落库 | 无动作 |
| Gas 估算失败 | 未落库 | 未占 nonce、无动作 |
| 冻结净额失败 | FAILED（abortPrepared） | 未冻结；不广播 |
| 扣手续费失败 | FAILED（abortPrepared） | 净额 99 已解冻；不广播 |
| 节点拒绝（广播阶段） | FAILED | 退款扫描器解冻 99 + 冲正手续费 1 |
| 广播结果不确定 | INIT | 保持冻结；由 INIT 接管判定成功/失败后收敛 |
| 上链 Revert | FAILED | 退款扫描器解冻 99 + 冲正手续费 1；回填 gas_cost |
| 被撤销/同 nonce 顶替 | REPLACED | 退款扫描器解冻 99 + 冲正手续费 1 |

---

## 五、gas_cost 回填

- 公式（`util/GasCostUtils` 纯函数）：`gas_cost = gasUsed × effectiveGasPrice`，
  其中 `effectiveGasPrice` 取收据实际成交单价（EIP-1559）；收据缺失时回退 `withdraw_record.gas_price`。
  换算为 ETH 展示精度：`MoneyUtils.toDisplay(gasCostWei, 18)`（`DECIMAL(38,18)`）。
- 回填时机：
  - `WithdrawTrackingServiceImpl` 确认达标落 `SUCCESS` 或链上 `Revert` 落 `FAILED` 后，调用
    `WithdrawRecordMapper.updateGasCost(withdrawNo, gasCost)`；
  - `WithdrawInitRecoveryServiceImpl` 从 INIT 接管到 SUCCESS / 链上失败且拿到收据时同样回填。
- 收据缺 `gasUsed` / 价格不可得时保持数据库默认 0，**不猜测**。
- 例：30,000 gas × 20 gwei = 600,000,000,000,000 wei = `0.0006 ETH`。

---

## 六、代码位置

| 文件 | 职责 |
|---|---|
| `sql/migration/20261223_withdraw_fee_gas_cost.sql` | `fee` / `gas_cost` 迁移 + 回滚说明 |
| `sql/schema.sql` | `withdraw_record` 增加两列并明确 `raw_value` 为净额 |
| `model/entity/WithdrawRecord.java` | `BigDecimal fee` / `BigDecimal gasCost` |
| `config/WithdrawProperties.java` / `application.yml` | `platform-fee-account-id` |
| `ledger/LedgerGroupFactory.java` | `withdrawFee(...)`（`BizType.FEE`，与本金分录分开） |
| `service/LedgerService.java` + impl | `chargeWithdrawFee(...)`、`refundWithdrawFee(...)`（冲正 FEE 分录） |
| `service/Erc20WithdrawService.java` + impl | `prepareWithdraw(..., BigDecimal fee)` 重载（旧 3 参保留） |
| `service/WithdrawApplyService.java` + impl | 6 参 `apply(..., feeRaw, ...)`；净额冻结 → 扣费 → 广播；失败补偿 |
| `model/dto/WithdrawApplyRequest.java` / `controller/WithdrawController.java` | 可选 `feeRaw` 解析与文档 |
| `service/impl/WithdrawRefundServiceImpl.java` | 失败/REPLACED 同时解冻净额 + 冲正手续费 |
| `util/GasCostUtils.java` | `gasUsed × effectiveGasPrice` → ETH 展示额 |
| `mapper/WithdrawRecordMapper.java` | `updateGasCost(...)` |
| `service/impl/WithdrawTrackingServiceImpl.java` / `WithdrawInitRecoveryServiceImpl.java` | 终态确认后回填 `gas_cost` |

---

## 七、测试

| 测试 | 新增/覆盖 |
|---|---|
| `LedgerGroupFactoryTest` | 提币手续费分录方向/子账/金额，`FEE` 与本金 `WITHDRAW` 不同 bizType、同单号各自幂等 |
| `LedgerServiceImplTest` | 手续费扣减余额变化（用户 100→99 / 平台手续费 0→1）；非正数拒绝；失败冲正方向对调（用户 99→100 / 手续费 1→0）；无手续费分录返回 null |
| `WithdrawApplyServiceTest` | 带手续费顺序：prepare(净额 99, fee 1) → freeze 99 → chargeWithdrawFee 1 → broadcast；扣费失败解冻 99 + abort 不广播；手续费 ≥ 总额/负数拒绝；手续费账户非 PLATFORM/币种不符拒绝；无手续费路径不写 FEE |
| `WithdrawRefundServiceImplTest` | 解冻后继续冲正手续费；手续费冲正失败保持 `refund_status=NONE` 重试 |
| `GasCostUtilsTest` | 优先 `effectiveGasPrice`、缺失回退 `gasPrice`、缺字段返回 null 不猜测 |
| `WithdrawTrackingServiceImplTest` | 成功收据回填 gas_cost（0.0006 ETH）；Revert 收据同样回填（0.00042 ETH） |

全量测试：**255 tests, 0 failures, 0 errors, 1 skipped**（跳过项为需本地 Anvil 的端到端用例）。

---

## 八、已知限制

1. **手续费不是费率引擎**：当前由调用方在 `feeRaw` 传入手续费，尚未按币种/档位自动计算。
2. **手续费与本金同币种**：手续费以提币代币计价；若要用 ETH/USDT 收取需引入汇率与额外账户。
3. **gas_cost 只记录真实上链的收据**：节点直接拒绝（未上链）保持 0；被同 nonce 顶替/撤销的原提币
   没有自己的链上收据，保持 0（撤销空交易本身的 gas 属平台操作成本，未单独记账）。
4. **gas_cost 是 ETH 计价**：账本/对账若要按 USDT 计算毛利需外部价格源折算，本 Day 不做。
5. 老数据 `fee`/`gas_cost` 默认 0，无法回填历史真实值。
