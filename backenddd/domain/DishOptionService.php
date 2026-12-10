<?php
declare(strict_types=1);

require_once __DIR__ . '/DomainException.php';

/**
 * Shared Dish Option Group management & checkout validation service (Stage 3.2 & Stage 1.3).
 * Ensures regular checkout and AI checkout apply identical required-group, min/max,
 * availability, dish-ownership, and surcharge rules.
 */
final class DishOptionService {
    /**
     * Load option groups and options attached to a dish.
     *
     * @param bool $includeUnavailable Include disabled options (for Seller/Admin management UI).
     */
    public static function getDishOptionGroups(PDO $pdo, int $dishId, bool $includeUnavailable = false): array {
        if ($dishId <= 0 || !SchemaInspector::hasTable($pdo, 'option_groups')
            || !SchemaInspector::hasTable($pdo, 'options')
            || !SchemaInspector::hasTable($pdo, 'dish_option_groups')
        ) {
            return [];
        }

        $gStmt = $pdo->prepare(
            'SELECT og.id, og.store_id, og.name, og.min_select, og.max_select, dog.sort_order
             FROM dish_option_groups dog
             JOIN option_groups og ON og.id = dog.option_group_id
             WHERE dog.dish_id = ?
             ORDER BY dog.sort_order ASC, og.id ASC'
        );
        $gStmt->execute([$dishId]);
        $groups = $gStmt->fetchAll(PDO::FETCH_ASSOC);
        if (!$groups) {
            return [];
        }

        $groupIds = array_map(static fn($g) => (int)$g['id'], $groups);
        $marks = implode(',', array_fill(0, count($groupIds), '?'));
        $optSql = "SELECT id, option_group_id, name, extra_price, is_available, sort_order
                   FROM options
                   WHERE option_group_id IN ($marks)";
        if (!$includeUnavailable) {
            $optSql .= ' AND is_available = 1';
        }
        $optSql .= ' ORDER BY sort_order ASC, id ASC';

        $oStmt = $pdo->prepare($optSql);
        $oStmt->execute($groupIds);
        $optsByGroup = [];
        foreach ($oStmt->fetchAll(PDO::FETCH_ASSOC) as $opt) {
            $gid = (int)$opt['option_group_id'];
            $optsByGroup[$gid][] = [
                'id' => (string)$opt['id'],
                'idInt' => (int)$opt['id'],
                'groupId' => (string)$gid,
                'name' => (string)$opt['name'],
                'extraPrice' => (float)$opt['extra_price'],
                'available' => (bool)$opt['is_available'],
                'sortOrder' => (int)$opt['sort_order'],
            ];
        }

        $result = [];
        foreach ($groups as $g) {
            $gid = (int)$g['id'];
            $opts = $optsByGroup[$gid] ?? [];
            $minSel = max(0, (int)$g['min_select']);
            $maxSel = max($minSel, max(1, (int)$g['max_select']));
            $result[] = [
                'id' => (string)$gid,
                'idInt' => $gid,
                'name' => (string)$g['name'],
                'minSelect' => $minSel,
                'maxSelect' => $maxSel,
                'required' => $minSel > 0,
                'sortOrder' => (int)$g['sort_order'],
                'options' => $opts,
            ];
        }
        return $result;
    }

    /**
     * Batch-load option groups for multiple dishes in 2 SQL queries (eliminates N+1 on Seller menu!).
     *
     * @param int[] $dishIds
     * @return array<int, array<int, array<string, mixed>>>
     */
    public static function getOptionGroupsForDishes(PDO $pdo, array $dishIds, bool $includeUnavailable = false): array {
        $ids = array_values(array_unique(array_filter(array_map('intval', $dishIds), static fn($v) => $v > 0)));
        if (!$ids
            || !SchemaInspector::hasTable($pdo, 'option_groups')
            || !SchemaInspector::hasTable($pdo, 'options')
            || !SchemaInspector::hasTable($pdo, 'dish_option_groups')
        ) {
            return [];
        }
        $marks = implode(',', array_fill(0, count($ids), '?'));
        $gStmt = $pdo->prepare(
            "SELECT dog.dish_id, og.id, og.store_id, og.name, og.min_select, og.max_select, dog.sort_order
             FROM dish_option_groups dog
             JOIN option_groups og ON og.id = dog.option_group_id
             WHERE dog.dish_id IN ($marks)
             ORDER BY dog.dish_id ASC, dog.sort_order ASC, og.id ASC"
        );
        $gStmt->execute($ids);
        $rows = $gStmt->fetchAll(PDO::FETCH_ASSOC);
        if (!$rows) {
            return [];
        }
        $groupIds = array_values(array_unique(array_map(static fn($r) => (int)$r['id'], $rows)));
        $gMarks = implode(',', array_fill(0, count($groupIds), '?'));
        $optSql = "SELECT id, option_group_id, name, extra_price, is_available, sort_order
                   FROM options
                   WHERE option_group_id IN ($gMarks)";
        if (!$includeUnavailable) {
            $optSql .= ' AND is_available = 1';
        }
        $optSql .= ' ORDER BY sort_order ASC, id ASC';
        $oStmt = $pdo->prepare($optSql);
        $oStmt->execute($groupIds);
        $optsByGroup = [];
        foreach ($oStmt->fetchAll(PDO::FETCH_ASSOC) as $opt) {
            $gid = (int)$opt['option_group_id'];
            $optsByGroup[$gid][] = [
                'id' => (string)$opt['id'],
                'idInt' => (int)$opt['id'],
                'groupId' => (string)$gid,
                'name' => (string)$opt['name'],
                'extraPrice' => (float)$opt['extra_price'],
                'available' => (bool)$opt['is_available'],
                'sortOrder' => (int)$opt['sort_order'],
            ];
        }
        $byDish = [];
        foreach ($rows as $g) {
            $did = (int)$g['dish_id'];
            $gid = (int)$g['id'];
            $minSel = max(0, (int)$g['min_select']);
            $maxSel = max($minSel, max(1, (int)$g['max_select']));
            $byDish[$did][] = [
                'id' => (string)$gid,
                'idInt' => $gid,
                'name' => (string)$g['name'],
                'minSelect' => $minSel,
                'maxSelect' => $maxSel,
                'required' => $minSel > 0,
                'sortOrder' => (int)$g['sort_order'],
                'options' => $optsByGroup[$gid] ?? [],
            ];
        }
        return $byDish;
    }

    /**
     * Validate customer-selected option IDs for a dish inside an order transaction.
     *
     * @param int[] $selectedOptionIds
     * @return array{options: array<int, array{optionId: int, name: string, extraPrice: float}>, extraTotal: float}
     */
    public static function validateDishSelection(PDO $pdo, int $dishId, string $dishName, array $selectedOptionIds): array {
        $cleanIds = [];
        foreach ($selectedOptionIds as $rawId) {
            if (is_int($rawId) || (is_string($rawId) && ctype_digit(trim($rawId)))) {
                $val = (int)$rawId;
                if ($val > 0) $cleanIds[$val] = $val;
            }
        }
        $cleanIds = array_values($cleanIds);

        $allGroups = self::getDishOptionGroups($pdo, $dishId, true);
        if (!$allGroups) {
            if ($cleanIds !== []) {
                throw new FoodHubDomainException(
                    422,
                    'OPTION_NOT_BELONG_TO_DISH',
                    'Món "' . $dishName . '" không có tùy chọn đã gửi lên.'
                );
            }
            return ['options' => [], 'extraTotal' => 0.0];
        }

        $optionIndex = [];
        foreach ($allGroups as $g) {
            foreach ($g['options'] as $opt) {
                $optionIndex[$opt['idInt']] = [
                    'groupId' => $g['idInt'],
                    'groupName' => $g['name'],
                    'optionId' => $opt['idInt'],
                    'name' => $opt['name'],
                    'extraPrice' => (float)$opt['extraPrice'],
                    'available' => (bool)$opt['available'],
                ];
            }
        }

        $selectedByGroup = [];
        $verified = [];
        $extraTotal = 0.0;

        foreach ($cleanIds as $oid) {
            if (!isset($optionIndex[$oid])) {
                throw new FoodHubDomainException(
                    422,
                    'OPTION_NOT_BELONG_TO_DISH',
                    'Tùy chọn #' . $oid . ' không thuộc món "' . $dishName . '".'
                );
            }
            $meta = $optionIndex[$oid];
            if (!$meta['available']) {
                throw new FoodHubDomainException(
                    409,
                    'OPTION_UNAVAILABLE',
                    'Tùy chọn "' . $meta['name'] . '" của món "' . $dishName . '" vừa tạm hết.',
                    ['dishId' => (string)$dishId, 'optionId' => (string)$oid]
                );
            }
            $selectedByGroup[$meta['groupId']][] = $meta;
            $verified[] = [
                'optionId' => $meta['optionId'],
                'name' => $meta['name'],
                'extraPrice' => $meta['extraPrice'],
            ];
            $extraTotal += $meta['extraPrice'];
        }

        foreach ($allGroups as $g) {
            $gid = $g['idInt'];
            $chosenCount = count($selectedByGroup[$gid] ?? []);
            $availableInGroup = count(array_filter($g['options'], static fn($o) => $o['available']));
            // Enforce minSelect when at least minSelect available options exist; if store disabled all options in a required group, block cleanly!
            if ($g['minSelect'] > 0 && $availableInGroup < $g['minSelect']) {
                throw new FoodHubDomainException(
                    409,
                    'REQUIRED_OPTION_GROUP_EXHAUSTED',
                    'Nhóm tùy chọn bắt buộc "' . $g['name'] . '" của món "' . $dishName . '" hiện tạm hết lựa chọn.'
                );
            }
            if ($chosenCount < $g['minSelect']) {
                throw new FoodHubDomainException(
                    422,
                    'MISSING_REQUIRED_OPTIONS',
                    'Vui lòng chọn tối thiểu ' . $g['minSelect'] . ' mục cho nhóm "' . $g['name'] . '" của món "' . $dishName . '".',
                    ['dishId' => (string)$dishId, 'groupId' => $g['id'], 'minSelect' => $g['minSelect']]
                );
            }
            if ($chosenCount > $g['maxSelect']) {
                throw new FoodHubDomainException(
                    422,
                    'TOO_MANY_OPTIONS_SELECTED',
                    'Nhóm "' . $g['name'] . '" của món "' . $dishName . '" chỉ cho phép chọn tối đa ' . $g['maxSelect'] . ' mục.',
                    ['dishId' => (string)$dishId, 'groupId' => $g['id'], 'maxSelect' => $g['maxSelect']]
                );
            }
        }

        usort($verified, static fn($a, $b) => $a['optionId'] <=> $b['optionId']);
        return [
            'options' => $verified,
            'extraTotal' => round($extraTotal, 2),
        ];
    }

    /**
     * Seller/Admin replaces or updates the option groups of a dish they own.
     * Payload shape: optionGroups: [{id?, name, minSelect, maxSelect, options: [{id?, name, extraPrice, available}]}]
     */
    public static function saveDishOptionGroups(PDO $pdo, array $actor, int $dishId, array $groupsPayload): array {
        if (!in_array($actor['role'] ?? '', ['seller', 'admin'], true)) {
            throw new FoodHubDomainException(403, 'FORBIDDEN', 'Chỉ cửa hàng hoặc quản trị viên được quản lý tùy chọn món.');
        }

        $dStmt = $pdo->prepare(
            'SELECT d.id, d.store_id, m.owner_user_id
             FROM dishes d
             JOIN stores s ON s.id = d.store_id
             JOIN merchants m ON m.id = s.merchant_id
             WHERE d.id = ? AND d.deleted_at IS NULL
             LIMIT 1'
        );
        $dStmt->execute([$dishId]);
        $dish = $dStmt->fetch(PDO::FETCH_ASSOC);
        if (!$dish) {
            throw new FoodHubDomainException(404, 'DISH_NOT_FOUND', 'Không tìm thấy món ăn.');
        }
        if ($actor['role'] !== 'admin' && (int)$dish['owner_user_id'] !== (int)$actor['id']) {
            $staffCheck = SchemaInspector::hasTable($pdo, 'store_staff')
                ? $pdo->prepare("SELECT 1 FROM store_staff WHERE store_id = ? AND user_id = ? AND is_active = 1 AND staff_role IN ('owner','manager') LIMIT 1")
                : null;
            $hasStaff = false;
            if ($staffCheck) {
                $staffCheck->execute([(int)$dish['store_id'], (int)$actor['id']]);
                $hasStaff = (bool)$staffCheck->fetchColumn();
            }
            if (!$hasStaff) {
                throw new FoodHubDomainException(403, 'STORE_OWNERSHIP_REQUIRED', 'Bạn không có quyền quản lý tùy chọn của cửa hàng này.');
            }
        }

        $storeId = (int)$dish['store_id'];
        if (count($groupsPayload) > 15) {
            throw new FoodHubDomainException(422, 'TOO_MANY_OPTION_GROUPS', 'Mỗi món hỗ trợ tối đa 15 nhóm tùy chọn.');
        }

        $normalizedGroups = [];
        foreach ($groupsPayload as $gIdx => $rawGroup) {
            if (!is_array($rawGroup)) continue;
            $gName = mb_substr(trim((string)($rawGroup['name'] ?? '')), 0, 120, 'UTF-8');
            if ($gName === '') {
                throw new FoodHubDomainException(422, 'INVALID_OPTION_GROUP', 'Tên nhóm tùy chọn không được để trống.');
            }
            $minSel = max(0, (int)($rawGroup['minSelect'] ?? 0));
            $maxSel = max(1, (int)($rawGroup['maxSelect'] ?? 1));
            if ($minSel > $maxSel) {
                throw new FoodHubDomainException(422, 'INVALID_MIN_MAX', 'Số lựa chọn tối thiểu không được lớn hơn số lựa chọn tối đa ở nhóm "' . $gName . '".');
            }
            $rawOpts = is_array($rawGroup['options'] ?? null) ? $rawGroup['options'] : [];
            if (!$rawOpts) {
                throw new FoodHubDomainException(422, 'EMPTY_OPTION_GROUP', 'Nhóm tùy chọn "' . $gName . '" cần có ít nhất 1 lựa chọn.');
            }
            $normOpts = [];
            foreach ($rawOpts as $oIdx => $rawOpt) {
                if (!is_array($rawOpt)) continue;
                $oName = mb_substr(trim((string)($rawOpt['name'] ?? '')), 0, 120, 'UTF-8');
                if ($oName === '') {
                    throw new FoodHubDomainException(422, 'INVALID_OPTION_NAME', 'Tên lựa chọn trong nhóm "' . $gName . '" không được để trống.');
                }
                $extraPrice = round(max(0.0, (float)($rawOpt['extraPrice'] ?? 0)), 2);
                $avail = array_key_exists('available', $rawOpt) ? (bool)$rawOpt['available'] : true;
                $optId = isset($rawOpt['id']) && ctype_digit((string)$rawOpt['id']) ? (int)$rawOpt['id'] : null;
                $normOpts[] = [
                    'id' => $optId,
                    'name' => $oName,
                    'extraPrice' => $extraPrice,
                    'available' => $avail ? 1 : 0,
                    'sortOrder' => $oIdx,
                ];
            }
            if ($minSel > count($normOpts)) {
                throw new FoodHubDomainException(422, 'INVALID_MIN_SELECT', 'Nhóm "' . $gName . '" yêu cầu chọn tối thiểu ' . $minSel . ' nhưng chỉ có ' . count($normOpts) . ' mục.');
            }
            $groupId = isset($rawGroup['id']) && ctype_digit((string)$rawGroup['id']) ? (int)$rawGroup['id'] : null;
            $normalizedGroups[] = [
                'id' => $groupId,
                'name' => $gName,
                'minSelect' => $minSel,
                'maxSelect' => $maxSel,
                'sortOrder' => $gIdx,
                'options' => $normOpts,
            ];
        }

        $ownTx = !$pdo->inTransaction();
        if ($ownTx) $pdo->beginTransaction();
        try {
            // Find existing groups exclusively linked to this dish
            $oldLinksStmt = $pdo->prepare('SELECT option_group_id FROM dish_option_groups WHERE dish_id = ?');
            $oldLinksStmt->execute([$dishId]);
            $oldGroupIds = array_map('intval', $oldLinksStmt->fetchAll(PDO::FETCH_COLUMN));

            $pdo->prepare('DELETE FROM dish_option_groups WHERE dish_id = ?')->execute([$dishId]);

            $keptGroupIds = [];
            foreach ($normalizedGroups as $g) {
                $gid = null;
                if ($g['id'] !== null && in_array($g['id'], $oldGroupIds, true)) {
                    $checkStore = $pdo->prepare('SELECT id FROM option_groups WHERE id = ? AND store_id = ? LIMIT 1');
                    $checkStore->execute([$g['id'], $storeId]);
                    if ($checkStore->fetchColumn()) {
                        $gid = $g['id'];
                        $pdo->prepare('UPDATE option_groups SET name = ?, min_select = ?, max_select = ? WHERE id = ?')
                            ->execute([$g['name'], $g['minSelect'], $g['maxSelect'], $gid]);
                    }
                }
                if ($gid === null) {
                    $pdo->prepare('INSERT INTO option_groups (store_id, name, min_select, max_select) VALUES (?, ?, ?, ?)')
                        ->execute([$storeId, $g['name'], $g['minSelect'], $g['maxSelect']]);
                    $gid = (int)$pdo->lastInsertId();
                }
                $keptGroupIds[] = $gid;

                $pdo->prepare('INSERT INTO dish_option_groups (dish_id, option_group_id, sort_order) VALUES (?, ?, ?)')
                    ->execute([$dishId, $gid, $g['sortOrder']]);

                $existingOptsStmt = $pdo->prepare('SELECT id FROM options WHERE option_group_id = ?');
                $existingOptsStmt->execute([$gid]);
                $existingOptIds = array_map('intval', $existingOptsStmt->fetchAll(PDO::FETCH_COLUMN));
                $keptOptIds = [];

                foreach ($g['options'] as $opt) {
                    if ($opt['id'] !== null && in_array($opt['id'], $existingOptIds, true)) {
                        $pdo->prepare('UPDATE options SET name = ?, extra_price = ?, is_available = ?, sort_order = ? WHERE id = ? AND option_group_id = ?')
                            ->execute([$opt['name'], $opt['extraPrice'], $opt['available'], $opt['sortOrder'], $opt['id'], $gid]);
                        $keptOptIds[] = $opt['id'];
                    } else {
                        $pdo->prepare('INSERT INTO options (option_group_id, name, extra_price, is_available, sort_order) VALUES (?, ?, ?, ?, ?)')
                            ->execute([$gid, $opt['name'], $opt['extraPrice'], $opt['available'], $opt['sortOrder']]);
                        $keptOptIds[] = (int)$pdo->lastInsertId();
                    }
                }

                $removedOptIds = array_values(array_diff($existingOptIds, $keptOptIds));
                if ($removedOptIds) {
                    $m = implode(',', array_fill(0, count($removedOptIds), '?'));
                    // Soft-disable if referenced by cart_item_options, else delete cleanly
                    $inCart = SchemaInspector::hasTable($pdo, 'cart_item_options')
                        ? $pdo->prepare("SELECT DISTINCT option_id FROM cart_item_options WHERE option_id IN ($m)")
                        : null;
                    $refCartIds = [];
                    if ($inCart) {
                        $inCart->execute($removedOptIds);
                        $refCartIds = array_map('intval', $inCart->fetchAll(PDO::FETCH_COLUMN));
                    }
                    $safeDelete = array_values(array_diff($removedOptIds, $refCartIds));
                    if ($safeDelete) {
                        $dm = implode(',', array_fill(0, count($safeDelete), '?'));
                        $pdo->prepare("DELETE FROM options WHERE id IN ($dm)")->execute($safeDelete);
                    }
                    if ($refCartIds) {
                        $rm = implode(',', array_fill(0, count($refCartIds), '?'));
                        $pdo->prepare("UPDATE options SET is_available = 0 WHERE id IN ($rm)")->execute($refCartIds);
                    }
                }
            }

            // Clean up orphaned option_groups that were removed from this dish and aren't attached to any other dish
            $removedGroupIds = array_values(array_diff($oldGroupIds, $keptGroupIds));
            foreach ($removedGroupIds as $rgid) {
                $stillUsed = $pdo->prepare('SELECT 1 FROM dish_option_groups WHERE option_group_id = ? LIMIT 1');
                $stillUsed->execute([$rgid]);
                if (!$stillUsed->fetchColumn()) {
                    try {
                        $pdo->prepare('DELETE FROM option_groups WHERE id = ? AND store_id = ?')->execute([$rgid, $storeId]);
                    } catch (Throwable) {
                        $pdo->prepare('UPDATE options SET is_available = 0 WHERE option_group_id = ?')->execute([$rgid]);
                    }
                }
            }

            if ($ownTx) $pdo->commit();
        } catch (Throwable $e) {
            if ($ownTx && $pdo->inTransaction()) $pdo->rollBack();
            throw $e;
        }

        if (function_exists('foodhubInvalidateJsonCache')) {
            foodhubInvalidateJsonCache('catalog-dishes.json');
        }

        return self::getDishOptionGroups($pdo, $dishId, true);
    }
}
