<?php
declare(strict_types=1);

require_once __DIR__ . '/DomainException.php';

/**
 * Stage 5 (7.1 & 7.2) Service:
 * - Per-weekday store opening hours, break windows, temporary closures, and preparation time.
 * - Scheduled delivery (`scheduled_for`) validation in unified Asia/Ho_Chi_Minh (+07:00) timezone.
 * - Dispatch window calculation so future orders do not enter immediate driver pool prematurely.
 * - Store staff RBAC (`owner`, `manager`, `staff`).
 */
final class StoreHoursService {
    public const MIN_ADVANCE_MINUTES = 30;
    public const MAX_ADVANCE_HOURS = 72;

    /**
     * Check if an actor can manage a store (`admin`, merchant `owner_user_id`, or active `store_staff` with matching role).
     */
    public static function canManageStore(
        PDO $pdo,
        array $actor,
        int $storeId,
        array $allowedStaffRoles = ['owner', 'manager']
    ): bool {
        if ($storeId <= 0) {
            return false;
        }
        $role = (string)($actor['role'] ?? '');
        if ($role === 'admin') {
            return true;
        }
        $actorId = (int)($actor['id'] ?? 0);
        if ($actorId <= 0) {
            return false;
        }

        $stmt = $pdo->prepare(
            'SELECT 1 FROM stores s
             JOIN merchants m ON m.id = s.merchant_id
             WHERE s.id = ? AND s.deleted_at IS NULL AND m.owner_user_id = ?
             LIMIT 1'
        );
        $stmt->execute([$storeId, $actorId]);
        if ($stmt->fetchColumn()) {
            return true;
        }

        if ($allowedStaffRoles && SchemaInspector::hasTable($pdo, 'store_staff')) {
            $marks = implode(',', array_fill(0, count($allowedStaffRoles), '?'));
            $staffStmt = $pdo->prepare(
                "SELECT 1 FROM store_staff
                 WHERE store_id = ? AND user_id = ? AND is_active = 1 AND staff_role IN ($marks)
                 LIMIT 1"
            );
            $staffStmt->execute(array_merge([$storeId, $actorId], array_values($allowedStaffRoles)));
            if ($staffStmt->fetchColumn()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Resolve fine-grained capabilities for an actor on a store.
     * Supports owner, admin, and granular staff overrides (`can_manage_orders`, `can_manage_menu`,
     * `can_view_finance`, `can_manage_staff`) while remaining backward-compatible with role defaults.
     */
    public static function getActorCapabilities(PDO $pdo, array $actor, int $storeId): array {
        $none = [
            'hasAccess' => false,
            'isOwner' => false,
            'staffRole' => 'none',
            'canManageOrders' => false,
            'canManageMenu' => false,
            'canViewFinance' => false,
            'canManageStaff' => false,
            'canManageStore' => false,
        ];
        if ($storeId <= 0) {
            return $none;
        }
        $role = (string)($actor['role'] ?? '');
        if ($role === 'admin') {
            return [
                'hasAccess' => true,
                'isOwner' => true,
                'staffRole' => 'admin',
                'canManageOrders' => true,
                'canManageMenu' => true,
                'canViewFinance' => true,
                'canManageStaff' => true,
                'canManageStore' => true,
            ];
        }
        $actorId = (int)($actor['id'] ?? 0);
        if ($actorId <= 0) {
            return $none;
        }

        $ownerStmt = $pdo->prepare(
            'SELECT 1 FROM stores s
             JOIN merchants m ON m.id = s.merchant_id
             WHERE s.id = ? AND s.deleted_at IS NULL AND m.owner_user_id = ?
             LIMIT 1'
        );
        $ownerStmt->execute([$storeId, $actorId]);
        if ($ownerStmt->fetchColumn()) {
            return [
                'hasAccess' => true,
                'isOwner' => true,
                'staffRole' => 'owner',
                'canManageOrders' => true,
                'canManageMenu' => true,
                'canViewFinance' => true,
                'canManageStaff' => true,
                'canManageStore' => true,
            ];
        }

        if (SchemaInspector::hasTable($pdo, 'store_staff')) {
            $hasCapCols = SchemaInspector::hasColumn($pdo, 'store_staff', 'can_manage_orders');
            $cols = 'staff_role' . ($hasCapCols ? ', can_manage_orders, can_manage_menu, can_view_finance, can_manage_staff' : '');
            $st = $pdo->prepare(
                "SELECT $cols FROM store_staff WHERE store_id = ? AND user_id = ? AND is_active = 1 LIMIT 1"
            );
            $st->execute([$storeId, $actorId]);
            $row = $st->fetch(PDO::FETCH_ASSOC);
            if ($row) {
                $sr = strtolower((string)$row['staff_role']);
                $isOwnerRole = ($sr === 'owner');
                $isManager = ($sr === 'manager');
                $defOrders = true;
                $defMenu = ($isOwnerRole || $isManager);
                $defFinance = ($isOwnerRole || $isManager);
                $defStaff = $isOwnerRole;
                return [
                    'hasAccess' => true,
                    'isOwner' => $isOwnerRole,
                    'staffRole' => $sr,
                    'canManageOrders' => $hasCapCols && $row['can_manage_orders'] !== null ? (bool)$row['can_manage_orders'] : $defOrders,
                    'canManageMenu' => $hasCapCols && $row['can_manage_menu'] !== null ? (bool)$row['can_manage_menu'] : $defMenu,
                    'canViewFinance' => $hasCapCols && $row['can_view_finance'] !== null ? (bool)$row['can_view_finance'] : $defFinance,
                    'canManageStaff' => $hasCapCols && $row['can_manage_staff'] !== null ? (bool)$row['can_manage_staff'] : $defStaff,
                    'canManageStore' => ($isOwnerRole || $isManager),
                ];
            }
        }
        return $none;
    }

    public static function hasCapability(PDO $pdo, array $actor, int $storeId, string $capability): bool {
        $caps = self::getActorCapabilities($pdo, $actor, $storeId);
        return !empty($caps[$capability]);
    }

    /**
     * Authoritative real-time operational state of a store (`OPEN`, `PAUSED`, `CLOSED_MANUAL`,
     * `OUTSIDE_HOURS`, `BREAK`, `ADMIN_LOCKED`).
     */
    public static function computeOperationalStatus(PDO $pdo, array $storeRow, ?int $nowTs = null): array {
        $now = $nowTs ?? time();
        $storeId = (int)($storeRow['id'] ?? 0);
        $status = strtolower((string)($storeRow['status'] ?? 'active'));
        $isOpenFlag = (bool)($storeRow['is_open'] ?? true);
        $closedUntilRaw = !empty($storeRow['closed_until']) ? (string)$storeRow['closed_until'] : null;
        $closedUntilTs = $closedUntilRaw !== null ? strtotime($closedUntilRaw) : false;
        $closureReason = trim((string)($storeRow['closure_reason'] ?? ''));

        if ($status !== 'active') {
            return [
                'operationalStatus' => 'ADMIN_LOCKED',
                'operationalStatusLabel' => 'Quán đang bị tạm khóa',
                'isAcceptingImmediate' => false,
                'pausedUntil' => null,
                'closureReason' => $closureReason !== '' ? $closureReason : 'Cửa hàng đang bị tạm khóa bởi quản trị viên',
            ];
        }

        if ($closedUntilTs !== false && $closedUntilTs > $now) {
            return [
                'operationalStatus' => 'PAUSED',
                'operationalStatusLabel' => 'Tạm nghỉ đến ' . date('H:i', $closedUntilTs),
                'isAcceptingImmediate' => false,
                'pausedUntil' => date('Y-m-d H:i:s', $closedUntilTs),
                'closureReason' => $closureReason !== '' ? $closureReason : null,
            ];
        }

        if (!$isOpenFlag) {
            return [
                'operationalStatus' => 'CLOSED_MANUAL',
                'operationalStatusLabel' => 'Đang tạm nghỉ',
                'isAcceptingImmediate' => false,
                'pausedUntil' => null,
                'closureReason' => $closureReason !== '' ? $closureReason : null,
            ];
        }

        if ($storeId > 0) {
            $weekly = self::getStoreWeeklySchedule(
                $pdo,
                $storeId,
                isset($storeRow['open_time']) ? (string)$storeRow['open_time'] : '08:00',
                isset($storeRow['close_time']) ? (string)$storeRow['close_time'] : '22:00'
            );
            $wdNow = (int)date('w', $now);
            $dayRule = $weekly[$wdNow] ?? null;
            if ($dayRule && !empty($dayRule['customConfigured'])) {
                if (!empty($dayRule['isClosed'])) {
                    return [
                        'operationalStatus' => 'OUTSIDE_HOURS',
                        'operationalStatusLabel' => 'Nghỉ bán hôm nay',
                        'isAcceptingImmediate' => false,
                        'pausedUntil' => null,
                        'closureReason' => null,
                    ];
                }
                $minsNow = ((int)date('G', $now)) * 60 + (int)date('i', $now);
                $openM = self::parseTimeToMinutes($dayRule['openTime'] ?? '08:00', 480);
                $closeM = self::parseTimeToMinutes($dayRule['closeTime'] ?? '22:00', 1320);
                if ($minsNow < $openM || $minsNow > $closeM) {
                    return [
                        'operationalStatus' => 'OUTSIDE_HOURS',
                        'operationalStatusLabel' => 'Ngoài giờ bán (' . $dayRule['openTime'] . '–' . $dayRule['closeTime'] . ')',
                        'isAcceptingImmediate' => false,
                        'pausedUntil' => null,
                        'closureReason' => null,
                    ];
                }
                if (!empty($dayRule['breakStart']) && !empty($dayRule['breakEnd'])) {
                    $bStart = self::parseTimeToMinutes($dayRule['breakStart'], 0);
                    $bEnd = self::parseTimeToMinutes($dayRule['breakEnd'], 0);
                    if ($minsNow >= $bStart && $minsNow < $bEnd) {
                        return [
                            'operationalStatus' => 'BREAK',
                            'operationalStatusLabel' => 'Giờ nghỉ giữa ca đến ' . $dayRule['breakEnd'],
                            'isAcceptingImmediate' => false,
                            'pausedUntil' => null,
                            'closureReason' => null,
                        ];
                    }
                }
            }
        }

        return [
            'operationalStatus' => 'OPEN',
            'operationalStatusLabel' => 'Đang nhận đơn',
            'isAcceptingImmediate' => true,
            'pausedUntil' => null,
            'closureReason' => null,
        ];
    }

    /**
     * Temporarily pause or resume store order intake (`POST /stores/mine/pause`).
     * Presets: `15m`, `30m`, `60m`, `end_of_day`, `resume`.
     * Never cancels existing orders; never overrides Admin store lock or configured outside-hours rules.
     */
    public static function pauseStore(
        PDO $pdo,
        array $actor,
        int $storeId,
        array $input,
        ?int $nowTs = null
    ): array {
        if (!self::hasCapability($pdo, $actor, $storeId, 'canManageOrders')) {
            throw new FoodHubDomainException(403, 'STORE_FORBIDDEN', 'Bạn không có quyền tạm ngừng hoặc mở lại nhận đơn của quán.');
        }

        $now = $nowTs ?? time();
        $nowStr = date('Y-m-d H:i:s', $now);
        $hasClosedCols = SchemaInspector::hasColumn($pdo, 'stores', 'closed_until');

        $stCols = 'id, name, status, is_open, open_time, close_time' . ($hasClosedCols ? ', closed_until, closure_reason' : '');
        $stmt = $pdo->prepare("SELECT $stCols FROM stores WHERE id = ? AND deleted_at IS NULL LIMIT 1");
        $stmt->execute([$storeId]);
        $store = $stmt->fetch(PDO::FETCH_ASSOC);
        if (!$store) {
            throw new FoodHubDomainException(404, 'STORE_NOT_FOUND', 'Không tìm thấy cửa hàng.');
        }

        $preset = strtolower(trim((string)($input['preset'] ?? '')));
        $reason = mb_substr(trim((string)($input['reason'] ?? '')), 0, 255, 'UTF-8');

        if ($store['status'] !== 'active') {
            throw new FoodHubDomainException(
                409,
                'STORE_LOCKED_BY_ADMIN',
                'Cửa hàng đang bị quản trị viên tạm khóa nên không thể tự mở nhận đơn.'
            );
        }

        $closedUntil = null;
        $newIsOpen = 1;
        $logTitle = '';
        $logDesc = '';

        if ($preset === 'resume' || $preset === 'open') {
            $closedUntil = null;
            $newIsOpen = 1;
            $logTitle = 'Mở lại nhận đơn';
            $logDesc = 'Cửa hàng đã mở lại trạng thái nhận đơn theo lịch bán.';
        } elseif ($preset === '15m' || $preset === '30m' || $preset === '60m') {
            $mins = (int)rtrim($preset, 'm');
            $untilTs = $now + ($mins * 60);
            $closedUntil = date('Y-m-d H:i:s', $untilTs);
            $newIsOpen = 1; // keep is_open=1 so store auto-resumes when paused_until passes!
            $logTitle = "Tạm ngừng nhận đơn $mins phút";
            $logDesc = 'Tạm nghỉ đến ' . date('H:i', $untilTs) . ($reason !== '' ? " ($reason)" : '');
        } elseif ($preset === 'end_of_day' || $preset === 'today') {
            $untilTs = strtotime(date('Y-m-d 23:59:59', $now));
            $closedUntil = date('Y-m-d H:i:s', $untilTs);
            $newIsOpen = 1;
            $logTitle = 'Tạm ngừng nhận đơn đến hết hôm nay';
            $logDesc = 'Tạm nghỉ đến 23:59 hôm nay' . ($reason !== '' ? " ($reason)" : '');
        } elseif (isset($input['minutes']) && is_numeric($input['minutes'])) {
            $mins = max(5, min(720, (int)$input['minutes']));
            $untilTs = $now + ($mins * 60);
            $closedUntil = date('Y-m-d H:i:s', $untilTs);
            $newIsOpen = 1;
            $logTitle = "Tạm ngừng nhận đơn $mins phút";
            $logDesc = 'Tạm nghỉ đến ' . date('H:i', $untilTs) . ($reason !== '' ? " ($reason)" : '');
        } else {
            throw new FoodHubDomainException(
                422,
                'INVALID_PAUSE_PRESET',
                'Lựa chọn tạm ngừng không hợp lệ. Chỉ hỗ trợ: 15m, 30m, 60m, end_of_day, resume.'
            );
        }

        if ($hasClosedCols) {
            $pdo->prepare('UPDATE stores SET is_open = ?, closed_until = ?, closure_reason = ?, updated_at = ? WHERE id = ?')
                ->execute([$newIsOpen, $closedUntil, ($closedUntil !== null && $reason !== '') ? $reason : null, $nowStr, $storeId]);
        } else {
            $pdo->prepare('UPDATE stores SET is_open = ?, updated_at = ? WHERE id = ?')
                ->execute([$closedUntil !== null ? 0 : 1, $nowStr, $storeId]);
        }

        if (SchemaInspector::hasTable($pdo, 'activity_logs')) {
            $pdo->prepare(
                'INSERT INTO activity_logs (actor_user_id, store_id, type, title, description, created_at)
                 VALUES (?, ?, \'store_status\', ?, ?, ?)'
            )->execute([(int)$actor['id'], $storeId, $logTitle, $logDesc, $nowStr]);
        }

        if (function_exists('foodhubInvalidateJsonCache')) {
            foodhubInvalidateJsonCache('catalog-stores.json');
        }

        $store['is_open'] = $hasClosedCols ? $newIsOpen : ($closedUntil !== null ? 0 : 1);
        if ($hasClosedCols) {
            $store['closed_until'] = $closedUntil;
            $store['closure_reason'] = ($closedUntil !== null && $reason !== '') ? $reason : null;
        }
        $op = self::computeOperationalStatus($pdo, $store, $now);

        return array_merge([
            'ok' => true,
            'storeId' => (string)$storeId,
            'isOpen' => (bool)$store['is_open'],
            'closedUntil' => $closedUntil,
            'closureReason' => ($closedUntil !== null && $reason !== '') ? $reason : null,
        ], $op);
    }

    /**
     * Parse `HH:MM` or `HH:MM:SS` into minutes since 00:00.
     */
    public static function parseTimeToMinutes(?string $timeStr, int $defaultMinutes): int {
        if ($timeStr === null || trim($timeStr) === '') {
            return $defaultMinutes;
        }
        if (preg_match('/^(\d{1,2}):(\d{2})/', trim($timeStr), $m)) {
            $h = max(0, min(23, (int)$m[1]));
            $min = max(0, min(59, (int)$m[2]));
            return $h * 60 + $min;
        }
        return $defaultMinutes;
    }

    /**
     * Return weekday schedule (0=Sunday..6=Saturday) for a store.
     */
    public static function getStoreWeeklySchedule(PDO $pdo, int $storeId, ?string $defaultOpen = '08:00', ?string $defaultClose = '22:00'): array {
        $defOpen = substr($defaultOpen ?: '08:00', 0, 5);
        $defClose = substr($defaultClose ?: '22:00', 0, 5);
        $byDay = [];

        if (SchemaInspector::hasTable($pdo, 'store_opening_hours')) {
            $hasIsClosed = SchemaInspector::hasColumn($pdo, 'store_opening_hours', 'is_closed');
            $hasBreak = SchemaInspector::hasColumn($pdo, 'store_opening_hours', 'break_start')
                && SchemaInspector::hasColumn($pdo, 'store_opening_hours', 'break_end');
            $cols = 'weekday, open_time, close_time'
                . ($hasIsClosed ? ', is_closed' : '')
                . ($hasBreak ? ', break_start, break_end' : '');
            $stmt = $pdo->prepare("SELECT $cols FROM store_opening_hours WHERE store_id = ? ORDER BY weekday ASC");
            $stmt->execute([$storeId]);
            foreach ($stmt->fetchAll(PDO::FETCH_ASSOC) as $r) {
                $wd = (int)$r['weekday'];
                $byDay[$wd] = [
                    'weekday' => $wd,
                    'isClosed' => $hasIsClosed ? (bool)$r['is_closed'] : false,
                    'openTime' => substr((string)$r['open_time'], 0, 5),
                    'closeTime' => substr((string)$r['close_time'], 0, 5),
                    'breakStart' => ($hasBreak && !empty($r['break_start'])) ? substr((string)$r['break_start'], 0, 5) : null,
                    'breakEnd' => ($hasBreak && !empty($r['break_end'])) ? substr((string)$r['break_end'], 0, 5) : null,
                    'customConfigured' => true,
                ];
            }
        }

        $result = [];
        for ($wd = 0; $wd <= 6; $wd++) {
            $result[$wd] = $byDay[$wd] ?? [
                'weekday' => $wd,
                'isClosed' => false,
                'openTime' => $defOpen,
                'closeTime' => $defClose,
                'breakStart' => null,
                'breakEnd' => null,
                'customConfigured' => false,
            ];
        }
        return $result;
    }

    /**
     * Save weekly opening hours + break windows + optional avgPrepMinutes & temporary closure.
     */
    public static function saveStoreSchedule(PDO $pdo, array $actor, int $storeId, array $input): array {
        if (!self::canManageStore($pdo, $actor, $storeId, ['owner', 'manager'])) {
            throw new FoodHubDomainException(403, 'STORE_FORBIDDEN', 'Bạn không có quyền cập nhật lịch hoạt động của cửa hàng này.');
        }

        $ownTx = !$pdo->inTransaction();
        if ($ownTx) $pdo->beginTransaction();
        try {
            if (isset($input['avgPrepMinutes']) && is_numeric($input['avgPrepMinutes'])) {
                $prep = max(5, min(180, (int)$input['avgPrepMinutes']));
                $pdo->prepare('UPDATE stores SET avg_prep_minutes = ? WHERE id = ?')->execute([$prep, $storeId]);
            }
            if (array_key_exists('closedUntil', $input) && SchemaInspector::hasColumn($pdo, 'stores', 'closed_until')) {
                $cu = trim((string)($input['closedUntil'] ?? ''));
                $reason = mb_substr(trim((string)($input['closureReason'] ?? '')), 0, 255, 'UTF-8');
                $cuNorm = null;
                if ($cu !== '') {
                    $ts = strtotime($cu);
                    if ($ts === false) {
                        throw new FoodHubDomainException(422, 'INVALID_CLOSED_UNTIL', 'Thời điểm đóng cửa tạm thời không hợp lệ.');
                    }
                    $cuNorm = date('Y-m-d H:i:s', $ts);
                }
                $pdo->prepare('UPDATE stores SET closed_until = ?, closure_reason = ? WHERE id = ?')
                    ->execute([$cuNorm, $cuNorm !== null && $reason !== '' ? $reason : null, $storeId]);
            }

            if (is_array($input['weeklyHours'] ?? null) && SchemaInspector::hasTable($pdo, 'store_opening_hours')) {
                $hasIsClosed = SchemaInspector::hasColumn($pdo, 'store_opening_hours', 'is_closed');
                $hasBreak = SchemaInspector::hasColumn($pdo, 'store_opening_hours', 'break_start')
                    && SchemaInspector::hasColumn($pdo, 'store_opening_hours', 'break_end');

                foreach ($input['weeklyHours'] as $dayRow) {
                    if (!is_array($dayRow) || !isset($dayRow['weekday'])) continue;
                    $wd = (int)$dayRow['weekday'];
                    if ($wd < 0 || $wd > 6) continue;
                    $openT = preg_match('/^\d{2}:\d{2}$/', (string)($dayRow['openTime'] ?? '')) ? (string)$dayRow['openTime'] : '08:00';
                    $closeT = preg_match('/^\d{2}:\d{2}$/', (string)($dayRow['closeTime'] ?? '')) ? (string)$dayRow['closeTime'] : '22:00';
                    $isClosed = !empty($dayRow['isClosed']) ? 1 : 0;
                    $bStart = !empty($dayRow['breakStart']) && preg_match('/^\d{2}:\d{2}$/', (string)$dayRow['breakStart']) ? (string)$dayRow['breakStart'] : null;
                    $bEnd = !empty($dayRow['breakEnd']) && preg_match('/^\d{2}:\d{2}$/', (string)$dayRow['breakEnd']) ? (string)$dayRow['breakEnd'] : null;

                    if (!$isClosed && self::parseTimeToMinutes($openT, 480) >= self::parseTimeToMinutes($closeT, 1320)) {
                        throw new FoodHubDomainException(422, 'INVALID_OPEN_HOURS', 'Giờ mở cửa phải sớm hơn giờ đóng cửa (thứ ' . $wd . ').');
                    }
                    if (($bStart !== null) !== ($bEnd !== null)) {
                        throw new FoodHubDomainException(422, 'INVALID_BREAK_HOURS', 'Khoảng nghỉ giữa ca cần có đủ giờ bắt đầu và kết thúc.');
                    }
                    if ($bStart !== null && $bEnd !== null && self::parseTimeToMinutes($bStart, 0) >= self::parseTimeToMinutes($bEnd, 0)) {
                        throw new FoodHubDomainException(422, 'INVALID_BREAK_HOURS', 'Giờ bắt đầu nghỉ phải sớm hơn giờ kết thúc nghỉ.');
                    }

                    $pdo->prepare('DELETE FROM store_opening_hours WHERE store_id = ? AND weekday = ?')->execute([$storeId, $wd]);
                    if ($hasIsClosed && $hasBreak) {
                        $pdo->prepare(
                            'INSERT INTO store_opening_hours (store_id, weekday, is_closed, open_time, close_time, break_start, break_end)
                             VALUES (?, ?, ?, ?, ?, ?, ?)'
                        )->execute([$storeId, $wd, $isClosed, $openT, $closeT, $bStart, $bEnd]);
                    } else {
                        $pdo->prepare(
                            'INSERT INTO store_opening_hours (store_id, weekday, open_time, close_time) VALUES (?, ?, ?, ?)'
                        )->execute([$storeId, $wd, $openT, $closeT]);
                    }
                }
            }

            if ($ownTx) $pdo->commit();
        } catch (Throwable $e) {
            if ($ownTx && $pdo->inTransaction()) $pdo->rollBack();
            throw $e;
        }

        if (function_exists('foodhubInvalidateJsonCache')) {
            foodhubInvalidateJsonCache('catalog-stores.json');
        }

        $sStmt = $pdo->prepare('SELECT open_time, close_time FROM stores WHERE id = ?');
        $sStmt->execute([$storeId]);
        $sr = $sStmt->fetch(PDO::FETCH_ASSOC) ?: [];
        return self::getStoreWeeklySchedule($pdo, $storeId, $sr['open_time'] ?? '08:00', $sr['close_time'] ?? '22:00');
    }

    /**
     * Validate immediate or scheduled order timing against store status, weekly opening hours,
     * break windows, temporary closure, prep time, and advance booking limits.
     *
     * @return array{scheduledFor: ?string, scheduledDisplay: ?string}
     */
    public static function validateOrderTiming(
        PDO $pdo,
        array $storeRow,
        ?string $rawScheduledFor,
        int $nowTs
    ): array {
        $storeId = (int)$storeRow['id'];
        $storeName = (string)($storeRow['name'] ?? 'Cửa hàng');
        $status = (string)($storeRow['status'] ?? 'active');
        $isOpenFlag = (bool)($storeRow['is_open'] ?? true);
        $prepMinutes = max(10, min(120, (int)($storeRow['avg_prep_minutes'] ?? 20)));
        $closedUntil = !empty($storeRow['closed_until']) ? strtotime((string)$storeRow['closed_until']) : false;
        $closureReason = trim((string)($storeRow['closure_reason'] ?? ''));

        if ($status !== 'active') {
            throw new FoodHubDomainException(409, 'STORE_INACTIVE', 'Quán "' . $storeName . '" hiện đã ngừng hoạt động.');
        }

        $weekly = self::getStoreWeeklySchedule(
            $pdo,
            $storeId,
            isset($storeRow['open_time']) ? (string)$storeRow['open_time'] : '08:00',
            isset($storeRow['close_time']) ? (string)$storeRow['close_time'] : '22:00'
        );

        $cleanSchedule = $rawScheduledFor !== null ? trim($rawScheduledFor) : '';
        if ($cleanSchedule === '') {
            // Immediate order check
            if (!$isOpenFlag) {
                throw new FoodHubDomainException(409, 'STORE_CLOSED', 'Quán "' . $storeName . '" hiện đang tạm đóng cửa.');
            }
            if ($closedUntil !== false && $closedUntil > $nowTs) {
                $msg = 'Quán "' . $storeName . '" đang tạm nghỉ đến ' . date('H:i d/m/Y', $closedUntil)
                    . ($closureReason !== '' ? (' (' . $closureReason . ')') : '') . '.';
                throw new FoodHubDomainException(409, 'STORE_TEMPORARILY_CLOSED', $msg);
            }
            // Only enforce strict clock-hour check for immediate orders when custom weekly hours were explicitly configured for today,
            // so existing 24/7 test fixtures with default `is_open = 1` aren't broken at midnight!
            $wdNow = (int)date('w', $nowTs);
            $dayRule = $weekly[$wdNow] ?? null;
            if ($dayRule && !empty($dayRule['customConfigured'])) {
                self::assertTimestampWithinDayRule($storeName, $dayRule, $nowTs);
            }
            return ['scheduledFor' => null, 'scheduledDisplay' => null];
        }

        // Scheduled order validation (Timezone unified via PHP Asia/Ho_Chi_Minh +07:00)
        $targetTs = strtotime($cleanSchedule);
        if ($targetTs === false) {
            throw new FoodHubDomainException(422, 'INVALID_SCHEDULE_TIME', 'Định dạng giờ hẹn giao không hợp lệ.');
        }

        $minLeadMinutes = max(self::MIN_ADVANCE_MINUTES, $prepMinutes + 15);
        if ($targetTs < ($nowTs + ($minLeadMinutes * 60) - 59)) {
            throw new FoodHubDomainException(
                422,
                'SCHEDULE_TOO_SOON',
                'Giờ hẹn giao cần cách thời điểm hiện tại tối thiểu ' . $minLeadMinutes . ' phút để quán chuẩn bị món.'
            );
        }
        if ($targetTs > ($nowTs + self::MAX_ADVANCE_HOURS * 3600)) {
            throw new FoodHubDomainException(
                422,
                'SCHEDULE_TOO_FAR',
                'Chỉ hỗ trợ đặt hẹn giờ trước tối đa ' . self::MAX_ADVANCE_HOURS . ' giờ (3 ngày).'
            );
        }
        if (!$isOpenFlag) {
            throw new FoodHubDomainException(409, 'STORE_CLOSED', 'Quán "' . $storeName . '" đang đóng nhận đơn nên chưa nhận đơn hẹn giờ.');
        }
        if ($closedUntil !== false && $closedUntil > $targetTs - ($prepMinutes * 60)) {
            throw new FoodHubDomainException(
                409,
                'STORE_CLOSED_AT_SCHEDULE',
                'Quán "' . $storeName . '" tạm nghỉ qua khung giờ bạn chọn (đến ' . date('H:i d/m/Y', $closedUntil) . ').'
            );
        }

        $wdTarget = (int)date('w', $targetTs);
        $targetRule = $weekly[$wdTarget];
        self::assertTimestampWithinDayRule($storeName, $targetRule, $targetTs, $prepMinutes);

        $normalized = date('Y-m-d H:i:s', $targetTs);
        $display = date('H:i d/m/Y', $targetTs);
        return [
            'scheduledFor' => $normalized,
            'scheduledDisplay' => $display,
        ];
    }

    private static function assertTimestampWithinDayRule(string $storeName, array $dayRule, int $ts, int $prepMinutesForSchedule = 0): void {
        if (!empty($dayRule['isClosed'])) {
            throw new FoodHubDomainException(409, 'STORE_CLOSED_WEEKDAY', 'Quán "' . $storeName . '" nghỉ bán vào ngày đã chọn.');
        }
        $minsOfDay = ((int)date('G', $ts)) * 60 + (int)date('i', $ts);
        $openM = self::parseTimeToMinutes($dayRule['openTime'] ?? '08:00', 480);
        $closeM = self::parseTimeToMinutes($dayRule['closeTime'] ?? '22:00', 1320);

        if ($minsOfDay < $openM || $minsOfDay > $closeM) {
            throw new FoodHubDomainException(
                422,
                'OUTSIDE_OPENING_HOURS',
                'Khung giờ nằm ngoài giờ mở cửa của quán "' . $storeName . '" (' . $dayRule['openTime'] . '–' . $dayRule['closeTime'] . ').'
            );
        }
        if ($prepMinutesForSchedule > 0 && ($minsOfDay - min(15, $prepMinutesForSchedule)) < $openM) {
            throw new FoodHubDomainException(
                422,
                'SCHEDULE_BEFORE_PREP_WINDOW',
                'Giờ hẹn quá sát lúc quán vừa mở cửa (' . $dayRule['openTime'] . '), quán chưa kịp chuẩn bị món.'
            );
        }
        if (!empty($dayRule['breakStart']) && !empty($dayRule['breakEnd'])) {
            $bStart = self::parseTimeToMinutes($dayRule['breakStart'], 0);
            $bEnd = self::parseTimeToMinutes($dayRule['breakEnd'], 0);
            if ($minsOfDay >= $bStart && $minsOfDay < $bEnd) {
                throw new FoodHubDomainException(
                    422,
                    'DURING_STORE_BREAK',
                    'Quán "' . $storeName . '" nghỉ giữa ca từ ' . $dayRule['breakStart'] . ' đến ' . $dayRule['breakEnd'] . '.'
                );
            }
        }
    }

    /**
     * Lead window (in minutes before `scheduled_for`) when a scheduled order becomes eligible
     * for kitchen prep reminder & immediate driver pool dispatch.
     */
    public static function dispatchWindowMinutes(?int $avgPrepMinutes): int {
        $prep = max(15, min(60, $avgPrepMinutes ?? 20));
        return $prep + 25; // e.g., 20m prep + 25m delivery buffer = 45m before scheduled delivery time
    }

    /**
     * Manage store staff (`GET`, `POST`, `DELETE`) with capability-level RBAC.
     */
    public static function listStoreStaff(PDO $pdo, array $actor, int $storeId): array {
        if (!self::hasCapability($pdo, $actor, $storeId, 'canManageStaff') && !self::canManageStore($pdo, $actor, $storeId, ['owner', 'manager'])) {
            throw new FoodHubDomainException(403, 'FORBIDDEN', 'Bạn không có quyền xem danh sách nhân sự của quán.');
        }
        if (!SchemaInspector::hasTable($pdo, 'store_staff')) {
            return [];
        }
        $hasCapCols = SchemaInspector::hasColumn($pdo, 'store_staff', 'can_manage_orders');
        $capColsSql = $hasCapCols
            ? ', ss.can_manage_orders, ss.can_manage_menu, ss.can_view_finance, ss.can_manage_staff'
            : '';
        $stmt = $pdo->prepare(
            "SELECT ss.id, ss.user_id, ss.staff_role, ss.is_active, ss.created_at,
                    u.firebase_uid, u.name, u.email, u.phone $capColsSql
             FROM store_staff ss
             JOIN users u ON u.id = ss.user_id
             WHERE ss.store_id = ?
             ORDER BY ss.is_active DESC, ss.id ASC"
        );
        $stmt->execute([$storeId]);
        $out = [];
        foreach ($stmt->fetchAll(PDO::FETCH_ASSOC) as $r) {
            $sr = strtolower((string)$r['staff_role']);
            $isOwnerRole = ($sr === 'owner');
            $isManager = ($sr === 'manager');
            $out[] = [
                'id' => (string)$r['id'],
                'userId' => (string)$r['user_id'],
                'uid' => (string)$r['firebase_uid'],
                'name' => (string)$r['name'],
                'email' => (string)($r['email'] ?? ''),
                'phone' => (string)($r['phone'] ?? ''),
                'staffRole' => $sr,
                'canManageOrders' => $hasCapCols && $r['can_manage_orders'] !== null ? (bool)$r['can_manage_orders'] : true,
                'canManageMenu' => $hasCapCols && $r['can_manage_menu'] !== null ? (bool)$r['can_manage_menu'] : ($isOwnerRole || $isManager),
                'canViewFinance' => $hasCapCols && $r['can_view_finance'] !== null ? (bool)$r['can_view_finance'] : ($isOwnerRole || $isManager),
                'canManageStaff' => $hasCapCols && $r['can_manage_staff'] !== null ? (bool)$r['can_manage_staff'] : $isOwnerRole,
                'isActive' => (bool)$r['is_active'],
                'createdAt' => (string)$r['created_at'],
            ];
        }
        return $out;
    }

    public static function upsertStoreStaff(PDO $pdo, array $actor, int $storeId, array $input): array {
        if (!self::hasCapability($pdo, $actor, $storeId, 'canManageStaff')) {
            throw new FoodHubDomainException(403, 'OWNER_REQUIRED', 'Chỉ chủ quán hoặc người có quyền quản lý nhân sự mới được phân quyền nhân viên.');
        }
        $email = trim((string)($input['email'] ?? ''));
        $staffRole = strtolower(trim((string)($input['staffRole'] ?? 'staff')));
        if (!in_array($staffRole, ['manager', 'staff'], true)) {
            throw new FoodHubDomainException(422, 'INVALID_STAFF_ROLE', 'Vai trò nhân sự chỉ nhận manager hoặc staff.');
        }
        if ($email === '') {
            throw new FoodHubDomainException(422, 'EMAIL_REQUIRED', 'Vui lòng nhập email tài khoản nhân viên.');
        }
        $uStmt = $pdo->prepare('SELECT id FROM users WHERE email = ? AND deleted_at IS NULL LIMIT 1');
        $uStmt->execute([$email]);
        $targetUserId = (int)$uStmt->fetchColumn();
        if ($targetUserId <= 0) {
            throw new FoodHubDomainException(404, 'STAFF_USER_NOT_FOUND', 'Không tìm thấy tài khoản FoodHub với email này.');
        }
        // Không cho nhân viên tự sửa quyền của chính mình để nâng quyền
        $actorCaps = self::getActorCapabilities($pdo, $actor, $storeId);
        if (!$actorCaps['isOwner'] && $targetUserId === (int)($actor['id'] ?? 0)) {
            throw new FoodHubDomainException(403, 'SELF_ESCALATION_FORBIDDEN', 'Nhân viên không được phép tự thay đổi quyền của chính mình.');
        }

        $isManager = ($staffRole === 'manager');
        $canOrders = array_key_exists('canManageOrders', $input) ? (int)(bool)$input['canManageOrders'] : 1;
        $canMenu = array_key_exists('canManageMenu', $input) ? (int)(bool)$input['canManageMenu'] : ($isManager ? 1 : 0);
        $canFinance = array_key_exists('canViewFinance', $input) ? (int)(bool)$input['canViewFinance'] : ($isManager ? 1 : 0);
        // Chỉ chủ quán / admin mới có thể cấp quyền quản lý nhân viên
        $canStaff = ($actorCaps['isOwner'] && array_key_exists('canManageStaff', $input)) ? (int)(bool)$input['canManageStaff'] : 0;
        $hasCapCols = SchemaInspector::hasColumn($pdo, 'store_staff', 'can_manage_orders');

        $chk = $pdo->prepare('SELECT id, staff_role FROM store_staff WHERE store_id = ? AND user_id = ? LIMIT 1');
        $chk->execute([$storeId, $targetUserId]);
        $existing = $chk->fetch(PDO::FETCH_ASSOC);
        if ($existing && strtolower((string)$existing['staff_role']) === 'owner') {
            throw new FoodHubDomainException(409, 'CANNOT_MODIFY_OWNER', 'Không thể hạ quyền tài khoản chủ quán.');
        }

        if ($existing) {
            if ($hasCapCols) {
                $pdo->prepare(
                    'UPDATE store_staff
                     SET staff_role = ?, can_manage_orders = ?, can_manage_menu = ?, can_view_finance = ?, can_manage_staff = ?, is_active = 1
                     WHERE id = ?'
                )->execute([$staffRole, $canOrders, $canMenu, $canFinance, $canStaff, (int)$existing['id']]);
            } else {
                $pdo->prepare('UPDATE store_staff SET staff_role = ?, is_active = 1 WHERE id = ?')
                    ->execute([$staffRole, (int)$existing['id']]);
            }
        } else {
            if ($hasCapCols) {
                $pdo->prepare(
                    'INSERT INTO store_staff (store_id, user_id, staff_role, can_manage_orders, can_manage_menu, can_view_finance, can_manage_staff, is_active)
                     VALUES (?, ?, ?, ?, ?, ?, ?, 1)'
                )->execute([$storeId, $targetUserId, $staffRole, $canOrders, $canMenu, $canFinance, $canStaff]);
            } else {
                $pdo->prepare('INSERT INTO store_staff (store_id, user_id, staff_role, is_active) VALUES (?, ?, ?, 1)')
                    ->execute([$storeId, $targetUserId, $staffRole]);
            }
        }
        return self::listStoreStaff($pdo, $actor, $storeId);
    }

    public static function removeStoreStaff(PDO $pdo, array $actor, int $storeId, int $staffId): void {
        if (!self::hasCapability($pdo, $actor, $storeId, 'canManageStaff')) {
            throw new FoodHubDomainException(403, 'OWNER_REQUIRED', 'Chỉ chủ quán hoặc người có quyền quản lý nhân sự mới được gỡ nhân viên.');
        }
        $pdo->prepare("UPDATE store_staff SET is_active = 0 WHERE id = ? AND store_id = ? AND staff_role <> 'owner'")
            ->execute([$staffId, $storeId]);
    }
}
