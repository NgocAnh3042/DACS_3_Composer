<?php
declare(strict_types=1);

/**
 * Structured domain error carrying HTTP status, Vietnamese user-facing message,
 * machine-readable error code, and optional safe details payload.
 * Preserves top-level `error` string for legacy Android callers while adding `code` & `message` for ErrorMapper.
 */
final class FoodHubDomainException extends RuntimeException {
    public function __construct(
        public readonly int $httpStatus,
        public readonly string $errorCode,
        string $vietnameseMessage,
        public readonly array $details = []
    ) {
        parent::__construct($vietnameseMessage);
    }

    public function toResponseBody(): array {
        $body = [
            'error' => $this->getMessage(),
            'code' => $this->errorCode,
            'message' => $this->getMessage(),
        ];
        if ($this->details !== []) {
            $body['details'] = $this->details;
        }
        return $body;
    }
}

/**
 * Lightweight schema capability inspector cached per PDO connection
 * so services degrade gracefully on older/minimal schemas without running ALTER TABLE in requests.
 */
final class SchemaInspector {
    private static array $tableCache = [];
    private static array $columnCache = [];
    private static array $mysqlSchemaMapLoaded = [];

    private static function connKey(PDO $pdo): string {
        return (string)spl_object_id($pdo);
    }

    /**
     * Load the full MySQL/TiDB (table -> columns) map once in a single query and cache it on disk (600s)
     * so subsequent HTTP requests execute ZERO `information_schema` roundtrips over WAN!
     */
    private static function ensureMysqlSchemaMap(PDO $pdo): void {
        $conn = self::connKey($pdo);
        if (!empty(self::$mysqlSchemaMapLoaded[$conn])) {
            return;
        }
        self::$mysqlSchemaMapLoaded[$conn] = true;

        $map = null;
        if (function_exists('foodhubReadJsonCache')) {
            $cached = foodhubReadJsonCache('schema-map-v1.json', 600);
            if (is_array($cached) && !empty($cached['tables']) && is_array($cached['tables'])) {
                $map = $cached['tables'];
            }
        }
        if ($map === null) {
            try {
                $stmt = $pdo->query(
                    'SELECT table_name, column_name
                     FROM information_schema.columns
                     WHERE table_schema = DATABASE()'
                );
                $built = [];
                if ($stmt) {
                    foreach ($stmt->fetchAll(PDO::FETCH_NUM) as $row) {
                        $t = strtolower((string)$row[0]);
                        $c = strtolower((string)$row[1]);
                        if ($t !== '' && $c !== '') {
                            $built[$t][$c] = true;
                        }
                    }
                }
                if ($built !== []) {
                    $map = $built;
                    if (function_exists('foodhubWriteJsonCache')) {
                        foodhubWriteJsonCache('schema-map-v1.json', ['tables' => $built]);
                    }
                }
            } catch (Throwable) {
                return;
            }
        }
        if (is_array($map)) {
            $prefix = $conn . ':';
            self::$tableCache[$prefix . '__loaded__'] = true;
            foreach ($map as $t => $cols) {
                self::$tableCache[$prefix . $t] = true;
                if (is_array($cols)) {
                    foreach ($cols as $c => $_) {
                        self::$columnCache[$prefix . $t . '.' . $c] = true;
                    }
                }
            }
        }
    }

    public static function hasTable(PDO $pdo, string $table): bool {
        $normTable = strtolower($table);
        $conn = self::connKey($pdo);
        $key = $conn . ':' . $normTable;
        if (array_key_exists($key, self::$tableCache)) {
            return self::$tableCache[$key];
        }
        try {
            $driver = (string)$pdo->getAttribute(PDO::ATTR_DRIVER_NAME);
            if ($driver === 'sqlite') {
                $stmt = $pdo->prepare("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1");
                $stmt->execute([$table]);
                return self::$tableCache[$key] = (bool)$stmt->fetchColumn();
            }
            self::ensureMysqlSchemaMap($pdo);
            if (!empty(self::$tableCache[$conn . ':__loaded__'])) {
                return self::$tableCache[$key] = !empty(self::$tableCache[$key]);
            }
            $stmt = $pdo->prepare('SELECT 1 FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = ? LIMIT 1');
            $stmt->execute([$table]);
            return self::$tableCache[$key] = (bool)$stmt->fetchColumn();
        } catch (Throwable) {
            return self::$tableCache[$key] = false;
        }
    }

    public static function hasColumn(PDO $pdo, string $table, string $column): bool {
        $normTable = strtolower($table);
        $normCol = strtolower($column);
        $conn = self::connKey($pdo);
        $key = $conn . ':' . $normTable . '.' . $normCol;
        if (array_key_exists($key, self::$columnCache)) {
            return self::$columnCache[$key];
        }
        if (!self::hasTable($pdo, $table)) {
            return self::$columnCache[$key] = false;
        }
        try {
            $driver = (string)$pdo->getAttribute(PDO::ATTR_DRIVER_NAME);
            if ($driver === 'sqlite') {
                $stmt = $pdo->query('PRAGMA table_info(' . preg_replace('/[^a-zA-Z0-9_]/', '', $table) . ')');
                $cols = $stmt ? $stmt->fetchAll(PDO::FETCH_ASSOC) : [];
                foreach ($cols as $c) {
                    if (strcasecmp((string)($c['name'] ?? ''), $column) === 0) {
                        return self::$columnCache[$key] = true;
                    }
                }
                return self::$columnCache[$key] = false;
            }
            self::ensureMysqlSchemaMap($pdo);
            if (!empty(self::$tableCache[$conn . ':__loaded__'])) {
                return self::$columnCache[$key] = !empty(self::$columnCache[$key]);
            }
            $stmt = $pdo->prepare('SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ? AND column_name = ? LIMIT 1');
            $stmt->execute([$table, $column]);
            return self::$columnCache[$key] = (bool)$stmt->fetchColumn();
        } catch (Throwable) {
            return self::$columnCache[$key] = false;
        }
    }

    public static function clearCache(?PDO $pdo = null): void {
        if ($pdo === null) {
            self::$tableCache = [];
            self::$columnCache = [];
            self::$mysqlSchemaMapLoaded = [];
            return;
        }
        $conn = self::connKey($pdo);
        unset(self::$mysqlSchemaMapLoaded[$conn]);
        $prefix = $conn . ':';
        foreach (array_keys(self::$tableCache) as $k) {
            if (str_starts_with($k, $prefix)) unset(self::$tableCache[$k]);
        }
        foreach (array_keys(self::$columnCache) as $k) {
            if (str_starts_with($k, $prefix)) unset(self::$columnCache[$k]);
        }
    }
}
