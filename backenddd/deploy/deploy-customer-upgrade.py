"""Safely deploy Customer Experience PHP updates to Alwaysdata with fast SSH backup, php -l, SHA-256 verification, and cache invalidation."""
from __future__ import annotations

from pathlib import Path
import hashlib
import importlib.util
import json
import shlex
import time

spec = importlib.util.spec_from_file_location('foodhub_deploy', Path(__file__).with_name('alwaysdata.py'))
deploy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(deploy)

FILES = [
    'api/index.php',
    'domain/OrderDomainService.php',
    'domain/ReviewFavoriteService.php',
    'recommendation/SearchHistoryService.php',
    'recommendation/recommendation-route.php',
]


def main():
    print('Connecting to Alwaysdata SSH...', flush=True)
    client = deploy.connect()
    try:
        sftp = client.open_sftp()
        ts = time.strftime('%Y%m%d-%H%M%S', time.gmtime())
        backup = deploy.PRIVATE + '/backups/customer-upgrade-' + ts
        deploy.run(client, 'mkdir -p ' + shlex.quote(backup + '/public') + ' ' + shlex.quote(backup + '/candidate') + ' && chmod 700 ' + shlex.quote(backup))
        print(f'Backup directory ready: {backup}', flush=True)

        # 1. Fast server-side backup via cp (instant, zero SFTP round-trip hang)
        for name in FILES:
            src_remote = deploy.PUBLIC + '/' + name
            dst_bkp = backup + '/public/' + name
            dst_dir = dst_bkp.rsplit('/', 1)[0]
            deploy.run(
                client,
                f'mkdir -p {shlex.quote(dst_dir)} && if [ -f {shlex.quote(src_remote)} ]; then cp -p {shlex.quote(src_remote)} {shlex.quote(dst_bkp)} && chmod 600 {shlex.quote(dst_bkp)}; fi'
            )
        print('Backup complete.', flush=True)

        # 2. Upload candidates and lint on target PHP version first
        for name in FILES:
            local_src = deploy.ROOT / 'backenddd' / name
            stage = backup + '/candidate/' + name
            deploy.upload_atomic(sftp, local_src, stage, 0o600)
            deploy.run(client, 'php -l ' + shlex.quote(stage))
            print(f'Linted candidate: {name}', flush=True)

        # 3. Atomic swap into public web root + verify SHA-256 remotely + live php -l
        for name in FILES:
            local_src = deploy.ROOT / 'backenddd' / name
            dest = deploy.PUBLIC + '/' + name
            deploy.upload_atomic(sftp, local_src, dest, 0o644)
            expected = hashlib.sha256(local_src.read_bytes()).hexdigest()
            out_hash = deploy.run(client, 'sha256sum ' + shlex.quote(dest)).strip().split()[0]
            if out_hash != expected:
                raise RuntimeError(f'SHA-256 mismatch for {name}: expected={expected} actual={out_hash}')
            deploy.run(client, 'php -l ' + shlex.quote(dest))
            print(f'Swapped & verified: {name}', flush=True)

        # 4. Invalidate stale catalog/live JSON caches so new fields appear immediately
        deploy.run(
            client,
            'rm -f /home/chinh/private/foodhub/cache/catalog-*.json '
            '/home/chinh/private/foodhub/cache/live-*.json '
            '/home/chinh/private/foodhub/cache/schema-map-v1.json '
            '/tmp/foodhub-cache/catalog-*.json '
            '/tmp/foodhub-cache/live-*.json '
            '/tmp/foodhub-cache/schema-map-v1.json 2>/dev/null || true'
        )

        print(json.dumps({
            'ok': True,
            'backup_directory': backup,
            'deployed_files': FILES,
            'checksums_verified': True,
            'php_lint_verified': True,
            'caches_cleared': True,
        }, indent=2, ensure_ascii=False), flush=True)
    finally:
        client.close()


if __name__ == '__main__':
    main()
