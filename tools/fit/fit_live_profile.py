#!/usr/bin/env python3
"""从 wasm oracle 对拍数据拟合直播 H5E 的 stride，并导出 C++ 决策树函数。"""
import json, collections, importlib.util
import numpy as np
from sklearn.tree import DecisionTreeClassifier
from sklearn.model_selection import train_test_split

ROOT = '/root/.codebuddy/artifact/2f8a7d30-9c21-4f0b-1d91-b59374dc3000/'
OUT = '/workspace/live_stride_generated.inc'
spec = importlib.util.spec_from_file_location('fit', ROOT + 'fit_stride.py')
fit = importlib.util.module_from_spec(spec)
spec.loader.exec_module(fit)


def collect():
    t1, t5 = [], []
    for fn in ['oracle_pairs2_v2.json', 'oracle_pairs3.json']:
        for x in json.load(open(ROOT + fn))['out']:
            if x['diffCount'] == 0:
                continue
            b = bytes(v & 0xff for v in x['before'])
            a = bytes(v & 0xff for v in x['after'])
            if x['type'] == 1:
                mask = fit.cpp_mask(b[:3])
                hits = fit.match_offsets(b, a, mask)
                if len(hits) < 3:
                    continue
                gaps = [hits[i + 1] - hits[i] for i in range(min(len(hits) - 1, 12))]
                s = collections.Counter(gaps).most_common(1)[0][0]
                if s < 4:
                    continue
                t1.append((list(b[:8]), s))
            elif x['type'] == 5:
                key = bytes(b[5:21])
                hits = []
                for o in range(32, min(len(b), len(a)) - 8):
                    if fit.tea_dec_block(b[o:o + 8], key) == bytes(a[o:o + 8]):
                        hits.append(o)
                if len(hits) < 3:
                    continue
                gaps = [hits[i + 1] - hits[i] for i in range(min(len(hits) - 1, 20))]
                s = collections.Counter(gaps).most_common(1)[0][0]
                if s < 8:
                    continue
                t5.append((list(b[5:21]), s))
    return t1, t5


def tree_to_cpp(clf, fn_name, feat_names, indent='  '):
    t = clf.tree_
    lines = []
    # 生成变量声明
    lines.append(f'inline uint32_t {fn_name}(const uint8_t* nal) {{')
    off = 5 if fn_name.endswith('type5_stride') else 0
    for i, nm in enumerate(feat_names):
        lines.append(f'{indent}const int {nm} = nal[{off + i}];')
    lines.append(f'{indent}// decision-tree stride classifier fitted from wasm oracle')
    # 递归生成
    def rec(node, depth):
        pad = indent + '  ' * depth
        if t.children_left[node] == -1:
            vals = np.asarray(t.value[node]).reshape(-1)
            cls = int(clf.classes_[int(np.argmax(vals))])
            lines.append(f'{pad}return {cls};')
            return
        f = feat_names[t.feature[node]]
        thr = t.threshold[node]
        lines.append(f'{pad}if ({f} <= {thr:.1f}) {{')
        rec(t.children_left[node], depth + 1)
        lines.append(f'{pad}}} else {{')
        rec(t.children_right[node], depth + 1)
        lines.append(f'{pad}}}')
    rec(0, 1)
    lines.append('}')
    return '\n'.join(lines)


def main():
    t1, t5 = collect()
    print('type1 samples', len(t1), 'strides', collections.Counter(s for _, s in t1).most_common())
    print('type5 samples', len(t5), 'strides', collections.Counter(s for _, s in t5).most_common())

    X1 = np.array([f for f, _ in t1]); y1 = np.array([s for _, s in t1])
    X5 = np.array([f for f, _ in t5]); y5 = np.array([s for _, s in t5])

    for name, X, y, depth in [('type1', X1, y1, 8), ('type5', X5, y5, 6)]:
        if len(X) < 4:
            continue
        Xtr, Xte, ytr, yte = train_test_split(X, y, test_size=0.25, random_state=42)
        clf = DecisionTreeClassifier(max_depth=depth, random_state=42).fit(Xtr, ytr)
        print(name, 'train', clf.score(Xtr, ytr), 'holdout', clf.score(Xte, yte))
        clf = DecisionTreeClassifier(max_depth=depth, random_state=42).fit(X, y)
        if name == 'type1':
            names = [f'b{i}' for i in range(8)]
            code = tree_to_cpp(clf, 'live_type1_stride', names)
        else:
            names = [f'k{i}' for i in range(16)]
            code = tree_to_cpp(clf, 'live_type5_stride', names)
        if name == 'type1':
            block1 = code
        else:
            block5 = code

    header = '''// 自动生成：直播 H5E stride 分类器（wasm oracle 拟合）
// 用法：在 cctv_h5e_decrypt.hpp 的 namespace cctv_h5e 内 include 本文件。
// 注意：这是经验拟合模型，仅覆盖当前观测到的直播头字节族。
'''
    with open(OUT, 'w') as f:
        f.write(header + '\n' + block1 + '\n\n' + block5 + '\n')
    print('written', OUT)


if __name__ == '__main__':
    main()
