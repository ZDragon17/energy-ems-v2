"""Huawei SUN2000 real Modbus register points.

Sources (cross-checked, with known conflicts noted in README-equivalent docstring):
  1. Huawei "Solar Inverter Modbus Interface Definitions" (vendor PDF, revision-dependent)
     - referenced by evcc discussion #1943; the original hosted copy is no longer online.
  2. https://github.com/basking-in-the-sun2000/solar-logger/blob/master/Huawei.default.py
     - concrete addr/registers/scale/type/unit table, matches SUN2000-10KTL-M1 field reports.
  3. https://www.modbuscloud.com/en/knowledge-base/huawei-sun2000-modbus (2026-09)
     - confirms 32080 active power int32 gain 1000, 32085 frequency gain 100,
       32087 temp gain 10, 32089 status enum (0x0200 running, 0x0300 fault),
       32106/32114 yield uint32 gain 100, meter via inverter at 37113.

IMPORTANT addressing rule (Huawei-specific):
  The number in the vendor map IS the protocol address. Read register 32080 at PDU
  address 32080 -- do NOT subtract 1 (that is the 4xxxx display-number convention used
  by some Modbus tools, and is the cause of many "all zeros" reports).

Conflicts found in public material (why a real-device check matters):
  - One blog lists 32080 as phase-A current with 32066 as active power; two other
    independent sources plus the vendor-derived table list 32080 as active power.
    We follow the vendor-derived table and flag the conflict.
  - Meter/battery addresses (37113 / 37760) are firmware dependent; treat as
    "verify by test poll" rather than a guaranteed contract.

Scale convention mapping to this project:
  Huawei gain is a divisor (real = raw / gain). Project `thing_register_map.scale`
  is a power-of-ten divisor (real = raw * 10^-scale), so scale = log10(gain).
"""

from dataclasses import dataclass
from typing import Dict, Iterable, Tuple


@dataclass(frozen=True)
class Point:
    metric: str
    addr: int
    dtype: str          # int16 | uint16 | int32 | uint32
    gain: int           # Huawei fixed gain: real = raw / gain
    unit: str
    desc: str

    @property
    def project_scale(self) -> int:
        """scale used by thing_register_map (raw * 10^-scale = real)."""
        s = 0
        g = self.gain
        while g > 1 and g % 10 == 0:
            g //= 10
            s += 1
        if g != 1:
            raise ValueError(f"gain {self.gain} is not a power of ten")
        return s

    @property
    def words(self) -> int:
        return 2 if self.dtype in ("int32", "uint32") else 1


# Inverter + DTSU666-H meter data, all at unit ID 1 through the inverter.
POINTS: Tuple[Point, ...] = (
    Point("dcPower",       32064, "int32",  1000, "kW",   "DC input power"),
    Point("activePower",   32080, "int32",  1000, "kW",   "AC active power"),
    Point("reactivePower", 32082, "int32",  1000, "kVar", "AC reactive power"),
    Point("powerFactor",   32084, "int16",  1000, "",     "power factor"),
    Point("gridFrequency", 32085, "uint16", 100,  "Hz",   "grid frequency"),
    Point("efficiency",    32086, "uint16", 100,  "%",    "inverter efficiency"),
    Point("innerTemp",     32087, "int16",  10,   "C",    "internal temperature"),
    Point("deviceStatus",  32089, "uint16", 1,    "enum", "0x0200=running, 0x0300=fault"),
    Point("faultCode",     32090, "uint16", 1,    "code", "highest-priority alarm"),
    Point("totalYield",    32106, "uint32", 100,  "kWh",  "accumulated energy yield"),
    Point("dailyYield",    32114, "uint32", 100,  "kWh",  "daily energy yield"),
    Point("gridPower",     37113, "int32",  1,    "W",    "meter grid power (+export / -import)"),
)

BY_METRIC = {p.metric: p for p in POINTS}


def signed(raw: int, bits: int) -> int:
    mask = (1 << bits) - 1
    raw &= mask
    return raw - (1 << bits) if raw & (1 << (bits - 1)) else raw


def write_point(registers: Dict[int, int], point: Point, value: float) -> None:
    """Write a point into a 16-bit register map, high word first (Huawei big-endian)."""
    raw = int(round(value * point.gain))
    bits = 32 if point.words == 2 else 16
    raw &= (1 << bits) - 1
    words = [(raw >> 16) & 0xFFFF, raw & 0xFFFF] if bits == 32 else [raw & 0xFFFF]
    for i, word in enumerate(words):
        registers[point.addr + i] = word


def read_point(registers: Dict[int, int], point: Point) -> float:
    """Read and scale a point from a 16-bit register map."""
    words = [registers.get(point.addr + i, 0) for i in range(point.words)]
    if point.words == 2:
        raw = (words[0] << 16) | words[1]
        raw = signed(raw, 32) if point.dtype == "int32" else raw
    else:
        raw = signed(words[0], 16) if point.dtype == "int16" else words[0]
    return raw / point.gain


def read_block(registers: Dict[int, int], start: int, quantity: int) -> bytes:
    """Build a Modbus FC03 payload: byte count + big-endian 16-bit words."""
    values = [registers.get(start + i, 0) & 0xFFFF for i in range(quantity)]
    return bytes([quantity * 2]) + b"".join(v.to_bytes(2, "big") for v in values)


def crc16(data: bytes) -> int:
    """Modbus CRC-16 (poly 0xA001, init 0xFFFF), low byte first on the wire."""
    crc = 0xFFFF
    for b in data:
        crc ^= b
        for _ in range(8):
            crc = (crc >> 1) ^ 0xA001 if crc & 1 else crc >> 1
    return crc & 0xFFFF


def rtu_fc03_response(unit: int, start: int, words: Iterable[int]) -> bytes:
    """Build a real Modbus RTU FC03 response frame as an inverter would emit it."""
    words = list(words)
    body = bytes([unit, 0x03, len(words) * 2]) + b"".join(
        (w & 0xFFFF).to_bytes(2, "big") for w in words)
    crc = crc16(body)
    return body + bytes([crc & 0xFF, crc >> 8])
