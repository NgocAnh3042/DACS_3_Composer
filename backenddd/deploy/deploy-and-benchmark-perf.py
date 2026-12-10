"""Benchmark Alwaysdata live HTTPS latency BEFORE and AFTER deploying the 5 PHP speed-optimization files."""
from __future__ import annotations

from pathlib import Path
import hashlib
import importlib.util
import json
import shlex
import stat
import time

spec_d = importlib.util.spec_from_file_location('foodhub_deploy', Path(__file__).with_name('alwaysdata.py'))
deploy = importlib.util.module_from_spec(spec_d)
spec_d.loader.exec_module(deploy)

spec_v = importlib.util.spec_from_file_location('foodhub_verify', Path(__file__).with_name('verify-live-upgrade.py'))
verify = importlib.util.module_from_spec(spec_v)
spec_v.loader.exec_module(verify)

FILES = [
    'database/connection.php',
    'domain/DomainException.php',
    'domain/DishOptionService.php',
    'domain/OrderDomainService.php',
    # Keep entrypoint LAST!
    'api/index.php',
]


def mint_tokens():
    gs = json.loads((deploy.ROOT / 'app/google-services.json').read_text(encoding='utf-8'))
    key = gs['client'][0]['api_key'][0]['current_key']
    client = deploy.connect()
    try:
        raw = deploy.run(
            client,
            'php -d display_errors=0 -r ' + shlex.quote(verify.MINT_TOKENS_PHP.removeprefix('<?php')) + ' ' + shlex.quote(key),
            timeout=60
        )
        return json.loads(raw.strip().splitlines()[-1])
    finally:
        client.close()


def benchmark(tokens: dict, passes: int = 2) -> list[dict]:
    routes = [
        ('customer', '/stores'),
        ('customer', '/dishes'),
        ('customer', '/orders'),
        ('driver', '/drivers/me'),
        ('driver', '/orders/available'),
        ('driver', '/orders'),
        ('driver', '/drivers/me/ledger'),
        ('admin', '/admin/finance/summary'),
    ]
    results = []
    for role, path in routes:
        tok = tokens.get(role)
        if not tok:
            continue
        headers = {'Authorization': 'Bearer ' + tok, 'Accept-Encoding': 'gzip'}
        timings = []
        last_status = 0
        for _ in range(passes):
            t0 = time.perf_counter()
            st, _ = verify.http_call(verify.BASE_API + path, headers=headers)
            dt = round((time.perf_counter() - t0) * 1000.0, 1)
            timings.append(dt)
            last_status = st
        results.append({
            'role': role,
            'path': path,
            'status': last_status,
            'pass1_ms': timings[0],
            'pass2_ms': timings[-1],
        })
    return results


def deploy_perf_files():
    client = deploy.connect()
    try:
        sftp = client.open_sftp()
        ts = time.strftime('%Y%m%d-%H%M%S', time.gmtime())
        backup = deploy.PRIVATE + '/backups/perf-' + ts
        deploy.mkdir(sftp, backup, 0o700)

        for name in FILES:
            src_remote = deploy.PUBLIC + '/' + name
            st = sftp.lstat(src_remote)
            if stat.S_ISREG(st.st_mode):
                dst_bkp = backup + '/public/' + name
                deploy.mkdir(sftp, dst_bkp.rsplit('/', 1)[0], 0o700)
                with sftp.open(src_remote, 'rb') as r, sftp.open(dst_bkp, 'wb') as w:
                    w.write(r.read())
                sftp.chmod(dst_bkp, 0o600)

        for name in FILES:
            local_src = deploy.ROOT / 'backenddd' / name
            stage = backup + '/candidate/' + name
            deploy.upload_atomic(sftp, local_src, stage, 0o600)
            deploy.run(client, 'php -l ' + shlex.quote(stage))

        for name in FILES:
            local_src = deploy.ROOT / 'backenddd' / name
            dest = deploy.PUBLIC + '/' + name
            deploy.upload_atomic(sftp, local_src, dest, 0o644)
            expected = hashlib.sha256(local_src.read_bytes()).hexdigest()
            actual = hashlib.sha256(sftp.open(dest, 'rb').read()).hexdigest()
            if actual != expected:
                raise RuntimeError(f'SHA-256 mismatch for {name}')
            deploy.run(client, 'php -l ' + shlex.quote(dest))

        return backup
    finally:
        client.close()


def main():
    minted = mint_tokens()
    tokens = minted['tokens']

    before = benchmark(tokens, passes=2)
    backup_dir = deploy_perf_files()
    # Pass 1 warms schema-map/TLS/JWT caches on server; Pass 2 measures steady-state warm latency!
    after = benchmark(tokens, passes=2)

    comparison = []
    for b, a in zip(before, after):
        saved_ms = round(b['pass2_ms'] - a['pass2_ms'], 1)
        pct = round((saved_ms / b['pass2_ms']) * 100.0, 1) if b['pass2_ms'] > 0 else 0.0
        comparison.append({
            'role': b['role'],
            'path': b['path'],
            'before_warm_ms': b['pass2_ms'],
            'after_cold_ms': a['pass1_ms'],
            'after_warm_ms': a['pass2_ms'],
            'saved_ms': saved_ms,
            'speedup_percent': pct,
            'status': a['status'],
        })

    print(json.dumps({
        'ok': True,
        'backup_directory': backup_dir,
        'deployed_files': FILES,
        'benchmark': comparison,
    }, indent=2, ensure_ascii=False))


if __name__ == '__main__':
    main()
