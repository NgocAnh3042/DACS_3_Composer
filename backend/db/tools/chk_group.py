import re,glob,os,sys
sys.argv=['x']
exec(open('sql_static_check.py',encoding='utf-8-sig').read().split('problems = []')[0])
def split_top(s):
    out,d,cur=[],0,''
    for ch in s:
        if ch=='(':d+=1
        elif ch==')':d-=1
        if ch==',' and d==0: out.append(cur);cur=''
        else: cur+=ch
    out.append(cur);return out
AGG=re.compile(r'\b(sum|count|max|min|avg|group_concat)\s*\(',re.I)
for f in glob.glob(os.path.join(ROOT,'src/main/java/**/*.java'),recursive=True):
    src=open(f,encoding='utf-8').read()
    for pos,s in java_strings(src):
        flat=re.sub(r'\s+',' ',s)
        if not re.match(r'\s*select\b',flat,re.I): continue
        m=re.match(r'\s*select\s+(?:distinct\s+)?(.*?)\s+from\b',flat,re.I)
        if not m: continue
        items=[i.strip() for i in split_top(m.group(1))]
        has_agg=any(AGG.search(i) for i in items)
        if not has_agg: continue
        gb=re.search(r'group by (.*?)(?: having | order by | limit |$)',flat,re.I)
        plain=[i for i in items if not AGG.search(i) and not re.match(r"^[\d'\"]",i)]
        # lọc: item không chứa aggregate
        if not gb and plain:
            print('NO_GROUP_BY',os.path.basename(f),src[:pos].count('\n')+1,plain[:3])
        elif gb:
            gcols=[g.strip().lower() for g in gb.group(1).split(',')]
            for i in plain:
                base=re.split(r'\s+as\s+',i,flags=re.I)[0].strip().lower()
                if base not in gcols and not any(base.split('.')[-1]==g.split('.')[-1] for g in gcols):
                    print('NOT_IN_GROUP',os.path.basename(f),src[:pos].count('\n')+1,i)

