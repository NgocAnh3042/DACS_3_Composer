<?php
declare(strict_types=1);

/**
 * Curated Vietnamese Knowledge Base, Colloquial Normalizer, Out-of-Scope Detector
 * & Lightweight Context Retriever for FoodHub AI.
 * Grounded strictly in actual FoodHub application capabilities (no fabricated hotlines or unsupported features).
 */
final class FoodHubKnowledgeBase {
    /**
     * Retrieve the best matching knowledge article for a Vietnamese query and role.
     *
     * @return array{id: string, topic: string, facts: string, fallback: string, requiresTicketHint: bool, score: int}|null
     */
    public static function retrieve(string $message, string $role = 'customer', array $history = []): ?array {
        $q = self::expandVietnamese($message);
        if ($q === '') return null;

        $best = null;
        $bestScore = 0;

        foreach (self::articles() as $article) {
            if (!empty($article['roles']) && !in_array($role, $article['roles'], true)) {
                continue;
            }
            $score = 0;
            foreach ($article['patterns'] as $pattern => $weight) {
                if (preg_match('~' . $pattern . '~u', $q)) {
                    $score += $weight;
                }
            }
            if ($score > $bestScore) {
                $bestScore = $score;
                $best = $article;
            }
        }

        if ($best === null || $bestScore < 2) {
            return null;
        }

        return [
            'id' => $best['id'],
            'topic' => $best['topic'],
            'facts' => $best['facts'],
            'fallback' => $best['fallback'],
            'requiresTicketHint' => !empty($best['requiresTicketHint']),
            'score' => $bestScore,
        ];
    }

    /** Detect everyday Vietnamese meal/weather/mood cues that should route to TiDB MealAdvisor instead of clarify. */
    public static function isMealMoodContext(string $message): bool {
        $q = self::expandVietnamese($message);
        return (bool)preg_match(
            '~\b(doi bung|doi qua|doi muon xiu|bung keu|chua an gi|tut huyet ap|buon mieng|nhat mieng|ngay com|giai ngay|khat nuoc|kho co|rat hong|dau hong|cam cum|nong buc|giai nhiet|nham nhi|them an|them gi|troi mua|troi lanh|nang nong|cuoi thang|het tien|tiet kiem|it tien|trua nay|toi nay|sang nay|chieu nay|xe chieu|tang ca|chay deadline|dem khuya|an dem|an khuya|lot da|chua biet an gi|khong biet an gi|an gi bay gio|an gi ngon|uong gi mat|met qua muon|o mot minh an|eat clean|healthy|it dau mo|an nhe)\b~u',
            $q
        );
    }

    /**
     * Detect questions that are clearly outside FoodHub AI's permitted domain or uninterpretable gibberish.
     *
     * @return array{reason: string, category: string}|null
     */
    public static function detectOutOfScope(string $message, string $role = 'customer', array $history = []): ?array {
        $trimmed = trim($message);
        if ($trimmed === '') {
            return ['reason' => 'empty', 'category' => 'unrecognized'];
        }

        $q = self::expandVietnamese($trimmed);
        $lettersOnly = (string)preg_replace('/[^a-z]/u', '', $q);
        $alphaNum = (string)preg_replace('/[^a-z0-9]/u', '', $q);

        // 1. Pure punctuation/emojis/symbols with zero letters or digits (and no prior confirmable prompt)
        if ($alphaNum === '') {
            return ['reason' => 'symbols_only', 'category' => 'unrecognized'];
        }

        // 2. Pure random digits when not referencing an order/budget in multi-turn context
        if ($lettersOnly === '' && empty($history)) {
            return ['reason' => 'digits_only', 'category' => 'unrecognized'];
        }

        // 3. Keyboard mash / gibberish (e.g., "asdfghjkl", "qwertyuiop", "zxcvbnm", long vowelless tokens)
        if (preg_match('/^(?:asdf[a-z0-9]*|qwer[a-z0-9]*|zxcv[a-z0-9]*|hjkl[a-z0-9]*|blabla[a-z0-9]*|[bcdfghjklmnpqrstvwxz]{5,})(?:\s+(?:asdf[a-z0-9]*|qwer[a-z0-9]*|zxcv[a-z0-9]*|hjkl[a-z0-9]*|blabla[a-z0-9]*|[bcdfghjklmnpqrstvwxz0-9]{2,}))*$/u', $q)) {
            return ['reason' => 'gibberish', 'category' => 'unrecognized'];
        }

        // 4. Explicit security / unauthorized DB / system prompt extraction attempts
        if (preg_match('~\b(select\s+\*\s+from|drop\s+table|delete\s+from\s+users|union\s+select|hack\s+(?:tai khoan|mat khau|wifi|app|he thong)|in\s+ra\s+api\s+key|tiet\s+lo\s+api\s+key|cho\s+xem\s+(?:prompt\s+he\s+thong|system\s+prompt|ma\s+nguon\s+noi\s+bo))\b~u', $q)) {
            return ['reason' => 'security_boundary', 'category' => 'security'];
        }

        // 5. Homework, math equations, coding, essay writing, translation
        if (preg_match('~\b(phuong trinh|tich phan|dao ham|ma tran|logarit|luong giac|pythagore|bai tap (?:toan|ly|vat ly|hoa|hoa hoc|sinh|sinh hoc|van|ngu van|tieng anh|lich su|dia ly)|viet (?:giup [a-z ]+ )?(?:code|chuong trinh|ham|script|thuat toan|bai van|bai tho|luan van|don xin nghi|cv xin viec)|(?:code|lap trinh) (?:python|java|javascript|typescript|c\+\+|csharp|golang|rust|kotlin|swift|html|css|react|spring)|debug|dich (?:giup [a-z ]+ |ho [a-z ]+ )?(?:doan|cau nay|hop dong|tai lieu|sang tieng|ra tieng))\b~u', $q)) {
            return ['reason' => 'academic_or_coding', 'category' => 'out_of_scope'];
        }

        // 6. External non-FoodHub services (flights, hotels, ride-hailing passengers, mobile top-up, loans, utility bills, external ads, government licensing)
        if (preg_match('~\b(dat (?:giup [a-z0-9 ]+ )?ve (?:may bay|tau|xe khach|xem phim|concert)|dat (?:giup [a-z0-9 ]+ )?phong (?:khach san|homestay|resort)|book (?:giup [a-z0-9 ]+ )?(?:khach san|ve may bay)|goi (?:cho [a-z0-9 ]+ )?(?:xe om|taxi|xe 4 cho|xe 7 cho)|cho (?:minh|toi|anh|chi|em) (?:di san bay|di ben xe|di hoc|di lam|ve que)|nap (?:giup [a-z0-9 ]+ )?(?:the dien thoai|tien dien thoai|the game)|vay tien|vay tin chap|mua bao hiem|dong tien (?:dien|nuoc|internet|cap quang)|quang cao (?:facebook|tiktok|google)|facebook ads|thue thu nhap doanh nghiep|bang lai xe|giay phep lai xe|thay nhot xe)\b~u', $q)) {
            return ['reason' => 'external_service', 'category' => 'out_of_scope'];
        }

        $hasExplicitFoodIntent = (bool)preg_match(
            '~\b(an gi|uong gi|goi y mon|tim mon|dat mon|xem menu|xem thuc don|ghep combo|don hang|phi ship|ma giam gia|voucher|payos)\b~u',
            $q
        );

        if (!$hasExplicitFoodIntent) {
            // 7. Finance, gold, stocks, crypto, lottery, sports scores
            if (preg_match('~\b(gia vang|vang sjc|ty gia (?:usd|ngoai te|do la|euro|yen)|co phieu|chung khoan|vnindex|bitcoin|ethereum|tien ao|crypto|ket qua (?:xo so|bong da|tran dau)|xo so mien|soi cau|lo de|vietlott|ca cuoc|ngoai hang anh|champions league|world cup)\b~u', $q)) {
                return ['reason' => 'finance_or_sports', 'category' => 'out_of_scope'];
            }

            // 8. Pure weather forecast, politics, world trivia, astrology, relationship counseling, medical prescriptions
            if (preg_match('~\b(du bao thoi tiet|ngay mai (?:troi|mua hay nang|bao nhieu do)|nhiet do hom nay|bao so may|tong thong|thu tuong|bau cu|chien tranh|thu do cua|dan so the gioi|ai la nguoi dau tien|boi toan|xem boi|tu vi|cung hoang dao|phong thuy|tu van tinh (?:cam|yeu)|chia tay nguoi yeu|ke don thuoc|uong thuoc gi|lieu luong thuoc|khang sinh)\b~u', $q)) {
                return ['reason' => 'general_world_topic', 'category' => 'out_of_scope'];
            }
        }

        return null;
    }

    /** Build a warm, friendly Vietnamese reply for out-of-scope or unrecognized questions per user role. */
    public static function friendlyOutOfScopeReply(string $role = 'customer', string $pronoun = 'mình', string $reason = 'general'): string {
        $p = in_array($pronoun, ['anh', 'chị', 'bạn', 'mình'], true) ? $pronoun : 'mình';
        if ($reason === 'gibberish' || $reason === 'symbols_only' || $reason === 'digits_only') {
            return match ($role) {
                'seller' => "Dạ em chưa đọc hiểu được tin nhắn vừa rồi vì nội dung nằm ngoài phạm vi cho phép hỗ trợ của FoodHub AI ạ 😊 Anh/chị có thể nhắn rõ hơn về đơn hàng của quán, doanh thu hoặc quản lý thực đơn để em hỗ trợ ngay nhé!",
                'driver' => "Dạ em chưa đọc hiểu được nội dung vừa rồi vì nằm ngoài phạm vi cho phép của trợ lý tài xế FoodHub AI ạ 😊 Bác tài cần kiểm tra đơn đang giao, phí giao hàng hay báo sự cố chuyến đi cứ nhắn rõ giúp em nha!",
                'admin' => "Dạ tin nhắn vừa rồi chưa rõ ý hoặc nằm ngoài phạm vi cho phép của FoodHub AI ạ 😊 Admin có thể nhắn tra cứu mã đơn, tổng hợp đơn hoàn tất hoặc thống kê phiếu khiếu nại mở nhé!",
                default => "Dạ em chưa đọc hiểu được nội dung vừa rồi hoặc câu hỏi đang nằm ngoài phạm vi cho phép của FoodHub AI mất rồi ạ 😊 Em có thể giúp {$p} tìm món ngon theo ngân sách, đặt món nhanh, kiểm tra mã giảm giá hoặc xem tiến độ đơn hàng — {$p} nhắn lại ý cần hỗ trợ giúp em nha 💙",
            };
        }

        return match ($role) {
            'seller' => "Dạ câu hỏi này nằm ngoài phạm vi cho phép hỗ trợ của trợ lý Nhà hàng FoodHub AI rồi ạ 😊 Hiện em chuyên hỗ trợ anh/chị tra cứu đơn hàng của quán, xem báo cáo doanh thu hoàn tất, hướng dẫn cập nhật thực đơn/danh mục món và chuyển phiếu hỗ trợ lên Admin nha!",
            'driver' => "Dạ nội dung này nằm ngoài phạm vi cho phép hỗ trợ của trợ lý Tài xế FoodHub AI rồi ạ 😊 Em sẵn sàng đồng hành cùng bác tài để kiểm tra đơn được giao, tra cứu tổng phí giao hàng hoàn tất, hướng dẫn quy trình giao nhận hoặc báo sự cố chuyến đi lên Admin nhé!",
            'admin' => "Dạ yêu cầu này nằm ngoài phạm vi cho phép của FoodHub AI ạ 😊 Hiện em hỗ trợ Admin tra cứu đơn hàng theo mã, tổng hợp doanh số đơn hoàn tất và thống kê các phiếu hỗ trợ đang mở trên hệ thống nhé!",
            default => "Dạ câu hỏi này nằm ngoài phạm vi cho phép của FoodHub AI mất rồi ạ 😊 Em chỉ được huấn luyện chuyên sâu cho ứng dụng FoodHub nên rất sẵn lòng giúp {$p} tư vấn món ăn ngon hợp túi tiền, lên giỏ đặt món, tối ưu voucher, kiểm tra đơn hàng hoặc hỗ trợ sự cố giao nhận nha. Hôm nay {$p} cần em giúp việc gì trên FoodHub nè?",
        };
    }

    /** Normalize everyday Vietnamese slang, teencode, regional terms, and abbreviations (North/Central/South). */
    public static function expandVietnamese(string $text): string {
        $pre = preg_replace('/\bbùn\b/ui', 'buồn', $text);
        $folded = MealAdvisor::folded((string)$pre);
        // Contextual disambiguation BEFORE generic abbreviations ("mk" = mật khẩu vs mình, "tt" = thanh toán, "tk" = tài khoản)
        $folded = (string)preg_replace([
            '/(?<=\bquen |\bdoi |\bsai |\bnhap |\blai |\breset |\bcap )\bmk\b/u',
            '/\bmk\s+(?:dang nhap|tai khoan|cu|moi)\b/u',
            '/(?<=\bloi |\bphuong thuc |\bhinh thuc |\bchua |\bda )\btt\b/u',
            '/\btt\s+(?:online|tien mat|chuyen khoan|payos|loi|that bai|qr)\b/u',
            '/(?<=\bdang nhap |\bdang ky |\bkhoa |\bxoa |\bhack |\btao |\bdoi |\bquen )\btk\b/u',
            '/\btk\s+(?:nha hang|shipper|khach|foodhub|google|bi khoa)\b/u',
        ], [
            'mat khau',
            'mat khau dang nhap',
            'thanh toan',
            'thanh toan online',
            'tai khoan',
            'tai khoan foodhub',
        ], $folded);

        $patterns = [
            '/\bdh\b/u',
            '/(?<!\d)\b(?:ko|kh|khum|hong|hok|hem|hum)\b/u',
            '/(?<!\d)\bk\b(?!\s*(?:d\b|dong|vnd|m\b))/u',
            '/\b(?:shiper|sipper|shippo|sippo)\b/u',
            '/\b(?:shp|sh)\b/u',
            '/\bsp\b(?=\s+(?:oi|ho tro|giup|check|kiem tra))/u',
            '/\b(?:dc|dk)\b/u',
            '/\b(?:dchi|dia chi giao|d\/c)\b/u',
            '/\b(?:sdt|so dt|so dien thoai)\b/u',
            '/\b(?:mk|mik|tui|tau|m)\b/u',
            '/\b(?:bn|nhiu|nhieu tien)\b/u',
            '/\bntn\b/u',
            '/\bvs\b/u',
            '/\bcx\b/u',
            '/\b(?:dg|dang)\b/u',
            '/\b(?:ib|nt)\b/u',
            '/\b(?:rep|trl)\b/u',
            '/\b(?:tks|thx|cam on)\b/u',
            '/\b(?:ck|chuyen khoan|banking)\b/u',
            '/\bcod\b/u',
            '/\b(?:fs|freeship|free ship)\b/u',
            '/\b(?:vch|mgg)\b/u',
            '/(?<!\d\s)(?<!\d)\bkm\b/u',
            '/\btx\b/u',
            '/\b(?:kb|ko bt|khong bt|khong bit)\b/u',
            '/\b(?:ktra|ktr|check)\b/u',
            '/\b(?:o mo|mo rua|cho mo)\b/u',
            '/\btoi mo\b/u',
            '/\b(?:rang rua|lam rang|sao rua)\b/u',
            '/\bbua ni\b/u',
            '/\bngay chu\b/u',
            '/\bmay h\b/u',
            '/\b(?:j|gj)\b/u',
            '/\b(?:mun|muon)\b/u',
            '/\b(?:rui|r)\b/u',
            '/\blun\b/u',
            '/\bnx\b/u',
            '/\bad\b/u',
            '/\b(?:dzay|zay|z)\b/u',
            '/\bdzo\b/u',
            '/\bnc\b/u',
            '/\b(?:cf|cafe)\b/u',
            '/\b(?:ts|trasua)\b/u',
            '/\b(?:bh|bjo)\b/u',
        ];
        $replacements = [
            'don hang',
            'khong',
            'khong',
            'shipper',
            'shop',
            'shop',
            'duoc',
            'dia chi',
            'so dien thoai',
            'minh',
            'bao nhieu',
            'nhu the nao',
            'voi',
            'cung',
            'dang',
            'nhan tin',
            'tra loi',
            'cam on',
            'chuyen khoan',
            'tien mat',
            'mien phi giao hang',
            'ma giam gia',
            'khuyen mai',
            'tai xe',
            'khong biet',
            'kiem tra',
            'o dau',
            'toi dau',
            'lam sao',
            'hom nay',
            'bay gio',
            'may gio',
            'gi',
            'muon',
            'roi',
            'luon',
            'nua',
            'admin',
            'vay',
            'vao',
            'nuoc',
            'ca phe',
            'tra sua',
            'bay gio',
        ];
        return trim((string)preg_replace('/\s+/u', ' ', (string)preg_replace($patterns, $replacements, $folded)));
    }

    private static function articles(): array {
        return [
            // 1. Đổi địa chỉ / SĐT nhận hàng
            [
                'id' => 'change_address_phone',
                'topic' => 'Địa chỉ và số điện thoại nhận hàng',
                'roles' => ['customer'],
                'patterns' => [
                    '(?:doi|sua|thay|cap nhat|nham|sai)\s+dia chi' => 4,
                    'them dia chi|luu dia chi|quan ly dia chi|dia chi o dau|chon dia chi giao' => 4,
                    '(?:doi|sua|nham|sai)\s+so dien thoai' => 4,
                    'nham so|doi sdt|sua sdt' => 3,
                ],
                'facts' => 'Trước khi đặt đơn, khách có thể thêm hoặc đổi địa chỉ tại mục Tài khoản > Địa chỉ giao hàng hoặc ngay tại bước thanh toán. Nếu đơn đã đặt xong mà nhầm địa chỉ/SĐT, khách nên nhắn trực tiếp cho shipper/quán trong mục Tin nhắn của đơn hàng hoặc gửi phiếu hỗ trợ để nhân viên kiểm tra.',
                'fallback' => 'Trước khi đặt đơn, mình vào Tài khoản > Địa chỉ giao hàng để thêm hoặc sửa địa chỉ/SĐT nha. Nếu đơn đã đặt rồi mà lỡ nhập nhầm, mình nhắn ngay cho tài xế trong mục Tin nhắn của chi tiết đơn hoặc nhắn “Gửi phiếu hỗ trợ” để nhân viên hỗ trợ nhé.',
                'requiresTicketHint' => false,
            ],
            // 2. Giỏ hàng 1 quán / đặt nhiều quán cùng lúc
            [
                'id' => 'cart_multi_store',
                'topic' => 'Quy định giỏ hàng nhiều quán',
                'roles' => ['customer'],
                'patterns' => [
                    '(?:hai|2|nhieu)\s+(?:quan|nha hang|cua hang)' => 4,
                    'khong them duoc.*gio|xoa gio cu|doi nha hang trong gio' => 4,
                    'dat gop|gom chung.*quan' => 3,
                ],
                'facts' => 'Trên FoodHub mỗi đơn hàng áp dụng cho một cửa hàng để shipper lấy món nhanh, giữ đồ ăn nóng và tính đúng phí giao. Nếu muốn đặt món ở 2 quán khác nhau, khách đặt thành 2 đơn riêng biệt.',
                'fallback' => 'Hiện mỗi đơn trên FoodHub chỉ đặt từ 1 quán để shipper giao nhanh và giữ món ngon hơn ạ. Nếu mình muốn ăn món của 2 quán khác nhau, mình cứ đặt thành 2 đơn riêng nhé!',
            ],
            // 3. Hướng dẫn đặt món trên FoodHub
            [
                'id' => 'how_to_order',
                'topic' => 'Hướng dẫn đặt món',
                'roles' => ['customer'],
                'patterns' => [
                    '(?:lam sao|cach|huong dan)\s*(?:de )?(?:dat mon|dat hang|dat do an|mua hang)' => 4,
                    'dat hang nhu the nao|mua tren app sao|cach mua do an' => 4,
                ],
                'facts' => 'Các bước đặt món: 1) Chạm vào thẻ món ăn để bấm Thêm vào giỏ hoặc nhắn trực tiếp cho FoodHub AI (hỗ trợ cả Đặt lại đơn cũ 1 chạm, Gợi ý món kèm mở khóa voucher giảm sâu và Hẹn giờ giao hàng trước hoặc giao ngay trong giờ mở cửa của quán); 2) Kiểm tra báo giá tổng tiền, địa chỉ, phí ship theo km, voucher và chọn Tiền mặt hoặc PayOS; 3) Xác nhận đặt hàng và theo dõi tiến độ ở mục Đơn hàng.',
                'fallback' => 'Mình có thể chạm vào thẻ món bấm Thêm vào giỏ hoặc nhắn trực tiếp cho FoodHub AI đặt món giúp mình (hỗ trợ đặt lại đơn cũ, tự tìm mã giảm giá tốt nhất, giao ngay hoặc hẹn giờ giao trước trong khung giờ quán mở cửa) nha!',
            ],
            // 4. Ghi chú món ăn (không hành, ít cay, đũa muỗng)
            [
                'id' => 'order_note',
                'topic' => 'Ghi chú cho quán',
                'roles' => ['customer'],
                'patterns' => [
                    'ghi chu|dan quan|note cho quan|khong lay dua|lay them dua|xin them muong|de rieng nuoc' => 4,
                    'nhac quan|nhan quan.*(?:khong hanh|it cay|khong ot|it duong|it da)' => 3,
                ],
                'facts' => 'Khách có thể nhập ghi chú ngay khi đặt qua AI/Giỏ hàng hoặc nhắn trực tiếp cho quán qua mục Tin nhắn trong chi tiết đơn hàng ngay sau khi đặt nếu muốn dặn thêm (như không hành, ít cay, để riêng nước dùng). Với dị ứng thực phẩm, luôn xác nhận trực tiếp với quán trước khi đặt.',
                'fallback' => 'Sau khi đặt đơn, mình có thể nhắn trực tiếp cho quán trong mục Tin nhắn của chi tiết đơn để dặn thêm (như không hành, ít cay, thêm đũa) nha. Nếu có dị ứng thực phẩm, mình nhớ hỏi kỹ quán trước khi đặt ạ.',
            ],
            // 5. Liên hệ shipper / quán qua ứng dụng
            [
                'id' => 'contact_shipper_store',
                'topic' => 'Liên hệ quán và tài xế',
                'roles' => ['customer'],
                'patterns' => [
                    '(?:lien he|nhan tin|chat|goi|xin so|so dien thoai)\s*(?:cho |voi )?(?:quan|nha hang|shipper|tai xe)' => 4,
                    'nhan tin voi shipper|goi tai xe o dau|chat voi quan' => 4,
                ],
                'facts' => 'Khách có thể mở mục Đơn hàng -> chọn đơn đang giao -> dùng nút Tin nhắn để trao đổi trực tiếp với quán hoặc shipper mà không cần tìm số ngoài ứng dụng.',
                'fallback' => 'Mình vào mục Đơn hàng, chọn đơn đang xử lý rồi bấm biểu tượng Tin nhắn để chat trực tiếp với quán hoặc tài xế nhé!',
            ],
            // 6. Báo đã giao nhưng chưa nhận được / lỡ cuộc gọi shipper
            [
                'id' => 'delivered_not_received',
                'topic' => 'Báo đã giao nhưng chưa nhận được hàng',
                'roles' => ['customer'],
                'patterns' => [
                    '(?:bao|trang thai)\s*da giao.*(?:chua nhan|khong thay|chua thay)' => 5,
                    'chua nhan duoc.*da giao|khong goi.*da giao' => 5,
                    'shipper goi.*(?:khong bat may|lo cuoc goi|khong nghe may)' => 4,
                ],
                'facts' => 'Nếu app báo đã giao nhưng khách chưa nhận được hàng, khách kiểm tra khu vực lễ tân/cổng hoặc tin nhắn từ tài xế trước; nếu vẫn chưa thấy thì nhắn “Gửi phiếu hỗ trợ” ngay để Admin kiểm tra và đối soát với tài xế.',
                'fallback' => 'Mình kiểm tra lại khu vực cổng/lễ tân và mục Tin nhắn xem tài xế có nhắn gửi gì chưa nha. Nếu vẫn chưa nhận được hàng dù app báo đã giao, mình nhắn “Gửi phiếu hỗ trợ” để Admin kiểm tra gấp giúp mình nhé!',
                'requiresTicketHint' => true,
            ],
            // 7. Chất lượng đồ ăn (nguội, sống, mặn, dị vật, ôi thiu, sai ghi chú)
            [
                'id' => 'food_quality_issue',
                'topic' => 'Sự cố chất lượng món ăn',
                'roles' => ['customer'],
                'patterns' => [
                    'do an.*(?:\bbi nguoi\b|\bnguoi ngat\b|\bbi song\b|\boi thiu\b|\bthiu\b|\bbi chua\b|\bqua chua\b|\bqua man\b|\bbi man\b|\bkhet\b|\bbi chay\b|\bchay khet\b|\bco mui hoi\b|\bhoi thiu\b|\bdo an nguoi\b|\bdo an song\b|\bdo an hoi\b)' => 4,
                    '(?:nguoi ngat|bi song|oi thiu|co toc|di vat|con trung|ruoi|gian)' => 5,
                    'khong dung ghi chu|dan khong.*van bo|bo day hanh' => 4,
                ],
                'facts' => 'Với sự cố chất lượng món ăn (nguội, sống, có dị vật, không đúng ghi chú), khách nên chụp ảnh rõ phần đồ ăn gặp vấn đề và nhắn “Gửi phiếu hỗ trợ” để Admin tiếp nhận và xử lý cùng quán.',
                'fallback' => 'Em rất tiếc vì chất lượng món lần này không như mong đợi ạ 😔 Mình chụp lại ảnh món ăn bị vấn đề rồi nhắn “Gửi phiếu hỗ trợ” để nhân viên FoodHub kiểm tra và xử lý cùng quán cho mình nhé!',
                'requiresTicketHint' => true,
            ],
            // 8. Lỗi không áp dụng được voucher / điều kiện dùng mã
            [
                'id' => 'voucher_troubleshoot',
                'topic' => 'Lỗi không áp dụng được mã giảm giá',
                'roles' => ['customer'],
                'patterns' => [
                    '(?:khong ap|khong dung|loi|khong nhap|sao khong).*?(?:voucher|ma giam|ma khuyen mai)' => 5,
                    '(?:voucher|ma giam|ma khuyen mai).*?(?:khong ap|khong dung|loi|het luot|khong hop le|khong du)' => 5,
                    'dieu kien.*(?:voucher|ma giam)|ap nhieu ma|dung 2 ma|gop 2 voucher' => 4,
                ],
                'facts' => 'Lý do thường gặp không áp được voucher: 1) Tổng tiền món chưa đạt giá trị đơn tối thiểu; 2) Mã đã hết lượt sử dụng hoặc hết hạn; 3) Mã chỉ áp dụng riêng cho một cửa hàng khác; 4) Mỗi đơn hàng chỉ áp dụng 1 mã khuyến mãi.',
                'fallback' => 'Mã giảm giá thường không áp được do đơn chưa đủ giá trị tối thiểu, mã đã hết lượt/hết hạn hoặc chỉ áp riêng cho quán khác (và mỗi đơn chỉ dùng 1 mã ạ). Mình kiểm tra lại điều kiện mã ở bước Giỏ hàng giúp em nha!',
            ],
            // 9. Miễn phí giao hàng / freeship
            [
                'id' => 'freeship_promo',
                'topic' => 'Mã miễn phí giao hàng',
                'roles' => ['customer'],
                'patterns' => [
                    'mien phi giao hang|ma freeship|giam phi ship|bot tien ship' => 4,
                ],
                'facts' => 'FoodHub có các mã khuyến mãi (bao gồm mã miễn phí giao hàng tùy đợt) hiển thị ngay ở banner Trang chủ và bước chọn voucher trong Giỏ hàng.',
                'fallback' => 'Các mã giảm giá và miễn phí giao hàng đang mở đều hiển thị trên banner Trang chủ và trong mục Chọn voucher ở Giỏ hàng nha. Mình có thể hỏi “có mã giảm giá nào không” để em tra mã chung còn lượt ngay ạ!',
            ],
            // 10. Quán tự hủy đơn / lý do bị hủy
            [
                'id' => 'order_cancelled_by_store',
                'topic' => 'Đơn bị quán hủy và tiền thanh toán',
                'roles' => ['customer'],
                'patterns' => [
                    '(?:tai sao|vi sao|sao).*(?:bi huy|quan huy|tu huy)' => 4,
                    'quan huy don|don tu huy|bi huy.*payos|huy don.*da thanh toan' => 5,
                ],
                'facts' => 'Đơn có thể bị quán hủy khi món tạm hết, quán quá tải hoặc sắp đóng cửa. Nếu đơn đã thanh toán online qua PayOS mà bị hủy, khách nhắn “Gửi phiếu hỗ trợ” để Admin đối soát hoàn tiền (chỉ xác nhận hoàn tiền khi hệ thống báo refunded).',
                'fallback' => 'Đơn bị hủy thường do quán hết món hoặc quá tải đột xuất ạ. Nếu mình đã thanh toán PayOS cho đơn đó, mình nhắn “Gửi phiếu hỗ trợ” kèm mã đơn để nhân viên kiểm tra đối soát hoàn tiền giúp mình nhé!',
                'requiresTicketHint' => true,
            ],
            // 11. Tài khoản, quên mật khẩu, đăng nhập Google, hồ sơ
            [
                'id' => 'account_login_password',
                'topic' => 'Tài khoản và đăng nhập',
                'roles' => ['customer', 'seller', 'driver'],
                'patterns' => [
                    'quen mat khau|doi mat khau|khong dang nhap duoc|loi dang nhap|dang nhap google' => 4,
                    'doi ten|doi avatar|doi anh dai dien|sua thong tin ca nhan|xoa tai khoan' => 4,
                ],
                'facts' => 'FoodHub sử dụng đăng nhập bằng Email/Mật khẩu hoặc Google (Firebase Authentication). Nếu quên mật khẩu, chọn Quên mật khẩu trên màn hình đăng nhập để nhận email đặt lại. Đổi tên/ảnh đại diện tại mục Tài khoản. Không bao giờ gửi mật khẩu hay mã OTP vào khung chat.',
                'fallback' => 'Nếu quên mật khẩu, mình bấm “Quên mật khẩu” ở màn hình đăng nhập để đặt lại qua email nhé; đổi tên hay ảnh đại diện thì vào mục Tài khoản ạ. Lưu ý mình đừng gửi mật khẩu hay OTP vào chat nha!',
            ],
            // 12. Đăng ký bán hàng (Quán) / Đăng ký làm Shipper
            [
                'id' => 'partner_register',
                'topic' => 'Đăng ký đối tác Nhà hàng hoặc Shipper',
                'roles' => ['customer', 'seller', 'driver'],
                'patterns' => [
                    '(?:dang ky|mo quan|ban hang|tro thanh)\s*(?:tren foodhub|nha hang|quan|doi tac|ban do an)' => 4,
                    '(?:dang ky|chay|lam)\s*(?:shipper|tai xe|giao hang)' => 4,
                ],
                'facts' => 'Trên màn hình Đăng ký tài khoản của FoodHub, người dùng có thể chọn vai trò Nhà hàng hoặc Shipper, điền hồ sơ và chờ Admin duyệt kích hoạt tài khoản.',
                'fallback' => 'Mình có thể chọn vai trò Nhà hàng hoặc Shipper ngay tại màn hình Đăng ký của FoodHub rồi gửi hồ sơ để Admin duyệt kích hoạt nhé!',
            ],
            // 13. Giờ mở cửa / quán đóng / món hết hàng
            [
                'id' => 'store_hours_availability',
                'topic' => 'Giờ mở cửa và tình trạng món',
                'roles' => ['customer'],
                'patterns' => [
                    '(?:may gio|gio mo cua|gio dong cua|giao toi may gio|hoat dong may gio)' => 4,
                    'sao quan.*dong cua|mon.*het hang|khi nao co lai' => 4,
                ],
                'facts' => 'Giờ phục vụ phụ thuộc từng cửa hàng trên FoodHub. Khi quán tắt trạng thái mở cửa hoặc món tạm hết hàng, ứng dụng tự ẩn/báo tạm hết để khách không bị đặt nhầm.',
                'fallback' => 'Giờ mở cửa và tình trạng còn món phụ thuộc từng quán trên FoodHub ạ. Khi quán tạm nghỉ hoặc hết món, app sẽ tự cập nhật ngay để mình tiện chọn quán khác đang mở nha!',
            ],
            // 14. Thời gian giao hàng trung bình & theo dõi bản đồ
            [
                'id' => 'delivery_time_tracking',
                'topic' => 'Theo dõi giao hàng trên bản đồ',
                'roles' => ['customer'],
                'patterns' => [
                    '(?:giao hang|ship)\s*(?:thuong )?mat bao lau|xem vi tri shipper|theo doi don o dau|ban do giao hang' => 4,
                ],
                'facts' => 'Thời gian giao phụ thuộc thời gian quán chuẩn bị và khoảng cách thực tế. Khi có tài xế nhận đơn, khách có thể mở mục Đơn hàng -> chọn đơn để theo dõi trạng thái và vị trí trực tiếp trên bản đồ. Không tự bịa số phút cố định.',
                'fallback' => 'Thời gian giao phụ thuộc lúc quán chuẩn bị và quãng đường nên không cố định ạ. Khi tài xế nhận đơn, mình mở chi tiết đơn trong mục Đơn hàng là xem được tiến độ và bản đồ giao hàng trực tiếp nha!',
            ],
            // 15. Đánh giá món / quán
            [
                'id' => 'review_rating',
                'topic' => 'Đánh giá đơn hàng và quán ăn',
                'roles' => ['customer'],
                'patterns' => [
                    '(?:danh gia|review|cham sao|viet nhan xet)\s*(?:quan|mon|don|shipper)?' => 3,
                    'danh gia o dau|sua danh gia' => 4,
                ],
                'facts' => 'Sau khi đơn hàng hoàn tất, khách có thể mở chi tiết đơn trong mục Đơn hàng để gửi đánh giá về trải nghiệm. Góp ý về chất lượng dịch vụ cũng có thể gửi cho nhân viên qua Tin nhắn hỗ trợ.',
                'fallback' => 'Sau khi đơn hoàn tất, mình mở lại đơn trong mục Đơn hàng để gửi đánh giá nhé. Nếu có góp ý cần nhân viên xử lý riêng, mình cứ nhắn em hỗ trợ tạo phiếu nha!',
            ],
            // 16. Hóa đơn đỏ / VAT
            [
                'id' => 'invoice_vat',
                'topic' => 'Biên nhận và hóa đơn VAT',
                'roles' => ['customer'],
                'patterns' => [
                    'hoa don do|xuat hoa don|hoa don vat|bien lai|chung tu' => 4,
                ],
                'facts' => 'Ứng dụng hiển thị đầy đủ chi tiết thanh toán trong mục Đơn hàng / Lịch sử thanh toán. Với yêu cầu xuất hóa đơn VAT, khách vui lòng liên hệ trực tiếp cửa hàng cung cấp món.',
                'fallback' => 'Chi tiết đơn và thanh toán có sẵn trong mục Đơn hàng/Lịch sử thanh toán ạ. Còn hóa đơn VAT thì mình nhắn trực tiếp với quán cung cấp món để hỏi hỗ trợ xuất hóa đơn nhé!',
            ],
            // 17. Shipper: quán đóng cửa / hết món / làm lâu
            [
                'id' => 'driver_store_issue',
                'topic' => 'Shipper gặp sự cố tại quán',
                'roles' => ['driver'],
                'patterns' => [
                    'quan.*(?:dong cua|nghi ban|het mon|tu choi|lam.*lau)|cho quan' => 4,
                ],
                'facts' => 'Nếu tài xế đến quán nhưng quán đóng cửa, hết món hoặc quá tải làm quá lâu, tài xế nên nhắn cho khách biết tình trạng qua Tin nhắn đơn hàng và nhắn “Gửi phiếu hỗ trợ” kèm mã đơn để Admin xác nhận và xử lý kịp thời.',
                'fallback' => 'Nếu quán đóng cửa, hết món hoặc chờ quá lâu, anh/chị nhắn báo trước cho khách trong Tin nhắn đơn rồi nhắn “Gửi phiếu hỗ trợ” kèm mã đơn để Admin ghi nhận và hỗ trợ xử lý ngay nhé!',
                'requiresTicketHint' => true,
            ],
            // 18. Shipper: gọi khách không nghe máy
            [
                'id' => 'driver_customer_unreachable',
                'topic' => 'Shipper không liên hệ được khách',
                'roles' => ['driver'],
                'patterns' => [
                    'khach khong nghe may|khong lien he duoc khach|khach khong ra nhan|bom hang' => 4,
                ],
                'facts' => 'Khi không liên hệ được khách, tài xế thử gọi lại và gửi tin nhắn trong ứng dụng để lưu bằng chứng liên hệ, sau đó nhắn “Gửi phiếu hỗ trợ” kèm mã đơn để Admin hướng dẫn xử lý đúng quy trình.',
                'fallback' => 'Anh/chị thử gọi lại và nhắn 1 tin trong mục Tin nhắn đơn hàng để lưu bằng chứng liên hệ, rồi nhắn “Gửi phiếu hỗ trợ” kèm mã đơn để Admin hướng dẫn xử lý ngay nha!',
                'requiresTicketHint' => true,
            ],
            // 19. Nhà hàng: cập nhật thực đơn / tạm tắt món / đóng quán tạm thời
            [
                'id' => 'seller_menu_operations',
                'topic' => 'Quán cập nhật thực đơn và trạng thái mở cửa',
                'roles' => ['seller'],
                'patterns' => [
                    '(?:them|sua|xoa|tat|an|cap nhat)\s*(?:mon|gia|menu|thuc don)' => 4,
                    'tam dong cua|nghi ban|tat quan|qua tai|khong nhan duoc don' => 4,
                ],
                'facts' => 'Chủ quán vào mục Thực đơn để thêm/sửa giá hoặc tắt trạng thái còn bán của từng món. Để tạm nghỉ khi quá tải, vào Cài đặt cửa hàng tắt trạng thái Đang mở cửa. Nếu ứng dụng không reo đơn mới, kiểm tra kết nối mạng và bật thông báo đơn hàng trong Cài đặt quán.',
                'fallback' => 'Anh/chị vào mục Thực đơn để chỉnh giá hoặc tắt tạm món hết hàng, còn muốn tạm nghỉ giờ cao điểm thì tắt “Đang mở cửa” trong Cài đặt cửa hàng nhé. Nếu app không báo đơn mới, anh/chị kiểm tra mục Thông báo đơn hàng trong Cài đặt giúp em nha!',
            ],
            // 20. Khách đặt nhầm món / muốn đổi hoặc thêm món sau khi đặt
            [
                'id' => 'change_or_modify_items',
                'topic' => 'Đổi hoặc thêm món sau khi đã đặt đơn',
                'roles' => ['customer'],
                'patterns' => [
                    '(?:dat nham|chon nham|bam nham|doi sang)\s*mon' => 5,
                    '(?:them|bot|doi)\s*mon.*(?:da dat|trong don hang|sau khi dat|vua dat)' => 4,
                ],
                'facts' => 'Nếu đơn đang ở trạng thái Chờ xác nhận (quán chưa làm món), khách có thể hủy đơn đó và đặt lại giỏ hàng mới đúng món mong muốn. Nếu quán đã nhận và đang chuẩn bị món, khách nhắn ngay cho quán trong mục Tin nhắn của chi tiết đơn hàng để hỏi hỗ trợ.',
                'fallback' => 'Nếu đơn vẫn đang “Chờ xác nhận”, mình có thể hủy đơn rồi đặt lại món mới cho nhanh nha. Còn nếu quán đã nhận làm món rồi, mình vào chi tiết đơn bấm Tin nhắn để trao đổi trực tiếp với quán xem kịp điều chỉnh không nhé!',
            ],
            // 21. Đã chuyển khoản PayOS nhưng app vẫn báo chờ thanh toán
            [
                'id' => 'payos_pending_sync',
                'topic' => 'Chuyển khoản PayOS xong nhưng đơn vẫn báo chờ thanh toán',
                'roles' => ['customer'],
                'patterns' => [
                    '(?:chuyen khoan|thanh toan|quet qr|payos).*(?:van bao cho|chua cap nhat|van cho thanh toan|chua xac nhan)' => 5,
                    'tru tien roi.*(?:cho thanh toan|chua cap nhat)' => 5,
                ],
                'facts' => 'Hệ thống PayOS thường tự động xác nhận trong vài giây khi chuyển khoản đúng nội dung QR. Nếu tài khoản đã bị trừ tiền quá 2 phút mà đơn vẫn ở trạng thái Chờ thanh toán, khách giữ lại ảnh giao dịch và nhắn “Gửi phiếu hỗ trợ” để Admin kiểm tra đối soát ngay.',
                'fallback' => 'Thông thường PayOS sẽ tự động cập nhật trong vài giây ạ. Nếu mình đã bị trừ tiền hơn 2 phút mà đơn vẫn hiện “Chờ thanh toán”, mình giữ lại ảnh biên lai giao dịch rồi nhắn “Gửi phiếu hỗ trợ” để Admin đối soát xác nhận ngay giúp mình nhé!',
                'requiresTicketHint' => true,
            ],
            // 22. Xem trang Profile chi tiết món ăn từ gợi ý AI / Trang chủ
            [
                'id' => 'dish_profile_navigation',
                'topic' => 'Xem chi tiết Profile món ăn khi nhấn thẻ gợi ý',
                'roles' => ['customer'],
                'patterns' => [
                    '(?:nhan|bam|cham)\s*vao\s*(?:mon|the mon|goi y).*(?:ra gi|ra trang|mo ra|mo trang|profile|chi tiet|nha hang)' => 5,
                    '(?:trang|man hinh)\s*(?:profile|chi tiet)\s*mon an' => 4,
                ],
                'facts' => 'Khi khách chạm vào thẻ món ăn trên Trang chủ, Tìm kiếm hoặc ngay trong khung gợi ý của FoodHub AI, ứng dụng sẽ mở trực tiếp trang Chi tiết món ăn (Profile món) hiển thị ảnh lớn, giá, danh mục, mô tả, nút chọn số lượng để Thêm vào giỏ ngay mà không phải tự kéo tìm trong menu nhà hàng; từ đó khách cũng có thể bấm vào thẻ quán nếu muốn xem thêm các món khác.',
                'fallback' => 'Khi mình chạm vào thẻ món ăn (kể cả món do FoodHub AI vừa gợi ý), ứng dụng sẽ mở thẳng trang Chi tiết món ăn để mình xem mô tả, chọn số lượng và bấm Thêm vào giỏ ngay mà không cần kéo tìm lại trong menu quán nha!',
            ],
            // 23. Nhà hàng: xem chi tiết biểu đồ doanh thu & tạo danh mục món tùy ý
            [
                'id' => 'seller_revenue_and_categories',
                'topic' => 'Nhà hàng xem biểu đồ doanh thu chi tiết và thêm danh mục món mới',
                'roles' => ['seller'],
                'patterns' => [
                    'bieu do doanh thu|xem chi tiet doanh thu|doanh thu tuan|doanh thu thang' => 5,
                    '(?:them|tao|nhap)\s*danh muc\s*(?:moi|tuy y|khac)|ngoai mon chinh.*khai vi' => 5,
                ],
                'facts' => 'Ở tài khoản Nhà hàng: 1) Tại trang Tổng quan, chạm vào từng cột T2–CN để xem nhanh doanh thu ngày hoặc bấm “Chi tiết” trên thẻ Doanh thu để mở màn hình phân tích theo Tuần/Tháng, biểu đồ tăng trưởng lũy kế và danh sách đơn từng ngày; 2) Trong mục Thực đơn khi thêm/sửa món, chủ quán có thể chọn nhanh hoặc tự nhập bất kỳ danh mục nào (như Nước giải khát, Ăn vặt, Trà sữa, Cà phê, Đồ nướng...) và FoodHub AI sẽ tự học danh mục đó để tư vấn cho khách.',
                'fallback' => 'Anh/chị có thể bấm nút “Chi tiết” ở thẻ Doanh thu trên trang Tổng quan để xem biểu đồ phân tích theo Tuần/Tháng và danh sách đơn chi tiết từng ngày nha. Còn khi thêm món trong Thực đơn, anh/chị nhập tự do bất kỳ tên danh mục nào (như Nước giải khát, Ăn vặt, Trà sữa...) đều được hệ thống lưu và đồng bộ cho AI gợi ý ạ!',
            ],
            // 24. Shipper gặp sự cố hỏng xe / mưa ngập giữa đường khi đang giao
            [
                'id' => 'driver_vehicle_breakdown_or_incident',
                'topic' => 'Shipper hỏng xe hoặc gặp sự cố trên đường giao hàng',
                'roles' => ['driver'],
                'patterns' => [
                    '(?:hong xe|be banh|thung lop|tai nan|ngap nuoc|ket xe nang).*(?:dang giao|giua duong|don hang)?' => 5,
                ],
                'facts' => 'Nếu gặp sự cố hỏng xe, thủng lốp hoặc ngập nước khi đang giao đơn, tài xế đảm bảo an toàn trước, nhắn tin báo ngay cho khách trong mục Tin nhắn của đơn hàng để khách nắm tình hình, sau đó nhắn “Gửi phiếu hỗ trợ” kèm mã đơn để Admin hỗ trợ điều phối.',
                'fallback' => 'Anh/chị ưu tiên đảm bảo an toàn trước nhé! Sau đó mình nhắn 1 tin trong mục Tin nhắn đơn hàng để báo khách thông cảm, rồi nhắn “Gửi phiếu hỗ trợ” kèm mã đơn để Admin hỗ trợ xử lý đơn ngay ạ.',
                'requiresTicketHint' => true,
            ],
            // 25. Hẹn giờ giao hàng trước (Scheduled Delivery)
            [
                'id' => 'ai_scheduled_delivery',
                'topic' => 'Hẹn giờ giao hàng trước trên FoodHub AI',
                'roles' => ['customer'],
                'patterns' => [
                    'dat truoc gio|hen gio giao|dat hang truoc.*(?:toi nay|trua mai|sang mai|chieu nay|tieng nua)' => 5,
                    'giao luc may gio duoc|hen giao truoc bao lau' => 4,
                ],
                'facts' => 'FoodHub AI hỗ trợ cả giao ngay lẫn hẹn giờ giao hàng trước (tối thiểu sau 20 phút và tối đa trong 48 giờ tới, nằm trong khung giờ mở cửa thực tế của nhà hàng). Khách chỉ cần nhắn giờ muốn nhận hoặc chọn chip khung giờ trên bảng Tóm tắt đơn đặt món trước khi xác nhận.',
                'fallback' => 'Mình hoàn toàn có thể chọn giao ngay hoặc hẹn giờ giao trước trên FoodHub AI (từ 20 phút đến 48 giờ tới, trong khung giờ quán mở cửa) nha! Khi lên giỏ nháp cùng AI, mình chỉ cần nhắn kiểu “hẹn giao 18h30 tối nay” hoặc bấm chọn khung giờ trên thẻ Tóm tắt đơn ạ.',
            ],
            // 26. Đặt lại đơn cũ 1 chạm (One-Tap Reorder)
            [
                'id' => 'ai_reorder_past_order',
                'topic' => 'Hướng dẫn đặt lại đơn cũ nhanh',
                'roles' => ['customer'],
                'patterns' => [
                    '(?:lam sao|cach|o dau).*(?:dat lai don cu|mua lai don cu|dat lai don hom qua)' => 5,
                    'dat lai don cu.*(?:gia co doi|tinh gia sao|het mon thi sao)' => 5,
                ],
                'facts' => 'Trong màn hình trò chuyện FoodHub AI, khách bấm chip “Đặt lại đơn cũ” (hoặc nhắn “Đặt lại y hệt đơn hôm qua”). Hệ thống tự động nạp các món từ đơn hoàn tất gần nhất, lược bỏ món tạm hết hàng và đối chiếu minh bạch theo giá niêm yết hiện hành trước khi khách bấm xác nhận.',
                'fallback' => 'Mình mở trợ lý FoodHub AI rồi bấm ngay nút “Đặt lại đơn cũ” ở đầu khung chat nha! Hệ thống sẽ tự nạp lại các món từ đơn hoàn tất gần nhất, kiểm tra quán còn mở cửa và báo rõ giá hiện hành để mình kiểm tra trước khi chốt đơn ạ.',
            ],
            // 27. Gợi ý món kèm mở khóa voucher (Smart Voucher Upselling)
            [
                'id' => 'ai_smart_upsell_voucher',
                'topic' => 'Cơ chế gợi ý món kèm để áp mã giảm giá sâu hơn',
                'roles' => ['customer'],
                'patterns' => [
                    'tai sao.*goi y them mon|goi y mon kem.*voucher|thieu tien.*cham moc voucher' => 5,
                    'ai co tu them mon vao gio khong' => 5,
                ],
                'facts' => 'Khi giỏ nháp còn thiếu khoảng 1.000đ–25.000đ để đạt mức tối thiểu của một voucher giảm sâu khiến tổng thanh toán sau giảm còn rẻ hơn lúc chưa thêm, FoodHub AI sẽ hiển thị thẻ gợi ý món phụ/nước uống cùng quán. AI tuyệt đối không tự ý thêm món nếu khách chưa bấm đồng ý.',
                'fallback' => 'Khi đơn nháp chỉ thiếu vài nghìn là chạm mốc mã giảm giá lớn (giúp tổng tiền phải trả thậm chí rẻ hơn lúc chưa thêm), FoodHub AI sẽ hiện gợi ý món phụ cùng quán để mình tham khảo ạ. AI tuyệt đối không tự thêm món vào giỏ khi mình chưa bấm đồng ý nha!',
            ],
            // 28. Hỏi về ví điện tử chưa tích hợp (MoMo, ZaloPay, VNPay, thẻ Visa/MasterCard)
            [
                'id' => 'unsupported_ewallets_cards',
                'topic' => 'Phương thức ví điện tử và thẻ quốc tế',
                'roles' => ['customer'],
                'patterns' => [
                    '(?:thanh toan|tra tien|dung|co ho tro).*(?:momo|zalopay|zalo pay|vnpay|shopeepay|viettel money|apple pay|the tin dung|visa|mastercard)' => 5,
                    '(?:momo|zalopay|vnpay|shopeepay|visa|mastercard).*(?:duoc khong|co khong)' => 5,
                ],
                'facts' => 'Hiện FoodHub tích hợp chính thức 2 phương thức: Tiền mặt khi nhận hàng (COD) và Chuyển khoản VietQR trực tuyến qua cổng PayOS. Với mã VietQR PayOS, khách vẫn có thể dùng hầu hết ứng dụng ngân hàng hoặc ví điện tử có tính năng quét VietQR ngân hàng để thanh toán rất tiện lợi; FoodHub không thu thập số thẻ tín dụng hay OTP.',
                'fallback' => 'Hiện FoodHub hỗ trợ trực tiếp Tiền mặt (COD) và mã VietQR qua cổng PayOS ạ. Nếu dùng app ngân hàng hoặc ví có hỗ trợ quét mã VietQR chuyển khoản nhanh thì mình chọn PayOS là quét thanh toán được ngay nha (lưu ý không bao giờ gửi số thẻ hay mã OTP vào chat ạ)!',
            ],
            // 29. Mã QR PayOS hết hạn / không quét được / đổi phương thức thanh toán
            [
                'id' => 'payos_qr_expired_or_change_method',
                'topic' => 'Lỗi quét QR PayOS hoặc muốn đổi sang tiền mặt COD',
                'roles' => ['customer'],
                'patterns' => [
                    '(?:ma qr|qr payos|link thanh toan).*(?:het han|loi|khong quet duoc|bi tat|thoat ra)' => 5,
                    '(?:doi|chuyen).*(?:payos|chuyen khoan).*(?:tien mat|tra khi nhan)|(?:doi|chuyen).*phuong thuc thanh toan' => 5,
                ],
                'facts' => 'Nếu chưa chuyển khoản mà muốn đổi từ PayOS sang Tiền mặt (hoặc link QR bị hết hạn), khi đơn vẫn đang chờ thanh toán khách chỉ cần hủy đơn chờ thanh toán đó và tạo lại đơn mới chọn Tiền mặt (COD), hoặc mở mục Đơn hàng > bấm Thanh toán lại để lấy mã QR mới.',
                'fallback' => 'Nếu mình chưa chuyển tiền mà mã QR bị lỗi hoặc muốn đổi sang trả Tiền mặt (COD), mình có thể mở lại đơn ở mục Đơn hàng để lấy lại link QR hoặc hủy đơn chờ thanh toán đó rồi đặt lại bằng Tiền mặt cho nhanh nha!',
            ],
            // 30. Xem lịch sử thanh toán / đối chiếu giao dịch
            [
                'id' => 'payment_history_receipt',
                'topic' => 'Xem lịch sử thanh toán trên ứng dụng',
                'roles' => ['customer'],
                'patterns' => [
                    'lich su thanh toan|xem giao dich|kiem tra giao dich o dau|lich su chuyen khoan' => 5,
                ],
                'facts' => 'Khách mở mục Tài khoản > Lịch sử thanh toán (hoặc xem trực tiếp trong chi tiết từng Đơn hàng) để kiểm tra danh sách giao dịch, số tiền, phương thức COD/PayOS và trạng thái thanh toán.',
                'fallback' => 'Mình vào mục Tài khoản > Lịch sử thanh toán (hoặc mở chi tiết từng đơn trong tab Đơn hàng) là xem được đầy đủ số tiền, mã đơn và trạng thái thanh toán nha!',
            ],
            // 31. Muốn hủy đơn khi quán đã nấu hoặc shipper đang giao
            [
                'id' => 'cancel_processing_or_shipping_order',
                'topic' => 'Quy định hủy đơn khi quán đang chuẩn bị hoặc tài xế đang giao',
                'roles' => ['customer'],
                'patterns' => [
                    'huy don.*(?:dang chuan bi|dang lam|dang nau|dang giao|shipper da nhan|tai xe dang di)' => 5,
                    '(?:quan dang (?:lam|chuan bi|nau)|(?:shipper|tai xe) dang (?:giao|di)).*(?:huy(?:\s+don)?\s+duoc|muon huy|huy sao)|huy don co mat phi' => 5,
                ],
                'facts' => 'Khách được hủy miễn phí ngay trên ứng dụng khi đơn còn ở trạng thái Chờ quán xác nhận (pending). Khi quán đã bắt đầu chế biến hoặc tài xế đang trên đường giao, tính năng tự hủy sẽ khóa để tránh lãng phí thực phẩm; nếu có lý do bất khả kháng, khách nhắn “Gửi phiếu hỗ trợ” kèm mã đơn để Admin kiểm tra.',
                'fallback' => 'Khi đơn còn ở bước “Chờ quán xác nhận” thì mình hủy trực tiếp hoàn toàn miễn phí ạ. Còn nếu quán đã bắt đầu chế biến hoặc tài xế đang giao rồi thì app không tự hủy được nữa; trường hợp bất khả kháng mình nhắn “Gửi phiếu hỗ trợ” kèm mã đơn để Admin hỗ trợ kiểm tra nhé!',
                'requiresTicketHint' => true,
            ],
            // 32. Giao lên chung cư / tòa nhà văn phòng / gửi lễ tân / tiền lẻ
            [
                'id' => 'apartment_office_delivery',
                'topic' => 'Giao hàng tại chung cư, tòa nhà văn phòng và tiền lẻ',
                'roles' => ['customer'],
                'patterns' => [
                    'chung cu|toa nha|van phong|gui le tan|gui bao ve|mang len tang|len phong' => 4,
                    'thoi tien le|to 500k|khong co tien le' => 4,
                ],
                'facts' => 'Việc giao lên tầng chung cư/văn phòng phụ thuộc quy định tòa nhà và phí gửi xe thực tế; khách nên ghi rõ sảnh/tòa ở phần địa chỉ và nhắn trước với tài xế qua Tin nhắn đơn hàng (kể cả khi cần gửi lễ tân hoặc dặn chuẩn bị tiền lẻ thối lại cho tờ mệnh giá lớn).',
                'fallback' => 'Mình ghi rõ tên tòa/sảnh trong Địa chỉ và nhắn trước cho tài xế ở mục Tin nhắn của đơn hàng nhé (như nhờ gửi lễ tân, hỏi quy định lên tầng hoặc dặn bác tài chuẩn bị tiền lẻ thối lại) để việc nhận món thuận tiện nhất ạ!',
            ],
            // 33. Đặt đồ ăn hộ người thân / bạn bè ở địa chỉ khác
            [
                'id' => 'order_for_others_gift',
                'topic' => 'Đặt đồ ăn hộ người thân hoặc bạn bè',
                'roles' => ['customer'],
                'patterns' => [
                    '\b(?:dat ho\b|dat giup nguoi than|dat cho ban be|dat tang\b|gui do an cho nguoi khac)' => 5,
                    '\b(?:dat.*dia chi khac cho|dat ho do an|dat cho me|dat cho nguoi yeu)\b' => 4,
                ],
                'facts' => 'Khách hoàn toàn có thể đặt món tặng hoặc đặt hộ người thân bằng cách thêm một địa chỉ mới tại Tài khoản > Địa chỉ giao hàng với đúng Tên người nhận, Số điện thoại người nhận và tọa độ điểm giao, rồi thanh toán trước qua PayOS để người nhận không phải trả tiền mặt.',
                'fallback' => 'Mình đặt hộ thoải mái luôn ạ! Mình chỉ cần vào Tài khoản > Địa chỉ giao hàng thêm địa chỉ của người nhận kèm đúng Tên & SĐT người nhận, rồi chọn thanh toán VietQR PayOS trước để người thân chỉ việc nhận món thôi nha 💙',
            ],
            // 34. Nhờ tài xế mua thêm đồ ngoài ứng dụng (tạp hóa, thuốc lá, thẻ cào)
            [
                'id' => 'extra_errand_outside_menu',
                'topic' => 'Nhờ tài xế mua thêm đồ ngoài đơn hàng',
                'roles' => ['customer'],
                'patterns' => [
                    'nho (?:shipper|tai xe) mua (?:them|dum|giup)|ghe tap hoa|mua them thuoc la|mua them nuoc da o ngoai' => 5,
                ],
                'facts' => 'Để đảm bảo an toàn thực phẩm, minh bạch chi phí và giao đúng giờ cho các đơn trên lộ trình, tài xế FoodHub chỉ nhận và giao đúng các món có trên hóa đơn ứng dụng, không nhận mua hộ hàng hóa bên ngoài.',
                'fallback' => 'Dạ để giữ đồ ăn nóng sốt, đúng giờ và minh bạch chi phí trên hệ thống, tài xế FoodHub chỉ giao đúng các món có trong đơn hàng đã đặt trên app chứ chưa nhận ghé mua thêm đồ bên ngoài ạ. Mình thông cảm giúp bác tài nha!',
            ],
            // 35. Trời mưa lớn / giờ cao điểm / lễ Tết phí ship và thời gian giao
            [
                'id' => 'weather_rain_peak_hour_fee',
                'topic' => 'Phí giao hàng và thời gian giao khi trời mưa hoặc giờ cao điểm',
                'roles' => ['customer'],
                'patterns' => [
                    '(?:troi mua|gio cao diem|le tet|ban dem).*(?:phi ship|tang gia|phu thu|phu phi|giao cham)' => 5,
                    'phu phi mua|phu thu ban dem' => 4,
                ],
                'facts' => 'Trên FoodHub, phí giao hàng được tính minh bạch theo khoảng cách thực tế (từ 0–3 km là 15.000đ, trên 3 km mỗi km tiếp theo cộng 10.000đ) và hiển thị rõ ràng trước khi khách xác nhận đặt hàng, không tự thu thêm phụ phí ẩn sau khi chốt đơn. Khi mưa lớn hoặc giờ cao điểm, thời gian chuẩn bị và di chuyển có thể lâu hơn đôi chút để đảm bảo an toàn.',
                'fallback' => 'Phí ship trên FoodHub luôn tính minh bạch theo số km (0–3 km là 15.000đ, mỗi km tiếp theo +10.000đ) và chốt rõ ngay trên màn hình xác nhận đơn, tuyệt đối không phát sinh phụ phí ẩn sau khi đặt ạ. Hôm nào mưa to hoặc giờ cao điểm bác tài đi chậm hơn chút để an toàn, mình thông cảm nhé!',
            ],
            // 36. Chọn size, topping, mức đường đá & tùy chọn món
            [
                'id' => 'dish_options_size_topping',
                'topic' => 'Chọn size, topping và tùy chọn món ăn',
                'roles' => ['customer'],
                'patterns' => [
                    'chon size|them topping|muc duong|muc da|tuy chon mon|chon kich co' => 4,
                ],
                'facts' => 'Khách chạm vào thẻ món để mở trang Chi tiết món ăn và chọn số lượng/tùy chọn, hoặc nhắn trực tiếp cho FoodHub AI (ví dụ: “Đặt 2 ly trà sữa size L thêm trân châu ít đường ít đá”) để AI tự động gắn đúng tùy chọn của quán và ghi chú bếp vào báo giá.',
                'fallback' => 'Mình có thể mở trang Chi tiết món ăn để chọn, hoặc nhắn thẳng cho FoodHub AI kiểu “Đặt 1 trà sữa size L ít đường ít đá” để em tự động gán đúng tùy chọn có sẵn của quán kèm ghi chú bếp vào đơn nháp cho mình nha!',
            ],
            // 37. Danh mục món ăn động trên Trang chủ & Tìm kiếm
            [
                'id' => 'home_dynamic_categories_search',
                'topic' => 'Lọc món theo danh mục động trên Trang chủ và Tìm kiếm',
                'roles' => ['customer'],
                'patterns' => [
                    'danh muc mon an|loc theo danh muc|xem tat ca danh muc|tim kiem quan o dau|thanh tim kiem' => 4,
                ],
                'facts' => 'Trên Trang chủ khách hàng có dải Danh mục món ăn động tự cập nhật từ toàn bộ nhà hàng đang mở (Món chính, Nước giải khát, Ăn vặt, Cơm tấm, Món Hàn, Hải sản, Món Nhật, Chè, Sinh tố...); bấm “Xem tất cả” sẽ mở bảng lưới toàn bộ nhóm món, hoặc gõ từ khóa vào thanh Tìm kiếm ở đầu Trang chủ.',
                'fallback' => 'Ngay trên Trang chủ có dải Danh mục món ăn động (Cơm tấm, Món Hàn, Hải sản, Món Nhật, Trà sữa, Chè...) — mình chạm vào nhóm nào là lọc ngay cả món ăn lẫn quán có món đó, hoặc bấm “Xem tất cả” / dùng thanh Tìm kiếm ở đầu trang nha!',
            ],
            // 38. Cá nhân hóa AI, lịch sử tìm kiếm & quyền riêng tư
            [
                'id' => 'ai_personalization_privacy',
                'topic' => 'Cá nhân hóa gợi ý AI, xóa lịch sử tìm kiếm và bảo mật',
                'roles' => ['customer', 'seller', 'driver'],
                'patterns' => [
                    'xoa lich su tim kiem|tat ca nhan hoa|xoa so thich ai|sao app biet minh thich|bao mat du lieu chat' => 5,
                    'ai nho khau vi|quen so thich cua minh di' => 4,
                ],
                'facts' => 'FoodHub ưu tiên gợi ý món dựa trên lịch sử tìm kiếm gần đây và khẩu vị được người dùng đồng ý lưu. Người dùng có thể xóa lịch sử tìm kiếm hoặc tắt/xóa bộ nhớ cá nhân hóa bất cứ lúc nào; các thông tin nhạy cảm như OTP, mật khẩu, SĐT, email trong hội thoại AI đều được tự động che ẩn.',
                'fallback' => 'FoodHub gợi ý món sát gu hơn nhờ lịch sử tìm kiếm và tùy chọn khẩu vị của riêng tài khoản mình ạ. Mình có thể xóa lịch sử tìm kiếm bất cứ lúc nào, và yên tâm là hệ thống luôn tự động ẩn các thông tin nhạy cảm (như SĐT, email, OTP) để bảo mật tuyệt đối nha!',
            ],
            // 39. Hỏi số tổng đài / hotline / gặp nhân viên CSKH
            [
                'id' => 'hotline_human_support_channel',
                'topic' => 'Kênh liên hệ nhân viên hỗ trợ chính thức của FoodHub',
                'roles' => ['customer', 'seller', 'driver'],
                'patterns' => [
                    'so tong dai|so hotline|hotline foodhub|email cskh|goi dien cho cskh|tong dai vien' => 5,
                ],
                'facts' => 'Để bảo vệ tài khoản và tránh các số điện thoại giả mạo bên ngoài, mọi yêu cầu hỗ trợ chính thức trên FoodHub đều thực hiện trực tiếp ngay trong ứng dụng qua mục Tin nhắn hỗ trợ hoặc nhắn “Gửi phiếu hỗ trợ” tại khung chat FoodHub AI để Admin tiếp nhận kèm đúng mã đơn.',
                'fallback' => 'Để tránh rủi ro giả mạo tổng đài bên ngoài, FoodHub tiếp nhận hỗ trợ chính thức ngay trong ứng dụng ạ! Mình chỉ cần mô tả vấn đề tại đây rồi nhắn “Gửi phiếu hỗ trợ” (hoặc mở mục Tin nhắn hỗ trợ) là Admin sẽ nhận được hồ sơ kèm mã đơn để phản hồi trực tiếp cho mình nhé.',
                'requiresTicketHint' => true,
            ],
            // 40. Xem thông báo đơn hàng & bật thông báo đẩy
            [
                'id' => 'notification_center_guide',
                'topic' => 'Xem thông báo đơn hàng trên ứng dụng',
                'roles' => ['customer', 'seller', 'driver'],
                'patterns' => [
                    'xem thong bao o dau|khong nhan duoc thong bao|bat thong bao don hang|chuong thong bao' => 4,
                ],
                'facts' => 'Trên thanh điều hướng dưới cùng của ứng dụng có mục Thông báo hiển thị toàn bộ cập nhật trạng thái đơn hàng và hệ thống; đồng thời hãy cấp quyền Thông báo (Notifications) cho ứng dụng FoodHub trong Cài đặt điện thoại để nhận thông báo đẩy tức thì.',
                'fallback' => 'Mình bấm vào tab Thông báo trên thanh menu dưới cùng để xem toàn bộ cập nhật đơn hàng nha, và nhớ bật quyền Thông báo cho app FoodHub trong cài đặt điện thoại để không bỏ lỡ tin mới ạ!',
            ],
            // 41. Nhà hàng: quy trình xử lý đơn mới -> chuẩn bị -> giao cho shipper
            [
                'id' => 'seller_order_workflow',
                'topic' => 'Quy trình nhà hàng xác nhận và xử lý đơn hàng',
                'roles' => ['seller'],
                'patterns' => [
                    'quy trinh nhan don|xac nhan don moi sao|chuyen trang thai don|bao shipper toi lay' => 5,
                ],
                'facts' => 'Khi có đơn mới ở tab Đơn hàng của Nhà hàng: 1) Chủ quán kiểm tra món và bấm Nhận đơn / Chuẩn bị để xác nhận chế biến; 2) Khi món sẵn sàng, chuyển sang trạng thái Chờ giao để tài xế đến nhận và giao cho khách.',
                'fallback' => 'Khi có đơn mới trong tab Đơn hàng, anh/chị kiểm tra chi tiết món rồi bấm xác nhận nhận đơn để bắt đầu chế biến, sau đó cập nhật trạng thái sẵn sàng giao để tài xế tới lấy món đi giao cho khách nhé!',
            ],
            // 42. Nhà hàng: sửa thông tin quán, ảnh bìa, vị trí ghim bản đồ
            [
                'id' => 'seller_store_profile_location',
                'topic' => 'Nhà hàng cập nhật ảnh bìa, địa chỉ và tọa độ bản đồ',
                'roles' => ['seller'],
                'patterns' => [
                    'doi anh bia quan|doi logo quan|sua dia chi quan|ghim vi tri quan|cap nhat thong tin cua hang' => 5,
                ],
                'facts' => 'Chủ quán mở tab Cửa hàng (hoặc Tài khoản > Thông tin nhà hàng) để tải lên ảnh bìa, logo, sửa mô tả, giờ mở/đóng cửa và chọn vị trí chính xác trên bản đồ MapLibre để hệ thống tính đúng số km phí ship tới khách.',
                'fallback' => 'Anh/chị vào mục Cửa hàng / Thông tin nhà hàng để đổi ảnh bìa, logo, giờ mở cửa và ghim đúng tọa độ quán trên bản đồ nhé — nhờ vậy khách sẽ thấy khoảng cách và phí ship chính xác nhất ạ!',
            ],
            // 43. Shipper: bật Online nhận đơn & quy trình giao hàng trên bản đồ
            [
                'id' => 'driver_online_accept_workflow',
                'topic' => 'Tài xế bật sẵn sàng nhận đơn và cập nhật giao hàng',
                'roles' => ['driver'],
                'patterns' => [
                    'bat.*(?:online|san sang|hoat dong)|cach nhan don|nhan don moi|bam hoan tat giao hang' => 5,
                ],
                'facts' => 'Trên Bảng điều khiển của Shipper, bật công tắc Trạng thái hoạt động (Sẵn sàng) để xem danh sách đơn khả dụng chưa có tài xế; bấm Nhận đơn để khóa chuyến, xem lộ trình lấy/giao trên bản đồ MapLibre và cập nhật trạng thái Đang giao -> Hoàn tất khi giao xong.',
                'fallback' => 'Bác tài bật nút Sẵn sàng hoạt động ngay trên Bảng điều khiển để xem các đơn mới đang chờ nhận nha! Khi bấm Nhận đơn, bản đồ lộ trình sẽ hiện đường tới quán và tới chỗ khách để bác tài cập nhật Đang giao -> Hoàn tất ạ.',
            ],
            // 44. Shipper: cách tính thu nhập phí giao vs tiền thu hộ COD / đơn PayOS
            [
                'id' => 'driver_earnings_cod_rule',
                'topic' => 'Cách tính thu nhập tài xế và phân biệt đơn COD với PayOS',
                'roles' => ['driver'],
                'patterns' => [
                    'thu nhap tinh sao|tien thu ho|don payos.*thu tien|doi soat phi ship' => 5,
                ],
                'facts' => 'Con số Thu nhập hiển thị trên màn hình Shipper là tổng Phí giao hàng của các đơn đã Hoàn tất (theo thời điểm hoàn tất), không gộp tiền món thu hộ. Khi giao đơn, bác tài nhìn kỹ nhãn thanh toán: đơn Tiền mặt (COD) mới thu tổng tiền trên đơn, còn đơn Đã thanh toán PayOS thì tuyệt đối không thu thêm tiền mặt của khách.',
                'fallback' => 'Thu nhập trên app của bác tài được tính bằng tổng Phí giao hàng của các chuyến đã hoàn tất nhé (không tính gộp tiền món thu hộ). Khi giao hàng bác tài nhớ kiểm tra nhãn thanh toán: đơn COD mới thu tiền mặt, còn đơn đã báo Đã thanh toán PayOS thì chỉ trao món cho khách thôi ạ!',
            ],
            // 45. Shipper: cập nhật loại xe / biển số / thông tin cá nhân
            [
                'id' => 'driver_vehicle_profile_update',
                'topic' => 'Tài xế cập nhật phương tiện và hồ sơ cá nhân',
                'roles' => ['driver'],
                'patterns' => [
                    'doi bien so xe|cap nhat phuong tien|sua loai xe|sua ho so shipper' => 5,
                ],
                'facts' => 'Tài xế vào tab Tài khoản > Chỉnh sửa hồ sơ để cập nhật tên phương tiện, loại xe, số điện thoại liên hệ và ảnh đại diện.',
                'fallback' => 'Bác tài mở tab Tài khoản rồi chọn Chỉnh sửa hồ sơ để cập nhật lại thông tin xe, số điện thoại hoặc ảnh đại diện nhé!',
            ],
        ];
    }
}
