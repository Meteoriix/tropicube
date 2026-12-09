#!/usr/bin/env python3
"""Create disposable MySQL/Redis, execute real integration tests, then remove only that test project."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import uuid

ROOT = Path(__file__).resolve().parents[2]


def check_redis_restore(compose):
    def execute(*args, timeout=30):
        return subprocess.check_output([*compose, "exec", "-T", "redis", *args],
                                       cwd=ROOT, timeout=timeout, text=True).strip()

    def source(*args):
        return execute("env", "REDISCLI_AUTH=integration-only", "redis-cli", *args)

    def restored(*args):
        return execute("redis-cli", "-p", "6380", *args)

    directory = "/tmp/tropicube-restore"
    execute("mkdir", directory)
    source("SET", "integration:restore", "durable")
    source("SET", "integration:expiry", "temporary", "EX", "180")
    source("--rdb", directory + "/dump.rdb")

    def start(appendonly):
        execute("redis-server", "--bind", "127.0.0.1", "--port", "6380", "--daemonize", "yes",
                "--dir", directory, "--dbfilename", "dump.rdb", "--save", "", "--appendonly", appendonly)

    def verify():
        assert restored("GET", "integration:restore") == "durable"
        assert restored("GET", "integration:expiry") == "temporary"
        assert 0 < int(restored("TTL", "integration:expiry")) <= 180

    start("no")
    verify()
    assert restored("CONFIG", "SET", "appendonly", "yes") == "OK"
    for _ in range(50):
        info = restored("INFO", "persistence")
        if all(field in info.splitlines() for field in ("aof_enabled:1", "aof_rewrite_in_progress:0",
                                                       "aof_rewrite_scheduled:0", "aof_last_bgrewrite_status:ok")):
            break
        time.sleep(0.2)
    else:
        raise AssertionError("Redis AOF rewrite did not complete")
    assert restored("SET", "integration:aof-only", "replayed") == "OK"
    restored("SHUTDOWN", "NOSAVE")
    # Remove the standalone snapshot so the second startup must read the AOF.
    execute("rm", directory + "/dump.rdb")
    start("yes")
    verify()
    assert restored("GET", "integration:aof-only") == "replayed"
    print("Redis RDB restore and AOF restart: keys and expiry preserved")


def main():
    project = "tropicube-test-" + uuid.uuid4().hex[:12]
    compose = ["docker", "compose", "-p", project, "-f", str(Path(__file__).with_name("compose.test.yml"))]
    try:
        subprocess.run([*compose, "up", "-d", "--wait", "--wait-timeout", "180"], check=True, cwd=ROOT)
        def port(service, internal):
            return subprocess.check_output([*compose, "port", service, internal], text=True).strip().rsplit(":", 1)[1]
        env = os.environ.copy()
        mysql_port = port("mysql", "3306")
        env["TROPICUBE_TEST_MYSQL_URL"] = f"jdbc:mysql://127.0.0.1:{mysql_port}/tropicube_integration?socketTimeout=10000"
        env["TROPICUBE_CLAN_TEST_URL"] = f"jdbc:mysql://127.0.0.1:{mysql_port}/clan_test?socketTimeout=10000"
        subprocess.run(
            [*compose, "exec", "-T", "mysql", "sh", "-c",
             'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; exec mysql -uroot -e "$1"', "sh",
             "CREATE DATABASE clan_test; GRANT ALL PRIVILEGES ON clan_test.* TO 'tropicube_test'@'%';"],
            check=True, cwd=ROOT, timeout=30)
        env["TROPICUBE_TEST_REDIS_PORT"] = port("redis", "6379")
        wrapper = [str(ROOT / "mvnw.cmd")] if os.name == "nt" else ["bash", str(ROOT / "mvnw")]
        result = subprocess.run([*wrapper, "--batch-mode", "--no-transfer-progress", "-pl", "tropicube-fallenkingdoms", "-am",
                               "-Dtest=*IntegrationTest,ClanSqlTest", "-Dsurefire.failIfNoSpecifiedTests=false", "test"], cwd=ROOT, env=env).returncode
        if result: return result
        # Exercise the production lock helper with the isolated service, never the live containers.
        import tropicube_ops as ops
        ops.MYSQL_CONTAINER = subprocess.check_output([*compose, "ps", "-q", "mysql"], text=True).strip()
        with ops.schema_lock() as holder:
            if ops.mysql("SELECT GET_LOCK('tropicube:core:schema',0);") != "0":
                raise AssertionError("Backup did not exclude concurrent migrations")
        if ops.mysql("SELECT GET_LOCK('tropicube:core:schema',0);") != "1":
            raise AssertionError("Backup lock was not released")
        print("Production backup lock: acquisition, exclusion and release verified")
        # Round-trip a real dump in a second disposable schema, using only synthetic data.
        ops.mysql("CREATE TABLE integration_recovery (id INT PRIMARY KEY, balance DECIMAL(19,2)); "
                  "INSERT INTO integration_recovery VALUES (1,123.45);")
        with tempfile.TemporaryFile() as dump:
            ops.docker("exec", ops.MYSQL_CONTAINER, "sh", "-c",
                       'export MYSQL_PWD="$MYSQL_PASSWORD"; exec mysqldump -u "$MYSQL_USER" --single-transaction --quick --no-tablespaces --set-gtid-purged=OFF "$MYSQL_DATABASE"', output=dump)
            dump.seek(0)
            subprocess.run(["docker", "exec", "-i", ops.MYSQL_CONTAINER, "sh", "-c",
                            'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; mysql -uroot -e "CREATE DATABASE tropicube_restore" && exec mysql -uroot tropicube_restore'],
                           stdin=dump, check=True, stdout=subprocess.DEVNULL, stderr=subprocess.PIPE)
        restored = ops.docker("exec", ops.MYSQL_CONTAINER, "sh", "-c",
                              'export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"; mysql -uroot --batch --skip-column-names tropicube_restore -e "SELECT balance FROM integration_recovery WHERE id=1"')
        if restored != "123.45": raise AssertionError("Restored monetary value differs")
        print("MySQL dump/import round trip: monetary value preserved")
        check_redis_restore(compose)
        return 0
    finally:
        subprocess.run([*compose, "down", "--volumes", "--remove-orphans"], cwd=ROOT, check=True)


if __name__ == "__main__":
    sys.exit(main())
