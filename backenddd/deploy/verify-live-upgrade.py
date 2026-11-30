"""Live HTTPS & Multi-Role Read-Only Smoke Verification for Alwaysdata + TiDB Cloud.

Zero fake orders/payments created; zero secrets/tokens printed.
"""
from __future__ import annotations

from pathlib import Path
import importlib.util
import json
import shlex
import urllib.error
import urllib.request

spec = importlib.util.spec_from_file_location('foodhub_deploy', Path(__file__).with_name('alwaysdata.py'))
deploy = importlib.util.module_from_spec(spec)
spec.loader.exec_module(deploy)

BASE_PUBLIC = 'https://chinh.alwaysdata.net/food-delivery-api'
BASE_API = BASE_PUBLIC + '/api'


def http_call(url: str, method: str = 'GET', headers: dict | None = None, payload: dict | None = None):
    req_headers = {'Accept': 'application/json', 'User-Agent': 'FoodHub-LiveCheck/1.0'}
    if headers:
        req_headers.update(headers)
    data = None
    if payload is not None:
        data = json.dumps(payload).encode('utf-8')
        req_headers['Content-Type'] = 'application/json; charset=utf-8'
    req = urllib.request.Request(url, data=data, headers=req_headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=25) as resp:
            raw = resp.read().decode('utf-8', errors='replace')
            return resp.status, (json.loads(raw) if raw.strip().startswith('{') else raw)
    except urllib.error.HTTPError as err:
        raw = err.read().decode('utf-8', errors='replace')
        parsed = None
        if raw.strip().startswith('{'):
            try:
                parsed = json.loads(raw)
            except Exception:
                parsed = raw
        return err.code, parsed


MINT_TOKENS_PHP = r"""<?php
declare(strict_types=1);
require '/home/chinh/www/food-delivery-api/database/connection.php';
$cfg = require '/home/chinh/private/foodhub/config.local.php';
$pdo = foodhubConnectDatabase($cfg['mysql'], true);
$sa = json_decode((string)file_get_contents($cfg['firebase_service_account_file']), true);
$googleJson = $argv[1] ?? '';
if (!$sa || $googleJson === '') throw new RuntimeException('Missing SA or Web API key');

function b64u(string $s): string { return rtrim(strtr(base64_encode($s), '+/', '-_'), '='); }

$roles = ['admin', 'customer', 'seller', 'driver'];
$tokens = [];
foreach ($roles as $r) {
    $st = $pdo->prepare("SELECT firebase_uid FROM users WHERE role = ? AND status = 'active' AND deleted_at IS NULL ORDER BY id ASC LIMIT 1");
    $st->execute([$r]);
    $uid = (string)$st->fetchColumn();
    if ($uid === '') continue;
    $now = time();
    $hdr = b64u(json_encode(['alg' => 'RS256', 'typ' => 'JWT']));
    $clm = b64u(json_encode([
        'iss' => $sa['client_email'],
        'sub' => $sa['client_email'],
        'aud' => 'https://identitytoolkit.googleapis.com/google.identity.identitytoolkit.v1.IdentityToolkit',
        'iat' => $now,
        'exp' => $now + 600,
        'uid' => $uid,
    ]));
    $unsigned = $hdr . '.' . $clm;
    openssl_sign($unsigned, $sig, $sa['private_key'], OPENSSL_ALGO_SHA256);
    $customToken = $unsigned . '.' . b64u($sig);

    $ctx = stream_context_create(['http' => [
        'method' => 'POST',
        'timeout' => 15,
        'header' => "Content-Type: application/json\r\n",
        'content' => json_encode(['token' => $customToken, 'returnSecureToken' => true]),
    ]]);
    $resp = json_decode((string)file_get_contents('https://identitytoolkit.googleapis.com/v1/accounts:signInWithCustomToken?key=' . urlencode($googleJson), false, $ctx), true);
    if (!empty($resp['idToken'])) {
        $tokens[$r] = $resp['idToken'];
    }
}
$dishId = (string)$pdo->query("SELECT id FROM dishes WHERE deleted_at IS NULL ORDER BY id ASC LIMIT 1")->fetchColumn();
$storeId = (string)$pdo->query("SELECT id FROM stores WHERE deleted_at IS NULL ORDER BY id ASC LIMIT 1")->fetchColumn();
echo json_encode(['tokens' => $tokens, 'sample_dish_id' => $dishId, 'sample_store_id' => $storeId]);
"""


def main():
    checks = {}

    # 1. Public health & security boundaries over HTTPS
    st_health, body_health = http_call(BASE_API + '/')
    assert st_health == 200 and isinstance(body_health, dict) and body_health.get('database') == 'connected', f'Health failed: {st_health}'
    checks['health'] = {'status': st_health, 'database': body_health.get('database')}

    st_cfg, _ = http_call(BASE_PUBLIC + '/config.local.php')
    assert st_cfg == 403, f'Expected 403 on config.local.php, got {st_cfg}'
    checks['config_blocked_403'] = True

    st_cron, _ = http_call(BASE_PUBLIC + '/tools/dispatch-scheduled-orders.php')
    assert st_cron == 403, f'Expected 403 on tools/dispatch-scheduled-orders.php, got {st_cron}'
    checks['cron_http_blocked_403'] = True

    st_unauth, _ = http_call(BASE_API + '/users/me')
    assert st_unauth == 401, f'Expected 401 on anonymous /users/me, got {st_unauth}'
    checks['unauth_rejected_401'] = True

    st_wh, body_wh = http_call(
        BASE_API + '/payos/webhook',
        method='POST',
        payload={'code': '00', 'data': {'orderCode': 999999, 'amount': 10000}, 'signature': 'invalid_sig'}
    )
    assert st_wh == 401, f'Expected 401 on invalid PayOS webhook signature, got {st_wh}'
    checks['invalid_payos_webhook_401'] = body_wh.get('code') if isinstance(body_wh, dict) else st_wh

    # 2. Mint short-lived Firebase ID tokens in memory (never printed!) to verify new Stage 1-8 routes
    gs = json.loads((deploy.ROOT / 'app/google-services.json').read_text(encoding='utf-8'))
    web_api_key = gs['client'][0]['api_key'][0]['current_key']

    client = deploy.connect()
    try:
        raw = deploy.run(
            client,
            'php -d display_errors=0 -r ' + shlex.quote(MINT_TOKENS_PHP.removeprefix('<?php')) + ' ' + shlex.quote(web_api_key),
            timeout=60
        )
        minted = json.loads(raw.strip().splitlines()[-1])
    finally:
        client.close()

    tokens = minted['tokens']
    dish_id = minted['sample_dish_id']
    store_id = minted['sample_store_id']

    # Admin endpoints: payments, refund-requests, complaints, finance summary/daily/fee-policies/merchant-settlements
    h_admin = {'Authorization': 'Bearer ' + tokens['admin']}
    st_pay, b_pay = http_call(BASE_API + '/payments', headers=h_admin)
    assert st_pay == 200 and isinstance(b_pay.get('data'), list), f'Admin /payments failed: {st_pay}'
    st_ref, b_ref = http_call(BASE_API + '/refund-requests', headers=h_admin)
    assert st_ref == 200 and isinstance(b_ref.get('data'), list), f'Admin /refund-requests failed: {st_ref}'
    st_cmp, b_cmp = http_call(BASE_API + '/complaints', headers=h_admin)
    assert st_cmp == 200 and isinstance(b_cmp.get('data'), list), f'Admin /complaints failed: {st_cmp}'
    st_fsum, b_fsum = http_call(BASE_API + '/admin/finance/summary', headers=h_admin)
    assert st_fsum == 200 and 'platformRevenue' in b_fsum.get('data', {}), f'Admin /admin/finance/summary failed: {st_fsum} {b_fsum}'
    st_fday, b_fday = http_call(BASE_API + '/admin/finance/daily', headers=h_admin)
    assert st_fday == 200 and isinstance(b_fday.get('data', {}).get('daily'), list), f'Admin /admin/finance/daily failed: {st_fday}'
    st_fpol, b_fpol = http_call(BASE_API + '/admin/fee-policies', headers=h_admin)
    assert st_fpol == 200 and isinstance(b_fpol.get('data'), list) and len(b_fpol['data']) >= 2, f'Admin /admin/fee-policies failed: {st_fpol}'
    st_mset, b_mset = http_call(BASE_API + '/admin/merchant-settlements', headers=h_admin)
    assert st_mset == 200 and 'summary' in b_mset.get('data', {}) and isinstance(b_mset.get('data', {}).get('periods'), list), f'Admin /admin/merchant-settlements failed: {st_mset}'
    checks['admin_routes'] = {
        'payments_count': len(b_pay['data']),
        'refund_requests_count': len(b_ref['data']),
        'complaints_count': len(b_cmp['data']),
        'finance_summary_ok': True,
        'finance_daily_ok': True,
        'fee_policies_count': len(b_fpol['data']),
        'merchant_settlements_ok': True,
    }

    # Customer endpoints: dish detail (with optionGroups), dish reviews/eligibility, favorites, reviews, AI out-of-scope guardrail
    h_cust = {'Authorization': 'Bearer ' + tokens['customer']}
    st_dish, b_dish = http_call(BASE_API + '/dishes/' + dish_id, headers=h_cust)
    assert st_dish == 200 and 'optionGroups' in b_dish.get('data', {}), f'Customer /dishes/{dish_id} failed: {st_dish}'
    st_drev, b_drev = http_call(BASE_API + '/dishes/' + dish_id + '/reviews', headers=h_cust)
    assert st_drev == 200 and 'canReview' in b_drev.get('data', {}), f'Customer /dishes/{dish_id}/reviews failed: {st_drev} {b_drev}'
    st_fav, b_fav = http_call(BASE_API + '/favorites', headers=h_cust)
    assert st_fav == 200 and isinstance(b_fav.get('data'), list), f'Customer /favorites failed: {st_fav}'
    st_rev, b_rev = http_call(BASE_API + '/reviews?restaurantId=' + store_id, headers=h_cust)
    assert st_rev == 200 and isinstance(b_rev.get('data'), list), f'Customer /reviews failed: {st_rev}'
    st_ai, b_ai = http_call(
        BASE_API + '/ai/meal-advisor',
        method='POST',
        headers=h_cust,
        payload={'message': 'Giải giúp mình phương trình x^2 - 5x + 6 = 0', 'budget': 100000, 'budgetScope': 'food'}
    )
    ai_data = b_ai.get('data', {}) if isinstance(b_ai, dict) else {}
    ai_msg = str(ai_data.get('message', ''))
    assert st_ai == 200 and ai_data.get('kind') in ('support', 'out_of_scope') and 'ngoài phạm vi cho phép' in ai_msg.lower(), f'AI out_of_scope failed: {st_ai}'
    checks['customer_routes'] = {
        'dish_detail_has_option_groups': True,
        'dish_reviews_eligibility_ok': True,
        'favorites_ok': True,
        'reviews_ok': True,
        'ai_out_of_scope_verified': True,
    }

    # Seller endpoints: stores/mine, stores/mine/hours, stores/mine/staff, stores/mine/finance, reviews?scope=restaurant
    if 'seller' in tokens:
        h_sel = {'Authorization': 'Bearer ' + tokens['seller']}
        st_sm, b_sm = http_call(BASE_API + '/stores/mine', headers=h_sel)
        if st_sm == 200:
            st_hr, b_hr = http_call(BASE_API + '/stores/mine/hours', headers=h_sel)
            st_sf, b_sf = http_call(BASE_API + '/stores/mine/staff', headers=h_sel)
            st_sfin, b_sfin = http_call(BASE_API + '/stores/mine/finance', headers=h_sel)
            st_srev, b_srev = http_call(BASE_API + '/reviews?scope=restaurant', headers=h_sel)
            assert st_hr == 200 and st_sf == 200 and st_sfin == 200 and st_srev == 200, f'Seller endpoints failed: {st_hr}/{st_sf}/{st_sfin}/{st_srev}'
            checks['seller_routes'] = {
                'stores_mine': 200,
                'weekly_days': len(b_hr.get('data', [])),
                'staff_count': len(b_sf.get('data', [])),
                'store_finance_ok': True,
                'store_reviews_ok': True,
            }
        else:
            checks['seller_routes'] = {'stores_mine': st_sm}

    # Driver endpoints: drivers/me (ratingCount), drivers/me/ledger, reviews?scope=driver, orders/available
    if 'driver' in tokens:
        h_drv = {'Authorization': 'Bearer ' + tokens['driver']}
        st_dme, b_dme = http_call(BASE_API + '/drivers/me', headers=h_drv)
        st_led, b_led = http_call(BASE_API + '/drivers/me/ledger', headers=h_drv)
        st_drv_rev, b_drv_rev = http_call(BASE_API + '/reviews?scope=driver', headers=h_drv)
        st_avl, b_avl = http_call(BASE_API + '/orders/available', headers=h_drv)
        assert st_dme == 200 and 'ratingCount' in b_dme.get('data', {}), f'Driver /drivers/me failed: {st_dme} {b_dme}'
        assert st_led == 200 and 'summary' in b_led.get('data', {}), f'Driver ledger failed: {st_led}'
        assert st_drv_rev == 200 and isinstance(b_drv_rev.get('data'), list), f'Driver reviews failed: {st_drv_rev}'
        assert st_avl == 200 and isinstance(b_avl.get('data'), list), f'Driver available orders failed: {st_avl}'
        checks['driver_routes'] = {
            'drivers_me_has_rating_count': True,
            'ledger_ok': True,
            'driver_reviews_ok': True,
            'available_orders_ok': True,
        }

    print(json.dumps({'live_https_verified': True, 'checks': checks}, indent=2, ensure_ascii=False))


if __name__ == '__main__':
    main()
