package com.example.backend.notification;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.notification.NotificationDtos.DeviceTokenRequest;
import com.example.backend.notification.NotificationDtos.Item;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationService {
    private final NotificationRepository repository;
    private final FcmClient fcmClient;
    public NotificationService(NotificationRepository repository, FcmClient fcmClient){
        this.repository=repository;
        this.fcmClient=fcmClient;
    }
    @Transactional public void upsert(FirebasePrincipal principal,DeviceTokenRequest request){
        long userId=userId(principal);
        if(request==null||request.token()==null||request.token().isBlank())throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,"Thiếu FCM token");
        String platform=request.platform()==null||request.platform().isBlank()?"android":request.platform().trim().toLowerCase(Locale.ROOT);
        if(!List.of("android","ios","web").contains(platform))throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY,"Platform không hợp lệ");
        repository.upsertDeviceToken(userId,request.token().trim(),platform);
    }
    @Transactional public void unregister(FirebasePrincipal principal,String token){
        long userId=userId(principal);
        String clean=token==null?"":token.trim();
        if(!clean.isEmpty())repository.deleteUserToken(userId,clean);
        else repository.deleteUserTokens(userId);
    }
    public List<Item> list(FirebasePrincipal principal){return repository.notifications(userId(principal));}
    @Transactional public void markAllRead(FirebasePrincipal principal){repository.markAllRead(userId(principal));}
    @Transactional public void markRead(FirebasePrincipal principal,long id){repository.markRead(id,userId(principal));}

    @Transactional
    public Map<String, Object> sendTestNotification(FirebasePrincipal principal, Map<String, Object> input) {
        long uid = userId(principal);
        String title = input != null && input.get("title") != null && !String.valueOf(input.get("title")).isBlank()
                ? String.valueOf(input.get("title")).trim()
                : "FoodHub — Kiểm tra thông báo đẩy";
        String body = input != null && input.get("body") != null && !String.valueOf(input.get("body")).isBlank()
                ? String.valueOf(input.get("body")).trim()
                : "Thiết bị Android của bạn đã kết nối thành công với thông báo đẩy FoodHub theo thời gian thực!";
        List<NotificationRepository.DeviceToken> tokens = repository.tokensForUsers(List.of(uid));
        int sent = 0;
        for (var tok : tokens) {
            FcmSendResult r = fcmClient.send(tok.value(), title, body, "system_test", "");
            if (r == FcmSendResult.SENT) {
                sent++;
            } else if (r == FcmSendResult.UNREGISTERED) {
                repository.deleteToken(tok.value());
            }
        }
        String summaryMsg = tokens.isEmpty()
                ? "Tài khoản chưa có thiết bị nào đăng ký mã thông báo (FCM token). Hãy cấp quyền Thông báo và thử lại."
                : (sent > 0
                        ? "Đã gửi thông báo đẩy tới " + sent + "/" + tokens.size() + " thiết bị của bạn."
                        : "Gửi FCM chưa thành công (token thiết bị có thể đã cũ). Hãy thử lại sau 2 giây.");
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tokensFound", tokens.size());
        data.put("sent", sent);
        data.put("oauthReady", true);
        data.put("message", summaryMsg);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ok", sent > 0);
        out.put("data", data);
        return out;
    }
    private long userId(FirebasePrincipal principal){if(principal==null||principal.userId()==null)throw new ApiException(HttpStatus.NOT_FOUND,"Không tìm thấy hồ sơ tài khoản");return principal.userId();}
}
