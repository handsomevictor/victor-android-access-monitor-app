# 测试数据

| 目录 | 内容 | 提交 |
|---|---|---|
| `fixtures/raw/` | `scripts/probe.sh` 和自检页从真机导出的原始输出 | **绝不提交**（已被 `.gitignore` 忽略） |
| `fixtures/sanitized/` | 从原始输出里手工截取并脱敏的小样本，给解析器测试用 | 提交 |

## 脱敏规则

- 第三方 App 的包名换成 `com.example.app1`、`com.example.app2`…。系统包名（`com.android.*`）可以保留。
- 删除: 设备序列号、IMEI、Android ID、账号和邮箱、手机号、Wi-Fi 名称、IP 和 MAC 地址、设备指纹里能定位到个人的部分。
- 时间不保留真实值: 时间戳、日期、"多久以前"、时长、次数都换成编的（可以保留先后顺序，以及是不是 0）。不用"整体平移一个偏移量"的办法: 偏移量一旦被人知道，真实时间就能算回来。
- 编的时间要早于两年前。`scripts/check-no-private-data.sh` 会拦住样本里最近两年内的时间。
- 每个样本只保留测试需要的那几段，不要整份文件。
- 提交前运行 `scripts/check-no-private-data.sh`。
