"""So sánh schema gốc PHP (backenddd) với schema-test.sql của Spring Boot (chỉ đọc file, không kết nối DB)."""
import re, sys, glob, os, json

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..', '..'))
PHP_FILES = [os.path.join(ROOT, 'backenddd/database/schema.sql')]
PHP_FILES += sorted(glob.glob(os.path.join(ROOT, 'backenddd/database/migrations/*.sql')))
PHP_FILES += sorted(glob.glob(os.path.join(ROOT, 'backenddd/migration/*.sql')))
TEST_FILE = os.path.join(ROOT, 'backend/src/test/resources/schema-test.sql')
SKIP = {'primary', 'key', 'unique', 'constraint', 'index', 'foreign', 'check', 'fulltext'}


def strip_comments(sql):
    sql = re.sub(r'/\*.*?\*/', ' ', sql, flags=re.S)
    return re.sub(r'--[^\n]*', ' ', sql)


def split_top(body):
    parts, depth, cur = [], 0, ''
    for ch in body:
        if ch == '(':
            depth += 1
        elif ch == ')':
            depth -= 1
        if ch == ',' and depth == 0:
            parts.append(cur)
            cur = ''
        else:
            cur += ch
    if cur.strip():
        parts.append(cur)
    return parts


def col_def(part):
    part = part.strip()
    m = re.match(r'`?([A-Za-z_][A-Za-z0-9_]*)`?\s+(.*)', part, flags=re.S)
    if not m or m.group(1).lower() in SKIP:
        return None
    return m.group(1).lower(), re.sub(r'\s+', ' ', m.group(2)).strip().lower()


def parse(files):
    tables = {}
    for f in files:
        sql = strip_comments(open(f, encoding='utf-8').read())
        for m in re.finditer(r'create\s+table\s+(?:if\s+not\s+exists\s+)?`?(\w+)`?\s*\(', sql, flags=re.I):
            start = m.end()
            depth, i = 1, start
            while i < len(sql) and depth:
                depth += (sql[i] == '(') - (sql[i] == ')')
                i += 1
            cols = tables.setdefault(m.group(1).lower(), {})
            for p in split_top(sql[start:i - 1]):
                c = col_def(p)
                if c:
                    cols[c[0]] = c[1]
        for m in re.finditer(r'alter\s+table\s+`?(\w+)`?\s+(.*?);', sql, flags=re.I | re.S):
            cols = tables.setdefault(m.group(1).lower(), {})
            for p in split_top(m.group(2)):
                a = re.match(r'\s*add\s+(?:column\s+)?(?:if\s+not\s+exists\s+)?`?(\w+)`?\s+(.*)', p, flags=re.I | re.S)
                if a and a.group(1).lower() not in SKIP:
                    cols[a.group(1).lower()] = re.sub(r'\s+', ' ', a.group(2)).strip().lower()
                mm = re.match(r'\s*(?:modify|change)\s+(?:column\s+)?`?(\w+)`?\s+(?:`?(\w+)`?\s+)?(.*)', p, flags=re.I | re.S)
                if mm:
                    cols[mm.group(1).lower()] = re.sub(r'\s+', ' ', mm.group(3)).strip().lower()
    return tables


php = parse(PHP_FILES)
test = parse([TEST_FILE])
out = {'php_tables': len(php), 'test_tables': len(test), 'missing_tables': [], 'missing_cols': {}, 'type_diff': {}}
for t, cols in sorted(test.items()):
    if t not in php:
        out['missing_tables'].append(t)
        continue
    for c, d in cols.items():
        if c not in php[t]:
            out['missing_cols'].setdefault(t, []).append(c)
        else:
            a = re.match(r'(\w+)', d).group(1)
            b = re.match(r'(\w+)', php[t][c]).group(1)
            fam = lambda x: 'int' if x in ('int', 'bigint', 'smallint', 'tinyint', 'integer', 'boolean', 'bool') else ('dec' if x in ('decimal', 'numeric', 'double', 'float') else ('str' if x in ('varchar', 'char', 'text', 'mediumtext', 'longtext', 'enum', 'json') else ('time' if x in ('timestamp', 'datetime', 'date', 'time') else x)))
            if fam(a) != fam(b):
                out['type_diff'].setdefault(t, {})[c] = {'test': d[:40], 'php': php[t][c][:40]}
json.dump(out, sys.stdout, ensure_ascii=False, indent=1)
if len(sys.argv) > 1 and sys.argv[1] == 'dump':
    json.dump(php, open(os.path.join(os.path.dirname(__file__), 'php_schema.json'), 'w'), indent=1)
