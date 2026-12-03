"""Safely deploy updated Shipper dispatch PHP files to Alwaysdata with backup, php -l, and SHA-256 verification."""
from __future__ import annotations

from pathlib import Path
import hashlib
import importlib.util
import json
import shlex
import stat
import time

spec = importlib.util.spec_from_file_location('foodhub_deploy', Path(__file__).with_name('alwaysdata.py'))
deploy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(deploy)

FILES = [
    'domain/OrderDomainService.php',
    'domain/OrderLifecycleService.php',
]


def main():
    client = deploy.connect()
    try:
        sftp = client.open_sftp()
        ts = time.strftime('%Y%m%d-%H%M%S', time.gmtime())
        backup = deploy.PRIVATE + '/backups/shipper-dispatch-' + ts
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

        print(json.dumps({
            'ok': True,
            'backup_directory': backup,
            'deployed_files': FILES,
            'checksums_verified': True,
            'php_lint_verified': True,
        }, indent=2, ensure_ascii=False))
    finally:
        client.close()


if __name__ == '__main__':
    main()
