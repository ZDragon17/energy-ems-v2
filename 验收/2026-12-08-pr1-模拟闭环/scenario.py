#!/usr/bin/env python3
"""Drive the real platform over loopback HTTP and MQTT and retain evidence."""
import csv
from datetime import datetime, timedelta, timezone
from decimal import Decimal
import json
from pathlib import Path
from queue import Queue
import secrets
import sys
from threading import Event
import time
import traceback
from urllib.error import HTTPError
from urllib.parse import urlparse
from urllib.request import Request, build_opener, ProxyHandler

import bcrypt
import paho.mqtt.client as mqtt
import psycopg2

from run_windows import HOST, METER_SN, SITE_ID

STORAGE_SN = 'ACCEPTANCE-ESS'
MONTH = '2026-11'
SHANGHAI = timezone(timedelta(hours=8))
MONTH_START = datetime(2026, 11, 1, tzinfo=SHANGHAI)
MONTH_END = datetime(2026, 12, 1, tzinfo=SHANGHAI)
SPIKE = datetime(2026, 11, 17, 10, 0, tzinfo=SHANGHAI)


def poll(action, accept, label, timeout=25, interval=0.5):
    end = time.monotonic() + timeout
    while True:
        value = action()
        if accept(value):
            return value
        if time.monotonic() >= end:
            raise AssertionError(f'{label}: last observation {value!r}')
        time.sleep(interval)


def matches(actual, expected, label):
    if actual != expected:
        raise AssertionError(f'{label}: expected {expected!r}, observed {actual!r}')


def stamp(moment=None):
    return int((moment or datetime.now(SHANGHAI)).timestamp() * 1000)


class Device:
    def __init__(self, sn, port):
        self.sn = sn
        self.port = port
        self.power = 0
        self.commands = Queue()
        self.subscribed = Event()
        self.client = mqtt.Client(mqtt.CallbackAPIVersion.VERSION2, client_id=sn)
        self.client.on_connect = self.on_connect
        self.client.on_subscribe = self.on_subscribe
        self.client.on_message = self.on_message

    def on_connect(self, client, userdata, flags, reason, properties):
        if reason == 0:
            client.subscribe(f'energy/{self.sn}/command', qos=1)

    def on_subscribe(self, client, userdata, mid, reasons, properties):
        if reasons and all(not reason.is_failure for reason in reasons):
            self.subscribed.set()

    def on_message(self, client, userdata, message):
        self.commands.put(json.loads(message.payload))

    def connect(self):
        self.subscribed.clear()
        self.client.connect(HOST, self.port, keepalive=15)
        self.client.loop_start()
        if not self.subscribed.wait(10):
            raise TimeoutError(f'{self.sn} MQTT subscription')

    def disconnect(self):
        self.client.disconnect()
        self.client.loop_stop()

    def publish(self, suffix, data):
        delivery = self.client.publish(f'energy/{self.sn}/{suffix}', json.dumps(data, separators=(',', ':')), qos=1)
        delivery.wait_for_publish(timeout=10)
        if not delivery.is_published():
            raise TimeoutError(f'{self.sn} MQTT PUBACK for {suffix}')

    def telemetry(self, **metrics):
        tick = stamp()
        self.publish('telemetry', [{'metric': key, 'value': value, 'ts': tick} for key, value in metrics.items()])

    def ack(self, command):
        ack = {'requestId': command['requestId'], 'status': 'success', 'sn': self.sn}
        self.publish('command/ack', ack)
        return ack


class Acceptance:
    def __init__(self, url, pg_port, mqtt_port, offline_cycle, output):
        endpoint = urlparse(url)
        matches((endpoint.scheme, endpoint.hostname), ('http', HOST), 'HTTP loopback guard')
        self.url = url
        self.http = build_opener(ProxyHandler({}))
        self.token = None
        self.offline_cycle = offline_cycle
        self.output = output
        self.db = psycopg2.connect(host=HOST, port=pg_port, user='simulation', dbname='acceptance')
        self.meter = Device(METER_SN, mqtt_port)
        self.storage = Device(STORAGE_SN, mqtt_port)
        self.results = {}

    def evidence(self, event, **detail):
        row = {'at': datetime.now(SHANGHAI).isoformat(timespec='milliseconds'), 'event': event, **detail}
        with (self.output / 'observations.jsonl').open('a', encoding='utf-8') as output:
            output.write(json.dumps(row, ensure_ascii=False, default=str) + '\n')
        print(f'{row["at"]} {event}', flush=True)

    def http_json(self, path, body=None):
        headers = {'Accept': 'application/json'}
        if body is not None:
            headers['Content-Type'] = 'application/json'
        if self.token:
            headers['Authorization'] = 'Bearer ' + self.token
        request = Request(self.url + path, data=json.dumps(body).encode() if body is not None else None, headers=headers)
        try:
            with self.http.open(request, timeout=90) as response:
                return response.status, json.load(response, parse_float=Decimal)
        except HTTPError as response:
            return response.code, json.load(response, parse_float=Decimal)

    def api(self, path, body=None):
        status, reply = self.http_json(path, body)
        if status != 200 or reply.get('code') != 0:
            raise AssertionError(f'{path}: HTTP {status}, business code {reply.get("code")}: {reply.get("message")}')
        return reply.get('data')

    def setup(self):
        password = secrets.token_urlsafe(24) + 'A1!'
        password_hash = bcrypt.hashpw(password.encode(), bcrypt.gensalt(rounds=10, prefix=b'2a')).decode()
        with self.db, self.db.cursor() as c:
            c.execute("SELECT extversion FROM pg_extension WHERE extname='timescaledb'")
            extension = c.fetchone()
            c.execute('SHOW timezone')
            matches(c.fetchone()[0], 'Asia/Shanghai', 'database session time zone')
            c.execute("SELECT version, success FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1")
            matches(c.fetchone(), ('100', True), 'latest Flyway version')
            c.execute("SELECT count(*) FROM flyway_schema_history WHERE version IS NOT NULL AND success")
            migration_count = c.fetchone()[0]
            c.execute("INSERT INTO sys_user(tenant_id,username,password,nickname,status,password_changed) VALUES (1,'simulation-admin',%s,'Simulation',1,true) RETURNING id", (password_hash,))
            c.execute('INSERT INTO sys_user_role(user_id,role_id) VALUES (%s,1)', (c.fetchone()[0],))
            c.execute("INSERT INTO site(id,tenant_id,name,type) VALUES (%s,1,'Simulation acceptance','factory')", (SITE_ID,))
            c.execute("INSERT INTO tariff_scheme(tenant_id,site_id,name,mode,effective_date) VALUES (1,%s,'Simulation TOU','tou',%s) RETURNING id", (SITE_ID, MONTH_START.date()))
            scheme = c.fetchone()[0]
            c.executemany('INSERT INTO tariff_tou_period(scheme_id,period_type,start_time,end_time,price) VALUES (%s,%s,%s,%s,%s)',
                          [(scheme, 'valley', '00:00', '08:00', '.20'), (scheme, 'peak', '08:00', '12:00', '1.00'),
                           (scheme, 'flat', '12:00', '24:00', '.50')])
            c.execute("INSERT INTO tariff_demand(scheme_id,price_per_kw,demand_type) VALUES (%s,38,'max')", (scheme,))
        self.db.set_session(readonly=True, autocommit=True)
        self.token = self.api('/api/auth/login', {'username': 'simulation-admin', 'password': password})['token']
        self.evidence('runtime', url=self.url, profile='prod', timezone='Asia/Shanghai', postgres=self.db.server_version,
                      timescaledb=extension[0] if extension else None, flyway_version='100', migration_count=migration_count)
        self.ids = {}
        manufacturer = self.api('/api/devices/catalog/manufacturers', {'name': 'Simulation'})['id']
        for device, category in ((self.meter, 'meter'), (self.storage, 'pcs')):
            product = self.api('/api/devices/products', {'name': device.sn, 'category': category,
                                                        'manufacturerId': manufacturer})
            self.ids[device.sn] = self.api('/api/devices', {'siteId': SITE_ID, 'productId': product['id'],
                                                            'sn': device.sn, 'name': device.sn, 'protocol': 'mqtt'})['id']
            device.connect()
            device.telemetry(activePower=device.power)
        rule = self.api('/api/alert/rules', {'siteId': SITE_ID, 'deviceId': self.ids[STORAGE_SN],
                       'metric': 'temperature', 'op': 'gt', 'threshold': 50, 'level': 'urgent', 'messageTpl': '模拟储能温度超限'})
        self.evidence('fixtures', site=SITE_ID, devices=self.ids, tariff=scheme, rule=rule)
        for device in (self.meter, self.storage):
            observed = poll(lambda: self.device(device), lambda row: row['status'] == 'online', 'initial online')
            self.evidence('initial-online', sn=device.sn, status=observed['status'], lastHeartbeat=observed['lastHeartbeat'])

    def device(self, device):
        return self.api(f'/api/devices/{self.ids[device.sn]}')

    def state(self, device):
        return self.api(f'/api/devices/{self.ids[device.sn]}/state')

    def alerts(self):
        return self.api(f'/api/alert/records?siteId={SITE_ID}&size=100')['records']

    def command(self, code, timeout_ms):
        return self.api(f'/api/devices/{self.ids[STORAGE_SN]}/command', {'functionCode': code, 'timeoutMs': timeout_ms})

    def command_state(self, command_id):
        return self.api(f'/api/devices/{self.ids[STORAGE_SN]}/commands/{command_id}')

    def roundtrip(self, code, power):
        command_id = self.command(code, 15000)
        message = self.storage.commands.get(timeout=10)
        pending = self.command_state(command_id)
        matches((pending['result'], pending['requestId'], message['functionCode']), ('pending', message['requestId'], code), code)
        self.storage.power = power
        ack = self.storage.ack(message)
        self.storage.telemetry(activePower=power, soc=57, temperature=25)
        final = poll(lambda: self.command_state(command_id), lambda row: row['result'] != 'pending', 'success ACK')
        matches((final['result'], bool(final.get('ackTime'))), ('success', True), code)
        state = poll(lambda: self.state(self.storage), lambda row: Decimal(row.get('activePower', '-999')) == power, 'device power')
        self.evidence('command-roundtrip', mqtt_command=message, pending=pending, mqtt_ack=ack, result=final, expected_power_kw=power, state=state)

    def commands_and_disconnect(self):
        self.roundtrip('start', 12)
        self.roundtrip('stop', 0)
        command_id = self.command('start', 2000)
        message = self.storage.commands.get(timeout=10)
        matches(message['requestId'], self.command_state(command_id)['requestId'], 'withheld ACK request')
        self.storage.power = 12
        self.storage.telemetry(activePower=self.storage.power, soc=57, temperature=25)
        failed = poll(lambda: self.command_state(command_id), lambda row: row['result'] != 'pending', 'ACK timeout')
        matches((failed['result'], failed['errorCode'], failed.get('ackTime')), ('failed', 'ACK_TIMEOUT', None), 'ACK timeout')
        ack = self.storage.ack(message)
        poll(lambda: (self.output / 'platform.log').read_text(encoding='utf-8', errors='replace'),
             lambda text: f'conflict/late, terminal state kept: logId={command_id},' in text, 'late ACK processed')
        matches(self.command_state(command_id), failed, 'late ACK terminal state')
        state = poll(lambda: self.state(self.storage), lambda row: Decimal(row.get('activePower', '-999')) == self.storage.power,
                     'actual device output after ACK timeout')
        self.evidence('ack-timeout', mqtt_command=message, result=failed, late_mqtt_ack=ack,
                      simulated_power_kw=self.storage.power, state=state, alert_records=self.alerts())
        self.roundtrip('stop', 0)
        self.storage.telemetry(activePower=self.storage.power, temperature=55)
        hot = poll(self.alerts, lambda rows: any(row['metric'] == 'temperature' for row in rows), 'actual telemetry alarm')
        self.evidence('telemetry-alarm', records=hot)
        before = self.device(self.storage)
        self.storage.disconnect()
        self.disconnected_at = time.monotonic()
        self.evidence('device-disconnected', lastHeartbeat=before['lastHeartbeat'], status=before['status'],
                      simulated_power_kw=self.storage.power, expected_detection_seconds=self.offline_cycle * 300)

    def billing(self):
        intervals = (MONTH_END - MONTH_START) // timedelta(minutes=15)
        rows = []
        expected_days = {}
        running = 1000
        with (self.output / 'meter-input.csv').open('w', newline='', encoding='utf-8') as data:
            writer = csv.writer(data)
            writer.writerow(['timestamp_shanghai', 'epoch_ms', 'metric', 'value'])
            def point(tick, metric, value):
                writer.writerow([tick.isoformat(), stamp(tick), metric, value])
                rows.append({'ts': stamp(tick), 'metric': metric, 'value': value})

            for idx in range(intervals):
                tick = MONTH_START + timedelta(minutes=15 * idx)
                point(tick, 'importKwh', running)
                increment = 16 if tick == SPIKE else 10
                running += increment
                period = 'valley' if tick.hour < 8 else 'peak' if tick.hour < 12 else 'flat'
                day = expected_days.setdefault(tick.date().isoformat(), {'valley': 0, 'peak': 0, 'flat': 0})
                day[period] += increment
                for offset in (0, 5, 10):
                    point(tick + timedelta(minutes=offset), 'activePower', 112 if tick == SPIKE and offset == 5 else 40)
            point(MONTH_END, 'importKwh', running)
            point(MONTH_END, 'activePower', 40)

        def energy_fee(day):
            return day['valley'] * Decimal('.20') + day['peak'] + day['flat'] * Decimal('.50')

        expected = {'kwh': running - 1000, 'peakKwh': sum(day['peak'] for day in expected_days.values()),
                    'flatKwh': sum(day['flat'] for day in expected_days.values()),
                    'valleyKwh': sum(day['valley'] for day in expected_days.values()),
                    'energyFee': sum(map(energy_fee, expected_days.values())), 'demandFee': 64 * 38}
        expected['totalFee'] = expected['energyFee'] + expected['demandFee']
        (self.output / 'billing-expected.json').write_text(json.dumps(expected, indent=2, default=str), encoding='utf-8')
        self.evidence('meter-replay-begin', intervals=intervals, frames=len(rows), expected=expected)
        for offset in range(0, len(rows), 128):
            self.meter.publish('telemetry', rows[offset:offset+128])
        def persisted():
            with self.db.cursor() as c:
                c.execute('SELECT metric,count(*),min(time),max(time) FROM device_telemetry WHERE device_sn=%s AND time BETWEEN %s AND %s GROUP BY metric ORDER BY metric',
                          (METER_SN, MONTH_START, MONTH_END))
                return c.fetchall()
        counts = poll(persisted, lambda v: [(row[0], row[1]) for row in v] == [('activePower', intervals*3+1), ('importKwh', intervals+1)],
                      'meter samples persisted', timeout=120)
        with self.db.cursor() as c:
            c.execute('SELECT time, metric, value FROM device_telemetry WHERE device_sn=%s AND time BETWEEN %s AND %s',
                      (METER_SN, MONTH_START, MONTH_END))
            observed = {(stamp(tick), metric): value for tick, metric, value in c.fetchall()}
        matches(observed == {(row['ts'], row['metric']): row['value'] for row in rows}, True, 'all billed timestamps and values match the input')
        self.evidence('meter-replay-persisted', counts=counts, all_timestamps_and_values_match=True)
        body = {'siteId': SITE_ID, 'yyyyMM': MONTH}
        job = self.api('/api/billing/monthly/generate', body)
        monthly = self.api(f'/api/billing/monthly?siteId={SITE_ID}&year=2026')
        bill = next(row for row in monthly if row['billMonth'] == MONTH)
        self.evidence('monthly-billing-observed', job=job, row=bill)
        matches(job['status'], 'success', 'monthly job')
        for key in ('kwh', 'energyFee', 'demandFee', 'totalFee'):
            matches(Decimal(bill[key]), expected[key], key)
        daily = self.api(f'/api/billing/daily?siteId={SITE_ID}&start=2026-11-01&end=2026-11-30&size=40')['records']
        (self.output / 'daily-bills.json').write_text(json.dumps(daily, indent=2, default=str), encoding='utf-8')
        matches({row['billDate'] for row in daily}, set(expected_days), 'complete set of daily bills')
        matches(len(daily), len(expected_days), 'daily row count')
        for row in daily:
            day = expected_days[row['billDate']]
            for key in ('valley', 'peak', 'flat'):
                matches(Decimal(row[key + 'Kwh']), day[key], f'{row["billDate"]} {key}')
            matches(Decimal(row['kwh']), sum(day.values()), f'{row["billDate"]} kwh')
            matches(Decimal(row['energyFee']), energy_fee(day), f'{row["billDate"]} energyFee')
        matches(self.api('/api/billing/monthly/generate', body)['id'], job['id'], 'monthly replay idempotence')
        matches(self.api(f'/api/billing/monthly?siteId={SITE_ID}&year=2026'), monthly, 'unchanged monthly bills on re-request')
        self.evidence('monthly-billing-reconciled', expected=expected, maximum_15_min_kw=64, daily_rows=len(daily), idempotent_job=job['id'])

    def offline(self):
        observed = poll(lambda: self.device(self.storage), lambda row: row['status'] == 'offline', 'device offline scan',
                        timeout=(self.offline_cycle + 1) * 300 + 15, interval=5)
        status, reply = self.http_json(f'/api/devices/{self.ids[STORAGE_SN]}/command', {'functionCode': 'start'})
        matches(reply.get('code') != 0 and 'offline' in reply.get('message', ''), True, 'offline command rejected')
        self.evidence('offline-observed', elapsed_seconds=round(time.monotonic()-self.disconnected_at, 1),
                      device_status=observed['status'], lastHeartbeat=observed['lastHeartbeat'], state=self.state(self.storage),
                      command_http=status, command_response=reply, alert_records=self.alerts(), simulated_power_kw=self.storage.power)
        self.storage.connect()
        self.storage.telemetry(activePower=self.storage.power, temperature=25)
        online = poll(lambda: self.device(self.storage), lambda row: row['status'] == 'online', 'device back online')
        state = poll(lambda: self.state(self.storage), lambda row: Decimal(row.get('activePower', '-999')) == self.storage.power, 'state restored')
        self.evidence('device-reconnected', status=online['status'], lastHeartbeat=online['lastHeartbeat'], state=state, alert_records=self.alerts())

    def check(self, name, action):
        try:
            action()
        except Exception:
            self.results[name] = 'failed'
            self.evidence('check-failed', name=name, error=traceback.format_exc())
        else:
            self.results[name] = 'passed'
            self.evidence('check-passed', name=name)

    def run(self):
        try:
            self.setup()
            self.check('device commands and disconnect', self.commands_and_disconnect)
            self.check('month billing', self.billing)
            if hasattr(self, 'disconnected_at'):
                self.check('offline and reconnect', self.offline)
            else:
                self.results['offline and reconnect'] = 'blocked'
        finally:
            self.evidence('results', checks=self.results)
            for device in (self.meter, self.storage):
                device.disconnect()
            self.db.close()
        return 0 if all(value == 'passed' for value in self.results.values()) else 1


if __name__ == '__main__':
    url, postgres, mqtt_port, cycle, evidence_dir = sys.argv[1:]
    sys.exit(Acceptance(url, int(postgres), int(mqtt_port), int(cycle), Path(evidence_dir)).run())
