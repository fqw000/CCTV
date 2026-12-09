# 花屏问题诊断数据

本目录收录花屏根因诊断所用数据（详见 `docs/04-花屏问题诊断.md`）：

- `oracle_fresh_pairs.json`：对未参与拟合的 fresh 分片逐 NAL 的 wasm 密文→明文对（100 个 NAL）。
- `oracle_pairs_expanded.json`：扩充采集的 oracle 对（292 个，type1 250 / type5 42）。
- `oracle_inputs_expanded.json`：从 20 个分片提取的去重 NAL 输入集。

诊断结论：

1. 解密后剩余花屏主因是 **stride 预测模型准确率不足**，非 SPS/PPS 或时间戳问题。
2. stride 是 wasm 内部动态计算值，非头部字节简单函数；决策树分组交叉验证准确率仅 type1≈55%、type5≈27%。
3. 随机森林 / GBDT / ExtraTrees 等强模型准确率也仅 24%~65%，扩展样本后无本质改善。
4. 根本解决需逆向 wasm 的 stride 计算函数，或设计运行时自适应 stride 探测。

复现脚本思路（Python + sklearn）：

```python
# 对每个 oracle pair, 用 G 变换/TEA 精确扫描出 cell 起点, 取间距众数作为 stride 真值
# 以 NAL 头部字节为特征, 用 GroupKFold 按头部前缀分组做交叉验证
from sklearn.ensemble import RandomForestClassifier
from sklearn.model_selection import GroupKFold, cross_val_score
# X=头部字节, y=stride, groups=头部前缀 -> cross_val_score(...) 评估准确率
```
