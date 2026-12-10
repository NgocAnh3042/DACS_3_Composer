"""Atomically deploy Multimodal Food Vision AI files to Alwaysdata and verify live HTTPS recognition."""
from __future__ import annotations

from pathlib import Path
import hashlib
import importlib.util
import json
import shlex
import time
import urllib.error
import urllib.request

spec = importlib.util.spec_from_file_location('foodhub_deploy', Path(__file__).with_name('alwaysdata.py'))
deploy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(deploy)

FILES = [
    'ai/FoodVisionMatcher.php',
    'ai/MealAdvisor.php',
    'ai/meal-advisor-route.php',
]

BASE_API = 'https://chinh.alwaysdata.net/food-delivery-api/api'

MINT_AND_SAMPLE_PHP = r"""<?php
declare(strict_types=1);
require '/home/chinh/www/food-delivery-api/database/connection.php';
$cfg = require '/home/chinh/private/foodhub/config.local.php';
$pdo = foodhubConnectDatabase($cfg['mysql'], true);
$sa = json_decode((string)file_get_contents($cfg['firebase_service_account_file']), true);
$googleJson = $argv[1] ?? '';
function b64u(string $s): string { return rtrim(strtr(base64_encode($s), '+/', '-_'), '='); }

$st = $pdo->query("SELECT firebase_uid FROM users WHERE role = 'customer' AND status = 'active' AND deleted_at IS NULL ORDER BY id ASC LIMIT 1");
$uid = (string)$st->fetchColumn();
$now = time();
$unsigned = b64u(json_encode(['alg' => 'RS256', 'typ' => 'JWT'])) . '.' . b64u(json_encode([
    'iss' => $sa['client_email'], 'sub' => $sa['client_email'],
    'aud' => 'https://identitytoolkit.googleapis.com/google.identity.identitytoolkit.v1.IdentityToolkit',
    'iat' => $now, 'exp' => $now + 600, 'uid' => $uid,
]));
openssl_sign($unsigned, $sig, $sa['private_key'], OPENSSL_ALGO_SHA256);
$ctx = stream_context_create(['http' => [
    'method' => 'POST', 'timeout' => 15,
    'header' => "Content-Type: application/json\r\n",
    'content' => json_encode(['token' => $unsigned . '.' . b64u($sig), 'returnSecureToken' => true]),
]]);
$resp = json_decode((string)file_get_contents('https://identitytoolkit.googleapis.com/v1/accounts:signInWithCustomToken?key=' . urlencode($googleJson), false, $ctx), true);
$dish = $pdo->query("SELECT id, name, image_url FROM dishes WHERE deleted_at IS NULL AND is_available = 1 AND image_url LIKE 'https://%' ORDER BY id ASC LIMIT 1")->fetch(PDO::FETCH_ASSOC);
echo json_encode(['token' => $resp['idToken'] ?? '', 'dish' => $dish]);
"""


def main():
    client = deploy.connect()
    try:
        sftp = client.open_sftp()
        ts = time.strftime('%Y%m%d-%H%M%S', time.gmtime())
        backup = deploy.PRIVATE + '/backups/vision-ai-' + ts
        deploy.run(client, f'mkdir -p {shlex.quote(backup + "/public/ai")} {shlex.quote(backup + "/candidate/ai")} && chmod 700 {shlex.quote(backup)}')

        for name in FILES:
            src_remote = deploy.PUBLIC + '/' + name
            dst_bkp = backup + '/public/' + name
            deploy.run(client, f'if [ -f {shlex.quote(src_remote)} ]; then cp -p {shlex.quote(src_remote)} {shlex.quote(dst_bkp)} && chmod 600 {shlex.quote(dst_bkp)}; fi')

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
            actual = deploy.run(client, 'sha256sum ' + shlex.quote(dest)).strip().split()[0]
            if actual != expected:
                raise RuntimeError(f'SHA-256 mismatch for {name}')
            deploy.run(client, 'php -l ' + shlex.quote(dest))

        gs = json.loads((deploy.ROOT / 'app/google-services.json').read_text(encoding='utf-8'))
        web_api_key = gs['client'][0]['api_key'][0]['current_key']
        raw = deploy.run(client, 'php -d display_errors=0 -r ' + shlex.quote(MINT_AND_SAMPLE_PHP.removeprefix('<?php')) + ' ' + shlex.quote(web_api_key), timeout=60)
        info = json.loads(raw.strip().splitlines()[-1])
    finally:
        client.close()

    dish = info['dish']
    req = urllib.request.Request(
        BASE_API + '/ai/meal-advisor',
        data=json.dumps({
            'message': '',
            'imageUrl': dish['image_url'],
            'budget': 500000,
            'budgetScope': 'food',
            'history': [],
        }).encode('utf-8'),
        headers={
            'Authorization': 'Bearer ' + info['token'],
            'Content-Type': 'application/json; charset=utf-8',
            'Accept': 'application/json',
        },
        method='POST',
    )
    try:
        with urllib.request.urlopen(req, timeout=35) as resp:
            body = json.loads(resp.read().decode('utf-8'))
            status = resp.status
    except urllib.error.HTTPError as err:
        raw_err = err.read().decode('utf-8', errors='replace')
        raise RuntimeError(f'HTTP {err.code} from /ai/meal-advisor: {raw_err}') from err

    data = body.get('data', {})
    recs = data.get('recommendations', [])
    assert status == 200 and data.get('source') == 'vision_ai' and data.get('kind') == 'visual_match' and len(recs) >= 1, (
        f'Live Vision AI check failed: status={status} body={body}'
    )
    print(json.dumps({
        'ok': True,
        'backup_directory': backup,
        'deployed_files': FILES,
        'live_vision_test': {
            'input_actual_dish': dish['name'],
            'detected_dish': data.get('visionAnalysis', {}).get('dishName'),
            'detected_category': data.get('visionAnalysis', {}).get('category'),
            'matched_count': len(recs),
            'top_matches': [
                {'name': r['dish']['name'], 'matchScore': r.get('matchScore'), 'restaurant': r.get('restaurantName')}
                for r in recs[:3]
            ],
        },
    }, indent=2, ensure_ascii=False))


if __name__ == '__main__':
    main()
