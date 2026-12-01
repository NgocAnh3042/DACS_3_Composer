<?php
declare(strict_types=1);

/** Account facts and mutations stay on FoodHub; the language model never supplies an authorization scope. */
final class FoodHubSupport {
    private const STATUS=['pending_payment'=>'đang chờ thanh toán','pending'=>'đang chờ quán xác nhận','accepted'=>'đã được quán nhận','processing'=>'đang được quán chuẩn bị','shipping'=>'đang được giao','completed'=>'đã hoàn tất','cancelled'=>'đã hủy'];
    private const FROM=' FROM orders o JOIN stores s ON s.id=o.store_id JOIN merchants m ON m.id=s.merchant_id LEFT JOIN deliveries d ON d.order_id=o.id LEFT JOIN drivers dr ON dr.id=d.driver_id LEFT JOIN users ship ON ship.id=dr.user_id ';
    private static function query(PDO $db,string $sql,array $args=[]): PDOStatement {
        $q=$db->prepare($sql);$q->execute($args);return $q;
    }
    public static function scope(array $me): array {
        return match($me['role']) {
            'customer'=>['o.customer_id=?',[$me['id']]],'seller'=>['m.owner_user_id=?',[$me['id']]],
            'driver'=>['dr.user_id=?',[$me['id']]],'admin'=>['1=1',[]],
            default=>throw new MealAdvisorException(403,'Tài khoản chưa có quyền hỗ trợ.')
        };
    }
    private static function order(PDO $db,array $me,?string $id): ?array {
        [$where,$params]=self::scope($me);
        if ($id!==null) {$where.=' AND o.id=?';$params[]=$id;}
        return self::query($db,'SELECT o.id,o.status,o.total_amount,o.payment_method,o.payment_status,s.name,ship.name AS shipper'.self::FROM.' WHERE '.$where.' ORDER BY o.placed_at DESC,o.id DESC LIMIT 1',$params)->fetch(PDO::FETCH_ASSOC)?:null;
    }
    private static function normalize(string $text): string {
        return FoodHubKnowledgeBase::expandVietnamese($text);
    }
    public static function intent(string $text): ?string {
        $q=self::normalize($text);
        foreach ([
            'feedback'=>'^(?:danh gia(?:\s*:|\s+cau tra loi|\s+tro ly|\s+chua giai quyet|\s+huu ich)|gop y cau tra loi|phan hoi tro ly)',
            'submit'=>'^(?:ok\s+|oke\s+|u\s+|da\s+|nho\s+(?:shop|em|ban)\s+)?(?:gui|tao|lap|chuyen)\s+(?:giup\s+(?:minh|toi|em|anh|chi)\s+)?(?:phieu|yeu cau)\s+ho tro(?: #?\d+)?(?:\s+(?:di|nha|nhe|luon|giup minh|voi|a))*[.! ]*$',
            'confirmCancel'=>'^(?:ok\s+|oke\s+|u\s+|da\s+)?xac nhan huy (?:don )?#?\d+(?:\s+(?:di|nha|nhe|luon|a))*[.! ]*$',
            'keepOrder'=>'(?:dung|khong|thoi khong|khoi)\s+huy(?:\s+don)?|khong\s+huy(?:\s+don)?\s+nua|(?:van|cu)\s+(?:cho|doi|giu|tiep tuc)\s+(?:giao|don)',
            'cancel'=>'huy (?:don|giup|dum|ho minh|cho minh|di|luon)|bo don|(?:the|vay) huy',
            'report'=>'doanh thu|bao cao|thong ke|phan loai khieu nai|phan hoi chua giai quyet|tong phi giao|thu nhap',
            'incident'=>'(?:giao|nhan|bi) (?:sai|nham|thieu)|thieu mon|bi do|do het|do an (?:hong|nguoi|song|oi thiu)|nguoi ngat|bi song|oi thiu|co toc|di vat|khong dung ghi chu|(?:bao|trang thai)\s*da giao.*(?:chua nhan|khong thay|chua thay)|khieu nai|tranh chap|chiem quyen|nhan vien (?:that|ho tro)|gap admin|bao su co|tru tien.*(?:loi|hai lan|2 lan)|khong hai long|tien bi tru (?:2|hai) lan|mat tien|phat sinh tien|tieu tien 2 lan|thanh toan 2 lan',
            'refund'=>'hoan tien|hoan tra|tra lai tien|lay lai tien',
            'voucher'=>'voucher|ma (?:giam|khuyen)|khuyen mai|ma giam gia|co ma giam|dung ma',
            'history'=>'lich su (?:mua|dat|don)|nhung mon.*(?:tung|da) (?:mua|dat)|hay dat mon gi',
            'pay'=>'thanh toan|vi dien tu|tien mat|payos|chuyen khoan',
            'order'=>'(?<!thuc )(?<!hoa )don (?:tui|toi|minh|hang|cua|moi|gan|nay|do|dau|#?\d+)|(?<!thuc )(?<!hoa )don.*(?:dat|giao)|shipper|ship toi dau|chua (?:thay )?giao|doi.*(?:tieng|phut)|giao cham|giao hang.*lau|khi nao.*(?:giao|toi)|tai xe|dau roi|o dau roi|toi mo roi|sao.*lau|sao chua thay|bao lau nua|con cach bao lau|ship lau|bao gio.*(?:giao|toi)|don bao gio|lau du vay|kiem tra.*don vua dat|khong thay don dau',
            'fee'=>'(?:^(?:cho (?:minh|toi|em|anh|chi) hoi )?(?:phi (?:ship|giao hang|van chuyen)|tien ship)(?: hien tai| la| bao nhieu| the nao| vay| ban| shop| em| a| nhi)*[?!. ]*$)|(?:(?:cach\s+)?\d+(?:[.,]\d+)?\s*km.*(?:phi\s*(?:ship|giao)|tien\s*ship|tinh\s*ship))|(?:(?:sao|tai sao).*(?:phi\s*ship|tien\s*ship).*(?:cao|dat|\d+\s*k|\d+\.\d+))|(?:cach tinh\s+(?:phi\s*(?:ship|giao hang)|tien\s*ship))',
            'allergy'=>'di ung|phan ve',
            'identity'=>'ban la ai|nguoi that|nhan vien that|ban la bot|ban la robot|la ai hay nguoi|tro ly ao',
            'farewell'=>'^(?:tam biet.*|bye.*|bai bai.*|thoi khong can nua.*|thoi khoi.*|chuc shop.*|hen gap lai.*)[!. ?❤️😊]*$',
            'thanks'=>'^(?:(?:ok|oke|okê)\s*(?:nha|nhe)?\s*)?(?:shop de thuong.*|cam on.*|thanks.*|ok nhe|oke nha|oke|okê|do an ngon.*|mon ngon.*)[!. ?❤️🥰😊]*$',
            'role'=>'quan ly mon|cap nhat don|nhan don|huong dan giao|tro giup|ban giup duoc gi|lam gi duoc|co the giup gi|(?:^|\b)(?:xin chao|chao|hello|hi|hey|alo|shop oi|cho minh hoi chut|co ai o do khong)(?:\s+(?:shop|ban|em|foodhub|oi|nhe|nha|a))*[!. ?]*$'
        ] as $intent=>$pattern) if (preg_match('~'.$pattern.'~u',$q)) return $intent;
        return null;
    }
    /** Reuse open support inbox and its image messages. Serialize identical submissions per account. */
    private static function ticket(PDO $db,array $me,?array $order,string $summary): string {
        $db->beginTransaction();
        try {
            self::query($db,'SELECT id FROM users WHERE id=?'.($db->getAttribute(PDO::ATTR_DRIVER_NAME)==='sqlite'?'':' FOR UPDATE'),[$me['id']]);
            $id=self::query($db,"SELECT c.id FROM conversations c JOIN messages msg ON msg.conversation_id=c.id WHERE c.type='support' AND c.status='open' AND c.created_by=? AND (c.order_id=? OR (c.order_id IS NULL AND ? IS NULL)) AND msg.content=? ORDER BY c.id DESC LIMIT 1",[$me['id'],$order['id']??null,$order['id']??null,$summary])->fetchColumn();
            if (!$id) {
                self::query($db,"INSERT INTO conversations(order_id,type,created_by) VALUES(?,'support',?)",[$order['id']??null,$me['id']]);
                $id=$db->lastInsertId();
                self::query($db,"INSERT INTO conversation_participants(conversation_id,user_id) SELECT ?,id FROM users WHERE id=? OR (role='admin' AND status='active' AND deleted_at IS NULL)",[$id,$me['id']]);
                self::query($db,"INSERT INTO messages(conversation_id,sender_user_id,message_type,content) VALUES(?,?,'text',?)",[$id,$me['id'],$summary]);
            }
            $db->commit();return (string)$id;
        } catch(Throwable $err) {if($db->inTransaction())$db->rollBack();throw $err;}
    }
    public static function detectEmotion(string $text): string {
        $q=self::normalize($text);
        // angry: strong frustration / accusation
        if (preg_match('/(tuc|\bbuc\b|buc xuc|buc minh|dien tiet|lam an kieu gi|lam an chan|ai ma chiu noi|lua dao|te qua|kem coi|khong chiu noi|gay gat|vo ly|nuc cuoi|khong chap nhan|qua dang|kinh khung|chan ngan|uc che|gion mat|chan that)/u',$q)) return 'angry';
        // urgent: needs speed
        if (preg_match('/(gap lam|can gap|nhanh giup|nhanh len|khan cap|trong 15p|trong 10p|voi len|voi voi|voi qua|can ngay|luc nay luon|tranh thu|sap di lam|tre gio)/u',$q)) return 'urgent';
        // sad / disappointed
        if (preg_match('/(buon|hut hang|tiec qua|that vong|chan ghe)/u',$q)) return 'sad';
        // confused
        if (preg_match('/(boi roi|khong hieu|chua hieu|ua vay la sao|la sao vay|khong ro|chua ro|giai thich lai)/u',$q)) return 'confused';
        // frustrated: something went wrong or extreme impatience
        if (preg_match('/(sai roi|nham roi|do het|thieu roi|hong roi|chan qua|bi do|ma sao lai|da noi roi ma|sai mat roi|hu het|mat het|giao sai|giao nham|thieu mon|doi muon xiu|doi xiu|lau du vay|sao lau du|gi ky vay)/u',$q)) return 'frustrated';
        // anxious: worry, waiting, wondering if on time
        if (preg_match('/(lo qua|hoi hop|sap.*het gio|khong biet.*kip|dang cho.*hoai|cho mai|sao.*chua thay|chua thay giao|sao.*lau|khi nao.*toi|chac.*kip|lo la|doi.*lau|doi ca tieng|doi gan.*tieng|troi oi|oi troi)/u',$q)) return 'anxious';
        // satisfied / happy
        if (preg_match('/(cam on|ngon|tuyet|tot lam|thanks|ok nha|oke|hai long|de thuong|vui qua|thich qua)/u',$q)) return 'satisfied';
        return 'neutral';
    }
    private static function dispatch(?callable $humanize,string $userMessage,array $history,array $facts,string $fallback,array $summary=[],array $approvedPrefs=[]): string {
        if ($humanize===null) return $fallback;
        $mergedSummary=$summary;
        if (!empty($approvedPrefs['preferredPronoun']) && empty($mergedSummary['pronoun'])) {
            $mergedSummary['pronoun']=$approvedPrefs['preferredPronoun'];
        }
        $facts['pronounPreference']=$facts['pronounPreference']??ConversationContext::detectPronoun($userMessage,$history,$mergedSummary);
        $facts['preferBrief']=$facts['preferBrief']??ConversationContext::prefersBrief($userMessage);
        $facts['isContinuation']=$facts['isContinuation']??(!empty($history));
        $facts['discourse']=$facts['discourse']??ConversationContext::analyzeDiscourse($userMessage,$history,$mergedSummary);
        $facts['adaptiveStyle']=$facts['adaptiveStyle']??UserPersonalization::resolveStyle($userMessage,(string)($facts['emotion']??'neutral'),$approvedPrefs);
        if ($approvedPrefs) $facts['approvedPreferences']=$approvedPrefs;
        try {
            $result=$humanize($userMessage,$history,$facts,$fallback);
            return (is_string($result)&&trim($result)!=='')?trim($result):$fallback;
        } catch(Throwable) { return $fallback; }
    }
    public static function reply(PDO $db,array $me,array $input,float $fee,?callable $classify=null,?callable $humanize=null): ?string {
        [$scope,$args]=self::scope($me);
        $text=$input['message'];$q=self::normalize($text);$kind=self::intent($text);
        $emotion=self::detectEmotion($text);
        $history=$input['history'];$prev=end($history)?:[];
        $summary=is_array($input['summary']??null)?$input['summary']:[];
        $approvedPrefs=is_array($input['approvedPreferences']??null)?$input['approvedPreferences']:[];
        $prior=(string)($prev['answer']??'');
        $priorQ=(string)($prev['question']??'');
        $hasOrderContext=str_contains($prior,'Đơn #') || !empty($summary['orderId']) || self::intent($priorQ)==='order';
        if (!$kind && str_contains($prior,'Gửi phiếu hỗ trợ') && preg_match('/^(?:ok|oke|u|uh|vang|da)?\s*(?:gui di|gui luon|gui giup|tao phieu|lam phieu|chuyen nhan vien|nho gui)[.! nha nhe a]*$/u',$q)) $kind='submit';
        if (!$kind && str_contains($prior,'Gửi phiếu hỗ trợ') && preg_match('/^(da |minh |toi |tui |bi |anh |co |chua |thu |van |thieu |mon |u |dung )/',$q)) $kind='incident';
        if (!$kind && preg_match('/^(?:u|uh|vang|da|ok|oke)?\s*(?:dung roi|chinh xac|dung a|dung nha|phai roi)[.! ]*$/u',$q)) {
            if (str_contains($prior,'Xác nhận hủy đơn')) $kind='cancel';
            elseif (str_contains($prior,'Gửi phiếu hỗ trợ')) $kind='incident';
            elseif ($hasOrderContext || str_contains($prior,'đơn vừa đặt')) $kind='order';
        }
        if (!$kind && $hasOrderContext && preg_match('/(?:^(?:vay |gio |the |con |ua |sao )?(?:sao roi|toi dau roi|bao lau nua|con bao lau|ai giao|no sao roi|cai vua nay|neu lau qua thi sao)[?.! ]*$|dung im mot cho|chua nhuc nhich|chay nguoc duong)/u',$q)) $kind='order';
        if (!$kind && $prev && (self::intent($priorQ)==='allergy' || str_contains($prior,'nguy cơ tiếp xúc chéo')) && !preg_match('/doi chu de|xem menu|thuc don|khau phan/',$q)) $kind='allergy';

        // Contextual FAQ / Policy retrieval (high-confidence match overrides generic voucher/order/clarify fallbacks)
        $hasExplicitOrderId=(bool)preg_match('/(?:#|\bdon(?:\s+hang)?\s+)\d+\b/',$q);
        $kb=FoodHubKnowledgeBase::retrieve($text,$me['role'],$history);
        if ($kb!==null && (
            $kind===null
            || ($kind==='voucher' && in_array($kb['id'],['voucher_troubleshoot','ai_smart_upsell_voucher','freeship_promo'],true))
            || ($kind==='pay' && !$hasExplicitOrderId && in_array($kb['id'],['unsupported_ewallets_cards','payos_qr_expired_or_change_method','payment_history_receipt','payos_pending_sync','driver_earnings_cod_rule'],true))
            || ($kind==='cancel' && !$hasExplicitOrderId && $kb['id']==='cancel_processing_or_shipping_order')
            || ($kind==='history' && in_array($kb['id'],['ai_personalization_privacy','payment_history_receipt'],true))
            || ($kind==='fee' && $kb['id']==='weather_rain_peak_hour_fee')
            || ($kind==='report' && in_array($kb['id'],['seller_revenue_and_categories','driver_earnings_cod_rule'],true) && preg_match('/\b(lam sao|cach|tinh sao|huong dan|o dau|nut nao|xem chi tiet bieu do|thu ho|payos)\b/',$q))
            || ($kind==='order' && !$hasExplicitOrderId && in_array($kb['id'],['contact_shipper_store','delivered_not_received','delivery_time_tracking','order_cancelled_by_store','change_address_phone','change_or_modify_items','apartment_office_delivery','order_for_others_gift','extra_errand_outside_menu','ai_scheduled_delivery','ai_reorder_past_order','driver_store_issue','driver_customer_unreachable','driver_vehicle_breakdown_or_incident','driver_online_accept_workflow','driver_earnings_cod_rule','seller_menu_operations','seller_order_workflow'],true))
            || ($kind==='role' && $kb['score']>=4)
        )) {
            $kbFacts=['intent'=>'faq','knowledgeId'=>$kb['id'],'knowledgeTopic'=>$kb['topic'],'verifiedKnowledge'=>$kb['facts'],'emotion'=>$emotion];
            if ($kb['requiresTicketHint']) $kbFacts['actionRequired']='Gửi phiếu hỗ trợ';
            return self::dispatch($humanize,$text,$history,$kbFacts,$kb['fallback'],$summary,$approvedPrefs);
        }

        // Friendly out-of-scope & gibberish detection across all roles
        if (!$kind) {
            $oos=FoodHubKnowledgeBase::detectOutOfScope($text,$me['role'],$history);
            if ($oos!==null) {
                $pronoun=ConversationContext::detectPronoun($text,$history,$summary);
                $oosFallback=FoodHubKnowledgeBase::friendlyOutOfScopeReply($me['role'],$pronoun,$oos['reason']);
                return self::dispatch($humanize,$text,$history,['intent'=>'out_of_scope','outOfScopeReason'=>$oos['reason'],'role'=>$me['role'],'emotion'=>$emotion],$oosFallback,$summary,$approvedPrefs);
            }
        }

        // Vietnamese meal/weather/mood cues ("trời mưa lạnh ăn gì?", "cuối tháng hết tiền ăn gì rẻ no?") -> route to TiDB MealAdvisor
        if (!$kind && $me['role']==='customer' && FoodHubKnowledgeBase::isMealMoodContext($text)) {
            return null;
        }

        if (!$kind && $classify && ($me['role']!=='customer' || !$prev || !($prev['dishIds']??[]) || preg_match('/\b(tien|ship|giao|don|doi|loi|buc|hu|hong|su co|tai khoan)\b/',$q)) && !preg_match('/\b(mon|menu|thuc don|an|mi|mien|chao|com|bun|pho|quan|cay|re nhat|goi y|combo|set|suat|khau phan|bua|giai khat|nuoc|uong|tra sua|ca phe|banh|an vat|trang mieng|chay|nuong|pizza|burger|xoi|hai san|oc|sushi|ramen|udon|tokbokki|kimbap|sinh to|che)\b/',$q)) {
            $kind=$classify($text,$priorQ);
        }
        if ($kind==='out_of_scope') {
            $pronoun=ConversationContext::detectPronoun($text,$history,$summary);
            $oosFallback=FoodHubKnowledgeBase::friendlyOutOfScopeReply($me['role'],$pronoun,'general');
            return self::dispatch($humanize,$text,$history,['intent'=>'out_of_scope','outOfScopeReason'=>'classified_out_of_scope','role'=>$me['role'],'emotion'=>$emotion],$oosFallback,$summary,$approvedPrefs);
        }
        if ($kind==='faq' && $kb!==null) {
            $kbFacts=['intent'=>'faq','knowledgeId'=>$kb['id'],'knowledgeTopic'=>$kb['topic'],'verifiedKnowledge'=>$kb['facts'],'emotion'=>$emotion];
            if ($kb['requiresTicketHint']) $kbFacts['actionRequired']='Gửi phiếu hỗ trợ';
            return self::dispatch($humanize,$text,$history,$kbFacts,$kb['fallback'],$summary,$approvedPrefs);
        }
        if (!$kind || $kind==='meal') return $me['role']==='customer'?null:self::dispatch($humanize,$text,$history,['intent'=>'role','role'=>$me['role'],'emotion'=>$emotion],self::guide($me['role']),$summary,$approvedPrefs);
        if ($kind==='clarify') return self::dispatch($humanize,$text,$history,['intent'=>'clarify','emotion'=>$emotion],'Mình cho em biết thêm một chút nhé. Mình đang hỏi về đơn vừa đặt, tìm món hay gặp sự cố khi dùng FoodHub ạ?',$summary,$approvedPrefs);
        $id=null;
        if (preg_match('/(?:#|\bdon\s+)(\d+)\b/',$q,$m)) $id=$m[1];
        elseif (!preg_match('/moi nhat|gan nhat|hoi nay/',$q)) {
            foreach(array_reverse($history) as $turn) if(preg_match('/Đơn #(\d+)\b/u',$turn['answer']??'',$m)) {$id=$m[1];break;}
            if ($id===null && !empty($summary['orderId'])) $id=(string)$summary['orderId'];
        }
        if ($kind==='identity') return self::dispatch($humanize,$text,$history,['intent'=>'identity','isAiAssistant'=>true,'emotion'=>$emotion],'Dạ em là FoodHub AI, trợ lý ảo của ứng dụng FoodHub ạ. Mình cần em hỗ trợ xem đơn hàng, tìm món hay giải đáp vấn đề gì nha?',$summary,$approvedPrefs);
        if ($kind==='keepOrder') {
            $orderRef = $id !== null ? (' #' . $id) : '';
            $msg = "Dạ em giữ nguyên đơn{$orderRef}, không hủy và vẫn tiếp tục xử lý giao như bình thường ạ. Khi nào cần kiểm tra tiến độ mình cứ nhắn em nhé!";
            return self::dispatch($humanize,$text,$history,['intent'=>'keep_order','orderId'=>$id,'actionTaken'=>'kept_active','emotion'=>$emotion],$msg,$summary,$approvedPrefs);
        }
        if ($kind==='farewell') return self::dispatch($humanize,$text,$history,['intent'=>'farewell','emotion'=>$emotion],'Dạ tạm biệt mình nha! Chúc mình có bữa ăn thật ngon miệng, khi nào cần hỗ trợ cứ nhắn em nhé 💙',$summary,$approvedPrefs);
        if ($kind==='thanks') return self::dispatch($humanize,$text,$history,['intent'=>'thanks','emotion'=>$emotion],'Dạ cảm ơn mình nhiều nha! Khi cần xem đơn hoặc tìm món, cứ nhắn em nhé.',$summary,$approvedPrefs);
        if ($kind==='role') return self::dispatch($humanize,$text,$history,['intent'=>'role','role'=>$me['role'],'emotion'=>$emotion],self::guide($me['role']),$summary,$approvedPrefs);
        if ($kind==='fee') {
            $calcPrefix='';
            $exactFacts=[];
            if (preg_match('/(\d+(?:[.,]\d+)?)\s*km\b/',$q,$dm)) {
                $km=(float)str_replace(',','.',$dm[1]);
                if ($km>0 && $km<=100) {
                    $calcFee=$km<=3.0?$fee:($fee+ceil($km-3.0)*10000.0);
                    $calcPrefix='Với quãng đường '.$dm[1].' km thì phí giao hàng là '.MenuKnowledge::money($calcFee).'. ';
                    $exactFacts=['distanceKm'=>$km,'calculatedFee'=>$calcFee,'calculatedFeeFormatted'=>MenuKnowledge::money($calcFee)];
                }
            }
            $msg=$calcPrefix.'Phí giao hàng từ 1–3 km là '.MenuKnowledge::money($fee).', trên 3 km cứ thêm mỗi 1 km cộng thêm 10.000đ (ví dụ 4 km là 25.000đ). Tổng sau voucher hiển thị ở màn hình xác nhận đơn.';
            return self::dispatch($humanize,$text,$history,array_merge(['intent'=>'fee','baseDeliveryFee'=>$fee,'baseFeeFormatted'=>MenuKnowledge::money($fee),'rule'=>'0-3km: 15.000đ, trên 3km: +10.000đ mỗi 1km tiếp theo (ví dụ 4km = 25.000đ)','emotion'=>$emotion],$exactFacts),$msg,$summary,$approvedPrefs);
        }
        if ($kind==='allergy') {
            $refs=$prev['dishIds']??[];
            $facts=[];
            foreach (MenuKnowledge::candidates($db,(float)($input['budget']??10000000),false,$text,$refs) as $dish) {
                $name=self::normalize($dish['name']);
                if (!str_contains($q,$name) && !(count($refs)===1 && (string)$dish['id']===(string)$refs[0])) continue;
                $facts[]=$dish['name'].' ('.$dish['restaurant_name'].'): '.(trim((string)$dish['description'])?:'quán chưa ghi thành phần').'.';
                if (count($facts)===2) break;
            }
            $msg=($facts?'Theo mô tả của quán: '.implode(' ',$facts):'Bạn gửi tên món và nguyên liệu cần tránh để mình đối chiếu mô tả của quán nhé.').' Quán có thể chưa ghi đủ thành phần hoặc nguy cơ tiếp xúc chéo. Hãy xác nhận với quán trước khi đặt.';
            return self::dispatch($humanize,$text,$history,['intent'=>'allergy','descriptions'=>$facts,'safeNotice'=>'Quán có thể chưa ghi đủ thành phần hoặc nguy cơ tiếp xúc chéo. Hãy xác nhận với quán trước khi đặt.','emotion'=>$emotion],$msg);
        }
        if ($kind==='voucher') {
            $v=self::query($db,"SELECT code,min_order_amount FROM vouchers WHERE is_active=1 AND store_id IS NULL AND (starts_at IS NULL OR starts_at<=NOW()) AND (ends_at IS NULL OR ends_at>=NOW()) AND (usage_limit IS NULL OR used_count<usage_limit) ORDER BY ends_at LIMIT 4")->fetchAll();
            $msg='Bạn chọn voucher ở bước xác nhận đơn. '.($v?'Mã áp dụng chung hiện có: '.implode(', ',array_map(static fn($r)=>$r['code'].' (đơn từ '.MenuKnowledge::money((float)$r['min_order_amount']).')',$v)).'.':'Hiện chưa thấy mã dùng chung còn lượt. Mã riêng của quán phụ thuộc giỏ hàng.');
            return self::dispatch($humanize,$text,$history,['intent'=>'voucher','vouchers'=>$v,'emotion'=>$emotion],$msg);
        }
        if ($kind==='feedback') {
            $summary="[Phản hồi AI · chờ nhân viên duyệt]\n".$text."\nCâu hỏi trước: ".($prev['question']??'')."\nTrả lời trước: ".$prior;
            $ticket=self::ticket($db,$me,null,$summary);
            $msg="Đã ghi nhận góp ý #$ticket để nhân viên xem lại câu trả lời.";
            return self::dispatch($humanize,$text,$history,['intent'=>'feedback','ticketId'=>$ticket,'emotion'=>$emotion],$msg);
        }
        if ($kind==='history') {
            $rows=self::query($db,'SELECT o.id,s.name,i.dish_name,i.quantity'.self::FROM.' JOIN order_items i ON i.order_id=o.id WHERE '.$scope." AND o.status='completed' ORDER BY o.placed_at DESC,o.id DESC,i.id LIMIT 8",$args)->fetchAll();
            $msg=$rows?'Những món trong các đơn đã hoàn tất gần đây: '.implode('; ',array_map(static fn($r)=>$r['dish_name'].' ×'.$r['quantity'].' tại '.$r['name'].' (#'.$r['id'].')',$rows)).'.':'Mình chưa thấy đơn đã hoàn tất trong lịch sử này.';
            return self::dispatch($humanize,$text,$history,['intent'=>'history','items'=>$rows,'emotion'=>$emotion],$msg);
        }
        if ($kind==='report') {
            if ($me['role']==='customer') return self::dispatch($humanize,$text,$history,['intent'=>'report','role'=>'customer','emotion'=>$emotion],'Bạn có thể xem lịch sử mua của mình. Báo cáo vận hành dành cho tài khoản quản lý.');
            if ($me['role']==='admin' && preg_match('/khieu nai|phan hoi|phieu/',$q)) {
                $rows=self::query($db,"SELECT msg.content FROM conversations c JOIN (SELECT conversation_id,MIN(id) AS first_id FROM messages GROUP BY conversation_id) initial_msg ON initial_msg.conversation_id=c.id JOIN messages msg ON msg.id=initial_msg.first_id WHERE c.type='support' AND c.status='open' AND (msg.content LIKE '[FoodHub · %' OR msg.content LIKE '[Phản hồi AI · %') ORDER BY c.id DESC LIMIT 100")->fetchAll(PDO::FETCH_COLUMN);
                $counts=[];
                foreach ($rows as $content) {
                    $category=strtok($content,"\n");
                    if (str_contains($category,'Phản hồi AI')) $category=str_contains(self::normalize(strtok("\n")?:''),'chua giai quyet')?'Phản hồi chưa giải quyết':'Góp ý chờ duyệt';
                    $category=trim(str_replace('FoodHub · ','',$category),'[]');
                    $counts[$category]=($counts[$category]??0)+1;
                }
                if (!$counts) return self::dispatch($humanize,$text,$history,['intent'=>'report','role'=>'admin','counts'=>[],'emotion'=>$emotion],'Hiện chưa có phiếu mở do trợ lý chuyển.');
                arsort($counts);
                $items=[];foreach ($counts as $category=>$count) $items[]=$category.' ('.$count.')';
                $msg='Trong tối đa 100 phiếu mở gần nhất từ trợ lý: '.implode(', ',$items).'. Mở Tin nhắn để đối chiếu câu hỏi với kết quả xử lý trước khi cập nhật hướng dẫn cho trợ lý.';
                return self::dispatch($humanize,$text,$history,['intent'=>'report','role'=>'admin','counts'=>$counts,'emotion'=>$emotion],$msg);
            }
            $r=self::query($db,'SELECT COUNT(*) AS n,COALESCE(SUM('.($me['role']==='driver'?'o.delivery_fee':'o.total_amount').'),0) AS total'.self::FROM.' WHERE '.$scope." AND o.status='completed'",$args)->fetch();
            $msg='Trong phạm vi tài khoản của bạn có '.$r['n'].' đơn hoàn tất. '.($me['role']==='driver'?'Tổng phí giao':'Tổng giá trị đơn gồm phí giao').' là '.MenuKnowledge::money((float)$r['total']).'.';
            return self::dispatch($humanize,$text,$history,['intent'=>'report','role'=>$me['role'],'orderCount'=>$r['n'],'totalAmount'=>(float)$r['total'],'emotion'=>$emotion],$msg);
        }
        $accountIncident=(bool)preg_match('/chiem quyen|tai khoan/',self::normalize($text.' '.($prev['question']??'')));
        if ($accountIncident && in_array($kind,['incident','submit'],true)) $id=null;
        $general=$accountIncident || ($me['role']!=='customer' && $id===null);
        $o=$general?null:self::order($db,$me,$id);
        if ($id!==null && !$o) return self::dispatch($humanize,$text,$history,['intent'=>'order_not_found','orderId'=>$id,'emotion'=>$emotion],'Mình không tìm thấy đơn đó trong phạm vi tài khoản này. Bạn kiểm tra lại mã đơn giúp mình nhé.');
        $label=$o?'Đơn #'.$o['id'].' tại '.$o['name']: 'Tài khoản của bạn';
        if ($kind==='submit') {
            if (!str_contains($prior,'Gửi phiếu hỗ trợ')) return self::dispatch($humanize,$text,$history,['intent'=>'submit','stage'=>'prompt','emotion'=>$emotion],'Bạn mô tả sự cố và cho mình biết đơn liên quan trước nhé.',$summary,$approvedPrefs);
            $lines=[];foreach($history as $turn) $lines[]=ConversationContext::sanitize(mb_substr((string)$turn['question'],0,350));
            $details=self::normalize(implode(' ',$lines));
            $category=match(true) {
                str_contains($details,'thieu')=>'Thiếu món',preg_match('/nham|sai mon/',$details)===1=>'Sai món',
                str_contains($details,'bi do')=>'Đổ món',preg_match('/nguoi|bi song|oi thiu|co toc|di vat/',$details)===1=>'Chất lượng món',
                preg_match('/da giao.*chua nhan/',$details)===1=>'Chưa nhận được hàng',
                preg_match('/thanh toan|tru tien|hoan tien/',$details)===1=>'Đối soát',
                str_contains($details,'tai khoan')=>'Tài khoản',default=>'Sự cố cần kiểm tra'
            };
            $ticketSummary="[FoodHub · $category]\n".$label."\nKhách mô tả: ".implode("\n",$lines)."\nHành động chờ xử lý: Admin kiểm tra và phản hồi qua Tin nhắn.";
            $ticket=self::ticket($db,$me,$o,$ticketSummary);
            $msg="Đã chuyển phiếu #$ticket vào hộp thư hỗ trợ của Admin. Bạn có thể bổ sung ảnh và theo dõi phản hồi trong Tin nhắn.";
            return self::dispatch($humanize,$text,$history,['intent'=>'submit','handoffCreated'=>true,'ticketId'=>$ticket,'category'=>$category,'label'=>$label,'orderId'=>$o['id']??null,'emotion'=>$emotion],$msg,$summary,$approvedPrefs);
        }
        if ($kind==='incident') {
            $detail=match(true) {
                $accountIncident=>'Bạn còn đăng nhập được tài khoản không? Đừng gửi mật khẩu hay mã xác thực trong chat.',
                (bool)preg_match('/da giao.*(?:chua nhan|khong thay|chua thay)/',$q)=>'Bạn kiểm tra lại khu vực cổng/lễ tân và tin nhắn từ tài xế xem có gửi nhầm chỗ chưa nhé. Nếu vẫn chưa nhận được, gửi phiếu ngay để Admin đối soát với tài xế.',
                (bool)preg_match('/nguoi|bi song|oi thiu|co toc|di vat|khong dung ghi chu/',$q)=>'Bạn chụp lại ảnh món ăn gặp vấn đề giúp mình nhé, sau khi mở phiếu có thể gửi ảnh trực tiếp trong mục Tin nhắn để Admin xử lý cùng quán.',
                (bool)preg_match('/tru tien|thanh toan|hoan tien/',$q)=>'Bạn cho mình biết số tiền và khoảng giờ giao dịch để nhân viên đối soát nhé.',
                str_contains($q,'thieu')=>'Bạn cho mình biết tên món và số phần còn thiếu nhé.',
                (bool)preg_match('/sai|nham/',$q)=>'Bạn đặt món gì và thực tế nhận được món nào?',
                (bool)preg_match('/bi do|do het/',$q)=>'Phần nào bị đổ vậy bạn? Nếu còn ảnh lúc nhận, bạn có thể gửi trong Tin nhắn sau khi mở phiếu.',
                default=>'Bạn cho mình biết chi tiết sự cố và cách bạn đã thử xử lý nhé.'
            };
            $msg=str_contains($prior,'Gửi phiếu hỗ trợ') ? $label.'. Mình đã ghi thêm thông tin bạn vừa cung cấp. Nhắn “Gửi phiếu hỗ trợ” để chuyển nội dung cho nhân viên.' : 'Mình rất tiếc vì bạn gặp sự cố. '.$label.'. '.$detail.' Nhắn “Gửi phiếu hỗ trợ” để chuyển nội dung cho nhân viên.';
            return self::dispatch($humanize,$text,$history,['intent'=>'incident','label'=>$label,'order'=>$o,'promptDetail'=>$detail,'actionRequired'=>'Gửi phiếu hỗ trợ','emotion'=>$emotion],$msg,$summary,$approvedPrefs);
        }
        if ($kind==='pay' && !preg_match('/loi|that bai|tru tien|don |chua nhan/',$q)) {
            $msg='FoodHub hỗ trợ tiền mặt khi nhận hàng và thanh toán trực tuyến qua PayOS. Chọn phương thức tại bước xác nhận đơn; với PayOS, mở liên kết hoặc quét QR và chờ hệ thống xác nhận.';
            return self::dispatch($humanize,$text,$history,['intent'=>'pay','methods'=>['cash','payos'],'emotion'=>$emotion],$msg);
        }
        if (!$o && $general) return self::dispatch($humanize,$text,$history,['intent'=>'missing_order_id','emotion'=>$emotion],'Bạn gửi mã đơn, ví dụ “đơn #123”, để mình kiểm tra đúng giao dịch nhé.');
        if (!$o) return self::dispatch($humanize,$text,$history,['intent'=>'order_not_found','actionRequired'=>'Gửi phiếu hỗ trợ','emotion'=>$emotion],'Mình chưa thấy đơn nào thuộc phạm vi tài khoản này. Nếu bạn đã bị trừ tiền, nhắn “Gửi phiếu hỗ trợ” để nhân viên đối soát.');
        if ($kind==='refund'||$kind==='pay') {
            $payment=self::query($db,'SELECT status FROM payments WHERE order_id=? ORDER BY id DESC LIMIT 1',[$o['id']])->fetchColumn();
            if ($payment==='refunded') {
                $msg="$label: giao dịch đã được hệ thống ghi nhận hoàn tiền.";
                return self::dispatch($humanize,$text,$history,['intent'=>'refund','label'=>$label,'orderId'=>$o['id'],'paymentStatus'=>'refunded','emotion'=>$emotion],$msg);
            }
            if ($kind==='pay' && $payment==='paid') {
                $msg="$label đã được xác nhận thanh toán.";
                return self::dispatch($humanize,$text,$history,['intent'=>'pay','label'=>$label,'orderId'=>$o['id'],'paymentStatus'=>'paid','emotion'=>$emotion],$msg);
            }
            $msg="$label. ".($kind==='refund'?'Mình chưa thấy giao dịch được xác nhận hoàn tiền.':'Hệ thống chưa xác nhận giao dịch thành công. Nếu đã bị trừ tiền, bạn đừng thanh toán lần nữa.').' Nhắn “Gửi phiếu hỗ trợ” để nhân viên kiểm tra.';
            return self::dispatch($humanize,$text,$history,['intent'=>$kind,'label'=>$label,'orderId'=>$o['id'],'paymentStatus'=>$payment?:'pending','actionRequired'=>'Gửi phiếu hỗ trợ','emotion'=>$emotion],$msg);
        }
        if ($kind==='cancel'||$kind==='confirmCancel') {
            if ($me['role']!=='customer') return self::dispatch($humanize,$text,$history,['intent'=>'cancel','role'=>$me['role'],'emotion'=>$emotion],"$label. Bạn mở chi tiết đơn trong màn hình công việc để xem thao tác được phép.");
            if ($o['status']==='cancelled') return self::dispatch($humanize,$text,$history,['intent'=>'cancel','isCancelled'=>true,'orderId'=>$o['id'],'emotion'=>$emotion],"$label đã hủy.");
            if ($o['status']!=='pending'||$o['payment_method']!=='cash') {
                $msg="$label. Với trạng thái hoặc phương thức thanh toán này, mình cần nhân viên kiểm tra trước khi hủy. Nhắn “Gửi phiếu hỗ trợ” nếu bạn muốn tiếp tục.";
                return self::dispatch($humanize,$text,$history,['intent'=>'cancel','orderId'=>$o['id'],'actionRequired'=>'Gửi phiếu hỗ trợ','emotion'=>$emotion],$msg);
            }
            $confirm='Xác nhận hủy đơn #'.$o['id'];
            if ($kind!=='confirmCancel'||!str_contains($prior,$confirm)) {
                $msg="$label đang chờ quán xác nhận. Nếu muốn hủy, nhắn “{$confirm}”.";
                return self::dispatch($humanize,$text,$history,['intent'=>'cancel','orderId'=>$o['id'],'actionRequired'=>$confirm,'emotion'=>$emotion],$msg);
            }
            $db->beginTransaction();
            try {
                $changed=self::query($db,"UPDATE orders SET status='cancelled',cancelled_at=NOW(),cancel_reason='Khách xác nhận qua trợ lý' WHERE id=? AND customer_id=? AND status='pending' AND payment_method='cash'",[$o['id'],$me['id']])->rowCount();
                if (!$changed) {$db->rollBack();return self::dispatch($humanize,$text,$history,['intent'=>'cancel','error'=>'status_changed','emotion'=>$emotion],'Đơn vừa thay đổi trạng thái. Bạn kiểm tra lại trước khi hủy nhé.');}
                self::query($db,"UPDATE deliveries SET status='cancelled' WHERE order_id=?",[$o['id']]);
                self::query($db,"INSERT INTO order_status_logs(order_id,status,actor_user_id,note) VALUES(?,'cancelled',?,'Khách xác nhận qua trợ lý')",[$o['id'],$me['id']]);
                $db->commit();
            } catch(Throwable $err) {if($db->inTransaction())$db->rollBack();throw $err;}
            return self::dispatch($humanize,$text,$history,['intent'=>'confirmCancel','isCancelled'=>true,'orderId'=>$o['id'],'emotion'=>$emotion],"$label đã được hủy.");
        }
        $delay=preg_match('/doi|lau|cham|gap|chua thay|kieu gi/',$q)?'Mình hiểu bạn đang sốt ruột. ':'';
        $fallback=$delay.$label.' '.(self::STATUS[$o['status']]??'đang được kiểm tra').'. '.($o['shipper']?'Shipper phụ trách: '.$o['shipper'].'. ':'').(in_array($o['status'],['completed','cancelled'],true)?'':'Hiện chưa có giờ giao dự kiến chính xác.');
        return self::dispatch($humanize,$text,$history,['intent'=>'order','label'=>$label,'order'=>['id'=>$o['id'],'storeName'=>$o['name'],'statusText'=>self::STATUS[$o['status']]??'đang được kiểm tra','shipperName'=>$o['shipper']??null,'hasEstimatedTime'=>in_array($o['status'],['completed','cancelled'],true)],'hasEstimatedTime'=>in_array($o['status'],['completed','cancelled'],true),'delayDetected'=>(bool)$delay,'emotion'=>$emotion],$fallback);
    }
    private static function guide(string $role): string {
        return match ($role) {
            'seller'=>'Bạn mở Thực đơn để quản lý món và mục Đơn hàng để cập nhật tiến độ. Mình có thể tra đơn của quán hoặc tổng giá trị đơn hoàn tất.',
            'driver'=>'Bạn mở danh sách đơn có thể nhận để chọn chuyến. Mình có thể tra đơn được giao cho bạn, tổng phí giao hoặc giúp báo sự cố.',
            'admin'=>'Mình có thể tổng hợp đơn hoàn tất, thống kê phiếu hỗ trợ đang mở và tra cứu đơn theo mã.',
            default=>'Mình có thể giúp bạn tìm món, xem đơn vừa đặt, kiểm tra thanh toán hoặc gửi sự cố cho nhân viên.'
        };
    }
}
