#!/usr/bin/env python3
"""Start the release jar and disposable loopback services for simulation acceptance."""
import argparse
from pathlib import Path
import sys
import socket
import subprocess
import tempfile
import time
from urllib.error import URLError
from urllib.request import urlopen
import zipfile

SITE_ID = 10001
METER_SN = 'ACCEPTANCE-METER'
HOST = '127.0.0.1'
JVM = ['java', '-Duser.timezone=Asia/Shanghai']


def allocate_ports(count):
    sockets = [socket.socket() for _ in range(count)]
    try:
        for sock in sockets:
            sock.bind((HOST, 0))
        return [sock.getsockname()[1] for sock in sockets]
    finally:
        for sock in sockets:
            sock.close()


def wait_for(ready, process, label, timeout=120):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if process.poll() is not None:
            raise RuntimeError(f'{label} exited ({process.returncode})')
        try:
            if ready():
                return
        except OSError:
            pass
        time.sleep(0.5)
    raise RuntimeError(f'{label} readiness timed out')


def listening(port):
    with socket.create_connection((HOST, port), timeout=0.5):
        return True


def http_ready(url):
    try:
        with urlopen(url + '/actuator/health', timeout=2) as response:
            return response.status == 200 and b'"status":"UP"' in response.read()
    except URLError:
        return False


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--jar', type=Path, required=True)
    parser.add_argument('--postgres', type=Path, required=True, help='PostgreSQL installation directory')
    parser.add_argument('--timescale', action='store_true', help='Reproduce the stock TimescaleDB 2.17.2 startup')
    parser.add_argument('--redis', type=Path, required=True, help='redis-server.exe')
    parser.add_argument('--aedes', type=Path, required=True, help='Installed Aedes package directory')
    parser.add_argument('--kafka', type=Path, required=True, help='Kafka 3.8.1 distribution directory')
    parser.add_argument('--evidence', type=Path, required=True, help='A new directory for each run')
    parser.add_argument('--offline-cycle', type=int, choices=(1, 2, 3), default=1,
                        help='Multiples of the fixed 5-minute heartbeat threshold')
    args = parser.parse_args()
    for key in ('jar', 'postgres', 'redis', 'aedes', 'kafka', 'evidence'):
        setattr(args, key, getattr(args, key).resolve())
    args.evidence.mkdir(parents=True, exist_ok=False)
    pg = args.postgres / 'bin'
    has_timescale = (args.postgres / 'share/extension/timescaledb.control').is_file()
    if has_timescale != args.timescale:
        raise RuntimeError('Use --timescale with a TimescaleDB installation, or pass a stock PostgreSQL installation')
    with zipfile.ZipFile(args.jar) as jar:
        if not any('/V100__' in name for name in jar.namelist()):
            raise RuntimeError('Release jar has no V100 migration')

    run = Path(tempfile.mkdtemp(prefix='ems-simulation-'))
    print(f'Runtime directory: {run}', flush=True)
    postgres, redis, mqtt, kafka, controller, http = allocate_ports(6)
    url = f'http://{HOST}:{http}'
    processes = []

    def run_command(name, command):
        with (args.evidence / f'{name}.log').open('wb') as log:
            subprocess.run(command, cwd=run, stdout=log, stderr=subprocess.STDOUT, check=True)

    def start(name, command, port=None, ready=None):
        with (args.evidence / f'{name}.log').open('wb') as log:
            process = subprocess.Popen(command, cwd=run, stdout=log, stderr=subprocess.STDOUT)
        processes.append((name, process))
        wait_for(ready or (lambda: listening(port)), process, name)

    try:
        data = run / 'pgdata'
        run_command('initdb', [pg / 'initdb.exe', '-D', data, '-U', 'simulation', '-A', 'trust', '-E', 'UTF8'])
        pg_options = ['-c', 'shared_preload_libraries=timescaledb'] if args.timescale else []
        start('postgres', [pg / 'postgres.exe', '-D', data, '-h', HOST, '-p', str(postgres),
                           '-c', 'timezone=Asia/Shanghai', *pg_options], postgres)
        run_command('createdb', [pg / 'createdb.exe', '-h', HOST, '-p', str(postgres), '-U', 'simulation', 'acceptance'])
        start('redis', [args.redis, '--bind', HOST, '--port', str(redis), '--save', '', '--appendonly', 'no'], redis)
        start('mqtt', ['node', '-e', 'const broker = require(process.argv[1])(); '
                       'require("node:net").createServer(broker.handle).listen(+process.argv[2], "127.0.0.1");',
                       args.aedes, str(mqtt)], mqtt)
        config = run / 'kafka.properties'
        config.write_text(f'''process.roles=broker,controller
node.id=1
controller.quorum.voters=1@{HOST}:{controller}
listeners=PLAINTEXT://{HOST}:{kafka},CONTROLLER://{HOST}:{controller}
advertised.listeners=PLAINTEXT://{HOST}:{kafka}
controller.listener.names=CONTROLLER
listener.security.protocol.map=CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT
inter.broker.listener.name=PLAINTEXT
log.dirs={(run / 'kafka-data').as_posix()}
num.partitions=1
offsets.topic.replication.factor=1
transaction.state.log.replication.factor=1
transaction.state.log.min.isr=1
group.initial.rebalance.delay.ms=0
''', encoding='utf-8')
        kafka_java = JVM + ['-Xmx512m', '-Dlog4j.configuration=' + (args.kafka / 'config/log4j.properties').as_uri(),
                            '-cp', str(args.kafka / 'libs/*')]
        cluster = subprocess.check_output(kafka_java + ['kafka.tools.StorageTool', 'random-uuid'], cwd=run, text=True).strip().splitlines()[-1]
        run_command('kafka-format', kafka_java + ['kafka.tools.StorageTool', 'format', '-t', cluster, '-c', config])
        start('kafka', kafka_java + ['kafka.Kafka', config], kafka)
        start('platform', JVM + ['-Xmx768m', f'-DLOG_PATH={(run / "logs").as_posix()}', '-jar', args.jar,
                                 '--spring.profiles.active=prod', f'--server.address={HOST}', f'--server.port={http}',
                                 f'--DB_URL=jdbc:postgresql://{HOST}:{postgres}/acceptance?reWriteBatchedInserts=true',
                                 '--DB_USER=simulation', '--DB_PASSWORD=', f'--REDIS_HOST={HOST}',
                                 f'--REDIS_PORT={redis}', '--REDIS_PASSWORD=', '--mqtt.enabled=true',
                                 f'--mqtt.broker=tcp://{HOST}:{mqtt}', '--mqtt.command-ack-enabled=true',
                                 '--mqtt.topic.telemetry=energy/+/telemetry/#', '--energy.bus.enabled=true',
                                 f'--KAFKA_BOOTSTRAP={HOST}:{kafka}', '--energy.simulator.enabled=false',
                                 '--energy.ai.llm.base-url=', '--energy.notify.webhook-url=',
                                 '--management.endpoints.web.exposure.include=health,metrics',
                                 f'--energy.offline-cycle={args.offline_cycle}',
                                 f'--energy.billing.metering.meters-by-site[{SITE_ID}]={METER_SN}',
                                 f'--energy.billing.demand.meters-by-site[{SITE_ID}]={METER_SN}'],
              ready=lambda: http_ready(url))
        print(f'Platform running: {url}; MQTT: {mqtt}; PostgreSQL: {postgres}', flush=True)
        scenario = Path(__file__).with_name('scenario.py')
        subprocess.run([sys.executable, '-B', '-X', 'utf8', scenario, url, str(postgres), str(mqtt), str(args.offline_cycle), args.evidence],
                       cwd=run, check=True)
    finally:
        for name, process in reversed(processes):
            if process.poll() is None:
                if name == 'postgres':
                    subprocess.run([pg / 'pg_ctl.exe', '-D', run / 'pgdata', '-m', 'fast', '-w', 'stop'],
                                   capture_output=True, timeout=30, check=False)
                if process.poll() is None:
                    process.terminate()
                process.wait(timeout=15)
        for name, port in [('HTTP', http), ('PostgreSQL', postgres), ('Redis', redis), ('MQTT', mqtt), ('Kafka', kafka), ('Kafka controller', controller)]:
            try:
                listening(port)
            except OSError:
                continue
            raise RuntimeError(f'{name} remains listening on {port}')
        print('All disposable services stopped; runtime directory retained.', flush=True)


if __name__ == '__main__':
    main()
