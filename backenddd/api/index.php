<?php
declare(strict_types=1);

$foodhubRequestStartedAt = hrtime(true);
header('Content-Type: application/json; charset=utf-8');
header('Access-Control-Allow-Origin: *');
header('Access-Control-Allow-Headers: Authorization, Content-Type');
header('Access-Control-Allow-Methods: GET, POST, PUT, PATCH, DELETE, OPTIONS');
if ($_SERVER['REQUEST_METHOD'] === 'OPTIONS') { error_log(sprintf('[FoodHub request] method=OPTIONS route=/preflight duration_ms=%.2f sql_queries=0',(hrtime(true)-$foodhubRequestStartedAt)/1_000_000));http_response_code(204);exit; }
if (extension_loaded('zlib') && !ini_get('zlib.output_compression') && stripos((string)($_SERVER['HTTP_ACCEPT_ENCODING'] ?? ''), 'gzip') !== false) {
    @ob_start('ob_gzhandler');
}

function out(int $status, array $body): never {
    $resource = (string)($GLOBALS['foodhub_resource'] ?? '');
    if ($status === 200 && ($_SERVER['REQUEST_METHOD'] ?? '') === 'GET' && in_array($resource, ['categories','stores','dishes'], true)) {
        $encoded = json_encode($body, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES);
        if (is_string($encoded)) {
            $etag = '"'.hash('sha256', $encoded).'"';
            header('Cache-Control: private, max-age=60, stale-while-revalidate=120');
            header('ETag: '.$etag);
            header('Vary: Accept-Encoding');
            $provided = trim((string)($_SERVER['HTTP_IF_NONE_MATCH'] ?? ''));
            if ($provided === '*' || in_array($etag, array_map('trim', explode(',', $provided)), true)) {
                if(ob_get_level()>0)ob_end_clean();
                http_response_code(304);
                exit;
            }
            echo $encoded;
            http_response_code($status);
            exit;
        }
    }
    http_response_code($status);
    echo json_encode($body, JSON_UNESCAPED_UNICODE | JSON_UNESCAPED_SLASHES);
    exit;
}
function body(): array {
    $json = json_decode((string)file_get_contents('php://input'), true);
    if (!is_array($json)) out(400, ['error'=>'JSON không hợp lệ']);
    return $json;
}
function bearer(): string {
    $headers = function_exists('getallheaders') ? getallheaders() : [];
    $header = $_SERVER['HTTP_AUTHORIZATION'] ?? ($_SERVER['REDIRECT_HTTP_AUTHORIZATION'] ?? '');
    if ($header === '') {
        foreach ($headers as $name => $value) {
            if (strcasecmp((string)$name, 'Authorization') === 0) { $header = (string)$value; break; }
        }
    }
    if (!preg_match('/^Bearer\s+(.+)$/i', $header, $m)) out(401,['error'=>'Thiếu Firebase ID token']);
    return trim($m[1]);
}
function b64url(string $value): string {
    $raw=base64_decode(strtr($value,'-_','+/').str_repeat('=',(4-strlen($value)%4)%4),true);
    return $raw===false ? '' : $raw;
}
function foodhubDistanceKm(?float $lat1,?float $lng1,?float $lat2,?float $lng2): ?float {
    if($lat1===null||$lng1===null||$lat2===null||$lng2===null)return null;
    if(!is_finite($lat1)||!is_finite($lng1)||!is_finite($lat2)||!is_finite($lng2))return null;
    if((abs($lat1)<0.0001&&abs($lng1)<0.0001)||(abs($lat2)<0.0001&&abs($lng2)<0.0001))return null;
    if($lat1<-90||$lat1>90||$lat2<-90||$lat2>90||$lng1<-180||$lng1>180||$lng2<-180||$lng2>180)return null;
    $r=6371.0;$dLat=deg2rad($lat2-$lat1);$dLng=deg2rad($lng2-$lng1);
    $a=sin($dLat/2)**2+cos(deg2rad($lat1))*cos(deg2rad($lat2))*sin($dLng/2)**2;
    $raw=2*$r*atan2(sqrt($a),sqrt(max(0.0,1.0-$a)));
    return round(max(0.1,$raw),1);
}
function foodhubShippingFee(?float $distanceKm,float $baseFee=15000.0): float {
    if($distanceKm===null||!is_finite($distanceKm)||$distanceKm<=3.0)return $baseFee;
    $extraKm=max(1,(int)ceil(round($distanceKm-3.0,4)-1e-9));
    return $baseFee+($extraKm*10000.0);
}
function foodhubDeliveryEstimate(?float $distanceKm,?int $prepMinutes): string {
    $prep=($prepMinutes===null||$prepMinutes<=0||$prepMinutes>=28)?12:max(8,min(25,$prepMinutes));
    if($distanceKm===null||!is_finite($distanceKm))return ($prep+8).'–'.($prep+15).' phút';
    $travel=(int)ceil($distanceKm*2.5)+3;
    $min=max(12,$prep+$travel);
    $max=$min+($distanceKm>5.0?7:5);
    return $min.'–'.$max.' phút';
}
function foodhubCertificateCacheTtl(array $headers): int {
    $cacheControl='';$expiresAt=null;$age=0;
    foreach($headers as $header){
        if(preg_match('/^Cache-Control:\s*(.*)$/i',(string)$header,$m))$cacheControl=$m[1];
        elseif(preg_match('/^Expires:\s*(.*)$/i',(string)$header,$m))$expiresAt=strtotime($m[1])?:null;
        elseif(preg_match('/^Age:\s*(\d+)/i',(string)$header,$m))$age=(int)$m[1];
    }
    if(preg_match('/(?:^|,)\s*max-age\s*=\s*"?(\d+)/i',$cacheControl,$m))$ttl=(int)$m[1]-$age;
    elseif($expiresAt!==null)$ttl=$expiresAt-time()-$age;
    else $ttl=3600;
    return max(1,min(86400,$ttl));
}
function foodhubFetchFirebaseCertificates(): ?array {
    $url='https://www.googleapis.com/robot/v1/metadata/x509/securetoken@system.gserviceaccount.com';
    $ctx=stream_context_create(['http'=>['timeout'=>8,'ignore_errors'=>true,'header'=>"Accept: application/json\r\n"]]);
    $raw=@file_get_contents($url,false,$ctx);
    $headers=is_array($http_response_header??null)?$http_response_header:[];
    $streamStatus=0;foreach($headers as $header)if(preg_match('#^HTTP/\S+\s+(\d{3})#i',(string)$header,$match))$streamStatus=(int)$match[1];
    if($raw!==false&&($streamStatus<200||$streamStatus>=300))$raw=false;
    if($raw===false && function_exists('curl_init')) {
        $curl=curl_init($url);$headers=[];
        curl_setopt_array($curl,[CURLOPT_RETURNTRANSFER=>true,CURLOPT_CONNECTTIMEOUT=>5,CURLOPT_TIMEOUT=>8,CURLOPT_HTTPHEADER=>['Accept: application/json'],CURLOPT_HEADERFUNCTION=>static function($handle,string $line)use(&$headers):int{$headers[]=trim($line);return strlen($line);}]);
        $raw=curl_exec($curl);$status=(int)curl_getinfo($curl,CURLINFO_RESPONSE_CODE);curl_close($curl);
        if($status<200||$status>=300)$raw=false;
    }
    $certs=is_string($raw)?json_decode($raw,true):null;
    if(!is_array($certs)||!$certs)return null;
    return ['certs'=>$certs,'expires_at'=>time()+foodhubCertificateCacheTtl($headers)];
}
function foodhubFirebaseCertificates(bool $forceRefresh=false): ?array {
    $cache=foodhubCacheFile('foodhub-firebase-certs.json');
    if(!$forceRefresh && ($handle=@fopen($cache,'rb'))){
        $raw=false;if(flock($handle,LOCK_SH))$raw=stream_get_contents($handle);fclose($handle);
        $decoded=is_string($raw)?json_decode($raw,true):null;
        if(is_array($decoded)){
            // Accept the legacy raw cert map once, then refresh according to Google's response headers.
            $keys=is_array($decoded['certs']??null)?$decoded['certs']:$decoded;
            $expires=(int)($decoded['expires_at']??((@filemtime($cache)?:0)+3600));
            if($keys && $expires>time())return ['certs'=>$keys,'expires_at'=>$expires];
        }
    }
    $fresh=foodhubFetchFirebaseCertificates();
    if($fresh!==null)foodhubWriteJsonCache('foodhub-firebase-certs.json',$fresh);
    return $fresh;
}
function verifyToken(string $token, string $project): array {
    $now=time();
    $tokCacheKey='jwt-'.hash('sha256',$project.'|'.$token).'.json';
    if(function_exists('foodhubReadJsonCache')){
        $cachedClaims=foodhubReadJsonCache($tokCacheKey,300);
        if(is_array($cachedClaims) && !empty($cachedClaims['sub']) && ($cachedClaims['exp']??0)>$now){
            return $cachedClaims;
        }
    }
    $parts=explode('.',$token);
    if(count($parts)!==3) out(401,['error'=>'Firebase ID token không hợp lệ']);
    $head=json_decode(b64url($parts[0]),true) ?: [];
    $claims=json_decode(b64url($parts[1]),true) ?: [];
    $signature=b64url($parts[2]);
    if(($head['alg']??'')!=='RS256' || empty($head['kid']) || $signature==='') out(401,['error'=>'Token không hợp lệ']);
    $certificateSet=foodhubFirebaseCertificates();
    if($certificateSet===null)out(503,['error'=>'API chưa tải được khóa xác minh Firebase; kiểm tra kết nối HTTPS của PHP']);
    $keys=$certificateSet['certs'];
    $cert=$keys[$head['kid']]??null;
    if(!$cert){
        $refreshed=foodhubFirebaseCertificates(true);
        if($refreshed!==null){$keys=$refreshed['certs'];$cert=$keys[$head['kid']]??null;}
    }
    if(!$cert)out(401,['error'=>'Không tìm thấy khóa Firebase phù hợp với token (kid không khớp)']);
    $key=openssl_pkey_get_public($cert);
    if(!$key)out(500,['error'=>'Khóa chứng chỉ Firebase trong cache không hợp lệ']);
    $signatureResult=openssl_verify($parts[0].'.'.$parts[1],$signature,$key,OPENSSL_ALGO_SHA256);
    if($signatureResult!==1) {
        error_log('[FoodHub API] Firebase token signature verification failed; OpenSSL result='.$signatureResult);
        out(401,['error'=>'Chữ ký Firebase ID token không hợp lệ']);
    }
    if(($claims['aud']??'')!==$project || ($claims['iss']??'')!=="https://securetoken.google.com/$project" || empty($claims['sub']) || ($claims['exp']??0)<=$now || ($claims['iat']??PHP_INT_MAX)>$now+60) out(401,['error'=>'Token hết hạn hoặc sai Firebase project']);
    if(function_exists('foodhubWriteJsonCache')){
        foodhubWriteJsonCache($tokCacheKey,[
            'sub'=>$claims['sub'],
            'email'=>$claims['email']??'',
            'name'=>$claims['name']??'',
            'picture'=>$claims['picture']??'',
            'exp'=>(int)$claims['exp'],
        ]);
    }
    return $claims;
}
function account(?PDO &$pdo,string $uid,bool $bypassCache=false): array {
    $cacheKey='acct-'.hash('sha256',$uid).'.json';
    if(!$bypassCache){
        $cached=foodhubReadJsonCache($cacheKey,300);
        if(is_array($cached)&&isset($cached['id'],$cached['role'],$cached['status']))return $cached;
    }
    $db=foodhubDb($pdo);
    $s=$db->prepare('SELECT * FROM users WHERE firebase_uid=? AND deleted_at IS NULL');$s->execute([$uid]);$row=$s->fetch();
    if(!$row) out(404,['error'=>'Chưa có hồ sơ MySQL. Hãy gọi POST /users/me sau đăng nhập.']);
    foodhubWriteJsonCache($cacheKey,$row);
    return $row;
}
function externalUser(array $r): array {
    $roles=['customer'=>'user','seller'=>'restaurant','driver'=>'shipper','admin'=>'admin'];
    return ['id'=>(string)$r['id'],'uid'=>$r['firebase_uid'],'fullName'=>$r['name'],'name'=>$r['name'],'email'=>$r['email']??'',
        'phoneNumber'=>$r['phone']??'','phone'=>$r['phone']??'','address'=>$r['address_line']??'','avatarUrl'=>$r['avatar_url']??'',
        'role'=>$roles[$r['role']]??'user','status'=>strtoupper($r['status']),'isAvailable'=>$r['status']==='active'];
}
function b64encode(string $value): string { return rtrim(strtr(base64_encode($value),'+/','-_'),'='); }
function fcmAccessToken(string $serviceAccountPath): ?array {
    if(!is_file($serviceAccountPath))return null;
    $account=json_decode((string)file_get_contents($serviceAccountPath),true);if(!is_array($account)||empty($account['private_key'])||empty($account['client_email']))return null;
    $cache=foodhubCacheFile('foodhub-fcm-token.json');$cached=is_file($cache)?json_decode((string)file_get_contents($cache),true):null;if(is_array($cached)&&($cached['expires']??0)>time()+60)return $cached;
    $now=time();$header=b64encode(json_encode(['alg'=>'RS256','typ'=>'JWT']));$claim=b64encode(json_encode(['iss'=>$account['client_email'],'scope'=>'https://www.googleapis.com/auth/firebase.messaging','aud'=>'https://oauth2.googleapis.com/token','iat'=>$now,'exp'=>$now+3500]));$unsigned=$header.'.'.$claim;
    if(!openssl_sign($unsigned,$signature,$account['private_key'],OPENSSL_ALGO_SHA256))return null;$assertion=$unsigned.'.'.b64encode($signature);
    $ctx=stream_context_create(['http'=>['method'=>'POST','timeout'=>8,'header'=>"Content-Type: application/x-www-form-urlencoded\r\n",'content'=>http_build_query(['grant_type'=>'urn:ietf:params:oauth:grant-type:jwt-bearer','assertion'=>$assertion]),'ignore_errors'=>true]]);
    $response=@file_get_contents('https://oauth2.googleapis.com/token',false,$ctx);$json=$response?json_decode($response,true):null;if(!is_array($json)||empty($json['access_token']))return null;
    $result=['token'=>$json['access_token'],'expires'=>$now+(int)($json['expires_in']??3500)];@file_put_contents($cache,json_encode($result),LOCK_EX);return $result;
}
function notifyUser(PDO $pdo,array $config,int $userId,?int $orderId,string $type,string $title,string $message): array {
    return notifyUsers($pdo,$config,[$userId],$orderId,$type,$title,$message);
}
function notifyUsers(PDO $pdo,array $config,array $userIds,?int $orderId,string $type,string $title,string $message): array {
    $stats=['tokensFound'=>0,'sent'=>0,'failed'=>0,'pruned'=>0,'oauthReady'=>false];
    $userIds=array_values(array_unique(array_filter(array_map('intval',$userIds),static fn($id)=>$id>0)));
    if(!$userIds)return $stats;
    try {
        $values=implode(',',array_fill(0,count($userIds),'(?,?,?,?,?)'));$params=[];
        foreach($userIds as $userId)array_push($params,$userId,$type,$title,$message,$orderId);
        $q=$pdo->prepare("INSERT INTO notifications(user_id,type,title,body,related_order_id) VALUES $values");$q->execute($params);
        $marks=implode(',',array_fill(0,count($userIds),'?'));$q=$pdo->prepare("SELECT DISTINCT fcm_token FROM user_device_tokens WHERE user_id IN ($marks)");$q->execute($userIds);$tokens=$q->fetchAll(PDO::FETCH_COLUMN);
        $stats['tokensFound']=count($tokens);
        if(!$tokens)return $stats;
        $auth=fcmAccessToken((string)($config['firebase_service_account_file']??''));
        if(!$auth){error_log('FCM OAuth token unavailable');return $stats;}
        $stats['oauthReady']=true;
        $project=(string)$config['firebase_project_id'];$url="https://fcm.googleapis.com/v1/projects/$project/messages:send";
        $isUrgentOrder=in_array(strtolower($type),['new_order','driver_available_order','order_available'],true);
        $channelId=$isUrgentOrder?'foodhub_new_orders_v2':'foodhub_alerts_v2';
        $eventId=substr(hash('sha1',$type.':'.($orderId??0).':'.$title.':'.$message.':'.(int)(time()/10)),0,24);
        foreach($tokens as $token){
            $payload=[
                'message'=>[
                    'token'=>$token,
                    'notification'=>['title'=>$title,'body'=>$message],
                    'data'=>[
                        'type'=>$type,
                        'orderId'=>(string)($orderId??''),
                        'eventId'=>$eventId,
                        'title'=>$title,
                        'body'=>$message,
                        'channelId'=>$channelId,
                    ],
                    'android'=>[
                        'priority'=>'HIGH',
                        'ttl'=>'3600s',
                        'notification'=>[
                            'channel_id'=>$channelId,
                            'sound'=>'default',
                            'default_vibrate_timings'=>true,
                            'visibility'=>'PUBLIC',
                            'notification_priority'=>'PRIORITY_HIGH',
                        ],
                    ],
                ],
            ];
            $ctx=stream_context_create(['http'=>['method'=>'POST','timeout'=>6,'header'=>"Authorization: Bearer {$auth['token']}\r\nContent-Type: application/json\r\n",'content'=>json_encode($payload,JSON_UNESCAPED_UNICODE),'ignore_errors'=>true]]);
            $resp=@file_get_contents($url,false,$ctx);
            $httpCode=0;
            if(isset($http_response_header)&&is_array($http_response_header)){
                foreach($http_response_header as $hdr){
                    if(preg_match('#^HTTP/\S+\s+(\d{3})#',$hdr,$m)){$httpCode=(int)$m[1];break;}
                }
            }
            if($httpCode>=200&&$httpCode<300){
                $stats['sent']++;
            }else{
                $stats['failed']++;
                $errJson=is_string($resp)?json_decode($resp,true):null;
                $fcmStatus=(string)($errJson['error']['status']??'');
                $fcmDetailCode=(string)($errJson['error']['details'][0]['errorCode']??'');
                if($httpCode===404||$fcmDetailCode==='UNREGISTERED'||$fcmStatus==='NOT_FOUND'||($httpCode===400&&$fcmDetailCode==='INVALID_ARGUMENT')){
                    try{$pdo->prepare('DELETE FROM user_device_tokens WHERE fcm_token=?')->execute([$token]);$stats['pruned']++;}catch(Throwable $ignore){}
                }
                error_log("FCM send failed http={$httpCode} status={$fcmStatus} detail={$fcmDetailCode}");
            }
        }
    } catch(Throwable $e) { error_log('FCM notification failed: '.$e->getMessage()); }
    return $stats;
}
function payosRequest(array $config,string $path,string $method='GET',?array $payload=null): array {
    $payos=$config['payos']??[];$clientId=trim((string)($payos['client_id']??''));$apiKey=trim((string)($payos['api_key']??''));
    if($clientId===''||$apiKey==='')out(503,['error'=>'PayOS Client ID và API Key chưa được cấu hình trong config.local.php']);
    $headers="x-client-id: $clientId\r\nx-api-key: $apiKey\r\nAccept: application/json\r\n";$content='';
    if($payload!==null){$headers.="Content-Type: application/json\r\n";$content=json_encode($payload,JSON_UNESCAPED_UNICODE|JSON_UNESCAPED_SLASHES);}
    $ctx=stream_context_create(['http'=>['method'=>$method,'timeout'=>15,'ignore_errors'=>true,'header'=>$headers,'content'=>$content]]);
    $raw=@file_get_contents('https://api-merchant.payos.vn'.$path,false,$ctx);$response=$raw?json_decode($raw,true):null;
    if(!is_array($response)){error_log('PayOS API request failed: '.$path);out(502,['error'=>'Không kết nối được PayOS']);}
    return $response;
}

$base=dirname(__DIR__);
require_once $base.'/database/connection.php';
require_once $base.'/runtime.php';
require_once $base.'/domain/DomainException.php';
// Lazy-load domain services on demand so fast catalog/status routes skip parsing unused 5,000+ lines of PHP
spl_autoload_register(static function(string $class) use ($base): void {
    static $domainMap = [
        'DishOptionService' => '/domain/DishOptionService.php',
        'StoreHoursService' => '/domain/StoreHoursService.php',
        'PaymentRefundService' => '/domain/PaymentRefundService.php',
        'ShipperLedgerService' => '/domain/ShipperLedgerService.php',
        'OrderDomainService' => '/domain/OrderDomainService.php',
        'OrderLifecycleService' => '/domain/OrderLifecycleService.php',
        'ComplaintService' => '/domain/ComplaintService.php',
        'ReviewFavoriteService' => '/domain/ReviewFavoriteService.php',
        'FinancialEngineService' => '/domain/FinancialEngineService.php',
        'MerchantSettlementService' => '/domain/MerchantSettlementService.php',
        'AdminFinanceService' => '/domain/AdminFinanceService.php',
        'CatalogVoucherService' => '/domain/CatalogVoucherService.php',
        'MerchantCopilotService' => '/domain/MerchantCopilotService.php',
    ];
    if (isset($domainMap[$class])) {
        require_once $base . $domainMap[$class];
    }
});
$configPath=is_file($base.'/config.local.php')?$base.'/config.local.php':(is_file($base.'/config.runtime.local.php')?$base.'/config.runtime.local.php':$base.'/config.example.php');
$config=require $configPath;
date_default_timezone_set((string)($config['timezone']??'Asia/Ho_Chi_Minh'));
$path=trim((string)parse_url($_SERVER['REQUEST_URI'],PHP_URL_PATH),'/');
$parts=array_values(array_filter(explode('/',preg_replace('#^.*?/api/?#','',$path))));
$routeResource=strtolower((string)($parts[0]??'root'));
$routeId=(string)($parts[1]??'');
$knownRouteIds=['me','mine','available','read-all','create-link','ledger','reconcile','quote','finance','fee-policies','merchant-settlements','commission-agreements','bulk'];
$routeLabel=$routeResource.($routeId!==''?('/'.(in_array($routeId,$knownRouteIds,true)?$routeId:'{id}')):'');
if(($parts[2]??'')!=='')$routeLabel.='/'.(in_array($parts[2],['messages','option-groups','hours','staff','vouchers','copilot','accept','otp','proof','ledger','reviews','finance','settlements','settlement-inquiries','summary','daily','orders','export-csv','activate','confirm','payouts','commission-agreements','pause','handover','prep-time','duplicate','reorder-preview'],true)?$parts[2]:'{sub}');
$requestMethod=(string)($_SERVER['REQUEST_METHOD']??'GET');
FoodHubQueryMetrics::reset();
register_shutdown_function(static function() use ($foodhubRequestStartedAt,$requestMethod,$routeLabel): void {
    $elapsedMs=(hrtime(true)-$foodhubRequestStartedAt)/1_000_000;
    error_log(sprintf('[FoodHub request] method=%s route=/%s duration_ms=%.2f sql_queries=%d', $requestMethod, $routeLabel, $elapsedMs, FoodHubQueryMetrics::count()));
});
$pdo=null;
function foodhubDb(?PDO &$pdo): PDO {
    if($pdo instanceof PDO)return $pdo;
    global $config;
    try {
        $pdo=foodhubConnectDatabase($config['mysql'], true);
        return $pdo;
    } catch(Throwable $e) {
        out(503,['error'=>'Không kết nối được database. Kiểm tra host, cổng, tài khoản, mật khẩu và chứng chỉ TLS trong config.local.php.']);
    }
}
function foodhubInvalidateLiveCaches(): void {
    foodhubInvalidateJsonCache('live-orders', 'live-avail', 'live-driver', 'live-finance');
}

if(!$parts) { foodhubDb($pdo); out(200,['ok'=>true,'service'=>'FoodHub API','database'=>'connected']); }
if(($parts[0]??'')==='payos' && ($parts[1]??'')==='webhook' && $_SERVER['REQUEST_METHOD']==='POST') {
    foodhubDb($pdo);
    $payload=json_decode((string)file_get_contents('php://input'),true);
    if(!is_array($payload))out(400,['error'=>'PayOS webhook payload không hợp lệ','code'=>'INVALID_WEBHOOK_PAYLOAD']);
    try {
        $res=PaymentRefundService::handlePayosWebhook($pdo,$config,$payload);
        foodhubInvalidateLiveCaches();
        out(200,$res);
    } catch (FoodHubDomainException $de) {
        out($de->httpStatus,$de->toResponseBody());
    } catch(Throwable $e) {
        if($pdo instanceof PDO && $pdo->inTransaction())$pdo->rollBack();
        error_log('PayOS webhook failed: '.preg_replace('/(signature|checksum|token)=[^\s&]+/i','$1=[REDACTED]',$e->getMessage()));
        out(500,['error'=>'Không xử lý được PayOS webhook','code'=>'WEBHOOK_INTERNAL_ERROR']);
    }
}
$claims=verifyToken(bearer(),(string)$config['firebase_project_id']);
$uid=(string)$claims['sub'];$method=$_SERVER['REQUEST_METHOD'];
$resource=strtolower($parts[0]);$id=$parts[1]??null;
$GLOBALS['foodhub_resource']=$resource;

if($resource==='ai' && $id==='meal-advisor' && $method==='POST' && count($parts)===2) {
    foodhubDb($pdo);
    require $base.'/ai/meal-advisor-route.php';
}
if($resource==='ai' && $id==='order-drafts') {
    foodhubDb($pdo);
    require $base.'/ai/ai-order-draft-route.php';
}
if($resource==='ai' && in_array($id,['preferences','feedback','metrics'],true)) {
    foodhubDb($pdo);
    require $base.'/ai/ai-personalization-route.php';
}
if(($resource==='search' && $id==='history') || ($resource==='recommendations' && in_array($id,['personalized','preferences'],true))) {
    foodhubDb($pdo);
    require $base.'/recommendation/recommendation-route.php';
}

try {
    if($resource==='device-tokens' && $method==='POST' && $id==='unregister'){$u=account($pdo,$uid);foodhubDb($pdo);$in=body();$token=trim((string)($in['token']??''));if($token!==''){$pdo->prepare('DELETE FROM user_device_tokens WHERE user_id=? AND fcm_token=?')->execute([$u['id'],$token]);}else{$pdo->prepare('DELETE FROM user_device_tokens WHERE user_id=?')->execute([$u['id']]);}out(200,['ok'=>true]);}
    if($resource==='device-tokens' && $method==='POST'){$u=account($pdo,$uid);foodhubDb($pdo);$in=body();$token=trim((string)($in['token']??''));if($token==='')out(422,['error'=>'Thiếu FCM token']);$s=$pdo->prepare('INSERT INTO user_device_tokens(user_id,fcm_token,platform,last_seen_at) VALUES(?,?,?,NOW()) ON DUPLICATE KEY UPDATE user_id=VALUES(user_id),platform=VALUES(platform),last_seen_at=NOW()');$s->execute([$u['id'],$token,$in['platform']??'android']);out(200,['ok'=>true]);}
    if($resource==='device-tokens' && $method==='DELETE'){$u=account($pdo,$uid);foodhubDb($pdo);$in=body();$token=trim((string)($in['token']??($_GET['token']??'')));if($token!==''){$pdo->prepare('DELETE FROM user_device_tokens WHERE user_id=? AND fcm_token=?')->execute([$u['id'],$token]);}else{$pdo->prepare('DELETE FROM user_device_tokens WHERE user_id=?')->execute([$u['id']]);}out(200,['ok'=>true]);}
    if($resource==='conversations') {
        $me=account($pdo,$uid);foodhubDb($pdo);
        if(($parts[2]??'')==='messages' && $id) {
            $member=$pdo->prepare('SELECT 1 FROM conversation_participants cp JOIN conversations c ON c.id=cp.conversation_id WHERE cp.conversation_id=? AND cp.user_id=?');$member->execute([$id,$me['id']]);if(!$member->fetchColumn()&&$me['role']!=='admin')out(403,['error'=>'Bạn không thuộc cuộc trò chuyện này']);
            if($method==='GET'){[$limit,$offset]=foodhubPagination(50,200);$s=$pdo->prepare('SELECT m.id,m.content,m.image_url,m.message_type,m.created_at,m.is_seen,m.is_delivered,u.firebase_uid FROM messages m JOIN users u ON u.id=m.sender_user_id WHERE m.conversation_id=? AND m.deleted_at IS NULL ORDER BY m.created_at DESC,m.id DESC LIMIT ? OFFSET ?');$s->bindValue(1,(int)$id,PDO::PARAM_INT);$s->bindValue(2,$limit,PDO::PARAM_INT);$s->bindValue(3,$offset,PDO::PARAM_INT);$s->execute();$rows=[];foreach(array_reverse($s->fetchAll()) as $r)$rows[]=['messageId'=>(string)$r['id'],'senderId'=>$r['firebase_uid'],'receiverId'=>'','content'=>$r['content']??'','imageUrl'=>$r['image_url'],'type'=>strtoupper($r['message_type']),'createdAt'=>$r['created_at'],'seen'=>(bool)$r['is_seen'],'delivered'=>(bool)$r['is_delivered'],'deleted'=>false];out(200,['data'=>$rows]);}
            if($method==='POST'){$in=body();if(($in['action']??'')==='read'){$pdo->prepare('UPDATE conversation_participants SET last_read_at=NOW() WHERE conversation_id=? AND user_id=?')->execute([$id,$me['id']]);$pdo->prepare('UPDATE messages SET is_seen=1 WHERE conversation_id=? AND sender_user_id<>?')->execute([$id,$me['id']]);out(200,['ok'=>true]);}$type=strtoupper((string)($in['type']??'TEXT'))==='IMAGE'?'image':'text';$s=$pdo->prepare('INSERT INTO messages(conversation_id,sender_user_id,message_type,content,image_url,is_delivered) VALUES(?,?,?,?,?,1)');$s->execute([$id,$me['id'],$type,$in['content']??null,$in['imageUrl']??null]);$messageId=(string)$pdo->lastInsertId();$last=$type==='image'?'Đã gửi một ảnh':(string)($in['content']??'');$pdo->prepare('UPDATE conversations SET updated_at=NOW() WHERE id=?')->execute([$id]);$recipients=$pdo->prepare('SELECT user_id FROM conversation_participants WHERE conversation_id=? AND user_id<>?');$recipients->execute([$id,$me['id']]);notifyUsers($pdo,$config,array_map('intval',$recipients->fetchAll(PDO::FETCH_COLUMN)),null,'chat','Tin nhắn mới',$last);out(201,['id'=>$messageId,'data'=>['messageId'=>$messageId,'senderId'=>$uid,'content'=>$in['content']??'','imageUrl'=>$in['imageUrl']??null,'type'=>strtoupper($type),'createdAt'=>date('Y-m-d H:i:s'),'seen'=>false,'delivered'=>true,'lastMessage'=>$last]]);}
        }
        if($method==='GET' && !$id){
            [$limit,$offset]=foodhubPagination(100,200);
            $sql='SELECT c.id,c.order_id,c.type,c.created_at,c.updated_at FROM conversations c JOIN conversation_participants cp ON cp.conversation_id=c.id WHERE cp.user_id=?';$args=[$me['id']];
            if($me['role']==='admin'){$sql='SELECT DISTINCT c.id,c.order_id,c.type,c.created_at,c.updated_at FROM conversations c LEFT JOIN conversation_participants cp ON cp.conversation_id=c.id WHERE cp.user_id=? OR c.type=\'support\'';}
            $sql.=' ORDER BY c.updated_at DESC,c.id DESC LIMIT ? OFFSET ?';$s=$pdo->prepare($sql);$s->bindValue(1,(int)$me['id'],PDO::PARAM_INT);$s->bindValue(2,$limit,PDO::PARAM_INT);$s->bindValue(3,$offset,PDO::PARAM_INT);$s->execute();$convs=$s->fetchAll();
            if(!$convs)out(200,['data'=>[]]);
            $convIds=array_map(static fn($c)=>(int)$c['id'],$convs);$marks=implode(',',array_fill(0,count($convIds),'?'));
            $partByConv=[];$myReadAt=[];
            $pq=$pdo->prepare("SELECT cp.conversation_id,cp.user_id,cp.last_read_at,u.firebase_uid,u.role FROM conversation_participants cp JOIN users u ON u.id=cp.user_id WHERE cp.conversation_id IN ($marks)");
            $pq->execute($convIds);
            foreach($pq as $pr){$cid=(int)$pr['conversation_id'];$partByConv[$cid][]=$pr;if((int)$pr['user_id']===(int)$me['id'])$myReadAt[$cid]=$pr['last_read_at'];}
            $lastByConv=[];
            $lq=$pdo->prepare("SELECT m.conversation_id,m.content,m.message_type,m.created_at FROM messages m JOIN (SELECT conversation_id,MAX(id) AS max_id FROM messages WHERE conversation_id IN ($marks) AND deleted_at IS NULL GROUP BY conversation_id) latest ON latest.max_id=m.id");
            $lq->execute($convIds);
            foreach($lq as $lr)$lastByConv[(int)$lr['conversation_id']]=$lr;
            $unreadByConv=[];
            $uq=$pdo->prepare("SELECT m.conversation_id,COUNT(*) AS cnt FROM messages m LEFT JOIN conversation_participants cp ON cp.conversation_id=m.conversation_id AND cp.user_id=? WHERE m.conversation_id IN ($marks) AND m.deleted_at IS NULL AND m.sender_user_id<>? AND (cp.last_read_at IS NULL OR m.created_at>cp.last_read_at) GROUP BY m.conversation_id");
            $uq->execute(array_merge([(int)$me['id']],$convIds,[(int)$me['id']]));
            foreach($uq as $ur)$unreadByConv[(int)$ur['conversation_id']]=(int)$ur['cnt'];
            $rows=[];
            foreach($convs as $c){
                $cid=(int)$c['id'];$participants=[];$roles=[];$unread=[];
                foreach($partByConv[$cid]??[] as $pr){$participants[]=$pr['firebase_uid'];$roles[$pr['firebase_uid']]=$pr['role'];$unread[$pr['firebase_uid']]=0;}
                $unread[$uid]=$unreadByConv[$cid]??0;$lm=$lastByConv[$cid]??null;
                $rows[]=['id'=>(string)$cid,'participants'=>$participants,'participantRoles'=>$roles,'orderId'=>$c['order_id']===null?null:(string)$c['order_id'],'type'=>strtoupper($c['type']),'lastMessage'=>$lm?($lm['message_type']==='image'?'Đã gửi một ảnh':($lm['content']??'')):'','lastMessageTime'=>$lm['created_at']??$c['created_at'],'createdAt'=>$c['created_at'],'unreadCount'=>$unread,'typing'=>(object)[]];
            }
            out(200,['data'=>$rows]);
        }
        if($method==='POST' && !$id){$in=body();$type=strtolower((string)($in['type']??'customer_store'));$type=$type==='support'?'support':(in_array($type,['customer_driver','customer_store'],true)?$type:'customer_store');$uids=array_values(array_unique(array_map('strval',$in['participants']??[$uid])));if(!in_array($uid,$uids,true))$uids[]=$uid;$pdo->beginTransaction();$storeIds=array_values(array_filter($uids,static fn($v)=>ctype_digit($v)));if($storeIds){$marks=implode(',',array_fill(0,count($storeIds),'?'));$storeOwner=$pdo->prepare("SELECT s.id,u.firebase_uid FROM stores s JOIN merchants m ON m.id=s.merchant_id JOIN users u ON u.id=m.owner_user_id WHERE s.id IN ($marks)");$storeOwner->execute(array_map('intval',$storeIds));$owners=[];foreach($storeOwner as $owner)$owners[(string)$owner['id']]=$owner['firebase_uid'];foreach($uids as $key=>$participantUid)if(isset($owners[$participantUid]))$uids[$key]=$owners[$participantUid];}$uids=array_values(array_unique($uids));$marks=implode(',',array_fill(0,count($uids),'?'));$find=$pdo->prepare("SELECT id FROM users WHERE firebase_uid IN ($marks) AND deleted_at IS NULL");$find->execute($uids);$participantIds=array_map('intval',$find->fetchAll(PDO::FETCH_COLUMN));$pdo->prepare('INSERT INTO conversations(order_id,type,created_by) VALUES(?,?,?)')->execute([isset($in['orderId'])&&$in['orderId']!==''?(int)$in['orderId']:null,$type,$me['id']]);$convId=(int)$pdo->lastInsertId();if($participantIds){$values=implode(',',array_fill(0,count($participantIds),'(?,?)'));$params=[];foreach($participantIds as $participantId){$params[]=$convId;$params[]=$participantId;}$add=$pdo->prepare("INSERT IGNORE INTO conversation_participants(conversation_id,user_id) VALUES $values");$add->execute($params);}$pdo->commit();out(201,['id'=>(string)$convId]);}
    }
    if($resource==='users' && $id!== 'me' && ($id!==null || $method==='GET')) {
        $viewer=account($pdo,$uid);foodhubDb($pdo);if($method==='GET' && $id!==null && $viewer['role']!=='admin'){$q=$pdo->prepare('SELECT 1 FROM conversation_participants a JOIN conversation_participants b ON b.conversation_id=a.conversation_id JOIN users u ON u.id=b.user_id WHERE a.user_id=? AND u.firebase_uid=? LIMIT 1');$q->execute([$viewer['id'],$id]);if(!$q->fetchColumn())out(403,['error'=>'Chỉ có thể xem thông tin người đang trò chuyện với bạn']);}
        elseif($viewer['role']!=='admin')out(403,['error'=>'Chỉ quản trị viên được quản lý tài khoản']);
        if($method==='GET'){if($id!==null){$q=$pdo->prepare('SELECT * FROM users WHERE firebase_uid=? AND deleted_at IS NULL');$q->execute([$id]);$user=$q->fetch();if(!$user)out(404,['error'=>'Không tìm thấy tài khoản']);out(200,['data'=>externalUser($user)]);}$q=$pdo->query('SELECT * FROM users WHERE deleted_at IS NULL ORDER BY created_at DESC');out(200,['data'=>array_map('externalUser',$q->fetchAll())]);}
        if($method==='PATCH'){$in=body();$status=isset($in['isAvailable'])?((bool)$in['isAvailable']?'active':'suspended'):null;$q=$pdo->prepare('UPDATE users SET name=COALESCE(?,name),email=COALESCE(?,email),phone=COALESCE(?,phone),role=COALESCE(?,role),status=COALESCE(?,status) WHERE firebase_uid=? AND deleted_at IS NULL');$role=isset($in['role'])?match(strtolower((string)$in['role'])){'restaurant','seller'=>'seller','shipper','driver'=>'driver','admin'=>'admin',default=>'customer'}:null;$q->execute([$in['name']??$in['fullName']??null,$in['email']??null,$in['phone']??$in['phoneNumber']??null,$role,$status,$id]);foodhubInvalidateJsonCache('acct-'.hash('sha256',(string)$id).'.json','catalog-stores.json','catalog-dishes.json');out(200,['ok'=>true]);}
        if($method==='DELETE'){$q=$pdo->prepare('UPDATE users SET status="suspended",deleted_at=NOW() WHERE firebase_uid=?');$q->execute([$id]);foodhubInvalidateJsonCache('acct-'.hash('sha256',(string)$id).'.json','catalog-stores.json','catalog-dishes.json');out(200,['ok'=>true]);}
    }
    if($resource==='users' && ($id==='me' || $id===null)) {
        if($method==='GET') { $u=account($pdo,$uid);out(200,['data'=>externalUser($u)]); }
        if($method==='POST' || $method==='PUT' || $method==='PATCH') {
            foodhubDb($pdo);
            $in=body();$exists=$pdo->prepare('SELECT id FROM users WHERE firebase_uid=?');$exists->execute([$uid]);$old=$exists->fetch();
            $fullName=trim((string)($in['fullName']??$in['name']??''));
            $email=trim((string)($claims['email']??$in['email']??''));$phone=trim((string)($in['phoneNumber']??$in['phone']??''));
            $verifiedEmail=trim((string)($claims['email']??''));
            if(!$old && $verifiedEmail!=='' && ($claims['email_verified']??false)===true) {
                // A Firebase project change can issue a new UID for the same verified Google email.
                // Reattach that identity to the existing MySQL row instead of creating a duplicate profile.
                $legacy=$pdo->prepare('SELECT id FROM users WHERE email=? AND deleted_at IS NULL LIMIT 1');
                $legacy->execute([$verifiedEmail]);
                $legacyId=$legacy->fetchColumn();
                if($legacyId!==false) {
                    $relink=$pdo->prepare('UPDATE users SET firebase_uid=? WHERE id=? AND deleted_at IS NULL');
                    $relink->execute([$uid,$legacyId]);
                    $exists->execute([$uid]);$old=$exists->fetch();
                }
            }
            if(!$old) {
                $requested=strtolower(trim((string)($in['role']??'customer')));
                $role=match($requested){'restaurant','seller','nhà hàng'=>'seller','shipper','driver'=>'driver',default=>'customer'};
                $s=$pdo->prepare('INSERT INTO users(firebase_uid,name,email,phone,role,avatar_url) VALUES(?,?,?,?,?,?)');
                $s->execute([$uid,$fullName,$email?:null,$phone?:null,$role,$in['avatarUrl']??null]);
            } else {
                $s=$pdo->prepare('UPDATE users SET name=COALESCE(NULLIF(?,\'\'),name),email=COALESCE(NULLIF(?,\'\'),email),phone=COALESCE(NULLIF(?,\'\'),phone),address_line=COALESCE(?,address_line),avatar_url=COALESCE(?,avatar_url),last_login_at=NOW() WHERE firebase_uid=?');
                $s->execute([$fullName,$email,$phone,$in['address']??null,$in['avatarUrl']??null,$uid]);
            }
            out(200,['data'=>externalUser(account($pdo,$uid,true))]);
        }
    }
    if($resource==='addresses') {
        $u=account($pdo,$uid);$userId=(int)$u['id'];$addrCache='addrs-'.hash('sha256',$uid).'.json';
        if($method==='GET') {
            $cachedAddrs=foodhubReadJsonCache($addrCache,120);
            if(is_array($cachedAddrs))out(200,['data'=>$cachedAddrs]);
            foodhubDb($pdo);
            $s=$pdo->prepare('SELECT * FROM user_addresses WHERE user_id=? ORDER BY is_default DESC,updated_at DESC');$s->execute([$userId]);
            $rows=array_map(static fn($r)=>['id'=>(string)$r['id'],'label'=>$r['label'],'name'=>$r['receiver_name'],'receiverName'=>$r['receiver_name'],'phone'=>$r['receiver_phone'],'receiverPhone'=>$r['receiver_phone'],'address'=>$r['address_line'],'addressDetail'=>$r['address_line'],'ward'=>$r['ward'],'district'=>$r['district'],'city'=>$r['city'],'latitude'=>$r['latitude']===null?null:(float)$r['latitude'],'longitude'=>$r['longitude']===null?null:(float)$r['longitude'],'isDefault'=>(bool)$r['is_default']],$s->fetchAll());
            foodhubWriteJsonCache($addrCache,$rows);
            out(200,['data'=>$rows]);
        }
        foodhubDb($pdo);
        if(in_array($method,['POST','PUT','PATCH'],true)) {
            $in=body();$label=(string)($in['label']??$in['name']??'Địa chỉ');$receiver=(string)($in['receiverName']??$in['name']??'');$phone=(string)($in['receiverPhone']??$in['phone']??'');$address=(string)($in['address']??$in['addressDetail']??'');
            $lat=$in['latitude']??null;$lng=$in['longitude']??null;$default=(int)(bool)($in['isDefault']??false);
            $pdo->beginTransaction();if($default)$pdo->prepare('UPDATE user_addresses SET is_default=0 WHERE user_id=?')->execute([$userId]);
            if($id && ctype_digit($id)){$s=$pdo->prepare('UPDATE user_addresses SET label=?,receiver_name=?,receiver_phone=?,address_line=?,latitude=?,longitude=?,is_default=? WHERE id=? AND user_id=?');$s->execute([$label,$receiver,$phone,$address,$lat,$lng,$default,$id,$userId]);$newId=(int)$id;}
            else{$s=$pdo->prepare('INSERT INTO user_addresses(user_id,label,receiver_name,receiver_phone,address_line,latitude,longitude,is_default) VALUES(?,?,?,?,?,?,?,?)');$s->execute([$userId,$label,$receiver,$phone,$address,$lat,$lng,$default]);$newId=(int)$pdo->lastInsertId();}
            $pdo->commit();foodhubInvalidateJsonCache($addrCache);out(200,['id'=>(string)$newId]);
        }
        if($method==='DELETE' && $id){$s=$pdo->prepare('DELETE FROM user_addresses WHERE id=? AND user_id=?');$s->execute([$id,$userId]);foodhubInvalidateJsonCache($addrCache);out(200,['ok'=>true]);}
    }
    if($resource==='stores') {
        if($id==='mine') {
            $u=account($pdo,$uid);foodhubDb($pdo);
            $hasClosedCols=SchemaInspector::hasColumn($pdo,'stores','closed_until');
            $storeFields='s.id,s.merchant_id,s.status,s.name,s.description,s.address_line,s.phone,s.email,s.open_time,s.close_time,s.cover_url,s.logo_url,s.is_open,s.order_notify,s.sound_notify,s.push_notify,s.email_notify,s.promo_notify,s.latitude,s.longitude,s.rating_avg,s.rating_count,s.avg_prep_minutes'.($hasClosedCols?',s.closed_until,s.closure_reason':'');
            $ownedSql=SchemaInspector::hasTable($pdo,'store_staff')
                ?"SELECT $storeFields FROM stores s LEFT JOIN merchants m ON m.id=s.merchant_id WHERE s.deleted_at IS NULL AND (m.owner_user_id=? OR EXISTS(SELECT 1 FROM store_staff ss WHERE ss.store_id=s.id AND ss.user_id=? AND ss.is_active=1)) ORDER BY s.id LIMIT 1"
                :"SELECT $storeFields FROM stores s JOIN merchants m ON m.id=s.merchant_id WHERE m.owner_user_id=? AND s.deleted_at IS NULL ORDER BY s.id LIMIT 1";
            $owned=$pdo->prepare($ownedSql);
            $owned->execute(SchemaInspector::hasTable($pdo,'store_staff')?[$u['id'],$u['id']]:[$u['id']]);
            $store=$owned->fetch();

            $subRoute=strtolower((string)($parts[2]??''));
            if($subRoute==='pause' && $method==='POST') {
                if(!$store)out(404,['error'=>'Tài khoản chưa có cửa hàng']);
                $res=StoreHoursService::pauseStore($pdo,$u,(int)$store['id'],body());
                foodhubInvalidateLiveCaches();
                out(200,['data'=>$res]);
            }
            if($subRoute==='hours') {
                if(!$store)out(404,['error'=>'Tài khoản chưa có cửa hàng']);
                if($method==='GET')out(200,['data'=>array_values(StoreHoursService::getStoreWeeklySchedule($pdo,(int)$store['id'],$store['open_time']??'08:00',$store['close_time']??'22:00'))]);
                if(in_array($method,['PUT','PATCH','POST'],true))out(200,['data'=>array_values(StoreHoursService::saveStoreSchedule($pdo,$u,(int)$store['id'],body()))]);
            }
            if($subRoute==='staff') {
                if(!$store)out(404,['error'=>'Tài khoản chưa có cửa hàng']);
                if($method==='GET')out(200,['data'=>StoreHoursService::listStoreStaff($pdo,$u,(int)$store['id'])]);
                if($method==='POST')out(200,['data'=>StoreHoursService::upsertStoreStaff($pdo,$u,(int)$store['id'],body())]);
                if($method==='DELETE' && isset($parts[3]) && ctype_digit((string)$parts[3])){StoreHoursService::removeStoreStaff($pdo,$u,(int)$store['id'],(int)$parts[3]);out(200,['ok'=>true]);}
            }
            if($subRoute==='finance' && $method==='GET') {
                if(!$store)out(404,['error'=>'Tài khoản chưa có cửa hàng']);
                out(200,['data'=>MerchantSettlementService::getStoreFinanceOverview($pdo,$u,(int)$store['id'],$config,$_GET)]);
            }
            if($subRoute==='settlements' && $method==='GET') {
                if(!$store)out(404,['error'=>'Tài khoản chưa có cửa hàng']);
                out(200,['data'=>MerchantSettlementService::listSettlements($pdo,$u,$_GET,(int)$store['id'])]);
            }
            if($subRoute==='settlement-inquiries' && $method==='POST') {
                if(!$store)out(404,['error'=>'Tài khoản chưa có cửa hàng']);
                out(201,MerchantSettlementService::createSettlementInquiry($pdo,$u,(int)$store['id'],body()));
            }
            if($subRoute==='copilot') {
                if(!$store)out(404,['error'=>'Tài khoản chưa có cửa hàng']);
                if($method==='GET' && ($parts[3]??'')===''){
                    out(200,['data'=>MerchantCopilotService::getStoreCopilotReport($pdo,$u,(int)$store['id'],$config)]);
                }
                if($method==='POST' && strtolower((string)($parts[3]??''))==='reply-draft'){
                    out(200,['data'=>MerchantCopilotService::generateReplyDrafts($pdo,$u,(int)$store['id'],body())]);
                }
            }
            if($subRoute==='vouchers') {
                if(!$store)out(404,['error'=>'Tài khoản chưa có cửa hàng']);
                $vId=isset($parts[3])&&ctype_digit((string)$parts[3])?(int)$parts[3]:null;
                if($method==='GET')out(200,['data'=>CatalogVoucherService::listMerchantVouchers($pdo,$u,(int)$store['id'])]);
                if($method==='POST'){
                    $created=CatalogVoucherService::createMerchantVoucher($pdo,$u,(int)$store['id'],body());
                    foodhubInvalidateJsonCache('catalog-vouchers.json');
                    out(201,['id'=>$created['id'],'data'=>$created]);
                }
                if(in_array($method,['PATCH','PUT'],true) && $vId){
                    $updated=CatalogVoucherService::updateMerchantVoucher($pdo,$u,(int)$store['id'],$vId,body());
                    foodhubInvalidateJsonCache('catalog-vouchers.json');
                    out(200,['ok'=>true,'data'=>$updated]);
                }
                if($method==='DELETE' && $vId){
                    $deleted=CatalogVoucherService::deleteMerchantVoucher($pdo,$u,(int)$store['id'],$vId);
                    foodhubInvalidateJsonCache('catalog-vouchers.json');
                    out(200,$deleted);
                }
            }

            if(!$store && $method==='POST') {
                if(!in_array($u['role'],['seller','admin'],true))out(403,['error'=>'Tài khoản chưa có quyền quản lý cửa hàng']);$in=body();$pdo->beginTransaction();
                $q=$pdo->prepare('SELECT id FROM merchants WHERE owner_user_id=? LIMIT 1');$q->execute([$u['id']]);$merchantId=$q->fetchColumn();
                if(!$merchantId){$q=$pdo->prepare('INSERT INTO merchants(owner_user_id,brand_name,hotline,status) VALUES(?,?,?,?)');$q->execute([$u['id'],$in['name']??'Thương hiệu mới',$in['phone']??null,'active']);$merchantId=$pdo->lastInsertId();}
                $prepInit=isset($in['avgPrepMinutes'])&&is_numeric($in['avgPrepMinutes'])?max(5,min(180,(int)$in['avgPrepMinutes'])):25;
                $q=$pdo->prepare('INSERT INTO stores(merchant_id,name,description,address_line,phone,email,open_time,close_time,avg_prep_minutes,cover_url,logo_url,status) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)');$q->execute([$merchantId,$in['name']??'Cửa hàng của tôi',$in['description']??null,$in['address']??null,$in['phone']??null,$in['email']??$u['email'],$in['openTime']??'08:00',$in['closeTime']??'22:00',$prepInit,$in['coverImage']??null,$in['avatarUrl']??null,'active']);$storeId=(int)$pdo->lastInsertId();$pdo->prepare('INSERT INTO store_staff(store_id,user_id,staff_role) VALUES(?,?,?)')->execute([$storeId,$u['id'],'owner']);$pdo->commit();foodhubInvalidateJsonCache('catalog-stores.json','catalog-dishes.json','catalog-categories');$q=$pdo->prepare("SELECT $storeFields FROM stores s WHERE s.id=?");$q->execute([$storeId]);$store=$q->fetch();
            }
            if(!$store)out(404,['error'=>'Tài khoản chưa có cửa hàng']);
            if(in_array($method,['PATCH','PUT'],true)){
                if(!StoreHoursService::canManageStore($pdo,$u,(int)$store['id'],['owner','manager']))out(403,['error'=>'Chỉ chủ quán hoặc quản lý được sửa thông tin cửa hàng']);
                $in=body();
                $prepUpd=isset($in['avgPrepMinutes'])&&is_numeric($in['avgPrepMinutes'])?max(5,min(180,(int)$in['avgPrepMinutes'])):($store['avg_prep_minutes']??25);
                $q=$pdo->prepare('UPDATE stores SET name=?,description=?,address_line=?,phone=?,email=?,open_time=?,close_time=?,avg_prep_minutes=?,cover_url=?,logo_url=?,is_open=?,order_notify=?,sound_notify=?,push_notify=?,email_notify=?,promo_notify=?,latitude=?,longitude=? WHERE id=?');
                $q->execute([$in['name']??$store['name'],$in['description']??$store['description'],$in['address']??$store['address_line'],$in['phone']??$store['phone'],$in['email']??$store['email'],$in['openTime']??$store['open_time'],$in['closeTime']??$store['close_time'],$prepUpd,$in['coverImage']??$store['cover_url'],$in['avatarUrl']??$store['logo_url'],isset($in['isOpen'])?(int)(bool)$in['isOpen']:(int)$store['is_open'],isset($in['orderNotify'])?(int)(bool)$in['orderNotify']:(int)$store['order_notify'],isset($in['soundNotify'])?(int)(bool)$in['soundNotify']:(int)$store['sound_notify'],isset($in['pushNotify'])?(int)(bool)$in['pushNotify']:(int)$store['push_notify'],isset($in['emailNotify'])?(int)(bool)$in['emailNotify']:(int)$store['email_notify'],isset($in['promoNotify'])?(int)(bool)$in['promoNotify']:(int)$store['promo_notify'],$in['latitude']??$store['latitude'],$in['longitude']??$store['longitude'],$store['id']]);
                if(is_array($in['weeklyHours']??null)||array_key_exists('closedUntil',$in)){StoreHoursService::saveStoreSchedule($pdo,$u,(int)$store['id'],$in);}
                foodhubInvalidateJsonCache('catalog-stores.json','catalog-dishes.json','catalog-categories');$q=$pdo->prepare("SELECT $storeFields FROM stores s WHERE s.id=?");$q->execute([$store['id']]);$store=$q->fetch();
            }
            $sid=(int)$store['id'];
            $weekly=array_values(StoreHoursService::getStoreWeeklySchedule($pdo,$sid,$store['open_time']??'08:00',$store['close_time']??'22:00'));
            $opState=StoreHoursService::computeOperationalStatus($pdo,$store);
            $caps=StoreHoursService::getActorCapabilities($pdo,$u,$sid);
            $hasDishPause=SchemaInspector::hasColumn($pdo,'dishes','paused_until');
            $hasDishHidden=SchemaInspector::hasColumn($pdo,'dishes','is_hidden');
            $oosSql='SELECT COUNT(*) FROM dishes WHERE store_id=? AND deleted_at IS NULL AND (is_available=0'.($hasDishPause?' OR (paused_until IS NOT NULL AND paused_until>NOW())':'').')'.($hasDishHidden?' AND is_hidden=0':'');
            $oosStmt=$pdo->prepare($oosSql);$oosStmt->execute([$sid]);$oosCount=(int)$oosStmt->fetchColumn();
            $pendAgr=0;
            if(SchemaInspector::hasTable($pdo,'store_commission_agreements')){$pa=$pdo->prepare("SELECT COUNT(*) FROM store_commission_agreements WHERE store_id=? AND status='pending_confirmation'");$pa->execute([$sid]);$pendAgr=(int)$pa->fetchColumn();}
            $unansRev=0;
            if(SchemaInspector::hasTable($pdo,'reviews') && SchemaInspector::hasColumn($pdo,'reviews','seller_reply')){$ur=$pdo->prepare("SELECT COUNT(*) FROM reviews WHERE store_id=? AND moderation_status='visible' AND (seller_reply IS NULL OR TRIM(seller_reply)='')");$ur->execute([$sid]);$unansRev=(int)$ur->fetchColumn();}
            $data=['id'=>(string)$sid,'name'=>$store['name'],'storeStatus'=>strtoupper((string)($store['status']??'active')),'rating'=>(float)$store['rating_avg'],'ratingCount'=>(int)($store['rating_count']??0),'address'=>$store['address_line']??'','deliveryTime'=>(string)($store['avg_prep_minutes']??30),'avgPrepMinutes'=>(int)($store['avg_prep_minutes']??25),'distance'=>'','description'=>$store['description']??'','coverImage'=>$store['cover_url']??'','avatarUrl'=>$store['logo_url']??'','email'=>$store['email']??'','phone'=>$store['phone']??'','openTime'=>$store['open_time']??'','closeTime'=>$store['close_time']??'','closedUntil'=>$hasClosedCols?($store['closed_until']??null):null,'closureReason'=>$hasClosedCols?($store['closure_reason']??null):null,'operationalStatus'=>$opState['operationalStatus'],'operationalStatusLabel'=>$opState['operationalStatusLabel'],'isAcceptingImmediate'=>$opState['isAcceptingImmediate'],'capabilities'=>$caps,'outOfStockDishesCount'=>$oosCount,'pendingAgreementsCount'=>$pendAgr,'unansweredReviewsCount'=>$unansRev,'serverTime'=>date('Y-m-d H:i:s'),'weeklyHours'=>$weekly,'orderNotify'=>(bool)$store['order_notify'],'soundNotify'=>(bool)$store['sound_notify'],'pushNotify'=>(bool)$store['push_notify'],'emailNotify'=>(bool)$store['email_notify'],'promoNotify'=>(bool)$store['promo_notify'],'latitude'=>$store['latitude']===null?null:(float)$store['latitude'],'longitude'=>$store['longitude']===null?null:(float)$store['longitude'],'isOpen'=>(bool)$store['is_open']];out(200,['data'=>$data]);
        }
        if($method==='GET'){
            $uLat=isset($_GET['lat'])&&is_numeric($_GET['lat'])?(float)$_GET['lat']:null;$uLng=isset($_GET['lng'])&&is_numeric($_GET['lng'])?(float)$_GET['lng']:null;
            [$limit,$offset]=foodhubPagination(100,200);
            $qSearch=trim((string)($_GET['q']??''));
            $onlyOpen=in_array(strtolower(trim((string)($_GET['onlyOpen']??''))),['1','true','yes'],true);
            $minRating=isset($_GET['minRating'])&&is_numeric($_GET['minRating'])?(float)$_GET['minRating']:null;
            $maxDistanceKm=isset($_GET['maxDistanceKm'])&&is_numeric($_GET['maxDistanceKm'])?(float)$_GET['maxDistanceKm']:null;
            $sort=strtolower(trim((string)($_GET['sort']??'recommended')));
            $hasFilters=($qSearch!==''||$onlyOpen||$minRating!==null||$maxDistanceKm!==null||$sort!=='recommended');
            foodhubDb($pdo);
            $hasClosedCols=SchemaInspector::hasColumn($pdo,'stores','closed_until');
            $storeFields='s.id,s.name,s.rating_avg,s.rating_count,s.address_line,s.avg_prep_minutes,s.latitude,s.longitude,s.description,s.cover_url,s.logo_url,s.email,s.phone,s.open_time,s.close_time,s.is_open'.($hasClosedCols?',s.closed_until,s.closure_reason':'');
            if(!$id){
                if(!$hasFilters){
                    $storePageCache='catalog-stores.json-page-'.$limit.'-'.$offset.'.json';$storePage=foodhubReadJsonCache($storePageCache,300);
                    if(!is_array($storePage)){$s=$pdo->prepare("SELECT $storeFields FROM stores s WHERE s.status='active' AND s.deleted_at IS NULL ORDER BY s.name,s.id LIMIT ? OFFSET ?");$s->bindValue(1,$limit,PDO::PARAM_INT);$s->bindValue(2,$offset,PDO::PARAM_INT);$s->execute();$storePage=$s->fetchAll();foodhubWriteJsonCache($storePageCache,$storePage);}
                } else {
                    $s=$pdo->prepare("SELECT $storeFields FROM stores s WHERE s.status='active' AND s.deleted_at IS NULL ORDER BY s.name,s.id LIMIT 200");$s->execute();$storePage=$s->fetchAll();
                }
                $rows=[];
                $qLower=$qSearch!==''?mb_strtolower($qSearch,'UTF-8'):'';
                foreach($storePage as $r){
                    $sLat=$r['latitude']===null?null:(float)$r['latitude'];$sLng=$r['longitude']===null?null:(float)$r['longitude'];
                    $km=foodhubDistanceKm($sLat,$sLng,$uLat,$uLng);$prep=$r['avg_prep_minutes']===null?null:(int)$r['avg_prep_minutes'];
                    $opState=StoreHoursService::computeOperationalStatus($pdo,$r);
                    $isAccepting=(bool)$opState['isAcceptingImmediate'];
                    if($qLower!==''){
                        $hay=mb_strtolower((string)($r['name']??'').' '.(string)($r['description']??'').' '.(string)($r['address_line']??''),'UTF-8');
                        if(!str_contains($hay,$qLower))continue;
                    }
                    if($onlyOpen && !$isAccepting)continue;
                    if($minRating!==null && (float)$r['rating_avg']<$minRating)continue;
                    if($maxDistanceKm!==null && ($km===null || $km>$maxDistanceKm))continue;
                    $rows[]=['id'=>(string)$r['id'],'name'=>$r['name'],'rating'=>(float)$r['rating_avg'],'ratingCount'=>(int)($r['rating_count']??0),'address'=>$r['address_line']??'','deliveryTime'=>$km!==null?foodhubDeliveryEstimate($km,$prep):(string)($r['avg_prep_minutes']??15),'avgPrepMinutes'=>$prep??20,'distance'=>$km!==null?number_format($km,1,'.','').' km':'','distanceKm'=>$km,'shippingFee'=>foodhubShippingFee($km,(float)($config['delivery_fee']??15000)),'description'=>$r['description']??'','coverImage'=>$r['cover_url']??'','avatarUrl'=>$r['logo_url']??'','email'=>$r['email']??'','phone'=>$r['phone']??'','openTime'=>$r['open_time']??'','closeTime'=>$r['close_time']??'','closedUntil'=>$hasClosedCols?($r['closed_until']??null):null,'operationalStatus'=>$opState['operationalStatus'],'operationalStatusLabel'=>$opState['operationalStatusLabel'],'isAcceptingImmediate'=>$isAccepting,'latitude'=>$sLat,'longitude'=>$sLng,'isOpen'=>(bool)$r['is_open']];
                }
                if($sort==='nearest'){
                    usort($rows,static fn($a,$b)=>($a['distanceKm']??999999.0)<=>($b['distanceKm']??999999.0));
                } elseif($sort==='rating'){
                    usort($rows,static fn($a,$b)=>($b['rating']<=>$a['rating'])?:($b['ratingCount']<=>$a['ratingCount']));
                }
                if($hasFilters){$rows=array_slice($rows,$offset,$limit);}
                out(200,['data'=>$rows]);
            }
            $s=$pdo->prepare("SELECT $storeFields FROM stores s WHERE s.id=? AND s.deleted_at IS NULL");$s->execute([$id]);$r=$s->fetch();
            if(!$r)out(404,['error'=>'Không tìm thấy cửa hàng']);
            $sLat=$r['latitude']===null?null:(float)$r['latitude'];$sLng=$r['longitude']===null?null:(float)$r['longitude'];$km=foodhubDistanceKm($sLat,$sLng,$uLat,$uLng);$prep=$r['avg_prep_minutes']===null?null:(int)$r['avg_prep_minutes'];
            $opState=StoreHoursService::computeOperationalStatus($pdo,$r);
            out(200,['data'=>['id'=>(string)$r['id'],'name'=>$r['name'],'rating'=>(float)$r['rating_avg'],'ratingCount'=>(int)($r['rating_count']??0),'address'=>$r['address_line']??'','deliveryTime'=>$km!==null?foodhubDeliveryEstimate($km,$prep):(string)($r['avg_prep_minutes']??15),'avgPrepMinutes'=>$prep??20,'distance'=>$km!==null?number_format($km,1,'.','').' km':'','distanceKm'=>$km,'shippingFee'=>foodhubShippingFee($km,(float)($config['delivery_fee']??15000)),'description'=>$r['description']??'','coverImage'=>$r['cover_url']??'','avatarUrl'=>$r['logo_url']??'','email'=>$r['email']??'','phone'=>$r['phone']??'','openTime'=>$r['open_time']??'','closeTime'=>$r['close_time']??'','closedUntil'=>$hasClosedCols?($r['closed_until']??null):null,'operationalStatus'=>$opState['operationalStatus'],'operationalStatusLabel'=>$opState['operationalStatusLabel'],'isAcceptingImmediate'=>(bool)$opState['isAcceptingImmediate'],'latitude'=>$sLat,'longitude'=>$sLng,'isOpen'=>(bool)$r['is_open'],'weeklyHours'=>array_values(StoreHoursService::getStoreWeeklySchedule($pdo,(int)$r['id'],$r['open_time']??'08:00',$r['close_time']??'22:00'))]]);
        }
    }
    if($resource==='dishes') {
        if($id && ctype_digit($id) && ($parts[2]??'')==='option-groups') {
            foodhubDb($pdo);
            if($method==='GET'){
                $incUnavail=($_GET['includeUnavailable']??'0')==='1';
                out(200,['data'=>DishOptionService::getDishOptionGroups($pdo,(int)$id,$incUnavail)]);
            }
            if(in_array($method,['PUT','POST','PATCH'],true)){
                $u=account($pdo,$uid);$in=body();
                $saved=DishOptionService::saveDishOptionGroups($pdo,$u,(int)$id,(array)($in['optionGroups']??[]));
                out(200,['data'=>$saved]);
            }
        }
        if($id && ctype_digit($id) && ($parts[2]??'')==='reviews') {
            $u=account($pdo,$uid);foodhubDb($pdo);
            if($method==='GET')out(200,['data'=>ReviewFavoriteService::getDishReviewsAndEligibility($pdo,$u,(int)$id)]);
            if($method==='POST'){$res=ReviewFavoriteService::createDishReview($pdo,$u,(int)$id,body());foodhubInvalidateLiveCaches();out(201,$res);}
            if($method==='PATCH' && isset($parts[3]) && ctype_digit((string)$parts[3])){$in=body();$in['reviewType']='DISH';$res=ReviewFavoriteService::updateReview($pdo,$u,(int)$parts[3],$in);foodhubInvalidateLiveCaches();out(200,$res);}
        }
        if($id==='bulk' && $method==='POST') {
            $u=account($pdo,$uid);foodhubDb($pdo);$in=body();
            $storeId=(int)($in['restaurantId']??0);
            $dishIds=array_values(array_unique(array_filter(array_map('intval',(array)($in['dishIds']??[])),static fn($v)=>$v>0)));
            if($storeId<=0||!$dishIds)out(422,['error'=>'Thiếu cửa hàng hoặc danh sách món cần cập nhật']);
            if(!StoreHoursService::hasCapability($pdo,$u,$storeId,'canManageMenu'))out(403,['error'=>'Bạn không có quyền chỉnh sửa thực đơn của cửa hàng này']);
            $hasPauseCol=SchemaInspector::hasColumn($pdo,'dishes','paused_until');
            $hasHiddenCol=SchemaInspector::hasColumn($pdo,'dishes','is_hidden');
            $hasSortCol=SchemaInspector::hasColumn($pdo,'dishes','sort_order');
            $sets=[];$params=[];
            if(array_key_exists('available',$in)){$sets[]='is_available=?';$params[]=(int)(bool)$in['available'];if($hasPauseCol && (bool)$in['available']){$sets[]='paused_until=NULL';}}
            if($hasPauseCol && array_key_exists('pausePreset',$in)){
                $preset=strtolower(trim((string)$in['pausePreset']));
                if($preset==='30m'){$sets[]='paused_until=?';$params[]=date('Y-m-d H:i:s',time()+1800);$sets[]='is_available=1';}
                elseif($preset==='end_of_day'){$sets[]='paused_until=?';$params[]=date('Y-m-d 23:59:59');$sets[]='is_available=1';}
                elseif($preset==='clear'||$preset===''){$sets[]='paused_until=NULL';}
            }
            if($hasHiddenCol && array_key_exists('isHidden',$in)){$sets[]='is_hidden=?';$params[]=(int)(bool)$in['isHidden'];if((bool)$in['isHidden']){$sets[]='is_available=0';}}
            if(array_key_exists('category',$in) && trim((string)$in['category'])!==''){
                $cat=mb_substr(trim((string)preg_replace('/\s+/u',' ',(string)$in['category'])),0,120,'UTF-8');
                $qCat=$pdo->prepare('SELECT id FROM menu_categories WHERE store_id=? AND LOWER(name)=LOWER(?) LIMIT 1');$qCat->execute([$storeId,$cat]);$mcId=$qCat->fetchColumn();
                if(!$mcId){$pdo->prepare('INSERT INTO menu_categories(store_id,name) VALUES(?,?)')->execute([$storeId,$cat]);$mcId=$pdo->lastInsertId();}
                $sets[]='menu_category_id=?';$params[]=(int)$mcId;
            }
            if($hasSortCol && is_array($in['sortOrders']??null)){
                $pdo->beginTransaction();
                $updSort=$pdo->prepare('UPDATE dishes SET sort_order=? WHERE id=? AND store_id=? AND deleted_at IS NULL');
                foreach($in['sortOrders'] as $row){if(isset($row['id'],$row['sortOrder'])){$updSort->execute([(int)$row['sortOrder'],(int)$row['id'],$storeId]);}}
                $pdo->commit();
                foodhubInvalidateJsonCache('catalog-dishes.json','catalog-categories');
                out(200,['ok'=>true,'updatedCount'=>count($in['sortOrders'])]);
            }
            if(!$sets)out(422,['error'=>'Không có thay đổi hợp lệ để cập nhật hàng loạt']);
            $marks=implode(',',array_fill(0,count($dishIds),'?'));
            $stmt=$pdo->prepare('UPDATE dishes SET '.implode(',',$sets)." WHERE store_id=? AND deleted_at IS NULL AND id IN ($marks)");
            $stmt->execute(array_merge($params,[$storeId],$dishIds));
            foodhubInvalidateJsonCache('catalog-dishes.json','catalog-categories');
            out(200,['ok'=>true,'updatedCount'=>$stmt->rowCount()]);
        }
        if($id && ctype_digit($id) && ($parts[2]??'')==='duplicate' && $method==='POST') {
            $u=account($pdo,$uid);foodhubDb($pdo);
            $q=$pdo->prepare('SELECT * FROM dishes WHERE id=? AND deleted_at IS NULL LIMIT 1');$q->execute([(int)$id]);$src=$q->fetch(PDO::FETCH_ASSOC);
            if(!$src)out(404,['error'=>'Không tìm thấy món cần nhân bản']);
            $storeId=(int)$src['store_id'];
            if(!StoreHoursService::hasCapability($pdo,$u,$storeId,'canManageMenu'))out(403,['error'=>'Bạn không có quyền nhân bản món của cửa hàng này']);
            $newName=mb_substr(trim((string)$src['name']).' (Bản sao)',0,180,'UTF-8');
            $pdo->beginTransaction();
            $ins=$pdo->prepare('INSERT INTO dishes(store_id,platform_category_id,menu_category_id,name,description,image_url,price,is_available,stock_quantity,prep_minutes) VALUES(?,?,?,?,?,?,?,?,?,?)');
            $ins->execute([$storeId,$src['platform_category_id'],$src['menu_category_id'],$newName,$src['description'],$src['image_url'],$src['price'],(int)$src['is_available'],$src['stock_quantity'],$src['prep_minutes']]);
            $newDishId=(int)$pdo->lastInsertId();
            $optGroups=DishOptionService::getDishOptionGroups($pdo,(int)$id,true);
            if($optGroups){
                $cloneGroups=[];
                foreach($optGroups as $g){
                    $cloneOpts=[];
                    foreach(($g['options']??[]) as $o){$cloneOpts[]=['name'=>$o['name'],'extraPrice'=>$o['extraPrice'],'available'=>$o['available']];}
                    $cloneGroups[]=['name'=>$g['name'],'minSelect'=>$g['minSelect'],'maxSelect'=>$g['maxSelect'],'options'=>$cloneOpts];
                }
                DishOptionService::saveDishOptionGroups($pdo,$u,$newDishId,$cloneGroups);
            }
            $pdo->commit();
            foodhubInvalidateJsonCache('catalog-dishes.json','catalog-categories');
            out(201,['id'=>(string)$newDishId,'name'=>$newName]);
        }
        if($method==='DELETE') {
            $u=account($pdo,$uid);foodhubDb($pdo);if(!$id||!ctype_digit($id))out(400,['error'=>'ID món không hợp lệ']);
            $q=$pdo->prepare('SELECT d.store_id FROM dishes d WHERE d.id=? AND d.deleted_at IS NULL');$q->execute([$id]);$dish=$q->fetch();
            if(!$dish)out(404,['error'=>'Không tìm thấy món']);
            if(!StoreHoursService::hasCapability($pdo,$u,(int)$dish['store_id'],'canManageMenu'))out(403,['error'=>'Bạn không có quyền xóa món của cửa hàng này']);
            $pdo->prepare('UPDATE dishes SET deleted_at=NOW(),is_available=0 WHERE id=?')->execute([$id]);
            foodhubInvalidateJsonCache('catalog-dishes.json','catalog-categories');
            out(200,['ok'=>true]);
        }
        if($method==='GET'){
            $includeUnavailable=($_GET['includeUnavailable']??'0')==='1';
            [$limit,$offset]=foodhubPagination(100,200);
            if(!$includeUnavailable){
                if($id!==null){
                    if(!ctype_digit($id))out(400,['error'=>'ID món không hợp lệ']);
                    foodhubDb($pdo);
                    $q=$pdo->prepare("SELECT d.id,d.name,d.price,d.image_url,d.menu_category_id,d.platform_category_id,d.description,d.is_available,d.stock_quantity,d.prep_minutes,d.store_id,d.rating_avg,d.rating_count,mc.name AS menu_category_name,s.name AS restaurant_name,s.address_line AS restaurant_address,s.logo_url AS restaurant_logo,s.is_open AS restaurant_open,s.rating_avg AS store_rating_avg,s.rating_count AS store_rating_count FROM dishes d JOIN stores s ON s.id=d.store_id LEFT JOIN menu_categories mc ON mc.id=d.menu_category_id WHERE d.id=? AND d.deleted_at IS NULL AND s.status='active' LIMIT 1");
                    $q->execute([$id]);$r=$q->fetch();
                    if(!$r)out(404,['error'=>'Không tìm thấy món ăn']);
                    $optionGroups=DishOptionService::getDishOptionGroups($pdo,(int)$r['id'],false);
                    out(200,['data'=>['id'=>(string)$r['id'],'name'=>$r['name'],'price'=>(float)$r['price'],'imageUrl'=>$r['image_url']??'','category'=>$r['menu_category_name']??(string)($r['platform_category_id']??''),'description'=>$r['description']??'','available'=>(bool)$r['is_available'],'stockQuantity'=>$r['stock_quantity']!==null?(int)$r['stock_quantity']:null,'prepMinutes'=>$r['prep_minutes']!==null?(int)$r['prep_minutes']:null,'restaurantId'=>(string)$r['store_id'],'restaurantName'=>$r['restaurant_name']??'','restaurantAddress'=>$r['restaurant_address']??'','restaurantLogo'=>$r['restaurant_logo']??'','restaurantOpen'=>(bool)$r['restaurant_open'],'restaurantRating'=>(float)($r['store_rating_avg']??0),'restaurantRatingCount'=>(int)($r['store_rating_count']??0),'ratingAvg'=>(float)($r['rating_avg']??0),'ratingCount'=>(int)($r['rating_count']??0),'optionGroups'=>$optionGroups]]);
                }
                $storeId=(int)($_GET['restaurantId']??0);
                $catParam=isset($_GET['category'])?trim((string)$_GET['category']):'';
                $qSearch=trim((string)($_GET['q']??''));
                $minPrice=isset($_GET['minPrice'])&&is_numeric($_GET['minPrice'])?(float)$_GET['minPrice']:null;
                $maxPrice=isset($_GET['maxPrice'])&&is_numeric($_GET['maxPrice'])?(float)$_GET['maxPrice']:null;
                $onlyOpen=in_array(strtolower(trim((string)($_GET['onlyOpen']??''))),['1','true','yes'],true);
                $minRating=isset($_GET['minRating'])&&is_numeric($_GET['minRating'])?(float)$_GET['minRating']:null;
                $sort=strtolower(trim((string)($_GET['sort']??'recommended')));
                $hasSearchFilters=($qSearch!==''||$minPrice!==null||$maxPrice!==null||$onlyOpen||$minRating!==null||$sort!=='recommended');
                foodhubDb($pdo);
                $hasPauseCol=SchemaInspector::hasColumn($pdo,'dishes','paused_until');
                $hasHiddenCol=SchemaInspector::hasColumn($pdo,'dishes','is_hidden');
                $hasSortCol=SchemaInspector::hasColumn($pdo,'dishes','sort_order');
                $extraFilter=($hasHiddenCol?' AND d.is_hidden=0':'').($hasPauseCol?' AND (d.paused_until IS NULL OR d.paused_until<=NOW())':'');
                $sql="SELECT d.id,d.name,d.price,d.image_url,d.menu_category_id,d.platform_category_id,d.description,d.is_available,d.store_id,d.rating_avg,d.rating_count,mc.name AS menu_category_name,s.name AS restaurant_name,s.is_open AS restaurant_open FROM dishes d JOIN stores s ON s.id=d.store_id LEFT JOIN menu_categories mc ON mc.id=d.menu_category_id WHERE d.deleted_at IS NULL AND s.status='active' AND d.is_available=1$extraFilter";$params=[];
                if($storeId){$sql.=' AND d.store_id=?';$params[]=$storeId;}
                if($catParam!==''){if(ctype_digit($catParam)){$sql.=' AND (d.platform_category_id=? OR d.menu_category_id=?)';$params[]=(int)$catParam;$params[]=(int)$catParam;}else{$sql.=' AND LOWER(mc.name)=LOWER(?)';$params[]=$catParam;}}
                if($qSearch!==''){$like='%'.mb_strtolower($qSearch,'UTF-8').'%';$sql.=' AND (LOWER(d.name) LIKE ? OR LOWER(COALESCE(d.description,\'\')) LIKE ? OR LOWER(s.name) LIKE ?)';$params[]=$like;$params[]=$like;$params[]=$like;}
                if($minPrice!==null){$sql.=' AND d.price>=?';$params[]=$minPrice;}
                if($maxPrice!==null){$sql.=' AND d.price<=?';$params[]=$maxPrice;}
                if($onlyOpen){$sql.=' AND s.is_open=1';}
                if($minRating!==null){$sql.=' AND d.rating_avg>=?';$params[]=$minRating;}
                $orderBy=match($sort){
                    'price_asc'=>'d.price ASC, d.id DESC',
                    'price_desc'=>'d.price DESC, d.id DESC',
                    'rating'=>'d.rating_avg DESC, d.rating_count DESC, d.id DESC',
                    default=>($hasSortCol?'d.sort_order ASC,':'').'d.created_at DESC,d.id DESC',
                };
                $sql.=" ORDER BY $orderBy LIMIT ? OFFSET ?";
                $dishPage=null;
                $dishPageCache='catalog-dishes.json-page-'.hash('sha256',serialize([$storeId,$catParam,$limit,$offset])).'.json';
                if(!$hasSearchFilters){$dishPage=foodhubReadJsonCache($dishPageCache,300);}
                if(!is_array($dishPage)){$q=$pdo->prepare($sql);foreach($params as $i=>$param)$q->bindValue($i+1,$param,is_int($param)?PDO::PARAM_INT:PDO::PARAM_STR);$q->bindValue(count($params)+1,$limit,PDO::PARAM_INT);$q->bindValue(count($params)+2,$offset,PDO::PARAM_INT);$q->execute();$dishPage=$q->fetchAll();if(!$hasSearchFilters){foodhubWriteJsonCache($dishPageCache,$dishPage);}}
                $reqOptDishIds=[];
                if($dishPage && SchemaInspector::hasTable($pdo,'dish_option_groups') && SchemaInspector::hasTable($pdo,'option_groups')){
                    $dIds=array_values(array_unique(array_map(static fn($row)=>(int)$row['id'],$dishPage)));
                    $marks=implode(',',array_fill(0,count($dIds),'?'));
                    $rq=$pdo->prepare("SELECT DISTINCT dog.dish_id FROM dish_option_groups dog JOIN option_groups og ON og.id=dog.option_group_id WHERE dog.dish_id IN ($marks) AND og.min_select>0");
                    $rq->execute($dIds);
                    foreach($rq->fetchAll(PDO::FETCH_COLUMN) as $didVal){$reqOptDishIds[(int)$didVal]=true;}
                }
                $rows=[];foreach($dishPage as $r){$did=(int)$r['id'];$rows[]=['id'=>(string)$did,'name'=>$r['name'],'price'=>(float)$r['price'],'imageUrl'=>$r['image_url']??'','category'=>$r['menu_category_name']??(string)($r['platform_category_id']??''),'description'=>$r['description']??'','available'=>(bool)$r['is_available'],'restaurantId'=>(string)$r['store_id'],'restaurantName'=>$r['restaurant_name']??'','restaurantOpen'=>(bool)($r['restaurant_open']??true),'hasRequiredOptions'=>isset($reqOptDishIds[$did]),'ratingAvg'=>(float)($r['rating_avg']??0),'ratingCount'=>(int)($r['rating_count']??0)];}
                out(200,['data'=>$rows]);
            }
            $storeId=(int)($_GET['restaurantId']??0);
            $u=account($pdo,$uid);foodhubDb($pdo);
            if($storeId>0 && !StoreHoursService::canManageStore($pdo,$u,$storeId,['owner','manager','staff']))out(403,['error'=>'Bạn không quản lý cửa hàng này']);
            elseif($storeId===0 && $u['role']!=='admin')out(403,['error'=>'Thiếu mã cửa hàng']);
            $hasPauseCol=SchemaInspector::hasColumn($pdo,'dishes','paused_until');
            $hasHiddenCol=SchemaInspector::hasColumn($pdo,'dishes','is_hidden');
            $hasSortCol=SchemaInspector::hasColumn($pdo,'dishes','sort_order');
            $extraCols=($hasPauseCol?',d.paused_until':'').($hasHiddenCol?',d.is_hidden':'').($hasSortCol?',d.sort_order':'');
            $sql="SELECT d.id,d.name,d.price,d.image_url,d.platform_category_id,d.description,d.is_available,d.stock_quantity,d.prep_minutes,d.store_id,d.created_at,mc.name AS menu_category_name$extraCols FROM dishes d JOIN stores s ON s.id=d.store_id LEFT JOIN menu_categories mc ON mc.id=d.menu_category_id WHERE d.deleted_at IS NULL AND s.status='active'";
            $params=[];if($storeId){$sql.=' AND d.store_id=?';$params[]=$storeId;}
            if(isset($_GET['category']) && trim((string)$_GET['category'])!==''){$catParam=trim((string)$_GET['category']);if(ctype_digit($catParam)){$sql.=' AND (d.platform_category_id=? OR d.menu_category_id=?)';$params[]=(int)$catParam;$params[]=(int)$catParam;}else{$sql.=' AND LOWER(mc.name)=LOWER(?)';$params[]=$catParam;}}
            $sql.=' ORDER BY '.($hasSortCol?'d.sort_order ASC,':'').'d.created_at DESC,d.id DESC LIMIT ? OFFSET ?';$s=$pdo->prepare($sql);foreach($params as $i=>$param)$s->bindValue($i+1,$param,is_int($param)?PDO::PARAM_INT:PDO::PARAM_STR);$s->bindValue(count($params)+1,$limit,PDO::PARAM_INT);$s->bindValue(count($params)+2,$offset,PDO::PARAM_INT);$s->execute();$dishRows=$s->fetchAll();
            $optGroupsByDish=DishOptionService::getOptionGroupsForDishes($pdo,array_column($dishRows,'id'),true);
            $rows=[];
            foreach($dishRows as $r){
                $did=(int)$r['id'];
                $pausedUntil=$hasPauseCol&&!empty($r['paused_until'])&&strtotime((string)$r['paused_until'])>time()?(string)$r['paused_until']:null;
                $rows[]=['id'=>(string)$did,'name'=>$r['name'],'price'=>(float)$r['price'],'imageUrl'=>$r['image_url']??'','category'=>$r['menu_category_name']??(string)($r['platform_category_id']??''),'description'=>$r['description']??'','available'=>(bool)$r['is_available'],'pausedUntil'=>$pausedUntil,'isHidden'=>$hasHiddenCol?(bool)$r['is_hidden']:false,'sortOrder'=>$hasSortCol?(int)$r['sort_order']:0,'stockQuantity'=>$r['stock_quantity']!==null?(int)$r['stock_quantity']:null,'prepMinutes'=>$r['prep_minutes']!==null?(int)$r['prep_minutes']:null,'restaurantId'=>(string)$r['store_id'],'optionGroups'=>$optGroupsByDish[$did]??[]];
            }
            out(200,['data'=>$rows]);
        }
        if(in_array($method,['POST','PUT','PATCH'],true)) {
            $in=body();$storeId=(int)($in['restaurantId']??0);$u=account($pdo,$uid);foodhubDb($pdo);
            if($u['role']!=='seller' && $u['role']!=='admin')out(403,['error'=>'Chỉ tài khoản cửa hàng được quản lý món']);
            if(!StoreHoursService::hasCapability($pdo,$u,$storeId,'canManageMenu'))out(403,['error'=>'Bạn không có quyền chỉnh sửa thực đơn của cửa hàng này']);
            $catId=null;$menuCatId=null;$cat=mb_substr(trim((string)preg_replace('/\s+/u',' ',(string)($in['category']??''))),0,120,'UTF-8');
            if($cat===''){$cat='Món chính';}
            if(ctype_digit($cat)){$catId=(int)$cat;}
            else{$q=$pdo->prepare('SELECT id FROM menu_categories WHERE store_id=? AND LOWER(name)=LOWER(?) LIMIT 1');$q->execute([$storeId,$cat]);$menuCatId=$q->fetchColumn();if(!$menuCatId){$q=$pdo->prepare('INSERT INTO menu_categories(store_id,name) VALUES(?,?)');$q->execute([$storeId,$cat]);$menuCatId=$pdo->lastInsertId();}}
            $name=trim((string)($in['name']??''));$price=max(0,(float)($in['price']??0));$image=$in['imageUrl']??null;$desc=$in['description']??null;$available=(int)(bool)($in['available']??true);
            $stockQty=array_key_exists('stockQuantity',$in)&&$in['stockQuantity']!==null&&$in['stockQuantity']!==''?max(0,(int)$in['stockQuantity']):null;
            $prepMins=array_key_exists('prepMinutes',$in)&&$in['prepMinutes']!==null&&$in['prepMinutes']!==''?max(1,min(180,(int)$in['prepMinutes'])):null;
            $hasPauseCol=SchemaInspector::hasColumn($pdo,'dishes','paused_until');
            $hasHiddenCol=SchemaInspector::hasColumn($pdo,'dishes','is_hidden');
            $hasSortCol=SchemaInspector::hasColumn($pdo,'dishes','sort_order');
            $pausedUntilVal=null;
            if($hasPauseCol){
                $pPreset=strtolower(trim((string)($in['pausePreset']??'')));
                if($pPreset==='30m'){$pausedUntilVal=date('Y-m-d H:i:s',time()+1800);}
                elseif($pPreset==='end_of_day'){$pausedUntilVal=date('Y-m-d 23:59:59');}
                elseif(array_key_exists('pausedUntil',$in)&&!empty($in['pausedUntil'])){$ts=strtotime((string)$in['pausedUntil']);$pausedUntilVal=$ts!==false?date('Y-m-d H:i:s',$ts):null;}
            }
            $isHiddenVal=$hasHiddenCol&&array_key_exists('isHidden',$in)?(int)(bool)$in['isHidden']:null;
            $sortOrderVal=$hasSortCol&&array_key_exists('sortOrder',$in)&&is_numeric($in['sortOrder'])?(int)$in['sortOrder']:null;
            if($method==='POST'){
                $idemKey=trim((string)($in['idempotencyKey']??''));
                if($idemKey!==''){
                    $idemCache='dish-idem-'.hash('sha256',$storeId.':'.$idemKey).'.json';
                    $cachedId=foodhubReadJsonCache($idemCache,120);
                    if(is_array($cachedId)&&!empty($cachedId['id']))out(200,['id'=>(string)$cachedId['id'],'idempotentReplay'=>true]);
                }
                $q=$pdo->prepare('INSERT INTO dishes(store_id,platform_category_id,menu_category_id,name,description,image_url,price,is_available,stock_quantity,prep_minutes) VALUES(?,?,?,?,?,?,?,?,?,?)');
                $q->execute([$storeId,$catId,$menuCatId,$name,$desc,$image,$price,$available,$stockQty,$prepMins]);
                $newDishId=(int)$pdo->lastInsertId();
                if($hasHiddenCol&&$isHiddenVal!==null){$pdo->prepare('UPDATE dishes SET is_hidden=? WHERE id=?')->execute([$isHiddenVal,$newDishId]);}
                if($hasSortCol&&$sortOrderVal!==null){$pdo->prepare('UPDATE dishes SET sort_order=? WHERE id=?')->execute([$sortOrderVal,$newDishId]);}
                if(is_array($in['optionGroups']??null)){DishOptionService::saveDishOptionGroups($pdo,$u,$newDishId,$in['optionGroups']);}
                if($idemKey!==''){foodhubWriteJsonCache('dish-idem-'.hash('sha256',$storeId.':'.$idemKey).'.json',['id'=>(string)$newDishId]);}
                foodhubInvalidateJsonCache('catalog-dishes.json','catalog-categories');
                out(201,['id'=>(string)$newDishId]);
            }
            if(!$id||!ctype_digit($id))out(400,['error'=>'ID món không hợp lệ']);
            if(array_key_exists('stockQuantity',$in)||array_key_exists('prepMinutes',$in)){
                $q=$pdo->prepare('UPDATE dishes SET name=?,platform_category_id=?,menu_category_id=?,description=?,image_url=?,price=?,is_available=?,stock_quantity=?,prep_minutes=? WHERE id=? AND store_id=?');
                $q->execute([$name,$catId,$menuCatId,$desc,$image,$price,$available,$stockQty,$prepMins,$id,$storeId]);
            } else {
                $q=$pdo->prepare('UPDATE dishes SET name=?,platform_category_id=?,menu_category_id=?,description=?,image_url=?,price=?,is_available=? WHERE id=? AND store_id=?');
                $q->execute([$name,$catId,$menuCatId,$desc,$image,$price,$available,$id,$storeId]);
            }
            if($hasPauseCol && (array_key_exists('pausePreset',$in)||array_key_exists('pausedUntil',$in)||($available===1 && !array_key_exists('pausePreset',$in)))){
                $pdo->prepare('UPDATE dishes SET paused_until=? WHERE id=? AND store_id=?')->execute([$pausedUntilVal,$id,$storeId]);
            }
            if($hasHiddenCol && $isHiddenVal!==null){$pdo->prepare('UPDATE dishes SET is_hidden=? WHERE id=? AND store_id=?')->execute([$isHiddenVal,$id,$storeId]);}
            if($hasSortCol && $sortOrderVal!==null){$pdo->prepare('UPDATE dishes SET sort_order=? WHERE id=? AND store_id=?')->execute([$sortOrderVal,$id,$storeId]);}
            if(is_array($in['optionGroups']??null)){DishOptionService::saveDishOptionGroups($pdo,$u,(int)$id,$in['optionGroups']);}
            foodhubInvalidateJsonCache('catalog-dishes.json','catalog-categories');out(200,['ok'=>true]);
        }
    }
    if($resource==='platform-categories') {
        $u=account($pdo,$uid);foodhubDb($pdo);
        if($method==='GET')out(200,['data'=>CatalogVoucherService::listPlatformCategories($pdo,$u)]);
        if($method==='POST'){
            $created=CatalogVoucherService::createPlatformCategory($pdo,$u,body());
            foodhubInvalidateJsonCache('catalog-categories');
            out(201,['id'=>$created['id'],'data'=>$created]);
        }
        if(in_array($method,['PATCH','PUT'],true) && $id && ctype_digit($id)){
            $updated=CatalogVoucherService::updatePlatformCategory($pdo,$u,(int)$id,body());
            foodhubInvalidateJsonCache('catalog-categories');
            out(200,['ok'=>true,'data'=>$updated]);
        }
        if($method==='DELETE' && $id && ctype_digit($id)){
            $deleted=CatalogVoucherService::deletePlatformCategory($pdo,$u,(int)$id);
            foodhubInvalidateJsonCache('catalog-categories');
            out(200,$deleted);
        }
    }
    if($resource==='categories' && $method==='GET') {
        $storeId=(int)($_GET['restaurantId']??0);
        [$limit,$offset]=foodhubPagination(100,200);
        $catCache='catalog-categories-'.$storeId.'-'.$limit.'-'.$offset.'.json';
        $cachedCats=foodhubReadJsonCache($catCache,90);
        if(is_array($cachedCats))out(200,['data'=>array_slice($cachedCats,$offset,$limit)]);
        foodhubDb($pdo);
        $sql="SELECT mc.name,COUNT(d.id) AS dish_count FROM menu_categories mc JOIN stores s ON s.id=mc.store_id LEFT JOIN dishes d ON d.menu_category_id=mc.id AND d.deleted_at IS NULL AND d.is_available=1 WHERE mc.is_active=1 AND s.deleted_at IS NULL AND s.status='active'";
        $params=[];if($storeId){$sql.=' AND mc.store_id=?';$params[]=$storeId;}
        $sql.=' GROUP BY mc.name ORDER BY dish_count DESC,mc.name ASC LIMIT ? OFFSET ?';
        $q=$pdo->prepare($sql);foreach($params as $i=>$param)$q->bindValue($i+1,$param,PDO::PARAM_INT);$q->bindValue(count($params)+1,$limit,PDO::PARAM_INT);$q->bindValue(count($params)+2,$offset,PDO::PARAM_INT);$q->execute();
        $rows=[];foreach($q as $r)$rows[]=['name'=>$r['name'],'dishCount'=>(int)$r['dish_count']];
        foodhubWriteJsonCache($catCache,$rows);
        out(200,['data'=>$rows]);
    }
    if($resource==='promotions' || $resource==='vouchers') {
        $u=account($pdo,$uid);
        if($method==='GET'){
            if($u['role']!=='admin'){
                $cachedVouchers=foodhubReadJsonCache('catalog-vouchers.json',60);
                if(is_array($cachedVouchers))out(200,['data'=>$cachedVouchers]);
            }
            foodhubDb($pdo);
            $sql='SELECT * FROM vouchers';if($u['role']!=='admin')$sql.=' WHERE is_active=1 AND (starts_at IS NULL OR starts_at<=NOW()) AND (ends_at IS NULL OR ends_at>=NOW())';$sql.=' ORDER BY created_at DESC';$s=$pdo->query($sql);$rows=[];foreach($s as $r){$fSrc=strtoupper((string)($r['funding_source']??(($r['store_id']??null)!==null?'merchant':'platform')));$rows[]=['id'=>(string)$r['id'],'storeId'=>$r['store_id']===null?null:(string)$r['store_id'],'fundingSource'=>$fSrc,'code'=>$r['code'],'imageUrl'=>$r['image_url']??'','type'=>$r['discount_type'],'value'=>(float)$r['discount_value'],'maxDiscount'=>(float)($r['max_discount']??0),'minOrderValue'=>(float)$r['min_order_amount'],'usageCount'=>(int)$r['used_count'],'usageLimit'=>(int)($r['usage_limit']??0),'description'=>$r['description']??'','title'=>$r['title'],'status'=>$r['is_active']?'active':'expired','startDate'=>$r['starts_at'],'endDate'=>$r['ends_at']];}
            if($u['role']!=='admin')foodhubWriteJsonCache('catalog-vouchers.json',$rows);
            out(200,['data'=>$rows]);
        }
        foodhubDb($pdo);
        if($u['role']!=='admin')out(403,['error'=>'Chỉ admin được quản lý voucher']);
        if($method==='POST'){$in=body();$stId=isset($in['storeId'])&&$in['storeId']!==''?(int)$in['storeId']:null;$fSrc=strtolower(trim((string)($in['fundingSource']??($stId!==null?'merchant':'platform'))));if(!in_array($fSrc,['platform','merchant'],true))$fSrc='platform';if(SchemaInspector::hasColumn($pdo,'vouchers','funding_source')){$q=$pdo->prepare('INSERT INTO vouchers(store_id,funding_source,code,title,description,discount_type,discount_value,max_discount,min_order_amount,usage_limit,used_count,starts_at,ends_at,is_active) VALUES(?,?,?,?,?,?,?,?,?,?,0,?,?,?)');$q->execute([$stId,$fSrc,$in['code']??'',$in['title']??'',$in['description']??null,$in['type']??'percentage',(float)($in['value']??0),$in['maxDiscount']??null,(float)($in['minOrderValue']??0),isset($in['usageLimit'])?(int)$in['usageLimit']:null,$in['startDate']??null,$in['endDate']??null,($in['status']??'active')==='active'?1:0]);}else{$q=$pdo->prepare('INSERT INTO vouchers(store_id,code,title,description,discount_type,discount_value,max_discount,min_order_amount,usage_limit,used_count,starts_at,ends_at,is_active) VALUES(?,?,?,?,?,?,?,?,?,0,?,?,?)');$q->execute([$stId,$in['code']??'',$in['title']??'',$in['description']??null,$in['type']??'percentage',(float)($in['value']??0),$in['maxDiscount']??null,(float)($in['minOrderValue']??0),isset($in['usageLimit'])?(int)$in['usageLimit']:null,$in['startDate']??null,$in['endDate']??null,($in['status']??'active')==='active'?1:0]);}foodhubInvalidateJsonCache('catalog-vouchers.json');out(201,['id'=>(string)$pdo->lastInsertId()]);}
        if($method==='PATCH' && $id){$in=body();if(isset($in['status'])){$q=$pdo->prepare('UPDATE vouchers SET is_active=? WHERE id=?');$q->execute([$in['status']==='active'?1:0,$id]);}foodhubInvalidateJsonCache('catalog-vouchers.json');out(200,['ok'=>true]);}
        if($method==='DELETE' && $id){$q=$pdo->prepare('DELETE FROM vouchers WHERE id=?');$q->execute([$id]);foodhubInvalidateJsonCache('catalog-vouchers.json');out(200,['ok'=>true]);}
    }
    if($resource==='activity_logs') {
        $u=account($pdo,$uid);foodhubDb($pdo);
        if($method==='POST'){$in=body();$storeId=isset($in['storeId'])?(int)$in['storeId']:null;if($storeId===null){$q=$pdo->prepare('SELECT s.id FROM stores s JOIN merchants m ON m.id=s.merchant_id WHERE m.owner_user_id=? ORDER BY s.id LIMIT 1');$q->execute([$u['id']]);$storeId=$q->fetchColumn()?:null;}$q=$pdo->prepare('INSERT INTO activity_logs(actor_user_id,store_id,type,title,description,details) VALUES(?,?,?,?,?,?)');$q->execute([$u['id'],$storeId,$in['type']??'general',$in['title']??'Hoạt động',$in['description']??null,$in['details']??null]);out(201,['id'=>(string)$pdo->lastInsertId()]);}
        if($method==='GET'){$sql='SELECT a.* FROM activity_logs a';$args=[];if($u['role']==='seller'){$sql.=' JOIN stores s ON s.id=a.store_id JOIN merchants m ON m.id=s.merchant_id WHERE m.owner_user_id=?';$args[]=$u['id'];}elseif($u['role']!=='admin'){$sql.=' WHERE a.actor_user_id=?';$args[]=$u['id'];}$sql.=' ORDER BY a.created_at DESC LIMIT 200';$q=$pdo->prepare($sql);$q->execute($args);$rows=[];foreach($q as $r)$rows[]=['id'=>(string)$r['id'],'title'=>$r['title'],'description'=>$r['description']??'','details'=>$r['details']??'','type'=>$r['type'],'timestamp'=>strtotime($r['created_at'])*1000,'imageUrl'=>''];out(200,['data'=>$rows]);}
    }
    if($resource==='payments') {
        $u=account($pdo,$uid);foodhubDb($pdo);
        if($method==='POST' && $id==='create-link'){
            $in=body();
            $res=PaymentRefundService::createOrReusePayosLink($pdo,$config,$u,(int)($in['orderId']??0),!empty($in['forceNew']));
            out(200,$res);
        }
        if($method==='GET'){
            $rows=PaymentRefundService::listPayments($pdo,$u,$uid,$_GET);
            out(200,['data'=>$rows]);
        }
        if($method==='POST'){
            $in=body();$orderId=(int)($in['orderId']??0);
            $q=$pdo->prepare('SELECT id,total_amount,status FROM orders WHERE id=? AND customer_id=? AND payment_method=\'payos\'');$q->execute([$orderId,$u['id']]);$order=$q->fetch();
            if(!$order)out(404,['error'=>'Không tìm thấy đơn thanh toán']);
            if($order['status']==='cancelled')out(409,['error'=>'Đơn hàng đã hủy']);
            if(abs((float)$order['total_amount']-(float)($in['amount']??0))>0.01)out(422,['error'=>'Số tiền thanh toán không khớp đơn hàng']);
            $q=$pdo->prepare('UPDATE payments SET payment_link_id=?,checkout_url=?,status=\'processing\' WHERE order_id=? AND provider=\'payos\' AND status NOT IN (\'paid\',\'refunded\')');
            $q->execute([$in['paymentLinkId']??null,$in['checkoutUrl']??null,$orderId]);
            foodhubInvalidateLiveCaches();
            out(200,['ok'=>true]);
        }
    }
    if($resource==='refund-requests') {
        $u=account($pdo,$uid);foodhubDb($pdo);
        if($method==='GET')out(200,['data'=>PaymentRefundService::listRefundRequests($pdo,$u,$_GET)]);
        if($method==='POST'){$res=PaymentRefundService::createManualRefundRequest($pdo,$u,body());foodhubInvalidateLiveCaches();out(201,$res);}
        if($method==='PATCH' && $id && ctype_digit($id)){$res=PaymentRefundService::processRefundRequest($pdo,$config,$u,(int)$id,body());foodhubInvalidateLiveCaches();out(200,$res);}
    }
    if($resource==='notifications') {
        $u=account($pdo,$uid);foodhubDb($pdo);
        if($method==='GET'){$q=$pdo->prepare('SELECT * FROM notifications WHERE user_id=? ORDER BY created_at DESC LIMIT 200');$q->execute([$u['id']]);$rows=[];foreach($q as $r)$rows[]=['id'=>(string)$r['id'],'title'=>$r['title'],'content'=>$r['body'],'time'=>$r['created_at'],'type'=>str_contains((string)$r['type'],'order')?'order':'system','isRead'=>(bool)$r['is_read'],'orderId'=>isset($r['related_order_id'])&&$r['related_order_id']!==null?(string)$r['related_order_id']:null];out(200,['data'=>$rows]);}
        if($method==='POST' && $id==='test'){
            $in=body();
            $title=trim((string)($in['title']??'FoodHub — Kiểm tra thông báo đẩy'));
            $msg=trim((string)($in['body']??'Thiết bị Android của bạn đã kết nối thành công với thông báo đẩy FoodHub theo thời gian thực!'));
            $stats=notifyUser($pdo,$config,(int)$u['id'],null,'system_test',$title,$msg);
            $summaryMsg=$stats['tokensFound']===0
                ?'Tài khoản chưa có thiết bị nào đăng ký mã thông báo (FCM token). Hãy cấp quyền Thông báo và thử lại.'
                :($stats['sent']>0
                    ?"Đã gửi thông báo đẩy tới {$stats['sent']}/{$stats['tokensFound']} thiết bị của bạn."
                    :(!$stats['oauthReady']
                        ?'Máy chủ chưa lấy được quyền OAuth FCM.'
                        :'Gửi FCM chưa thành công (token thiết bị có thể đã cũ và vừa được dọn sạch). Hãy thử lại sau 2 giây.'));
            out(200,['ok'=>$stats['sent']>0,'data'=>array_merge($stats,['message'=>$summaryMsg])]);
        }
        if($method==='PATCH' && $id==='read-all'){$pdo->prepare('UPDATE notifications SET is_read=1,read_at=NOW() WHERE user_id=? AND is_read=0')->execute([$u['id']]);out(200,['ok'=>true]);}
        if($method==='PATCH' && $id){$pdo->prepare('UPDATE notifications SET is_read=1,read_at=NOW() WHERE id=? AND user_id=?')->execute([$id,$u['id']]);out(200,['ok'=>true]);}
    }
    if($resource==='drivers'){
        $u=account($pdo,$uid);
        if($id==='me' && ($parts[2]??'')==='ledger' && $method==='GET'){
            $ledCache='live-driver-ledger-'.$u['id'].'.json';
            $cachedLed=foodhubReadJsonCache($ledCache,45);
            if(is_array($cachedLed))out(200,['data'=>$cachedLed]);
            foodhubDb($pdo);
            $ledData=ShipperLedgerService::getDriverLedgerReport($pdo,$u,null,$config);
            foodhubWriteJsonCache($ledCache,$ledData);
            out(200,['data'=>$ledData]);
        }
        if($id==='ledger' && $method==='GET'){
            foodhubDb($pdo);
            $targetDrv=isset($_GET['driverId'])&&ctype_digit((string)$_GET['driverId'])?(int)$_GET['driverId']:null;
            out(200,['data'=>ShipperLedgerService::getDriverLedgerReport($pdo,$u,$targetDrv,$config)]);
        }
        if($id==='reconcile' && $method==='POST'){
            foodhubDb($pdo);
            $res=ShipperLedgerService::recordAdminReconciliation($pdo,$u,body());
            foodhubInvalidateLiveCaches();
            out(200,$res);
        }
        if($id==='me'){
            if($u['role']!=='driver')out(403,['error'=>'Tài khoản không phải shipper']);
            $drvMeCache='live-driver-me-'.$u['id'].'.json';
            if($method==='GET'){
                $cachedMe=foodhubReadJsonCache($drvMeCache,60);
                if(is_array($cachedMe))out(200,['data'=>$cachedMe]);
            }
            foodhubDb($pdo);
            $pdo->prepare('INSERT IGNORE INTO drivers(user_id,work_status) VALUES(?,?)')->execute([$u['id'],'offline']);
            $q=$pdo->prepare('SELECT * FROM drivers WHERE user_id=?');$q->execute([$u['id']]);$d=$q->fetch();
            if($method==='GET'){
                $drvRating=ReviewFavoriteService::getDriverRatingSummary($pdo,(int)$d['id']);
                $payload=['id'=>(string)$d['id'],'userId'=>$uid,'vehicleName'=>$d['vehicle_model']??'','vehicleType'=>$d['vehicle_type']??'','isAvailable'=>$d['work_status']==='available','workStatus'=>$d['work_status'],'completedTrips'=>(int)$d['completed_trips'],'ratingAvg'=>$drvRating['ratingCount']>0?$drvRating['ratingAvg']:(float)($d['rating_avg']??0),'ratingCount'=>$drvRating['ratingCount']];
                foodhubWriteJsonCache($drvMeCache,$payload);
                out(200,['data'=>$payload]);
            }
            if($method==='PATCH'){
                $in=body();
                if(array_key_exists('isAvailable',$in) && !(bool)$in['isAvailable'] && $d['work_status']==='busy'){
                    out(409,['error'=>'Bạn đang có chuyến giao chưa hoàn tất nên chưa thể tắt trực tuyến.','code'=>'DRIVER_HAS_ACTIVE_TRIP']);
                }
                $work=array_key_exists('isAvailable',$in)?((bool)$in['isAvailable']?'available':($d['work_status']==='busy'?'busy':'offline')):$d['work_status'];
                $pdo->prepare('UPDATE drivers SET work_status=?,vehicle_model=COALESCE(?,vehicle_model),vehicle_type=COALESCE(?,vehicle_type) WHERE user_id=?')->execute([$work,$in['vehicleName']??null,$in['vehicleType']??null,$u['id']]);
                foodhubInvalidateJsonCache('live-driver-me-'.$u['id']);
                out(200,['ok'=>true]);
            }
        }
    }
    if($resource==='deliveries' && $id && ctype_digit($id)){
        $u=account($pdo,$uid);foodhubDb($pdo);
        if(($parts[2]??'')==='accept' && $method==='POST'){
            $res=OrderLifecycleService::acceptDelivery($pdo,$config,$u,(int)$id);
            foodhubInvalidateLiveCaches();
            out(200,$res);
        }
        if(($parts[2]??'')==='otp' && $method==='POST'){
            out(200,ShipperLedgerService::issueDeliveryOtp($pdo,$config,$u,(int)$id));
        }
        if(($parts[2]??'')==='proof' && $method==='POST'){
            $res=OrderLifecycleService::attachDeliveryProof($pdo,$u,(int)$id,body());
            foodhubInvalidateLiveCaches();
            out(200,$res);
        }
    }
    if($resource==='orders') {
        $u=account($pdo,$uid);
        if($id==='quote' && $method==='POST'){
            foodhubDb($pdo);
            out(200,['data'=>OrderDomainService::quoteOrder($pdo,$config,$u,body())]);
        }
        if($id==='available' && $method==='GET'){
            if(($u['role']??'')!=='driver')out(403,['error'=>'Chỉ tài khoản shipper được xem danh sách đơn trống.','code'=>'DRIVER_ONLY']);
            [$limit,$offset]=foodhubPagination(100,200);
            $availCache='live-avail-'.$limit.'-'.$offset.'.json';
            $cachedAvail=foodhubReadJsonCache($availCache,10);
            if(is_array($cachedAvail))out(200,['data'=>$cachedAvail]);
            foodhubDb($pdo);
            $availData=OrderDomainService::fetchAvailableOrdersForDriver($pdo,$u,$limit,$offset);
            foodhubWriteJsonCache($availCache,$availData);
            out(200,['data'=>$availData]);
        }
        if($id && ctype_digit($id) && ($parts[2]??'')==='finance' && $method==='GET'){
            foodhubDb($pdo);
            out(200,['data'=>AdminFinanceService::getOrderFinancialDetail($pdo,$u,(int)$id)]);
        }
        if($id && ctype_digit($id) && ($parts[2]??'')==='handover' && $method==='POST'){
            foodhubDb($pdo);
            $res=OrderLifecycleService::confirmMerchantHandover($pdo,$config,$u,(int)$id,body());
            foodhubInvalidateLiveCaches();
            out(200,$res);
        }
        if($id && ctype_digit($id) && ($parts[2]??'')==='reorder-preview' && in_array($method,['GET','POST'],true)){
            foodhubDb($pdo);
            out(200,['data'=>OrderDomainService::previewReorder($pdo,$u,(int)$id)]);
        }
        if($id && ctype_digit($id) && ($parts[2]??'')==='prep-time' && in_array($method,['PATCH','PUT','POST'],true)){
            foodhubDb($pdo);
            $res=OrderLifecycleService::updateOrderPrepTime($pdo,$config,$u,(int)$id,body());
            foodhubInvalidateLiveCaches();
            out(200,$res);
        }
        if($method==='GET'){
            [$limit,$offset]=foodhubPagination(100,200);
            $singleId=$id!==null&&ctype_digit($id)?(int)$id:null;
            if($id!==null && $singleId===null)out(400,['error'=>'Mã đơn hàng không hợp lệ']);
            if($singleId===null){
                $ordCache='live-orders-'.$u['role'].'-'.$u['id'].'-'.$limit.'-'.$offset.'.json';
                $cachedOrders=foodhubReadJsonCache($ordCache,20);
                if(is_array($cachedOrders))out(200,['data'=>$cachedOrders]);
                foodhubDb($pdo);
                $data=OrderDomainService::fetchOrders($pdo,$u,null,$limit,$offset);
                if(is_array($data))foodhubWriteJsonCache($ordCache,$data);
                out(200,['data'=>$data]);
            }
            foodhubDb($pdo);
            $data=OrderDomainService::fetchOrders($pdo,$u,$singleId,$limit,$offset);
            if($data===null)out(404,['error'=>'Không tìm thấy đơn hàng hoặc bạn không có quyền xem đơn này']);
            out(200,['data'=>$data]);
        }
        if($method==='POST'){
            foodhubDb($pdo);
            $res=OrderDomainService::createOrder($pdo,$config,$u,body());
            foodhubInvalidateLiveCaches();
            out(!empty($res['idempotentReplay'])?200:201,$res);
        }
        if($method==='PATCH' && $id && ctype_digit($id)){
            foodhubDb($pdo);
            $res=OrderLifecycleService::transitionOrder($pdo,$config,$u,(int)$id,body());
            foodhubInvalidateLiveCaches();
            out(200,$res);
        }
    }
    if($resource==='admin') {
        $u=account($pdo,$uid);
        $sub1=strtolower((string)($parts[1]??''));
        $sub2=strtolower((string)($parts[2]??''));
        $sub3=strtolower((string)($parts[3]??''));
        $sub4=strtolower((string)($parts[4]??''));

        if($sub1==='finance') {
            if($sub2==='summary' && $method==='GET'){
                if(($u['role']??'')!=='admin')out(403,['error'=>'Chỉ quản trị viên mới có quyền xem báo cáo tài chính nền tảng.','code'=>'ADMIN_REQUIRED']);
                $fCache='live-finance-summary-'.hash('sha256',serialize($_GET)).'.json';
                $cachedF=foodhubReadJsonCache($fCache,30);
                if(is_array($cachedF))out(200,['data'=>$cachedF]);
                foodhubDb($pdo);
                $fData=AdminFinanceService::getSummary($pdo,$u,$_GET);
                foodhubWriteJsonCache($fCache,$fData);
                out(200,['data'=>$fData]);
            }
            if($sub2==='daily' && $method==='GET'){
                if(($u['role']??'')!=='admin')out(403,['error'=>'Chỉ quản trị viên mới có quyền xem báo cáo tài chính nền tảng.','code'=>'ADMIN_REQUIRED']);
                $fCache='live-finance-daily-'.hash('sha256',serialize($_GET)).'.json';
                $cachedF=foodhubReadJsonCache($fCache,30);
                if(is_array($cachedF))out(200,['data'=>$cachedF]);
                foodhubDb($pdo);
                $fData=AdminFinanceService::getDailySeries($pdo,$u,$_GET);
                foodhubWriteJsonCache($fCache,$fData);
                out(200,['data'=>$fData]);
            }
            if($sub2==='export-csv' && $method==='GET'){
                foodhubDb($pdo);
                $csvData=AdminFinanceService::exportCsv($pdo,$u,$_GET);
                if(($_GET['format']??'')==='raw'){
                    header('Content-Type: text/csv; charset=utf-8');
                    header('Content-Disposition: attachment; filename="'.$csvData['filename'].'"');
                    echo $csvData['csv'];exit;
                }
                out(200,['data'=>$csvData]);
            }
            if($sub2==='orders' && ctype_digit($sub3)) {
                foodhubDb($pdo);
                if($method==='GET' && $sub4==='')out(200,['data'=>AdminFinanceService::getOrderFinancialDetail($pdo,$u,(int)$sub3)]);
                if(in_array($method,['PATCH','POST'],true) && $sub4==='payment-cost'){
                    $in=body();
                    $res=AdminFinanceService::updateOrderPaymentProcessingCost(
                        $pdo,$u,(int)$sub3,(int)($in['paymentProcessingCostVnd']??$in['costVnd']??-1),(string)($in['reason']??''),$in['referenceCode']??null
                    );
                    foodhubInvalidateLiveCaches();
                    out(200,$res);
                }
            }
        }
        if($sub1==='fee-policies') {
            if($method==='GET' && $sub2===''){
                if(($u['role']??'')!=='admin')out(403,['error'=>'Chỉ quản trị viên được xem chính sách phí.','code'=>'ADMIN_REQUIRED']);
                $fCache='live-finance-policies.json';
                $cachedF=foodhubReadJsonCache($fCache,60);
                if(is_array($cachedF))out(200,['data'=>$cachedF]);
                foodhubDb($pdo);
                $fData=AdminFinanceService::listFeePolicies($pdo,$u,$config);
                foodhubWriteJsonCache($fCache,$fData);
                out(200,['data'=>$fData]);
            }
            foodhubDb($pdo);
            if($method==='POST' && $sub2===''){$res=AdminFinanceService::createFeePolicy($pdo,$u,body());foodhubInvalidateLiveCaches();out(201,$res);}
            if($method==='POST' && ctype_digit($sub2) && $sub3==='activate'){$res=AdminFinanceService::activateFeePolicy($pdo,$u,(int)$sub2,body());foodhubInvalidateLiveCaches();out(200,$res);}
        }
        if($sub1==='stores' && ctype_digit($sub2) && $sub3==='commission-agreements') {
            foodhubDb($pdo);
            if($method==='GET')out(200,['data'=>AdminFinanceService::listStoreAgreements($pdo,$u,(int)$sub2)]);
            if($method==='POST'){$res=AdminFinanceService::createStoreAgreement($pdo,$u,(int)$sub2,body());foodhubInvalidateLiveCaches();out(201,$res);}
        }
        if($sub1==='commission-agreements' && ctype_digit($sub2) && $sub3==='confirm' && $method==='POST') {
            foodhubDb($pdo);
            $res=AdminFinanceService::confirmStoreAgreement($pdo,$u,(int)$sub2,body());
            foodhubInvalidateLiveCaches();
            out(200,$res);
        }
        if($sub1==='merchant-settlements') {
            if($method==='GET' && $sub2===''){
                if(($u['role']??'')!=='admin')out(403,['error'=>'Chỉ quản trị viên được xem đối soát nhà hàng.','code'=>'ADMIN_REQUIRED']);
                $fCache='live-finance-mset-'.hash('sha256',serialize($_GET)).'.json';
                $cachedF=foodhubReadJsonCache($fCache,30);
                if(is_array($cachedF))out(200,['data'=>$cachedF]);
                foodhubDb($pdo);
                $fData=MerchantSettlementService::listSettlements($pdo,$u,$_GET);
                foodhubWriteJsonCache($fCache,$fData);
                out(200,['data'=>$fData]);
            }
            foodhubDb($pdo);
            if($method==='POST' && $sub2===''){$res=MerchantSettlementService::createOrCloseSettlementPeriod($pdo,$u,body());foodhubInvalidateLiveCaches();out(200,$res);}
            if($method==='POST' && ctype_digit($sub2) && $sub3==='payouts'){$res=MerchantSettlementService::recordOrReverseMerchantPayout($pdo,$u,(int)$sub2,body());foodhubInvalidateLiveCaches();out(200,$res);}
        }
    }
    foodhubDb($pdo);
    if($resource==='complaints') {
        $u=account($pdo,$uid);
        if($method==='GET' && !$id)out(200,['data'=>ComplaintService::listComplaints($pdo,$u,$_GET)]);
        if($method==='GET' && $id && ctype_digit($id))out(200,['data'=>ComplaintService::getComplaintById($pdo,$u,(int)$id)]);
        if($method==='POST' && !$id){$created=ComplaintService::createComplaint($pdo,$config,$u,body());out(!empty($created['idempotentReplay'])?200:201,['id'=>$created['id'],'data'=>$created]);}
        if($method==='PATCH' && $id && ctype_digit($id))out(200,['data'=>ComplaintService::updateComplaint($pdo,$config,$u,(int)$id,body())]);
    }
    if($resource==='reviews') {
        $u=account($pdo,$uid);
        if($method==='GET')out(200,['data'=>ReviewFavoriteService::listReviews($pdo,$u,$_GET)]);
        if($method==='POST'){$res=ReviewFavoriteService::createReview($pdo,$u,body());foodhubInvalidateLiveCaches();out(201,$res);}
        if($method==='PATCH' && $id && ctype_digit($id)){$res=ReviewFavoriteService::updateReview($pdo,$u,(int)$id,body());foodhubInvalidateLiveCaches();out(200,$res);}
    }
    if($resource==='favorites') {
        $u=account($pdo,$uid);
        if($method==='GET')out(200,['data'=>ReviewFavoriteService::listFavorites($pdo,$u,$config)]);
        if($method==='POST'){$in=body();out(200,ReviewFavoriteService::addFavorite($pdo,$u,(int)($in['restaurantId']??$in['storeId']??0)));}
        if($method==='DELETE' && $id && ctype_digit($id))out(200,ReviewFavoriteService::removeFavorite($pdo,$u,(int)$id));
    }
    out(404,['error'=>'API route chưa được hỗ trợ']);
} catch (FoodHubDomainException $de) {
    if($pdo instanceof PDO && $pdo->inTransaction())$pdo->rollBack();
    out($de->httpStatus,$de->toResponseBody());
} catch(Throwable $e) {
    if($pdo instanceof PDO && $pdo->inTransaction())$pdo->rollBack();
    $sanitized=preg_replace('/(Bearer\s+[A-Za-z0-9._-]+|signature=[^\s&]+|otp=\d+)/i','[REDACTED]',$e->__toString());
    error_log($sanitized ?? $e->getMessage());
    out(500,['error'=>'Lỗi xử lý yêu cầu hệ thống','code'=>'INTERNAL_SERVER_ERROR']);
}
