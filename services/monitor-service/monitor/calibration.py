"""离线构建局部外观参照库。每次只处理同一机位、同一布局和同一座位顺序。"""

import re

import numpy as np

from .appearance import VERSION, _validate


def build_reference(output, samples, *, camera, version, positions, excluded_digests):
    """samples 为 (帧 SHA-256, 对齐的区块, 本帧原始标注) 序列。
    excluded_digests 须包含评分帧及连续确认所依赖的前一帧。文件中不保存帧序号或时间。
    """
    positions = tuple(positions)
    if (
        not camera
        or not version
        or not all(positions)
        or not positions
        or len(set(positions)) != len(positions)
    ):
        raise ValueError("缺少机位、布局或有效位置")
    blocked = set(excluded_digests)
    if not blocked or not all(re.fullmatch("[0-9a-f]{64}", v) for v in blocked):
        raise ValueError("需要冻结评分帧摘要")
    vectors = []
    tags = []
    for digest, patches, labels in samples:
        if not re.fullmatch("[a-f0-9]{64}", digest) or digest in blocked:
            raise ValueError("重复帧或与评估集重合")
        if len(labels) != len(positions):
            raise ValueError("标注数量与布局不符")
        blocked.add(digest)
        vectors.append(patches)
        tags.append(list(labels))
    if not vectors:
        raise ValueError("没有可用的标定区块")
    x = np.stack(vectors)
    y = np.asarray(tags)
    _validate(x, y, x[0], "u" * len(positions))
    np.savez_compressed(
        output, camera=camera, version=version, ids=positions, model=VERSION, vectors=x, classes=y
    )
    return len(vectors)
