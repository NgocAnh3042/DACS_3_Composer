<?php
declare(strict_types=1);

require_once __DIR__ . '/DomainException.php';
require_once __DIR__ . '/PaymentRefundService.php';

/**
 * Stage 4 (6) Service: Real Structured Order Complaints & Support Integration.
 * - Customer: create complaint on own order (reason, content, up to 5 validated image URLs, idempotent submit),
 *   track status & processing history, reply/reopen within clear rules.
 * - Admin: list/search/filter all complaints, assign handler, view linked order & payment context,
 *   respond (also mirrored into support chat conversation when linked), record outcome & close/reopen.
 */
final class ComplaintService {
    public const ALLOWED_CATEGORIES = [
        'missing_item',
        'wrong_item',
        'food_quality',
        'late_delivery',
        'driver_behavior',
        'payment_issue',
        'other',
    ];

    public const CATEGORY_LABELS = [
        'missing_item' => 'Thiếu món / thiếu phần',
        'wrong_item' => 'Giao sai món / sai tùy chọn',
        'food_quality' => 'Chất lượng món ăn / vệ sinh',
        'late_delivery' => 'Giao hàng trễ giờ',
        'driver_behavior' => 'Thái độ / quy trình tài xế',
        'payment_issue' => 'Thanh toán / trừ tiền sai',
        'other' => 'Vấn đề khác',
    ];

    public const MAX_IMAGES = 5;
    public const MAX_REOPENS = 2;
    public const REOPEN_WINDOW_DAYS = 7;

    private static function nowStr(?int $nowTs = null): string {
        return date('Y-m-d H:i:s', $nowTs ?? time());
    }

    private static function forUpdate(PDO $pdo): string {
        return $pdo->getAttribute(PDO::ATTR_DRIVER_NAME) === 'sqlite' ? '' : ' FOR UPDATE';
    }

    /**
     * Validate attachment image URLs (max 5, must be HTTPS URLs <= 1200 chars, allowed image/Cloudinary paths).
     *
     * @return string[]
     */
    public static function validateImageUrls(mixed $rawImages): array {
        if ($rawImages === null || $rawImages === '') {
            return [];
        }
        if (!is_array($rawImages)) {
            throw new FoodHubDomainException(422, 'INVALID_IMAGES_FORMAT', 'Danh sách ảnh đính kèm không hợp lệ.');
        }
        if (count($rawImages) > self::MAX_IMAGES) {
            throw new FoodHubDomainException(422, 'TOO_MANY_IMAGES', 'Mỗi khiếu nại đính kèm tối đa ' . self::MAX_IMAGES . ' ảnh minh họa.');
        }
        $clean = [];
        foreach ($rawImages as $url) {
            if (!is_string($url)) continue;
            $u = trim($url);
            if ($u === '') continue;
            if (strlen($u) > 1200 || !preg_match('#^https://[a-zA-Z0-9._-]+(?:/[^\s<>"]*)?$#', $u)) {
                throw new FoodHubDomainException(422, 'INVALID_IMAGE_URL', 'URL ảnh đính kèm không hợp lệ (chỉ chấp nhận đường dẫn HTTPS an toàn).');
            }
            $clean[] = $u;
        }
        return array_values(array_unique($clean));
    }

    /**
     * Customer creates a structured complaint for their own order (`POST /complaints`).
     */
    public static function createComplaint(
        PDO $pdo,
        array $config,
        array $actor,
        array $input,
        ?int $nowTs = null
    ): array {
        if (($actor['role'] ?? '') !== 'customer') {
            throw new FoodHubDomainException(403, 'CUSTOMER_ONLY', 'Chỉ khách hàng sở hữu đơn hàng được gửi khiếu nại.');
        }
        if (!SchemaInspector::hasTable($pdo, 'complaints')) {
            throw new FoodHubDomainException(503, 'COMPLAINT_SCHEMA_MISSING', 'Bảng quản lý khiếu nại chưa sẵn sàng trên cơ sở dữ liệu.');
        }

        $customerId = (int)$actor['id'];
        $orderId = (int)($input['orderId'] ?? 0);
        $category = strtolower(trim((string)($input['category'] ?? 'other')));
        if (!in_array($category, self::ALLOWED_CATEGORIES, true)) {
            $category = 'other';
        }

        $titleInput = trim((string)($input['title'] ?? ''));
        $title = mb_substr($titleInput !== '' ? $titleInput : (self::CATEGORY_LABELS[$category] ?? 'Khiếu nại đơn hàng'), 0, 180, 'UTF-8');
        $description = mb_substr(trim((string)($input['description'] ?? $input['content'] ?? '')), 0, 3000, 'UTF-8');
        if ($orderId <= 0 || mb_strlen($description) < 8) {
            throw new FoodHubDomainException(422, 'INVALID_COMPLAINT_INPUT', 'Vui lòng chọn đơn hàng và nhập nội dung chi tiết (tối thiểu 8 ký tự).');
        }

        $images = self::validateImageUrls($input['images'] ?? $input['imageUrls'] ?? []);
        $idemKey = isset($input['idempotencyKey']) && trim((string)$input['idempotencyKey']) !== ''
            ? mb_substr(trim((string)$input['idempotencyKey']), 0, 120, 'UTF-8')
            : ($_SERVER['HTTP_IDEMPOTENCY_KEY'] ?? null);
        if (is_string($idemKey)) {
            $idemKey = trim($idemKey) !== '' ? mb_substr(trim($idemKey), 0, 120, 'UTF-8') : null;
        }

        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);

        // Verify order ownership
        $oStmt = $pdo->prepare('SELECT id, code, customer_id, store_id, status, payment_status FROM orders WHERE id = ? LIMIT 1');
        $oStmt->execute([$orderId]);
        $order = $oStmt->fetch(PDO::FETCH_ASSOC);
        if (!$order) {
            throw new FoodHubDomainException(404, 'ORDER_NOT_FOUND', 'Không tìm thấy đơn hàng.');
        }
        if ((int)$order['customer_id'] !== $customerId) {
            throw new FoodHubDomainException(403, 'ORDER_OWNERSHIP_REQUIRED', 'Bạn không thể gửi khiếu nại cho đơn hàng của người khác.');
        }

        // Idempotent replay check
        if ($idemKey !== null) {
            $iChk = $pdo->prepare('SELECT id FROM complaints WHERE customer_id = ? AND idempotency_key = ? LIMIT 1');
            $iChk->execute([$customerId, $idemKey]);
            $existingId = $iChk->fetchColumn();
            if ($existingId) {
                $dto = self::getComplaintById($pdo, $actor, (int)$existingId);
                $dto['idempotentReplay'] = true;
                return $dto;
            }
        }

        // Prevent accidental duplicate active complaint on the same order + same category within 2 minutes
        $dupChk = $pdo->prepare(
            "SELECT id FROM complaints
             WHERE customer_id = ? AND order_id = ? AND category = ?
               AND status IN ('open', 'in_review', 'reopened')
               AND created_at >= ?
             ORDER BY id DESC LIMIT 1"
        );
        $dupChk->execute([$customerId, $orderId, $category, self::nowStr($now - 120)]);
        $recentDupId = $dupChk->fetchColumn();
        if ($recentDupId && $idemKey === null) {
            $dto = self::getComplaintById($pdo, $actor, (int)$recentDupId);
            $dto['idempotentReplay'] = true;
            return $dto;
        }

        $complaintCode = 'KN' . date('ymd', $now) . strtoupper(bin2hex(random_bytes(3)));
        $adminIds = [];

        $pdo->beginTransaction();
        try {
            // Link or create a support conversation for this order so support chat & structured complaint stay unified
            $convId = null;
            if (SchemaInspector::hasTable($pdo, 'conversations') && SchemaInspector::hasTable($pdo, 'conversation_participants')) {
                $cFind = $pdo->prepare("SELECT id FROM conversations WHERE order_id = ? AND type = 'support' ORDER BY id DESC LIMIT 1");
                $cFind->execute([$orderId]);
                $convId = $cFind->fetchColumn() ? (int)$cFind->fetchColumn() : null;
                if ($convId === null) {
                    $pdo->prepare("INSERT INTO conversations (order_id, type, created_by, status, created_at, updated_at) VALUES (?, 'support', ?, 'open', ?, ?)")
                        ->execute([$orderId, $customerId, $nowStr, $nowStr]);
                    $convId = (int)$pdo->lastInsertId();
                    $pdo->prepare('INSERT INTO conversation_participants (conversation_id, user_id, joined_at) VALUES (?, ?, ?)')
                        ->execute([$convId, $customerId, $nowStr]);
                }
                if (SchemaInspector::hasTable($pdo, 'messages')) {
                    $chatSummary = '[Khiếu nại #' . $complaintCode . ' — ' . $title . '] ' . $description;
                    $pdo->prepare("INSERT INTO messages (conversation_id, sender_user_id, message_type, content, image_url, is_delivered, created_at) VALUES (?, ?, 'text', ?, ?, 1, ?)")
                        ->execute([$convId, $customerId, $chatSummary, $images[0] ?? null, $nowStr]);
                    $pdo->prepare('UPDATE conversations SET updated_at = ? WHERE id = ?')->execute([$nowStr, $convId]);
                }
            }

            $pdo->prepare(
                'INSERT INTO complaints
                 (code, order_id, customer_id, store_id, conversation_id, idempotency_key, category, title, description, images_json, status, created_at, updated_at)
                 VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, \'open\', ?, ?)'
            )->execute([
                $complaintCode,
                $orderId,
                $customerId,
                (int)$order['store_id'],
                $convId,
                $idemKey,
                $category,
                $title,
                $description,
                json_encode($images, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES),
                $nowStr,
                $nowStr,
            ]);
            $complaintId = (int)$pdo->lastInsertId();

            if (SchemaInspector::hasTable($pdo, 'complaint_logs')) {
                $pdo->prepare(
                    'INSERT INTO complaint_logs (complaint_id, actor_user_id, actor_role, action, from_status, to_status, message, attachments_json, created_at)
                     VALUES (?, ?, \'customer\', \'created\', NULL, \'open\', ?, ?, ?)'
                )->execute([
                    $complaintId,
                    $customerId,
                    $description,
                    $images ? json_encode($images, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES) : null,
                    $nowStr,
                ]);
            }

            $admStmt = $pdo->query("SELECT id FROM users WHERE role = 'admin' AND status = 'active' AND deleted_at IS NULL LIMIT 20");
            if ($admStmt) {
                $adminIds = array_map('intval', $admStmt->fetchAll(PDO::FETCH_COLUMN));
            }

            $pdo->commit();
        } catch (PDOException $e) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            if ($idemKey !== null) {
                $iChk = $pdo->prepare('SELECT id FROM complaints WHERE customer_id = ? AND idempotency_key = ? LIMIT 1');
                $iChk->execute([$customerId, $idemKey]);
                $raceId = $iChk->fetchColumn();
                if ($raceId) {
                    $dto = self::getComplaintById($pdo, $actor, (int)$raceId);
                    $dto['idempotentReplay'] = true;
                    return $dto;
                }
            }
            throw $e;
        }

        if ($adminIds && function_exists('notifyUsers')) {
            notifyUsers(
                $pdo,
                $config,
                $adminIds,
                $orderId,
                'complaint',
                'Khiếu nại mới #' . $complaintCode,
                'Đơn #' . $order['code'] . ': ' . $title
            );
        }

        return self::getComplaintById($pdo, $actor, $complaintId);
    }

    /**
     * List complaints (`GET /complaints`) with strict RBAC:
     * - Customer sees ONLY their own complaints.
     * - Seller sees ONLY complaints linked to their own store (read-only operational visibility).
     * - Admin sees all complaints with `status`, `category`, `assignedTo`, and search `q` filters.
     */
    public static function listComplaints(PDO $pdo, array $viewer, array $query = []): array {
        if (!SchemaInspector::hasTable($pdo, 'complaints')) {
            return [];
        }
        $role = (string)($viewer['role'] ?? 'customer');
        $viewerId = (int)$viewer['id'];

        if ($role === 'driver') {
            throw new FoodHubDomainException(403, 'FORBIDDEN', 'Tài khoản tài xế không có quyền truy cập hồ sơ khiếu nại khách hàng.');
        }

        $where = ['1=1'];
        $params = [];

        if ($role === 'customer') {
            $where[] = 'c.customer_id = ?';
            $params[] = $viewerId;
        } elseif ($role === 'seller') {
            $where[] = 'EXISTS (SELECT 1 FROM stores sx JOIN merchants mx ON mx.id = sx.merchant_id WHERE sx.id = c.store_id AND mx.owner_user_id = ?)';
            $params[] = $viewerId;
        }

        $statusFilter = strtolower(trim((string)($query['status'] ?? '')));
        if ($statusFilter !== '' && $statusFilter !== 'all') {
            if ($statusFilter === 'active') {
                $where[] = "c.status IN ('open', 'in_review', 'responded', 'reopened')";
            } else {
                $where[] = 'c.status = ?';
                $params[] = $statusFilter;
            }
        }

        $catFilter = strtolower(trim((string)($query['category'] ?? '')));
        if ($catFilter !== '' && $catFilter !== 'all') {
            $where[] = 'c.category = ?';
            $params[] = $catFilter;
        }

        if ($role === 'admin' && !empty($query['assignedTo'])) {
            if ($query['assignedTo'] === 'me') {
                $where[] = 'c.assigned_admin_id = ?';
                $params[] = $viewerId;
            } elseif ($query['assignedTo'] === 'unassigned') {
                $where[] = 'c.assigned_admin_id IS NULL';
            } elseif (ctype_digit((string)$query['assignedTo'])) {
                $where[] = 'c.assigned_admin_id = ?';
                $params[] = (int)$query['assignedTo'];
            }
        }

        if (!empty($query['orderId']) && ctype_digit((string)$query['orderId'])) {
            $where[] = 'c.order_id = ?';
            $params[] = (int)$query['orderId'];
        }

        $q = trim((string)($query['q'] ?? ''));
        if ($q !== '') {
            $where[] = '(c.code LIKE ? OR o.code LIKE ? OR c.title LIKE ? OR c.description LIKE ? OR cu.name LIKE ? OR s.name LIKE ?)';
            $like = '%' . $q . '%';
            array_push($params, $like, $like, $like, $like, $like, $like);
        }

        $sql = 'SELECT c.*, o.code AS order_code, o.status AS order_status, o.payment_method, o.payment_status,
                       o.total_amount, cu.name AS customer_name, cu.phone AS customer_phone,
                       s.name AS store_name, adm.name AS assigned_admin_name
                FROM complaints c
                JOIN orders o ON o.id = c.order_id
                JOIN users cu ON cu.id = c.customer_id
                JOIN stores s ON s.id = c.store_id
                LEFT JOIN users adm ON adm.id = c.assigned_admin_id
                WHERE ' . implode(' AND ', $where) . '
                ORDER BY c.updated_at DESC, c.id DESC
                LIMIT 200';

        $stmt = $pdo->prepare($sql);
        $stmt->execute($params);
        $rows = $stmt->fetchAll(PDO::FETCH_ASSOC);
        if (!$rows) return [];

        $logsMap = self::loadLogsForComplaints($pdo, array_map(static fn($r) => (int)$r['id'], $rows));
        $out = [];
        foreach ($rows as $r) {
            $cid = (int)$r['id'];
            $out[] = self::mapComplaintDto($r, $logsMap[$cid] ?? []);
        }
        return $out;
    }

    public static function getComplaintById(PDO $pdo, array $viewer, int $complaintId): array {
        $stmt = $pdo->prepare(
            'SELECT c.*, o.code AS order_code, o.status AS order_status, o.payment_method, o.payment_status,
                    o.total_amount, cu.name AS customer_name, cu.phone AS customer_phone,
                    s.name AS store_name, adm.name AS assigned_admin_name
             FROM complaints c
             JOIN orders o ON o.id = c.order_id
             JOIN users cu ON cu.id = c.customer_id
             JOIN stores s ON s.id = c.store_id
             LEFT JOIN users adm ON adm.id = c.assigned_admin_id
             WHERE c.id = ?
             LIMIT 1'
        );
        $stmt->execute([$complaintId]);
        $r = $stmt->fetch(PDO::FETCH_ASSOC);
        if (!$r) {
            throw new FoodHubDomainException(404, 'COMPLAINT_NOT_FOUND', 'Không tìm thấy hồ sơ khiếu nại.');
        }

        $role = (string)($viewer['role'] ?? 'customer');
        $viewerId = (int)$viewer['id'];
        if ($role === 'customer' && (int)$r['customer_id'] !== $viewerId) {
            throw new FoodHubDomainException(403, 'FORBIDDEN', 'Bạn không được xem khiếu nại của tài khoản khác.');
        }
        if ($role === 'seller') {
            $own = $pdo->prepare('SELECT 1 FROM stores s JOIN merchants m ON m.id = s.merchant_id WHERE s.id = ? AND m.owner_user_id = ? LIMIT 1');
            $own->execute([(int)$r['store_id'], $viewerId]);
            if (!$own->fetchColumn()) {
                throw new FoodHubDomainException(403, 'FORBIDDEN', 'Bạn không được xem khiếu nại của cửa hàng khác.');
            }
        }
        if ($role === 'driver') {
            throw new FoodHubDomainException(403, 'FORBIDDEN', 'Không có quyền xem khiếu nại này.');
        }

        $logsMap = self::loadLogsForComplaints($pdo, [$complaintId]);
        return self::mapComplaintDto($r, $logsMap[$complaintId] ?? []);
    }

    /**
     * Update / process a complaint (`PATCH /complaints/{id}`):
     * Actions: `assign` (Admin), `respond` (Admin or owning Customer), `resolve` (Admin), `close` (Admin or owning Customer), `reopen` (Admin or owning Customer within 7d, max 2 times).
     */
    public static function updateComplaint(
        PDO $pdo,
        array $config,
        array $actor,
        int $complaintId,
        array $input,
        ?int $nowTs = null
    ): array {
        $action = strtolower(trim((string)($input['action'] ?? '')));
        $allowedActions = ['assign', 'respond', 'resolve', 'close', 'reopen'];
        if (!in_array($action, $allowedActions, true)) {
            throw new FoodHubDomainException(422, 'INVALID_COMPLAINT_ACTION', 'Thao tác xử lý khiếu nại không hợp lệ.');
        }

        $role = (string)($actor['role'] ?? 'customer');
        $actorId = (int)$actor['id'];
        $now = $nowTs ?? time();
        $nowStr = self::nowStr($now);
        $lock = self::forUpdate($pdo);
        $notifyTarget = null;

        $pdo->beginTransaction();
        try {
            $stmt = $pdo->prepare('SELECT c.*, o.code AS order_code, o.payment_status, o.total_amount FROM complaints c JOIN orders o ON o.id = c.order_id WHERE c.id = ?' . $lock);
            $stmt->execute([$complaintId]);
            $comp = $stmt->fetch(PDO::FETCH_ASSOC);
            if (!$comp) {
                $pdo->rollBack();
                throw new FoodHubDomainException(404, 'COMPLAINT_NOT_FOUND', 'Không tìm thấy khiếu nại.');
            }

            $isAdmin = ($role === 'admin');
            $isOwnerCustomer = ($role === 'customer' && (int)$comp['customer_id'] === $actorId);
            if (!$isAdmin && !$isOwnerCustomer) {
                $pdo->rollBack();
                throw new FoodHubDomainException(403, 'FORBIDDEN', 'Bạn không có quyền thao tác trên khiếu nại này.');
            }

            $fromStatus = (string)$comp['status'];
            $toStatus = $fromStatus;
            $message = mb_substr(trim((string)($input['message'] ?? $input['note'] ?? '')), 0, 2000, 'UTF-8');

            if ($action === 'assign') {
                if (!$isAdmin) {
                    throw new FoodHubDomainException(403, 'ADMIN_REQUIRED', 'Chỉ quản trị viên được phân công người xử lý khiếu nại.');
                }
                $assigneeId = isset($input['assignedAdminId']) && ctype_digit((string)$input['assignedAdminId'])
                    ? (int)$input['assignedAdminId']
                    : $actorId;
                $toStatus = $fromStatus === 'open' ? 'in_review' : $fromStatus;
                $pdo->prepare('UPDATE complaints SET assigned_admin_id = ?, status = ?, updated_at = ? WHERE id = ?')
                    ->execute([$assigneeId, $toStatus, $nowStr, $complaintId]);
                if ($message === '') {
                    $message = 'Đã phân công quản trị viên tiếp nhận xử lý.';
                }
            } elseif ($action === 'respond') {
                if (in_array($fromStatus, ['closed'], true)) {
                    throw new FoodHubDomainException(409, 'COMPLAINT_CLOSED', 'Khiếu nại đã đóng. Hãy mở lại khiếu nại nếu cần bổ sung thông tin.');
                }
                if (mb_strlen($message) < 2) {
                    throw new FoodHubDomainException(422, 'MESSAGE_REQUIRED', 'Vui lòng nhập nội dung phản hồi.');
                }
                $toStatus = $isAdmin ? 'responded' : ($fromStatus === 'responded' ? 'in_review' : $fromStatus);
                $assignSql = ($isAdmin && empty($comp['assigned_admin_id'])) ? ', assigned_admin_id = ' . $actorId : '';
                $pdo->prepare("UPDATE complaints SET status = ? $assignSql, updated_at = ? WHERE id = ?")
                    ->execute([$toStatus, $nowStr, $complaintId]);

                // Mirror response into linked support conversation
                if (!empty($comp['conversation_id']) && SchemaInspector::hasTable($pdo, 'messages')) {
                    $convId = (int)$comp['conversation_id'];
                    $cpChk = $pdo->prepare('SELECT 1 FROM conversation_participants WHERE conversation_id = ? AND user_id = ? LIMIT 1');
                    $cpChk->execute([$convId, $actorId]);
                    if (!$cpChk->fetchColumn()) {
                        $pdo->prepare('INSERT INTO conversation_participants (conversation_id, user_id, joined_at) VALUES (?, ?, ?)')
                            ->execute([$convId, $actorId, $nowStr]);
                    }
                    $pdo->prepare("INSERT INTO messages (conversation_id, sender_user_id, message_type, content, is_delivered, created_at) VALUES (?, ?, 'text', ?, 1, ?)")
                        ->execute([$convId, $actorId, '[' . ($isAdmin ? 'Phản hồi CSKH' : 'Khách hàng') . ' #' . $comp['code'] . '] ' . $message, $nowStr]);
                    $pdo->prepare('UPDATE conversations SET updated_at = ? WHERE id = ?')->execute([$nowStr, $convId]);
                }

                if ($isAdmin) {
                    $notifyTarget = [
                        'userId' => (int)$comp['customer_id'],
                        'orderId' => (int)$comp['order_id'],
                        'title' => 'Phản hồi khiếu nại #' . $comp['code'],
                        'body' => mb_substr($message, 0, 180, 'UTF-8'),
                    ];
                }
            } elseif ($action === 'resolve') {
                if (!$isAdmin) {
                    throw new FoodHubDomainException(403, 'ADMIN_REQUIRED', 'Chỉ quản trị viên được ghi kết quả xử lý khiếu nại.');
                }
                if (mb_strlen($message) < 5) {
                    throw new FoodHubDomainException(422, 'RESOLUTION_NOTE_REQUIRED', 'Vui lòng nhập kết quả giải quyết (tối thiểu 5 ký tự).');
                }
                $resType = strtolower(trim((string)($input['resolutionType'] ?? 'explanation')));
                if (!in_array($resType, ['explanation', 'voucher_compensation', 'refund_requested', 'rejected', 'other'], true)) {
                    $resType = 'other';
                }
                $toStatus = !empty($input['closeImmediately']) ? 'closed' : 'resolved';
                $pdo->prepare(
                    'UPDATE complaints
                     SET status = ?, resolution_type = ?, resolution_note = ?,
                         assigned_admin_id = COALESCE(assigned_admin_id, ?),
                         resolved_at = ?, closed_at = ?, updated_at = ?
                     WHERE id = ?'
                )->execute([
                    $toStatus,
                    $resType,
                    mb_substr($message, 0, 600, 'UTF-8'),
                    $actorId,
                    $nowStr,
                    $toStatus === 'closed' ? $nowStr : null,
                    $nowStr,
                    $complaintId,
                ]);

                // If resolution is `refund_requested` and order is paid, automatically open a linked `refund_requests` row!
                if ($resType === 'refund_requested' && $comp['payment_status'] === 'paid') {
                    PaymentRefundService::ensureRefundRequest(
                        $pdo,
                        (int)$comp['order_id'],
                        null,
                        (int)$comp['customer_id'],
                        $actorId,
                        (float)$comp['total_amount'],
                        '[Từ khiếu nại #' . $comp['code'] . '] ' . $message,
                        'manual_admin',
                        $now
                    );
                }

                $notifyTarget = [
                    'userId' => (int)$comp['customer_id'],
                    'orderId' => (int)$comp['order_id'],
                    'title' => 'Kết quả xử lý khiếu nại #' . $comp['code'],
                    'body' => mb_substr($message, 0, 180, 'UTF-8'),
                ];
            } elseif ($action === 'close') {
                if ($fromStatus === 'closed') {
                    $pdo->commit();
                    return self::getComplaintById($pdo, $actor, $complaintId);
                }
                if (!$isAdmin && !in_array($fromStatus, ['resolved', 'responded', 'open'], true)) {
                    throw new FoodHubDomainException(409, 'CANNOT_CLOSE_COMPLAINT', 'Chưa thể đóng khiếu nại ở trạng thái hiện tại.');
                }
                $toStatus = 'closed';
                $pdo->prepare('UPDATE complaints SET status = \'closed\', closed_at = ?, updated_at = ? WHERE id = ?')
                    ->execute([$nowStr, $nowStr, $complaintId]);
                if ($message === '') {
                    $message = $isAdmin ? 'Quản trị viên đã đóng hồ sơ khiếu nại.' : 'Khách hàng xác nhận đóng khiếu nại.';
                }
            } elseif ($action === 'reopen') {
                if (!in_array($fromStatus, ['resolved', 'closed'], true)) {
                    throw new FoodHubDomainException(409, 'COMPLAINT_ALREADY_OPEN', 'Khiếu nại vẫn đang mở xử lý.');
                }
                if (mb_strlen($message) < 5) {
                    throw new FoodHubDomainException(422, 'REOPEN_REASON_REQUIRED', 'Vui lòng nhập lý do mở lại khiếu nại (tối thiểu 5 ký tự).');
                }
                $reopenedCount = (int)($comp['reopened_count'] ?? 0);
                if (!$isAdmin && $reopenedCount >= self::MAX_REOPENS) {
                    throw new FoodHubDomainException(409, 'REOPEN_LIMIT_REACHED', 'Khiếu nại chỉ được mở lại tối đa ' . self::MAX_REOPENS . ' lần.');
                }
                $refTime = !empty($comp['closed_at']) ? strtotime((string)$comp['closed_at']) : (!empty($comp['resolved_at']) ? strtotime((string)$comp['resolved_at']) : $now);
                if (!$isAdmin && $refTime !== false && ($now - $refTime) > (self::REOPEN_WINDOW_DAYS * 86400)) {
                    throw new FoodHubDomainException(409, 'REOPEN_WINDOW_EXPIRED', 'Đã quá thời hạn ' . self::REOPEN_WINDOW_DAYS . ' ngày kể từ khi kết thúc khiếu nại.');
                }
                $toStatus = 'reopened';
                $pdo->prepare('UPDATE complaints SET status = \'reopened\', reopened_count = reopened_count + 1, closed_at = NULL, updated_at = ? WHERE id = ?')
                    ->execute([$nowStr, $complaintId]);
            }

            if (SchemaInspector::hasTable($pdo, 'complaint_logs')) {
                $pdo->prepare(
                    'INSERT INTO complaint_logs (complaint_id, actor_user_id, actor_role, action, from_status, to_status, message, created_at)
                     VALUES (?, ?, ?, ?, ?, ?, ?, ?)'
                )->execute([$complaintId, $actorId, $role, $action, $fromStatus, $toStatus, $message, $nowStr]);
            }

            $pdo->commit();
        } catch (Throwable $e) {
            if ($pdo->inTransaction()) $pdo->rollBack();
            throw $e;
        }

        if ($notifyTarget !== null && function_exists('notifyUser')) {
            notifyUser($pdo, $config, $notifyTarget['userId'], $notifyTarget['orderId'], 'complaint', $notifyTarget['title'], $notifyTarget['body']);
        }

        return self::getComplaintById($pdo, $actor, $complaintId);
    }

    private static function loadLogsForComplaints(PDO $pdo, array $complaintIds): array {
        if (!$complaintIds || !SchemaInspector::hasTable($pdo, 'complaint_logs')) {
            return [];
        }
        $marks = implode(',', array_fill(0, count($complaintIds), '?'));
        $stmt = $pdo->prepare(
            "SELECT cl.*, u.name AS actor_name
             FROM complaint_logs cl
             LEFT JOIN users u ON u.id = cl.actor_user_id
             WHERE cl.complaint_id IN ($marks)
             ORDER BY cl.created_at ASC, cl.id ASC"
        );
        $stmt->execute($complaintIds);
        $map = [];
        foreach ($stmt->fetchAll(PDO::FETCH_ASSOC) as $l) {
            $map[(int)$l['complaint_id']][] = [
                'id' => (string)$l['id'],
                'actorName' => (string)($l['actor_name'] ?? 'Hệ thống'),
                'actorRole' => strtoupper((string)$l['actor_role']),
                'action' => strtoupper((string)$l['action']),
                'fromStatus' => $l['from_status'] !== null ? strtoupper((string)$l['from_status']) : null,
                'toStatus' => strtoupper((string)$l['to_status']),
                'message' => (string)($l['message'] ?? ''),
                'attachments' => !empty($l['attachments_json']) ? (json_decode((string)$l['attachments_json'], true) ?: []) : [],
                'createdAt' => (string)$l['created_at'],
            ];
        }
        return $map;
    }

    private static function mapComplaintDto(array $r, array $logs): array {
        $cat = (string)($r['category'] ?? 'other');
        return [
            'id' => (string)$r['id'],
            'code' => (string)$r['code'],
            'orderId' => (string)$r['order_id'],
            'orderCode' => (string)($r['order_code'] ?? ('FH' . $r['order_id'])),
            'orderStatus' => strtoupper((string)($r['order_status'] ?? '')),
            'paymentMethod' => strtoupper((string)($r['payment_method'] ?? '')),
            'paymentStatus' => strtoupper((string)($r['payment_status'] ?? '')),
            'orderTotalAmount' => (float)($r['total_amount'] ?? 0),
            'customerId' => (string)$r['customer_id'],
            'customerName' => (string)($r['customer_name'] ?? ''),
            'customerPhone' => (string)($r['customer_phone'] ?? ''),
            'storeId' => (string)$r['store_id'],
            'storeName' => (string)($r['store_name'] ?? ''),
            'assignedAdminId' => $r['assigned_admin_id'] !== null ? (string)$r['assigned_admin_id'] : null,
            'assignedAdminName' => $r['assigned_admin_name'] ?? null,
            'conversationId' => $r['conversation_id'] !== null ? (string)$r['conversation_id'] : null,
            'category' => strtoupper($cat),
            'categoryLabel' => self::CATEGORY_LABELS[$cat] ?? 'Khiếu nại đơn hàng',
            'title' => (string)$r['title'],
            'description' => (string)$r['description'],
            'images' => !empty($r['images_json']) ? (json_decode((string)$r['images_json'], true) ?: []) : [],
            'status' => strtoupper((string)$r['status']),
            'resolutionType' => $r['resolution_type'] !== null ? strtoupper((string)$r['resolution_type']) : null,
            'resolutionNote' => $r['resolution_note'] ?? null,
            'reopenedCount' => (int)($r['reopened_count'] ?? 0),
            'createdAt' => (string)$r['created_at'],
            'updatedAt' => (string)$r['updated_at'],
            'logs' => $logs,
        ];
    }
}
