import sys,os
sys.argv=['x']
src=open('schema_diff.py',encoding='utf-8-sig').read().split('php = parse(PHP_FILES)')[0]
exec(src)
test=parse([TEST_FILE])
tabs=sorted(test)
o=[]
o.append("-- verify-schema.sql: CHẠY THỦ CÔNG trên TiDB Cloud (chỉ đọc, không thay đổi dữ liệu).\n-- Sinh tự động bởi backend/db/tools/gen_verify.py từ các bảng/cột mà Spring Boot giai đoạn 1-4 sử dụng.\n")
o.append("-- 1) Danh sách bảng hiện có (tên bảng phải viết thường)\nSHOW TABLES;\n")
o.append("-- 2) Bảng nào mà Spring cần nhưng DB chưa có (kết quả mong đợi: 0 dòng)\nSELECT t.table_name AS missing_table FROM (\n"+"\n".join(("  SELECT '%s' AS table_name"%t)+(" UNION ALL" if i<len(tabs)-1 else "") for i,t in enumerate(tabs))+"\n) t\nLEFT JOIN information_schema.tables it ON it.table_schema = DATABASE() AND it.table_name = t.table_name\nWHERE it.table_name IS NULL;\n")
pairs=[(t,c) for t in tabs for c in sorted(test[t])]
o.append("-- 3) Cột nào mà Spring cần nhưng DB chưa có (kết quả mong đợi: 0 dòng)\nSELECT x.table_name, x.column_name AS missing_column FROM (\n"+"\n".join(("  SELECT '%s' AS table_name, '%s' AS column_name"%p)+(" UNION ALL" if i<len(pairs)-1 else "") for i,p in enumerate(pairs))+"\n) x\nLEFT JOIN information_schema.columns ic ON ic.table_schema = DATABASE() AND ic.table_name = x.table_name AND ic.column_name = x.column_name\nWHERE ic.column_name IS NULL;\n")
o.append("-- 4) Bảng có tên chứa chữ hoa (TiDB/Linux phân biệt hoa thường; mong đợi 0 dòng)\nSELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name <> LOWER(table_name);\n")
o.append("-- 5) Kiểu dữ liệu các cột tiền/số lượng quan trọng để đối chiếu thủ công\nSELECT table_name, column_name, column_type, is_nullable FROM information_schema.columns\nWHERE table_schema = DATABASE() AND table_name IN ('orders','order_items','payments','refund_requests','driver_ledger_entries','order_financial_snapshots','merchant_settlement_periods','ai_order_quotes')\nORDER BY table_name, ordinal_position;\n")
o.append("-- 6) Sql mode hiện tại (kiểm tra ONLY_FULL_GROUP_BY)\nSELECT @@sql_mode;\n")
o.append("-- 7) DESCRIBE chi tiết các bảng giai đoạn 1-4\n"+"\n".join("DESCRIBE %s;"%t for t in tabs)+"\n")
os.makedirs('..',exist_ok=True)
open('../verify-schema.sql','w',encoding='utf-8').write("\n".join(o))
print(len(tabs),'tables',len(pairs),'columns')
