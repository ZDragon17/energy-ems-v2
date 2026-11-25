"""Minimal Huawei SUN2000-like Modbus TCP slave for real-protocol debugging.

Emulates the behaviour that matters for an EMS gateway integration:
  - Modbus TCP MBAP framing, unit ID 1, holding registers read with FC03.
  - Vendor register addresses are used verbatim (32080 means PDU address 32080,
    NOT 32079) -- unlike 4xxxx display-number convention.
  - Single FC03 request is capped at 32 registers; larger requests return
    Modbus exception 0x02 (a documented SUN2000 firmware constraint).
  - int32/uint32 values occupy two registers, high word first.
  - Meter data is inside the inverter register space (37113), not a separate slave.

No third-party packages: this runs on a stock Python 3 install.
"""

import math
import socketserver
import struct
import threading
import time
from datetime import datetime
from typing import Dict

from points import POINTS, Point, write_point


class Sun2000RegisterSpace:
    def __init__(self, peak_kw: float = 8.6, daily_kwh: float = 42.0,
                 total_kwh: float = 18436.0, start_hour: int = 6, end_hour: int = 18):
        self.peak_kw = peak_kw
        self.daily_kwh = daily_kwh
        self.total_kwh = total_kwh
        self.start_hour = start_hour
        self.end_hour = end_hour
        self.fault = False
        self.lock = threading.RLock()
        self.registers: Dict[int, int] = {}
        self.ticks = 0
        self.write_log = []
        self.tick()

    def _irradiance(self, now: datetime) -> float:
        hour = now.hour + now.minute / 60.0
        if hour <= self.start_hour or hour >= self.end_hour:
            return 0.0
        return math.sin(math.pi * (hour - self.start_hour) / (self.end_hour - self.start_hour))

    def tick(self, now: datetime = None) -> None:
        """Advance the simulated physical process by one sampling interval."""
        now = now or datetime.now()
        with self.lock:
            self.ticks += 1
            sun = self._irradiance(now)
            active = round(self.peak_kw * sun, 3)
            dc = round(active / 0.97, 3) if active else 0.0
            if self.fault:
                active = dc = 0.0
            # Energy counters integrate slowly; daily counter resets at midnight by
            # the real device, which we do not emulate beyond monotonic growth here.
            self.daily_kwh += active / 3600.0
            self.total_kwh += active / 3600.0

            values = {
                "dcPower": dc,
                "activePower": active,
                "reactivePower": round(active * 0.04, 3),
                "powerFactor": 0.99 if active else 0.0,
                "gridFrequency": 50.02,
                "efficiency": 97.0 if active else 0.0,
                "innerTemp": 25.0 + 11.0 * sun,
                "deviceStatus": 0x0300 if self.fault else (0x0200 if active else 0x0000),
                "faultCode": 0x1234 if self.fault else 0,
                "totalYield": self.total_kwh,
                "dailyYield": self.daily_kwh,
                # Positive = export to grid. Night/load makes it negative (import).
                "gridPower": round(active * 1000 - 320.0, 1),
            }
            for point in POINTS:
                write_point(self.registers, point, values[point.metric])

    def read(self, start: int, quantity: int) -> bytes:
        with self.lock:
            return bytes([quantity * 2]) + b"".join(
                (self.registers.get(start + i, 0) & 0xFFFF).to_bytes(2, "big")
                for i in range(quantity))

    def write(self, addr: int, value: int) -> None:
        with self.lock:
            self.registers[addr] = value & 0xFFFF
            self.write_log.append((addr, value, time.time()))

    def inject_fault(self) -> None:
        with self.lock:
            self.fault = True
            self.tick()


class Sun2000ModbusTCPServer(socketserver.ThreadingTCPServer):
    allow_reuse_address = True
    daemon_threads = True

    def __init__(self, address, space: Sun2000RegisterSpace, verbose: bool = False):
        self.space = space
        self.verbose = verbose
        super().__init__(address, Sun2000ModbusHandler)


class Sun2000ModbusHandler(socketserver.BaseRequestHandler):
    MAX_REGISTERS = 32          # SUN2000 rejects longer FC03 reads with exception 0x02
    UNIT_ID = 1

    def handle(self):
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
                response = self._exception(tx, unit, func, 0x02)  # illegal data address
            elif func == 0x03:
                response = self._read_holding(tx, unit, pdu)
            elif func == 0x06:
                response = self._write_single(tx, unit, pdu)
            else:
                response = self._exception(tx, unit, func, 0x01)  # illegal function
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
        return Sun2000ModbusHandler._mbap(tx, unit, bytes([func | 0x80, code]))

    def _read_holding(self, tx: int, unit: int, pdu: bytes) -> bytes:
        if len(pdu) < 5:
            return self._exception(tx, unit, 0x03, 0x03)
        start, quantity = struct.unpack(">HH", pdu[1:5])
        if quantity == 0 or quantity > self.MAX_REGISTERS:
            return self._exception(tx, unit, 0x03, 0x02)
        data = self.server.space.read(start, quantity)
        if self.server.verbose:
            print(f"[slave] FC03 unit={unit} start={start} qty={quantity}", flush=True)
        return self._mbap(tx, unit, bytes([0x03]) + data)

    def _write_single(self, tx: int, unit: int, pdu: bytes) -> bytes:
        if len(pdu) < 5:
            return self._exception(tx, unit, 0x06, 0x03)
        addr, value = struct.unpack(">HH", pdu[1:5])
        self.server.space.write(addr, value)
        if self.server.verbose:
            print(f"[slave] FC06 unit={unit} addr={addr} value={value}", flush=True)
        return self._mbap(tx, unit, pdu[:5])


def start_slave(host: str = "127.0.0.1", port: int = 1502,
                space: Sun2000RegisterSpace = None, verbose: bool = False):
    space = space or Sun2000RegisterSpace()
    server = Sun2000ModbusTCPServer((host, port), space, verbose=verbose)
    thread = threading.Thread(target=server.serve_forever, daemon=True,
                              name="sun2000-modbus-slave")
    thread.start()
    return server, space
