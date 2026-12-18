"""TN-B-001 离线复算。python tests/test_b_accuracy.py <标注与预测逐帧对齐的.jsonl>

每行 camera、sample、digest（帧 SHA-256）、expected、predicted。逐座顺序相同，
f / p / c / u 依次为可用、有人、物品占座、未知。调用方须冻结独立集并核对来源。
退出 0 仅表明输入上的数值达到阈值，无法证明标签独立或模型适用性。
"""

import json
import re
from argparse import ArgumentParser
from fractions import Fraction
from pathlib import Path

KEYS = "fpcu"


def score(frames):
    seen, hashes = set(), set()
    matrix = [[0] * 4 for _ in KEYS]
    for frame in frames:
        key = (frame["camera"], frame["sample"])
        digest = frame["digest"]
        if not isinstance(key[0], str) or not key[0].strip() or type(key[1]) is not int or key[1] < 0:
            raise ValueError("机位或采样序号无效")
        if not isinstance(digest, str) or not re.fullmatch("[a-f0-9]{64}", digest):
            raise ValueError("帧摘要无效")
        if key in seen or digest in hashes:
            raise ValueError("重复采样或重复画面")
        seen.add(key)
        hashes.add(digest)
        actual, output = frame["expected"], frame["predicted"]
        if (
            not isinstance(actual, str)
            or not isinstance(output, str)
            or not actual
            or len(actual) != len(output)
        ):
            raise ValueError("逐座标注和预测长度不一致")
        for a, b in zip(actual, output, strict=True):
            matrix[KEYS.index(a)][KEYS.index(b)] += 1
    if not all(map(sum, matrix)):
        raise ValueError("测试集未覆盖全部四态")
    rates = [
        Fraction(2 * matrix[i][i], sum(matrix[i]) + sum(row[i] for row in matrix)) for i in range(4)
    ]
    macro = sum(rates) / 4
    return dict(
        frames=len(seen),
        seats=sum(map(sum, matrix)),
        order=KEYS,
        matrix=matrix,
        f1Percent=[round(float(r * 100), 3) for r in rates],
        macroF1Percent=round(float(100 * macro), 4),
        meets85=macro >= Fraction(85, 100),
    )


def test_calculation():
    sample = dict(camera="x", sample=0, digest="a" * 64, expected="fpcu", predicted="fpfu")
    row = score([sample])
    assert row["matrix"][2] == [1, 0, 0, 0]
    assert row["f1Percent"] == [66.667, 100, 0, 100]
    assert row["macroF1Percent"] == 66.6667 and not row["meets85"]
    assert score([sample | {"predicted": "fpcu"}])["meets85"]


def test_invalid_inputs():
    import pytest

    sample = dict(camera="x", sample=0, digest="f" * 64, expected="fpcu", predicted="fpcu")
    for case in (
        [],
        [sample, sample],
        [sample, sample | {"sample": 1}],
        [sample | {"predicted": "fpc"}],
        [sample | {"expected": "fpcx"}],
        [sample | {"expected": "fppp"}],
        [sample | {"digest": "bad"}],
    ):
        with pytest.raises(ValueError):
            score(case)


if __name__ == "__main__":
    parser = ArgumentParser(description="复算四态混淆矩阵和 Macro-F1")
    parser.add_argument("pairs", type=Path)
    with parser.parse_args().pairs.open(encoding="utf-8-sig") as src:
        report = score(json.loads(line) for line in src if line.strip())
    print(json.dumps(report))
    raise SystemExit(0 if report["meets85"] else 1)
