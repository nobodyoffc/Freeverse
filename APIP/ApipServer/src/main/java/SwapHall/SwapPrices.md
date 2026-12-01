# swapPrice 接口说明

接口路径：`/swapHall/v1/swapPrice`

从 `swap_price` 索引中查询兑换（swap）价格记录，按时间从新到旧排列（先按 `time` 降序，再按 `sid` 升序）。

## 请求方式

| 方式 | 认证 | 参数位置 |
|------|------|----------|
| GET  | 免费，无需认证 | URL 查询字符串，例如 `?sid=xxx&size=20` |
| POST | 加密请求 | 请求体中的 `fcdsl.other` 对象 |

所有参数都是字符串，均为可选。

## 参数

| 参数 | 说明 |
|------|------|
| `sid` | 兑换服务的 ID。指定后只返回该服务的价格记录，此时忽略 `gTick` 和 `mTick`。 |
| `gTick` | 交易对中“货物”一方的代币代码（如 `fch`）。仅在没有 `sid` 时生效。 |
| `mTick` | 交易对中“货币”一方的代币代码。仅在没有 `sid` 时生效，可与 `gTick` 同时使用。 |
| `startTime` | 时间下限（包含）。毫秒级 Unix 时间戳，例如 `1795877919025`。 |
| `endTime` | 时间上限（不包含）。毫秒级 Unix 时间戳。 |
| `size` | 每页最多返回的记录数，默认 50。 |
| `last` | 翻页游标。把上一次返回结果中的 `last` 值（时间和 sid）用逗号连接后传入，即可获取下一页。 |

说明：

- `sid`、`gTick`、`mTick` 会被转换成小写后再匹配。
- 不带任何参数时，返回所有服务中最新的 50 条记录。

## 返回结果

成功时 `data` 为价格记录数组，每条记录包含：

| 字段 | 说明 |
|------|------|
| `id` | 记录 ID |
| `sid` | 兑换服务 ID |
| `gTick` | 货物方代币代码 |
| `mTick` | 货币方代币代码 |
| `gAmt` | 货物方数量 |
| `mAmt` | 货币方数量 |
| `price` | 成交价格 |
| `time` | 时间，毫秒级 Unix 时间戳 |

回复中另外包含：

- `total`：符合条件的记录总数
- `got`：本次返回的记录数
- `last`：本页最后一条记录的排序值，用作下一页请求的 `last` 参数

没有符合条件的记录时，返回错误码 `1011`（数据未找到）。

## 示例

查询某服务最近 20 条价格：

```
GET /swapHall/v1/swapPrice?sid=<服务ID>&size=20
```

查询 fch 在某时间段内的价格：

```
GET /swapHall/v1/swapPrice?gTick=fch&startTime=1795800000000&endTime=1795900000000
```

获取下一页（`last` 取自上一次回复）：

```
GET /swapHall/v1/swapPrice?gTick=fch&last=1795877919025,<sid>
```

POST 方式时，参数放在 `fcdsl.other` 中：

```json
{
  "fcdsl": {
    "other": {
      "gTick": "fch",
      "mTick": "usdt",
      "size": "20"
    }
  }
}
```
