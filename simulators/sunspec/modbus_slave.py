"""SunSpec Modbus TCP 从站（模拟真实 DER 设备，纯标准库）。

模型链严格按 SunSpec 官方定义构建：
  Common(1, L=66) @0 → Inverter(103, L=50) @68
  → [可选 Vendor(65001, L=2) @120，用于验证网关跳过未知模型]
  → Meter(203, L=105) @120/124 → End(0xFFFF, L=0) @227/231
  链必须连续，未知模型开启时后面的基址自动后移。

Modbus TCP 帧按官方 Messaging Implementation Guide V1.0b §3.1.3：
  MBAP 7 字节 >HHHB（TXID/ProtoID/Length/UnitID），端口 502（本模拟用 1503 避开冲突）。
支持 FC03 读寄存器、FC06 写寄存器（用于运行时修改 sunssf，验证网关动态换算）。
异常响应遵循规范 §7：功能码 | 0x80 + 异常码。
"""

from __future__ import annotations

import socketserver
import struct
import threading
from typing import Dict

from sunspec_models import END_MODEL_ID, load_model, Point

# 模型链布局（PDU 地址；对应 4xxxx 显示编号 = 地址 + 40001）。
# 链必须连续：未知厂商模型开启时电表/End 后移，否则留空洞会让 [ID][L] 遍历读到 0。
COMMON_BASE = 0
INVERTER_BASE = 68
VENDOR_MODEL_ID = 65001
VENDOR_BASE = 120
VENDOR_LENGTH = 2


def _enc(point: Point, value) -> dict[int, int]:
    """把工程原始值编码到点位占用的寄存器（大端，16 位一字）。"""
    typ = point.typ.lower()
    if typ == "string":
        data = str(value).encode("ascii", "replace")[: point.size * 2]
        data = data.ljust(point.size * 2, b"\x00")
        return {point.offset + i: (data[2 * i] << 8) | data[2 * i + 1]
                for i in range(point.size)}
    if typ in ("uint32", "acc32", "bitfield32", "int32", "uint64", "int64"):
        nbytes = point.size * 2
        signed = typ.startswith("int")
        raw = int(value) & ((1 << (8 * nbytes)) - 1)
        return {point.offset + i: (raw >> (16 * (point.size - 1 - i))) & 0xFFFF
                for i in range(point.size)}
    return {point.offset: int(value) & 0xFFFF}


class SunSpecRegisterSpace:
    def __init__(self, with_vendor_model: bool = False, peak_w: int = 8560):
        self.registers: Dict[int, int] = {}
        self.lock = threading.RLock()
        self.fault = False
        self.with_vendor_model = with_vendor_model
        self.peak_w = peak_w
        self.models = {mid: load_model(mid) for mid in (1, 103, 203)}
        self.meter_base = VENDOR_BASE + 2 + VENDOR_LENGTH if with_vendor_model else VENDOR_BASE
        self.layout = [(1, COMMON_BASE), (103, INVERTER_BASE), (203, self.meter_base)]
        self.end_base = self.meter_base + 2 + self.models[203].length
        self._build()

    def _write_point(self, mid: int, name: str, value) -> None:
        model = self.models[mid]
        base = dict(self.layout)[mid]
        for offset, word in _enc(model.point(name), value).items():
            self.registers[base + offset] = word

    def _build(self) -> None:
        with self.lock:
            self.registers.clear()
            for mid, base in self.layout:
                model = self.models[mid]
                self.registers[base] = mid
                self.registers[base + 1] = model.length

            self._write_point(1, "Mn", "SunSpec")
            self._write_point(1, "Md", "SIM-103")
            self._write_point(1, "Opt", "")
            self._write_point(1, "Vr", "1.0")
            self._write_point(1, "SN", "SUNSPEC-SIM-001")
            self._write_point(1, "DA", 1)

            if self.with_vendor_model:
                self.registers[VENDOR_BASE] = VENDOR_MODEL_ID
                self.registers[VENDOR_BASE + 1] = VENDOR_LENGTH
                self.registers[VENDOR_BASE + 2] = 0xCAFE
                self.registers[VENDOR_BASE + 3] = 0xBABE

            # SF 只在初始化时写入一次；运行时通过 FC06 修改后不会被 tick 覆盖。
            self._write_point(103, "W_SF", 0)
            self._write_point(103, "Hz_SF", -2)
            self._write_point(103, "WH_SF", 1)   # 1843600 × 10^1 = 18436000 Wh
            self._write_point(103, "DCW_SF", 0)
            self._write_point(103, "Tmp_SF", -1)  # 360 × 10^-1 = 36.0 °C
            self._write_point(103, "PF_SF", -3)
            self._write_point(203, "W_SF", 0)
            self._write_point(203, "Hz_SF", -2)
            self._write_point(203, "TotWh_SF", -1)

            self.tick()

    def tick(self) -> None:
        """推进一个采样周期；只更新动态量，不覆盖运行时改过的 SF 寄存器。"""
        with self.lock:
            w = 0 if self.fault else self.peak_w
            self._write_point(103, "W", w)
            self._write_point(103, "Hz", 5002)
            self._write_point(103, "WH", 1843600)
            self._write_point(103, "DCW", 0 if self.fault else self.peak_w + 20)
            self._write_point(103, "TmpSnk", 360)
            self._write_point(103, "PF", 990)
            self._write_point(103, "St", 6 if self.fault else 4)  # 6=Fault, 4=MPPT
            self._write_point(203, "W", -320 if self.fault else 8264)
            self._write_point(203, "Hz", 5002)
            self._write_point(203, "TotWhImp", 12345600)

            self.registers[self.end_base] = END_MODEL_ID
            self.registers[self.end_base + 1] = 0

    def set_sf(self, model_id: int, name: str, sf: int) -> None:
        """运行时修改 sunssf 寄存器（模拟固件/配置变更），验证网关动态换算。"""
        with self.lock:
            self._write_point(model_id, name, sf)

    def write(self, addr: int, value: int) -> None:
        with self.lock:
            self.registers[addr] = value & 0xFFFF

    def inject_fault(self) -> None:
        with self.lock:
            self.fault = True
            self.tick()

    def read(self, start: int, quantity: int) -> bytes:
        with self.lock:
            return bytes([quantity * 2]) + b"".join(
                (self.registers.get(start + i, 0) & 0xFFFF).to_bytes(2, "big")
                for i in range(quantity))


class SunSpecTCPServer(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True

    def __init__(self, address, space: SunSpecRegisterSpace, verbose: bool = False):
        self.space = space
        self.verbose = verbose
        super().__init__(address, SunSpecModbusHandler)


class SunSpecModbusHandler(socketserver.BaseRequestHandler):
    UNIT_ID = 1
    MAX_REGISTERS = 125  # Modbus 规范 §6.3 上限

    def handle(self) -> None:
        while True:
            header = self._recv_exact(7)
            if header is None:
                return
            tx, proto, length, unit = struct.unpack(">HHHB", header)
            if proto != 0 or length < 2:
                return
            pdu = self._recv_exact(length - 1)
            if pdu is None:
                return
            func = pdu[0]
            if unit != self.UNIT_ID:
                response = self._exception(tx, unit, func, 0x02)
            elif func == 0x03:
                response = self._read_holding(tx, unit, pdu)
            elif func == 0x06:
                response = self._write_single(tx, unit, pdu)
            else:
                response = self._exception(tx, unit, func, 0x01)
            self.request.sendall(response)

    def _recv_exact(self, n: int) -> bytes | None:
        buf = b""
        while len(buf) < n:
            chunk = self.request.recv(n - len(buf))
            if not chunk:
                return None
            buf += chunk
        return buf

    @staticmethod
    def _mbap(tx: int, unit: int, pdu: bytes) -> bytes:
        return struct.pack(">HHHB", tx, 0, len(pdu) + 1, unit) + pdu

    @staticmethod
    def _exception(tx: int, unit: int, func: int, code: int) -> bytes:
        return SunSpecModbusHandler._mbap(tx, unit, bytes([func | 0x80, code]))

    def _read_holding(self, tx: int, unit: int, pdu: bytes) -> bytes:
        if len(pdu) < 5:
            return self._exception(tx, unit, 0x03, 0x03)
        start, quantity = struct.unpack(">HH", pdu[1:5])
        if quantity == 0 or quantity > self.MAX_REGISTERS:
            return self._exception(tx, unit, 0x03, 0x02)
        data = self.server.space.read(start, quantity)
        if self.server.verbose:
            print(f"[slave] FC03 start={start} qty={quantity}", flush=True)
        return self._mbap(tx, unit, bytes([0x03]) + data)

    def _write_single(self, tx: int, unit: int, pdu: bytes) -> bytes:
        if len(pdu) < 5:
            return self._exception(tx, unit, 0x06, 0x03)
        addr, value = struct.unpack(">HH", pdu[1:5])
        self.server.space.write(addr, value)
        if self.server.verbose:
            print(f"[slave] FC06 addr={addr} value={value}", flush=True)
        return self._mbap(tx, unit, pdu[:5])


def start_slave(host: str = "127.0.0.1", port: int = 1503,
                space: SunSpecRegisterSpace = None, verbose: bool = False):
    space = space or SunSpecRegisterSpace()
    server = SunSpecTCPServer((host, port), space, verbose=verbose)
    thread = threading.Thread(target=server.serve_forever, daemon=True,
                              name="sunspec-modbus-slave")
    thread.start()
    return server, space
