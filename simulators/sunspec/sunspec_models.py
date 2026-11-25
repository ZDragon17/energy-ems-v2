"""SunSpec 官方模型定义加载与解码（网关侧，纯标准库）。

模型定义直接来自 SunSpec Alliance 官方仓库 https://github.com/sunspec/models
的 json/model_*.json，不在本文件里手工维护点位——避免"博客点位表"漂移。

关键点：
- 模型 = [ID(1寄存器)][L(1寄存器)] + L 个数据寄存器；L 不含头两寄存器。
- 点位偏移由 JSON points 顺序累加得到，16/32 位混排，不是固定每指标 2 寄存器。
- sunssf 类型的点位是 scale factor，工程值 = 原始值 × 10^SF，SF 运行时从寄存器读。
"""

from __future__ import annotations

import json
import os
from dataclasses import dataclass
from decimal import Decimal
from typing import Any

MODELS_DIR = os.path.join(os.path.dirname(os.path.abspath(__file__)), "models")
END_MODEL_ID = 0xFFFF
SUNSSF_TYPES = {"sunssf"}


@dataclass(frozen=True)
class Point:
    name: str
    offset: int
    typ: str
    size: int
    sf: str | None
    units: str
    desc: str


@dataclass(frozen=True)
class ModelDef:
    mid: int
    label: str
    points: tuple[Point, ...]
    length: int  # 头之后的寄存器数（JSON 里的 L）

    def point(self, name: str) -> Point:
        for p in self.points:
            if p.name == name:
                return p
        raise KeyError(f"model {self.mid} 无点位 {name}")


def load_model(mid: int) -> ModelDef:
    path = os.path.join(MODELS_DIR, f"model_{mid}.json")
    with open(path, encoding="utf-8") as f:
        group = json.load(f)["group"]
    points: list[Point] = []
    offset = 0
    for raw in group["points"]:
        points.append(Point(
            name=raw["name"],
            offset=offset,
            typ=raw["type"],
            size=int(raw["size"]),
            sf=raw.get("sf"),
            units=raw.get("units", ""),
            desc=raw.get("desc", ""),
        ))
        offset += int(raw["size"])
    total = offset
    if total < 2:
        raise ValueError(f"model {mid} 寄存器数异常: {total}")
    return ModelDef(mid=mid, label=group.get("label", ""),
                    points=tuple(points), length=total - 2)


def _u16(word: int) -> int:
    return word & 0xFFFF


def _i16(word: int) -> int:
    v = word & 0xFFFF
    return v - 0x10000 if v >= 0x8000 else v


def raw_value(words: dict[int, int], point: Point) -> Any:
    """从寄存器字典按点位类型取原始值（不做 SF 换算）。"""
    base = point.offset
    try:
        w0 = words[base]
    except KeyError as e:
        raise KeyError(f"点位 {point.name} 偏移 {base} 不在读取块内") from e

    typ = point.typ.lower()
    if typ in ("uint16", "enum16", "pad"):
        return _u16(w0)
    if typ in ("int16", "sunssf"):
        return _i16(w0)
    if typ in ("uint32", "acc32", "bitfield32"):
        return (_u16(w0) << 16) | _u16(words[base + 1])
    if typ == "int32":
        v = (_u16(w0) << 16) | _u16(words[base + 1])
        return v - 0x100000000 if v >= 0x80000000 else v
    if typ in ("uint64", "int64"):
        v = 0
        for i in range(4):
            v = (v << 16) | _u16(words[base + i])
        if typ == "int64" and v >= 0x8000000000000000:
            v -= 0x10000000000000000
        return v
    if typ == "string":
        data = bytearray()
        for i in range(point.size):
            word = _u16(words[base + i])
            data.append((word >> 8) & 0xFF)
            data.append(word & 0xFF)
        return data.decode("ascii", errors="replace").rstrip("\x00 ").strip()
    if typ == "float32":
        import struct
        packed = bytes((_u16(words[base + i]) >> 8, _u16(words[base + i]) & 0xFF)
                       for i in range(2))
        return struct.unpack(">f", packed)[0]
    raise ValueError(f"未支持的 SunSpec 类型: {point.typ} ({point.name})")


def engineer_value(model: ModelDef, point: Point, words: dict[int, int]) -> Decimal | int | str:
    """工程值 = 原始值 × 10^SF；SF 从同一模型的 sunssf 点位实时读取。"""
    raw = raw_value(words, point)
    if point.sf is None or isinstance(raw, str):
        return raw
    sf_point = model.point(point.sf)
    if sf_point.typ.lower() not in SUNSSF_TYPES:
        raise ValueError(f"{point.name} 的 sf={point.sf} 不是 sunssf 类型")
    sf = int(raw_value(words, sf_point))
    if not -10 <= sf <= 10:
        raise ValueError(f"{point.sf} 异常: {sf}，拒绝换算（避免量纲错误污染金额）")
    return Decimal(str(raw)) * (Decimal(10) ** sf)


def model_chain(words: dict[int, int], base: int = 0, max_models: int = 32) -> list[tuple[int, int, int]]:
    """遍历 [ID][L] 模型链，返回 (模型ID, L, 起始偏移)。遇到 End Model 结束。

    读到未知 ID 时调用方按 L 跳过即可——这是 SunSpec 前向兼容的核心机制。
    """
    chain: list[tuple[int, int, int]] = []
    offset = base
    for _ in range(max_models):
        if offset + 2 > max(words) + 1:
            raise ValueError("模型链在读取块内不完整（缺 [ID][L] 头）")
        mid = _u16(words[offset])
        length = _u16(words[offset + 1])
        if mid == END_MODEL_ID:
            if length != 0:
                raise ValueError(f"End Model 的 L 必须为 0，实际 {length}")
            chain.append((mid, length, offset))
            return chain
        if length == 0:
            raise ValueError(f"模型 {mid} 的 L=0，无法继续遍历")
        chain.append((mid, length, offset))
        offset += 2 + length
    raise ValueError(f"模型链超过 {max_models} 个仍未遇到 End Model")
