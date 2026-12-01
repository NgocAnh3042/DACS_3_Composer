<?php
declare(strict_types=1);

/**
 * FoodHub Catalog & Merchant Voucher Domain Service (Phase 1.1 & 1.2):
 *  - Admin CRUD for `platform_categories`
 *  - Merchant-scoped CRUD for store-sponsored `vouchers` (always forces `store_id` + `funding_source = 'merchant'`)
 */
final class CatalogVoucherService
{
    public static function slugifyVietnamese(string $name): string
    {
        $map = [
            'à'=>'a','á'=>'a','ạ'=>'a','ả'=>'a','ã'=>'a','â'=>'a','ầ'=>'a','ấ'=>'a','ậ'=>'a','ẩ'=>'a','ẫ'=>'a','ă'=>'a','ằ'=>'a','ắ'=>'a','ặ'=>'a','ẳ'=>'a','ẵ'=>'a',
            'è'=>'e','é'=>'e','ẹ'=>'e','ẻ'=>'e','ẽ'=>'e','ê'=>'e','ề'=>'e','ế'=>'e','ệ'=>'e','ể'=>'e','ễ'=>'e',
            'ì'=>'i','í'=>'i','ị'=>'i','ỉ'=>'i','ĩ'=>'i',
            'ò'=>'o','ó'=>'o','ọ'=>'o','ỏ'=>'o','õ'=>'o','ô'=>'o','ồ'=>'o','ố'=>'o','ộ'=>'o','ổ'=>'o','ỗ'=>'o','ơ'=>'o','ờ'=>'o','ớ'=>'o','ợ'=>'o','ở'=>'o','ỡ'=>'o',
            'ù'=>'u','ú'=>'u','ụ'=>'u','ủ'=>'u','ũ'=>'u','ư'=>'u','ừ'=>'u','ứ'=>'u','ự'=>'u','ử'=>'u','ữ'=>'u',
            'ỳ'=>'y','ý'=>'y','ỵ'=>'y','ỷ'=>'y','ỹ'=>'y','đ'=>'d',
        ];
        $lower = mb_strtolower(trim($name), 'UTF-8');
        $ascii = strtr($lower, $map);
        $slug = preg_replace('/[^a-z0-9]+/', '-', $ascii) ?? '';
        $slug = trim($slug, '-');
        return $slug !== '' ? substr($slug, 0, 100) : ('danh-muc-' . substr(bin2hex(random_bytes(3)), 0, 6));
    }

    // =========================================================================
    // 1.1 PLATFORM CATEGORIES CRUD (ADMIN)
    // =========================================================================

    public static function listPlatformCategories(PDO $pdo, array $actor): array
    {
        $isAdmin = (($actor['role'] ?? '') === 'admin');
        $where = $isAdmin ? '' : 'WHERE pc.is_active = 1';
        $sql = "SELECT pc.id, pc.name, pc.slug, pc.icon_url, pc.sort_order, pc.is_active,
                       (SELECT COUNT(*) FROM dishes d WHERE d.platform_category_id = pc.id AND d.deleted_at IS NULL) AS dish_count
                FROM platform_categories pc
                $where
                ORDER BY pc.sort_order ASC, pc.id ASC";
        $rows = [];
        foreach ($pdo->query($sql)->fetchAll(PDO::FETCH_ASSOC) as $r) {
            $rows[] = self::projectPlatformCategory($r);
        }
        return $rows;
    }

    public static function createPlatformCategory(PDO $pdo, array $actor, array $input): array
    {
        if (($actor['role'] ?? '') !== 'admin') {
            throw new FoodHubDomainException(403, 'ADMIN_ONLY', 'Chỉ quản trị viên được quản lý danh mục nền tảng.');
        }
        $name = trim((string)($input['name'] ?? ''));
        if ($name === '' || mb_strlen($name, 'UTF-8') > 100) {
            throw new FoodHubDomainException(422, 'INVALID_CATEGORY_NAME', 'Tên danh mục bắt buộc và tối đa 100 ký tự.');
        }
        $slugInput = trim((string)($input['slug'] ?? ''));
        $slug = $slugInput !== '' ? self::slugifyVietnamese($slugInput) : self::slugifyVietnamese($name);
        $iconUrl = trim((string)($input['iconUrl'] ?? ''));
        if ($iconUrl !== '' && !preg_match('#^https?://#i', $iconUrl)) {
            throw new FoodHubDomainException(422, 'INVALID_ICON_URL', 'URL biểu tượng phải bắt đầu bằng http:// hoặc https://.');
        }
        $sortOrder = isset($input['sortOrder']) && is_numeric($input['sortOrder']) ? (int)$input['sortOrder'] : 0;
        $isActive = array_key_exists('isActive', $input) ? ((bool)$input['isActive'] ? 1 : 0) : 1;

        $dup = $pdo->prepare('SELECT id FROM platform_categories WHERE slug = ? LIMIT 1');
        $dup->execute([$slug]);
        if ($dup->fetchColumn()) {
            throw new FoodHubDomainException(409, 'DUPLICATE_CATEGORY_SLUG', 'Danh mục với đường dẫn "' . $slug . '" đã tồn tại.');
        }

        $ins = $pdo->prepare('INSERT INTO platform_categories(name, slug, icon_url, sort_order, is_active) VALUES(?, ?, ?, ?, ?)');
        $ins->execute([$name, $slug, $iconUrl !== '' ? $iconUrl : null, $sortOrder, $isActive]);
        $newId = (int)$pdo->lastInsertId();

        $fetch = $pdo->prepare(
            'SELECT pc.id, pc.name, pc.slug, pc.icon_url, pc.sort_order, pc.is_active, 0 AS dish_count
             FROM platform_categories pc WHERE pc.id = ?'
        );
        $fetch->execute([$newId]);
        return self::projectPlatformCategory($fetch->fetch(PDO::FETCH_ASSOC) ?: []);
    }

    public static function updatePlatformCategory(PDO $pdo, array $actor, int $categoryId, array $input): array
    {
        if (($actor['role'] ?? '') !== 'admin') {
            throw new FoodHubDomainException(403, 'ADMIN_ONLY', 'Chỉ quản trị viên được cập nhật danh mục nền tảng.');
        }
        $curStmt = $pdo->prepare('SELECT * FROM platform_categories WHERE id = ? LIMIT 1');
        $curStmt->execute([$categoryId]);
        $cur = $curStmt->fetch(PDO::FETCH_ASSOC);
        if (!$cur) {
            throw new FoodHubDomainException(404, 'CATEGORY_NOT_FOUND', 'Không tìm thấy danh mục nền tảng.');
        }

        $name = array_key_exists('name', $input) ? trim((string)$input['name']) : (string)$cur['name'];
        if ($name === '' || mb_strlen($name, 'UTF-8') > 100) {
            throw new FoodHubDomainException(422, 'INVALID_CATEGORY_NAME', 'Tên danh mục bắt buộc và tối đa 100 ký tự.');
        }
        $slug = array_key_exists('slug', $input) && trim((string)$input['slug']) !== ''
            ? self::slugifyVietnamese((string)$input['slug'])
            : (string)$cur['slug'];
        if ($slug !== (string)$cur['slug']) {
            $dup = $pdo->prepare('SELECT id FROM platform_categories WHERE slug = ? AND id <> ? LIMIT 1');
            $dup->execute([$slug, $categoryId]);
            if ($dup->fetchColumn()) {
                throw new FoodHubDomainException(409, 'DUPLICATE_CATEGORY_SLUG', 'Đường dẫn danh mục "' . $slug . '" đã tồn tại.');
            }
        }
        $iconUrl = array_key_exists('iconUrl', $input) ? trim((string)($input['iconUrl'] ?? '')) : (string)($cur['icon_url'] ?? '');
        if ($iconUrl !== '' && !preg_match('#^https?://#i', $iconUrl)) {
            throw new FoodHubDomainException(422, 'INVALID_ICON_URL', 'URL biểu tượng không hợp lệ.');
        }
        $sortOrder = array_key_exists('sortOrder', $input) && is_numeric($input['sortOrder'])
            ? (int)$input['sortOrder']
            : (int)$cur['sort_order'];
        $isActive = array_key_exists('isActive', $input)
            ? ((bool)$input['isActive'] ? 1 : 0)
            : (int)$cur['is_active'];

        $pdo->prepare('UPDATE platform_categories SET name = ?, slug = ?, icon_url = ?, sort_order = ?, is_active = ? WHERE id = ?')
            ->execute([$name, $slug, $iconUrl !== '' ? $iconUrl : null, $sortOrder, $isActive, $categoryId]);

        $fetch = $pdo->prepare(
            'SELECT pc.id, pc.name, pc.slug, pc.icon_url, pc.sort_order, pc.is_active,
                    (SELECT COUNT(*) FROM dishes d WHERE d.platform_category_id = pc.id AND d.deleted_at IS NULL) AS dish_count
             FROM platform_categories pc WHERE pc.id = ?'
        );
        $fetch->execute([$categoryId]);
        return self::projectPlatformCategory($fetch->fetch(PDO::FETCH_ASSOC) ?: []);
    }

    public static function deletePlatformCategory(PDO $pdo, array $actor, int $categoryId): array
    {
        if (($actor['role'] ?? '') !== 'admin') {
            throw new FoodHubDomainException(403, 'ADMIN_ONLY', 'Chỉ quản trị viên được xóa danh mục nền tảng.');
        }
        $cur = $pdo->prepare('SELECT id FROM platform_categories WHERE id = ? LIMIT 1');
        $cur->execute([$categoryId]);
        if (!$cur->fetchColumn()) {
            throw new FoodHubDomainException(404, 'CATEGORY_NOT_FOUND', 'Không tìm thấy danh mục nền tảng.');
        }
        $pdo->prepare('UPDATE dishes SET platform_category_id = NULL WHERE platform_category_id = ?')->execute([$categoryId]);
        $pdo->prepare('DELETE FROM platform_categories WHERE id = ?')->execute([$categoryId]);
        return ['ok' => true, 'deletedId' => (string)$categoryId];
    }

    private static function projectPlatformCategory(array $r): array
    {
        return [
            'id' => (string)($r['id'] ?? ''),
            'name' => (string)($r['name'] ?? ''),
            'slug' => (string)($r['slug'] ?? ''),
            'iconUrl' => (string)($r['icon_url'] ?? ''),
            'sortOrder' => (int)($r['sort_order'] ?? 0),
            'isActive' => (bool)($r['is_active'] ?? true),
            'dishCount' => (int)($r['dish_count'] ?? 0),
        ];
    }

    // =========================================================================
    // 1.2 MERCHANT-SPONSORED VOUCHERS CRUD (STORE-SCOPED)
    // =========================================================================

    private static function assertCanManageStoreVouchers(PDO $pdo, array $actor, int $storeId): void
    {
        $canStore = StoreHoursService::hasCapability($pdo, $actor, $storeId, 'canManageStore');
        $canMenu = StoreHoursService::hasCapability($pdo, $actor, $storeId, 'canManageMenu');
        if (!$canStore && !$canMenu) {
            throw new FoodHubDomainException(403, 'VOUCHER_MANAGE_FORBIDDEN', 'Tài khoản của bạn chưa được cấp quyền quản lý khuyến mãi của quán.');
        }
    }

    public static function listMerchantVouchers(PDO $pdo, array $actor, int $storeId): array
    {
        self::assertCanManageStoreVouchers($pdo, $actor, $storeId);
        $stmt = $pdo->prepare('SELECT * FROM vouchers WHERE store_id = ? ORDER BY created_at DESC, id DESC');
        $stmt->execute([$storeId]);
        $rows = [];
        foreach ($stmt->fetchAll(PDO::FETCH_ASSOC) as $r) {
            $rows[] = self::projectVoucher($r);
        }
        return $rows;
    }

    public static function createMerchantVoucher(PDO $pdo, array $actor, int $storeId, array $input): array
    {
        self::assertCanManageStoreVouchers($pdo, $actor, $storeId);
        $code = strtoupper(preg_replace('/[^A-Za-z0-9_-]/', '', trim((string)($input['code'] ?? ''))) ?? '');
        if (strlen($code) < 3 || strlen($code) > 32) {
            throw new FoodHubDomainException(422, 'INVALID_VOUCHER_CODE', 'Mã khuyến mãi phải gồm 3–32 ký tự chữ hoặc số (không dấu, không khoảng trắng).');
        }
        $title = trim((string)($input['title'] ?? ''));
        if ($title === '') {
            throw new FoodHubDomainException(422, 'INVALID_VOUCHER_TITLE', 'Vui lòng nhập tiêu đề ưu đãi.');
        }
        $type = strtolower(trim((string)($input['type'] ?? 'percentage')));
        if (!in_array($type, ['percentage', 'fixed', 'free_shipping'], true)) {
            throw new FoodHubDomainException(422, 'INVALID_VOUCHER_TYPE', 'Loại giảm giá không hợp lệ (percentage, fixed, free_shipping).');
        }
        $value = (float)($input['value'] ?? 0);
        if ($type === 'percentage' && ($value <= 0 || $value > 90)) {
            throw new FoodHubDomainException(422, 'INVALID_VOUCHER_VALUE', 'Mức giảm theo phần trăm phải từ 1% đến 90%.');
        }
        if ($type !== 'percentage' && $value <= 0) {
            throw new FoodHubDomainException(422, 'INVALID_VOUCHER_VALUE', 'Giá trị giảm giá phải lớn hơn 0đ.');
        }
        $maxDiscount = isset($input['maxDiscount']) && $input['maxDiscount'] !== '' && is_numeric($input['maxDiscount'])
            ? max(0.0, (float)$input['maxDiscount'])
            : null;
        if ($maxDiscount !== null && $maxDiscount <= 0.0) {
            $maxDiscount = null;
        }
        $minOrder = max(0.0, (float)($input['minOrderValue'] ?? 0));
        $usageLimit = isset($input['usageLimit']) && $input['usageLimit'] !== '' && is_numeric($input['usageLimit'])
            ? max(1, (int)$input['usageLimit'])
            : null;
        $desc = trim((string)($input['description'] ?? ''));
        $imageUrl = trim((string)($input['imageUrl'] ?? ''));
        $startDate = self::normalizeDateTime($input['startDate'] ?? null);
        $endDate = self::normalizeDateTime($input['endDate'] ?? null);
        $isActive = strtolower((string)($input['status'] ?? 'active')) === 'active' ? 1 : 0;

        $dup = $pdo->prepare('SELECT id FROM vouchers WHERE code = ? LIMIT 1');
        $dup->execute([$code]);
        if ($dup->fetchColumn()) {
            throw new FoodHubDomainException(409, 'DUPLICATE_VOUCHER_CODE', 'Mã khuyến mãi "' . $code . '" đã tồn tại trên hệ thống. Vui lòng chọn mã khác.');
        }

        // Always force store_id = $storeId and funding_source = 'merchant' so merchants can NEVER create platform-funded vouchers
        $hasFunding = SchemaInspector::hasColumn($pdo, 'vouchers', 'funding_source');
        $hasImage = SchemaInspector::hasColumn($pdo, 'vouchers', 'image_url');
        if ($hasFunding && $hasImage) {
            $q = $pdo->prepare(
                'INSERT INTO vouchers(store_id, funding_source, code, title, description, image_url, discount_type, discount_value, max_discount, min_order_amount, usage_limit, used_count, starts_at, ends_at, is_active)
                 VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?)'
            );
            $q->execute([$storeId, 'merchant', $code, $title, $desc !== '' ? $desc : null, $imageUrl !== '' ? $imageUrl : null, $type, $value, $maxDiscount, $minOrder, $usageLimit, $startDate, $endDate, $isActive]);
        } elseif ($hasFunding) {
            $q = $pdo->prepare(
                'INSERT INTO vouchers(store_id, funding_source, code, title, description, discount_type, discount_value, max_discount, min_order_amount, usage_limit, used_count, starts_at, ends_at, is_active)
                 VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?)'
            );
            $q->execute([$storeId, 'merchant', $code, $title, $desc !== '' ? $desc : null, $type, $value, $maxDiscount, $minOrder, $usageLimit, $startDate, $endDate, $isActive]);
        } else {
            $q = $pdo->prepare(
                'INSERT INTO vouchers(store_id, code, title, description, discount_type, discount_value, max_discount, min_order_amount, usage_limit, used_count, starts_at, ends_at, is_active)
                 VALUES(?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?)'
            );
            $q->execute([$storeId, $code, $title, $desc !== '' ? $desc : null, $type, $value, $maxDiscount, $minOrder, $usageLimit, $startDate, $endDate, $isActive]);
        }

        $newId = (int)$pdo->lastInsertId();
        $fetch = $pdo->prepare('SELECT * FROM vouchers WHERE id = ? LIMIT 1');
        $fetch->execute([$newId]);
        return self::projectVoucher($fetch->fetch(PDO::FETCH_ASSOC) ?: []);
    }

    public static function updateMerchantVoucher(PDO $pdo, array $actor, int $storeId, int $voucherId, array $input): array
    {
        self::assertCanManageStoreVouchers($pdo, $actor, $storeId);
        $curStmt = $pdo->prepare('SELECT * FROM vouchers WHERE id = ? AND store_id = ? LIMIT 1');
        $curStmt->execute([$voucherId, $storeId]);
        $cur = $curStmt->fetch(PDO::FETCH_ASSOC);
        if (!$cur) {
            throw new FoodHubDomainException(404, 'VOUCHER_NOT_FOUND', 'Không tìm thấy mã khuyến mãi thuộc cửa hàng của bạn.');
        }

        $title = array_key_exists('title', $input) ? trim((string)$input['title']) : (string)$cur['title'];
        if ($title === '') {
            throw new FoodHubDomainException(422, 'INVALID_VOUCHER_TITLE', 'Tiêu đề ưu đãi không được để trống.');
        }
        $desc = array_key_exists('description', $input) ? trim((string)($input['description'] ?? '')) : (string)($cur['description'] ?? '');
        $type = array_key_exists('type', $input) ? strtolower(trim((string)$input['type'])) : (string)$cur['discount_type'];
        if (!in_array($type, ['percentage', 'fixed', 'free_shipping'], true)) {
            throw new FoodHubDomainException(422, 'INVALID_VOUCHER_TYPE', 'Loại giảm giá không hợp lệ.');
        }
        $value = array_key_exists('value', $input) ? (float)$input['value'] : (float)$cur['discount_value'];
        if ($type === 'percentage' && ($value <= 0 || $value > 90)) {
            throw new FoodHubDomainException(422, 'INVALID_VOUCHER_VALUE', 'Mức giảm theo phần trăm phải từ 1% đến 90%.');
        }
        if ($type !== 'percentage' && $value <= 0) {
            throw new FoodHubDomainException(422, 'INVALID_VOUCHER_VALUE', 'Giá trị giảm giá phải lớn hơn 0đ.');
        }
        $maxDiscount = array_key_exists('maxDiscount', $input)
            ? (is_numeric($input['maxDiscount']) && (float)$input['maxDiscount'] > 0 ? (float)$input['maxDiscount'] : null)
            : ($cur['max_discount'] === null ? null : (float)$cur['max_discount']);
        $minOrder = array_key_exists('minOrderValue', $input)
            ? max(0.0, (float)$input['minOrderValue'])
            : (float)$cur['min_order_amount'];
        $usageLimit = array_key_exists('usageLimit', $input)
            ? (is_numeric($input['usageLimit']) && (int)$input['usageLimit'] > 0 ? (int)$input['usageLimit'] : null)
            : ($cur['usage_limit'] === null ? null : (int)$cur['usage_limit']);
        $startDate = array_key_exists('startDate', $input) ? self::normalizeDateTime($input['startDate']) : $cur['starts_at'];
        $endDate = array_key_exists('endDate', $input) ? self::normalizeDateTime($input['endDate']) : $cur['ends_at'];
        $isActive = array_key_exists('status', $input)
            ? (strtolower((string)$input['status']) === 'active' ? 1 : 0)
            : (int)$cur['is_active'];

        $pdo->prepare(
            'UPDATE vouchers
             SET title = ?, description = ?, discount_type = ?, discount_value = ?, max_discount = ?,
                 min_order_amount = ?, usage_limit = ?, starts_at = ?, ends_at = ?, is_active = ?
             WHERE id = ? AND store_id = ?'
        )->execute([
            $title,
            $desc !== '' ? $desc : null,
            $type,
            $value,
            $maxDiscount,
            $minOrder,
            $usageLimit,
            $startDate,
            $endDate,
            $isActive,
            $voucherId,
            $storeId,
        ]);

        $fetch = $pdo->prepare('SELECT * FROM vouchers WHERE id = ? AND store_id = ? LIMIT 1');
        $fetch->execute([$voucherId, $storeId]);
        return self::projectVoucher($fetch->fetch(PDO::FETCH_ASSOC) ?: []);
    }

    public static function deleteMerchantVoucher(PDO $pdo, array $actor, int $storeId, int $voucherId): array
    {
        self::assertCanManageStoreVouchers($pdo, $actor, $storeId);
        $stmt = $pdo->prepare('DELETE FROM vouchers WHERE id = ? AND store_id = ?');
        $stmt->execute([$voucherId, $storeId]);
        if ($stmt->rowCount() === 0) {
            throw new FoodHubDomainException(404, 'VOUCHER_NOT_FOUND', 'Không tìm thấy mã khuyến mãi thuộc cửa hàng của bạn.');
        }
        return ['ok' => true, 'deletedId' => (string)$voucherId];
    }

    private static function normalizeDateTime($raw): ?string
    {
        $s = trim((string)($raw ?? ''));
        if ($s === '') {
            return null;
        }
        if (preg_match('/^\d{4}-\d{2}-\d{2}$/', $s)) {
            return $s . ' 23:59:59';
        }
        if (preg_match('/^\d{4}-\d{2}-\d{2}[ T]\d{2}:\d{2}(:\d{2})?/', $s)) {
            $clean = str_replace('T', ' ', substr($s, 0, 19));
            return strlen($clean) === 16 ? ($clean . ':00') : $clean;
        }
        return null;
    }

    private static function projectVoucher(array $r): array
    {
        $fSrc = strtoupper((string)($r['funding_source'] ?? (($r['store_id'] ?? null) !== null ? 'merchant' : 'platform')));
        return [
            'id' => (string)($r['id'] ?? ''),
            'storeId' => ($r['store_id'] ?? null) === null ? null : (string)$r['store_id'],
            'fundingSource' => $fSrc,
            'code' => (string)($r['code'] ?? ''),
            'imageUrl' => (string)($r['image_url'] ?? ''),
            'type' => (string)($r['discount_type'] ?? 'percentage'),
            'value' => (float)($r['discount_value'] ?? 0),
            'maxDiscount' => (float)($r['max_discount'] ?? 0),
            'minOrderValue' => (float)($r['min_order_amount'] ?? 0),
            'usageCount' => (int)($r['used_count'] ?? 0),
            'usageLimit' => (int)($r['usage_limit'] ?? 0),
            'description' => (string)($r['description'] ?? ''),
            'title' => (string)($r['title'] ?? ''),
            'status' => ((int)($r['is_active'] ?? 0)) === 1 ? 'active' : 'expired',
            'startDate' => $r['starts_at'] ?? null,
            'endDate' => $r['ends_at'] ?? null,
        ];
    }
}
