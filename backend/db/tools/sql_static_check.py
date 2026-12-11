"""PhÃ¢n tÃ­ch tÄ©nh SQL trong backend/src/main/java: kiá»ƒm tra báº£ng/cá»™t cÃ³ trong schema gá»‘c PHP (php_schema.json)."""
import re, json, os, glob, sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, '..', '..'))
php = json.load(open(os.path.join(HERE, 'php_schema.json')))
KW = {'select', 'from', 'where', 'and', 'or', 'on', 'join', 'left', 'right', 'inner', 'outer', 'group', 'order', 'by', 'limit', 'set', 'values', 'as', 'in', 'is', 'not', 'null', 'case', 'when', 'then', 'else', 'end', 'having', 'union', 'all', 'distinct', 'using', 'for', 'update', 'desc', 'asc', 'exists', 'into', 'insert', 'delete', 'like', 'between', 'offset', 'cross'}


def java_strings(src):
    res = []
    for m in re.finditer(r'"""(.*?)"""', src, flags=re.S):
        res.append((m.start(), m.group(1)))
    src2 = re.sub(r'"""(.*?)"""', lambda m: ' ' * len(m.group(0)), src, flags=re.S)
    # ná»‘i cÃ¡c chuá»—i "..." + "..." liÃªn tiáº¿p
    for m in re.finditer(r'"(?:[^"\\\n]|\\.)*"(?:\s*\+\s*"(?:[^"\\\n]|\\.)*")*', src2):
        parts = re.findall(r'"((?:[^"\\\n]|\\.)*)"', m.group(0))
        res.append((m.start(), ''.join(parts)))
    return res


problems = []
seen_tables = set()
for f in glob.glob(os.path.join(ROOT, 'src/main/java/**/*.java'), recursive=True):
    src = open(f, encoding='utf-8').read()
    for pos, s in java_strings(src):
        if not re.match(r'\s*(select|insert|update|delete|with)\b', s, flags=re.I):
            continue
        line = src[:pos].count('\n') + 1
        flat = re.sub(r'\s+', ' ', s)
        alias = {}
        for m in re.finditer(r'\b(?:from|join|update|into)\s+`?([a-z_][a-z0-9_]*)`?(?:\s+(?:as\s+)?([a-z_][a-z0-9_]*))?', flat, flags=re.I):
            t = m.group(1)
            if t.lower() in KW:
                continue
            a = m.group(2)
            tl = t.lower()
            seen_tables.add(tl)
            if tl not in php:
                if re.match(r'^[a-z_]+$', t) and not t.lower().startswith(('information_schema', 'dual')):
                    problems.append((os.path.basename(f), line, 'TABLE_MISSING', t))
                continue
            alias[tl] = tl
            if t != tl:
                problems.append((os.path.basename(f), line, 'TABLE_CASE', t))
            if a and a.lower() not in KW:
                alias[a.lower()] = tl
        for m in re.finditer(r'\b([a-z_][a-z0-9_]*)\.([a-z_][a-z0-9_]*)\b', flat, flags=re.I):
            a, c = m.group(1).lower(), m.group(2).lower()
            if a in alias and c not in php[alias[a]] and c != '*':
                problems.append((os.path.basename(f), line, 'COL_MISSING', f'{alias[a]}.{c}'))
        # INSERT INTO t (cols)
        for m in re.finditer(r'insert\s+into\s+`?(\w+)`?\s*\(([^)]*)\)', flat, flags=re.I):
            t = m.group(1).lower()
            if t in php:
                for c in [x.strip().strip('`').lower() for x in m.group(2).split(',')]:
                    if c and c not in php[t]:
                        problems.append((os.path.basename(f), line, 'COL_MISSING', f'{t}.{c}'))
        # UPDATE t SET a = ?, b = ?
        for m in re.finditer(r'update\s+`?(\w+)`?\s+(?:\w+\s+)?set\s+(.*?)(?:\s+where\b|$)', flat, flags=re.I):
            t = m.group(1).lower()
            if t in php:
                for c in re.findall(r'(?:^|,)\s*(?:\w+\.)?`?([a-z_][a-z0-9_]*)`?\s*=', m.group(2), flags=re.I):
                    if c.lower() not in php[t]:
                        problems.append((os.path.basename(f), line, 'COL_MISSING', f'{t}.{c.lower()}'))
        # cÃ¢u SELECT 1 báº£ng khÃ´ng alias: cá»™t tráº§n
        tabs = [t.lower() for t in re.findall(r'\bfrom\s+`?([a-z_]\w*)`?', flat, flags=re.I)]
        joins = re.findall(r'\bjoin\s+', flat, flags=re.I)
        if len(set(tabs)) == 1 and not joins and tabs[0] in php and re.match(r'\s*select', flat, flags=re.I):
            sel = re.match(r'\s*select\s+(.*?)\s+from\b', flat, flags=re.I)
            if sel and '(' not in sel.group(1):
                for c in [x.strip() for x in sel.group(1).split(',')]:
                    c0 = re.split(r'\s+as\s+', c, flags=re.I)[0].strip().strip('`')
                    if re.match(r'^[a-z_]\w*$', c0, flags=re.I) and c0.lower() not in php[tabs[0]]:
                        problems.append((os.path.basename(f), line, 'COL_MISSING', f'{tabs[0]}.{c0.lower()}'))
uniq = sorted(set(problems))
for p in uniq:
    print('\t'.join(map(str, p)))
print('--- tables referenced:', len(seen_tables), 'problems:', len(uniq), file=sys.stderr)

# ---- Lượt 2: định danh trần phải tồn tại ở ít nhất một bảng được tham chiếu ----
EXTRA_KW = KW | {'true','false','current_timestamp','now','interval','day','hour','minute','second','month','year','date','int','signed','unsigned','char','decimal','json','count','sum','min','max','avg','coalesce','ifnull','if','round','ceil','floor','abs','greatest','least','concat','length','lower','upper','trim','substring','date_format','timestampdiff','datediff','date_add','date_sub','cast','any_value','group_concat','separator','duplicate','key','values','over','partition','row_number','rank','exists','nullif','timestamp','datetime','boolean','bigint','replace','curdate','unix_timestamp','from_unixtime','extract','binary','escape','with','recursive','rows','range','window'}
bare = []
for f in glob.glob(os.path.join(ROOT, 'src/main/java/**/*.java'), recursive=True):
    src = open(f, encoding='utf-8').read()
    for pos, s in java_strings(src):
        if not re.match(r'\s*(select|insert|update|delete|with)\b', s, flags=re.I):
            continue
        line = src[:pos].count('\n') + 1
        flat = re.sub(r"'(?:[^'\\]|\\.)*'", "''", re.sub(r'\s+', ' ', s))
        tabs = set()
        als = set()
        for m in re.finditer(r'\b(?:from|join|update|into)\s+`?([a-z_][a-z0-9_]*)`?(?:\s+(?:as\s+)?([a-z_][a-z0-9_]*))?', flat, flags=re.I):
            if m.group(1).lower() in php:
                tabs.add(m.group(1).lower())
                if m.group(2):
                    als.add(m.group(2).lower())
        for m in re.finditer(r'\bas\s+`?([a-z_]\w*)`?', flat, flags=re.I):
            als.add(m.group(1).lower())
        if not tabs:
            continue
        cols = set(c for t in tabs for c in php[t]) | set(tabs)
        stripped = re.sub(r'\b\w+\.\w+\b', ' ', flat)
        stripped = re.sub(r'\b\w+\s*\(', '(', stripped)
        # nếu có subquery vào bảng khác thì bỏ qua để tránh dương tính giả
        for m in re.finditer(r'\b([a-z_][a-z0-9_]*)\b', stripped, flags=re.I):
            w = m.group(1).lower()
            if w in EXTRA_KW or w in cols or w in als or w.isdigit():
                continue
            bare.append((os.path.basename(f), line, 'BARE_UNKNOWN', w, ','.join(sorted(tabs))))
for p in sorted(set(bare)):
    print('\t'.join(map(str, p)))
print('bare problems:', len(set(bare)), file=sys.stderr)
