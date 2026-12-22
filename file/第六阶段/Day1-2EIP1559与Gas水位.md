# Day 1-2：EIP-1559 与 Gas 水位

> 对应 18 周计划第 6 周 Day 1-2
> 目标：理解 EIP-1559 三个价格字段与 `baseFee` 销毁；给出“按笔数”的 Gas 水位阈值；列出三处代码改造点
> 产出：水位/EIP-1559 纯计算器 + 两个只读接口 + 改造点清单与阈值公式

---

## 一、EIP-1559 三个数字

```text
用户签名时给两个上限：
  maxPriorityFeePerGas  给验证者的小费（竞价）
  maxFeePerGas          单价总上限

实际结算：
  baseFee               协议收取并销毁（不归验证者）
  effectivePriority = min(maxPriorityFeePerGas, maxFeePerGas - baseFee)
  实际单价 = baseFee + effectivePriority
```

常用估算：

```text
maxFeePerGas = 2 × baseFee + maxPriorityFeePerGas
```

红线：**`maxFeePerGas < baseFee` 的交易直接进不了块**——发送前必须拒绝，
不能等节点报错。`Eip1559FeeCalculator.requireSendable` 就是这道闸门。

与 legacy 的区别：

| 维度 | legacy（当前提币） | EIP-1559（type-2） |
|---|---|---|
| 字段 | 单个 `gasPrice` | `maxFeePerGas` + `maxPriorityFeePerGas` |
| 基础费 | 全部给矿工/验证者 | `baseFee` 销毁，只有小费给验证者 |
| 价格波动 | 用户猜一个价 | 用两个上限表达“愿意付多少” |
| 提价 | `gasPrice × 1.125` | `priorityFee × 1.25`，`maxFee` 同步上调 |

本次 Day 只做**计算与查询**；真正的 type-2 签名重载留到第 7 周 Day 3-4，
旧 legacy 调用方保持零改动。

---

## 二、三处改造点（Day 1-2 盘点）

| # | 位置 | 现状 | 改造方向 |
|---|---|---|---|
| 1 | `ChainServiceImpl.getBalance` / `ChainService` | 只查 ETH 余额；没有 baseFee/priorityFee 入口 | 已补 `baseFee()` 与 `maxPriorityFeePerGas()`；余额接口保持原签名 |
| 2 | `GasRepriceUtils` | 对 legacy `gasPrice` 做 `bump/candidate/cap` | 第 7 周平移到 type-2：只提 `maxPriorityFeePerGas`，`maxFeePerGas` 同步上调；旧函数保留 |
| 3 | `Erc20WithdrawServiceImpl` | `buildErc20Transfer(nonce, gasPrice, gasLimit, ...)` 构造 legacy 交易 | 第 7 周加 type-2 重载，调用方按配置切换；旧方法保留是验收条件 |

**本单元不动**：

- `TransferStreamEngine`：WS 重连/心跳属于事件入口，与 gas 价格无关；
- `TransferEventDecoder`：Input Data 解码是取数手段，不改；
- `DebugTraceService`：trace 只用于取内部转账，不改。

这三处只作为“事件怎么进来/链上怎么取数”的底座，不在本周改造范围内。

---

## 三、Gas 水位阈值：按笔数，不按绝对值

```text
threshold = N × 单笔平均 gas × 当前 gasPrice
N = 50（目标可支撑 50 笔提币）
单笔平均 gas ≈ 60,000（ERC-20 transfer 实测 5-6 万）
```

示例：`gasPrice = 20 gwei` 时

```text
threshold = 50 × 60,000 × 20e9 = 60,000,000,000,000,000 wei = 0.06 ETH
```

为什么不用“0.1 ETH”这种绝对阈值：

- gasPrice 从 10 gwei 涨到 100 gwei，同样 0.1 ETH 能支撑的笔数相差 10 倍；
- 按笔数折算，行情变化时阈值自动跟着变；
- 水位是容量预警，用平均值足够，不需要逐笔估算。

配置：

```yaml
web3:
  gas:
    water-level:
      target-withdrawals: 50     # N
      avg-withdraw-gas: 60000    # 单笔平均 gas
```

---

## 四、本次实现的只读接口

### 4.1 水位

```bash
curl -s http://localhost:8080/api/chain/gas/water-level | jq
```

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "address": "0xf39f...2266",
    "balanceWei": "1000000000000000000",
    "gasPriceWei": "20000000000",
    "avgWithdrawGas": "60000",
    "targetWithdrawals": 50,
    "thresholdWei": "60000000000000000",
    "deficitWei": "0",
    "needsTopUp": false
  }
}
```

- 热钱包地址由 `web3.withdraw.hot-wallet-private-key` 现算，不额外维护地址配置；
- `gasPrice` 用 `GasEstimateService.currentGasPrice()`（含安全系数），阈值偏保守；
- 服务受 `web3.withdraw.enabled=true` 门控，关闭时接口返回明确提示。

### 4.2 EIP-1559 费用建议

```bash
curl -s http://localhost:8080/api/chain/gas/eip1559 | jq
```

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "baseFeeWei": "20000000000",
    "priorityFeeWei": "2000000000",
    "maxFeePerGasWei": "42000000000"
  }
}
```

- `baseFee` 读最新区块 `baseFeePerGas`；链不支持 EIP-1559（字段为空）时明确报错；
- `priorityFee` 读 `eth_maxPriorityFeePerGas`。

---

## 五、代码位置

| 文件 | 职责 |
|---|---|
| `util/GasWaterLevelCalculator.java` | 阈值/缺口纯计算 |
| `util/Eip1559FeeCalculator.java` | `maxFee = 2×baseFee + priority` 与发送前校验 |
| `service/GasInsightService.java` + `impl` | 组装余额、gasPrice、baseFee、priorityFee |
| `controller/GasController.java` | `/api/chain/gas/water-level`、`/api/chain/gas/eip1559` |
| `config/GasProperties.java` | `web3.gas.*` |
| `service/ChainService` + `impl` | 新增 `baseFee()` / `maxPriorityFeePerGas()` |

---

## 六、测试

| 测试 | 用例数 | 覆盖 |
|---|---|---|
| `GasWaterLevelCalculatorTest` | 4 | 公式、缺口、余额充足、非法参数 |
| `Eip1559FeeCalculatorTest` | 4 | 公式、maxFee < baseFee 拒绝、非法参数 |
| `GasInsightServiceImplTest` | 3 | 水位组装、费用组装、未配置私钥 |

---

## 七、与后续 Day 的边界

| 内容 | 本 Day | 后续 |
|---|---|---|
| 水位计算/查询 | ✅ | —— |
| 自动补充 Job、`gas_refill_tx`、独立 nonce | ✅ Day 3-4 | [Day3-4 文档](Day3-4Gas水位Job与补充交易.md) |
| 批量发送限频（10 QPS） | ✅ Day 3-4 | `TransactionSendLimiter` |
| 归集批次 `sweep_batch/item` | ✅ Day 5-6 | [Day5-6 文档](Day5-6归集与实测.md) |
| type-2 签名重载、priority 提价 | ⬜ | 第 7 周 Day 3-4 |
| `fee` / `gas_cost` 列与手续费分录 | ⬜ | 第 7 周 Day 1-2 |

---

## 八、自测

1. **baseFee 去哪了？** 被协议销毁，不给验证者；验证者只拿 `priorityFee`。
2. **`maxFee < baseFee` 会怎样？** 交易无法进块，必须在发送前拒绝，而不是等节点报错。
3. **水位为什么按笔数不按绝对值？** gasPrice 波动时，固定 ETH 数额能支撑的笔数会大幅变化。
4. **补充交易的 nonce 能复用提币计数器吗？** 不能。两条链上动作共用计数器会互抢 nonce，双方都卡；
   第 6 周 Day 3-4 会用独立 nonce 表。
5. **归集 gas 能转嫁给用户吗？** 不能混进用户提币手续费；gas 是平台真实支出，手续费是平台收入，
   两者必须分开记（第 7 周）。