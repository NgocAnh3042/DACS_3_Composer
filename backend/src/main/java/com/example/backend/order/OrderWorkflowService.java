package com.example.backend.order;

import com.example.backend.api.ApiException;
import com.example.backend.auth.FirebasePrincipal;
import com.example.backend.order.OrderDtos.CreateRequest;
import com.example.backend.order.OrderDtos.DriverView;
import com.example.backend.order.OrderDtos.OrderSummary;
import com.example.backend.order.OrderDtos.OrderView;
import com.example.backend.order.OrderDtos.AvailableOrder;
import com.example.backend.order.OrderDtos.QuoteView;
import com.example.backend.order.OrderDtos.StatusRequest;
import com.example.backend.notification.FcmNotificationEvent;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrderWorkflowService {
    private final OrderWorkflowRepository repository;
    private final BigDecimal baseDeliveryFee;
    private final ApplicationEventPublisher events;
    private final SecureRandom random = new SecureRandom();

    public OrderWorkflowService(OrderWorkflowRepository repository, ApplicationEventPublisher events,
            @Value("${foodhub.delivery-fee:15000}") BigDecimal baseDeliveryFee) {
        this.repository = repository;
        this.events = events;
        this.baseDeliveryFee = baseDeliveryFee;
    }

    public List<OrderView> list(FirebasePrincipal principal, Long id, int limit, int offset) {
        return repository.list(requireUserId(principal), principal.databaseRole(), id, limit, offset);
    }
    public List<AvailableOrder> available(FirebasePrincipal principal,int limit,int offset){requireRole(principal,"driver");return repository.available(limit,offset);}

    @Transactional(readOnly = true)
    public QuoteView quote(FirebasePrincipal principal, CreateRequest input) {
        PricedOrder priced = calculateOrderPricing(principal, input, false);
        return new QuoteView(priced.subtotal(), priced.shippingFee(), priced.serviceFee(),
                priced.discountAmount(), priced.totalPrice());
    }

    @Transactional
    public CreateResponse create(FirebasePrincipal principal, CreateRequest input) {
        PricedOrder priced = calculateOrderPricing(principal, input, true);
        long userId = priced.userId();
        BigDecimal subtotal = priced.subtotal();
        BigDecimal fee = priced.shippingFee();
        BigDecimal serviceFee = priced.serviceFee();
        BigDecimal discount = priced.discountAmount();
        BigDecimal total = priced.totalPrice();
        List<OrderWorkflowRepository.StockDecrement> decrements = new ArrayList<>();
        for (var entry : priced.qtyByDish().entrySet()) {
            var dish = priced.dishes().get(entry.getKey());
            if (dish != null && dish.stockQuantity() != null) {
                decrements.add(new OrderWorkflowRepository.StockDecrement(dish.id(), entry.getValue()));
            }
        }
        repository.decrementDishStockBatch(decrements);
        String method="payos".equalsIgnoreCase(input.paymentMethod())||"online".equalsIgnoreCase(input.paymentMethod())?"payos":"cash";
        String initial="payos".equals(method)?"pending_payment":"pending";
        String code="FH"+LocalDate.now().format(DateTimeFormatter.ofPattern("yyMMdd"))+String.format(Locale.ROOT,"%08X",random.nextInt());
        boolean needName = input.customerName() == null || input.customerName().isBlank();
        boolean needPhone = input.customerPhone() == null || input.customerPhone().isBlank();
        OrderWorkflowRepository.ContactRow contact = (needName || needPhone) ? repository.customerContact(userId) : null;
        String receiver = needName ? value(contact.name()) : input.customerName();
        String phone = needPhone ? value(contact.phone()) : input.customerPhone();
        long orderId=repository.insertOrder(code,userId,input.restaurantId(),initial,receiver,phone,value(input.customerAddress()),input.customerLat(),input.customerLng(),input.note(),subtotal,fee,serviceFee,discount,total,method);
        boolean hasAnyOptions = priced.items().stream().anyMatch(item -> !item.options().isEmpty());
        List<OrderWorkflowRepository.ItemInsert> itemInserts = priced.items().stream()
                .map(item -> new OrderWorkflowRepository.ItemInsert(item.dish(), item.unitPrice(), item.quantity()))
                .toList();
        List<Long> orderItemIds = repository.insertItemsBatch(orderId, itemInserts, hasAnyOptions);
        if (hasAnyOptions) {
            List<OrderWorkflowRepository.ItemOptionInsert> optionInserts = new ArrayList<>();
            for (int i = 0; i < priced.items().size(); i++) {
                long orderItemId = orderItemIds.get(i);
                for (var option : priced.items().get(i).options()) {
                    optionInserts.add(new OrderWorkflowRepository.ItemOptionInsert(orderItemId, option));
                }
            }
            repository.insertItemOptionsBatch(optionInserts);
        }
        if(priced.voucher()!=null) repository.useVoucher(orderId,priced.voucher().id(),discount);
        repository.insertRelated(orderId,userId,initial,fee,method);
        Long ownerId = repository.notifyStoreOwnerByOwnerId(priced.ownerUserId(), orderId, "Có đơn hàng mới", "Bạn vừa nhận đơn #" + code);
        if(ownerId!=null) events.publishEvent(new FcmNotificationEvent(List.of(ownerId),"new_order","Có đơn hàng mới","Bạn vừa nhận đơn #"+code,orderId));
        return new CreateResponse(Long.toString(orderId),new OrderSummary(Long.toString(orderId),initial.toUpperCase(Locale.ROOT),total,Long.toString(input.restaurantId())));
    }

    /**
     * Hàm tính giá dùng chung cho cả báo giá (/api/orders/quote) và tạo đơn (/api/orders).
     */
    private PricedOrder calculateOrderPricing(FirebasePrincipal principal, CreateRequest input, boolean lockForUpdate) {
        long userId=requireUserId(principal);
        if (!"customer".equals(principal.databaseRole())) throw error(HttpStatus.FORBIDDEN,"Chỉ khách hàng được tạo đơn");
        if (input==null || input.restaurantId()==null || input.restaurantId()<=0 || input.items()==null || input.items().isEmpty())
            throw error(HttpStatus.UNPROCESSABLE_ENTITY,"Thiếu cửa hàng hoặc món");
        var store=repository.storeForOrder(input.restaurantId(), lockForUpdate);
        if(store==null) throw error(HttpStatus.UNPROCESSABLE_ENTITY,"Cửa hàng hiện không nhận đơn");
        java.util.Map<Long, Integer> qtyByDish = new java.util.TreeMap<>();
        for (var requested : input.items()) {
            if (requested == null || requested.dishId() == null || requested.dishId() <= 0)
                throw error(HttpStatus.UNPROCESSABLE_ENTITY, "Món không hợp lệ hoặc không thuộc cùng cửa hàng");
            int qty = Math.max(1, Math.min(99, requested.quantity() == null ? 1 : requested.quantity()));
            qtyByDish.merge(requested.dishId(), qty, Integer::sum);
        }
        var dishes=repository.orderDishes(new ArrayList<>(qtyByDish.keySet()), lockForUpdate);
        for (var entry : qtyByDish.entrySet()) {
            var dish = dishes.get(entry.getKey());
            if (dish == null || dish.storeId() != input.restaurantId())
                throw error(HttpStatus.UNPROCESSABLE_ENTITY, "Món không hợp lệ hoặc không thuộc cùng cửa hàng");
            if (dish.stockQuantity() != null && dish.stockQuantity() < entry.getValue())
                throw error(HttpStatus.CONFLICT, "Món \"" + dish.name() + "\" chỉ còn " + dish.stockQuantity() + " phần trong kho");
        }
        List<Long> optionDishIds = new ArrayList<>();
        for (var requested : input.items()) {
            if (requested.optionIds() != null && !requested.optionIds().isEmpty()) {
                optionDishIds.add(requested.dishId());
            }
        }
        var optionsByDish = repository.dishOptionsByDishIds(optionDishIds);

        BigDecimal subtotal=BigDecimal.ZERO;
        List<PricedItem> priced=new ArrayList<>();
        for(var requested:input.items()) {
            var dish=dishes.get(requested.dishId());
            int quantity=Math.max(1,Math.min(99,requested.quantity()==null?1:requested.quantity()));
            List<OrderWorkflowRepository.OptionRow> selectedOptions=resolveOptions(
                    optionsByDish.getOrDefault(dish.id(), java.util.Map.of()), requested.optionIds());
            BigDecimal extraPrice=selectedOptions.stream().map(OrderWorkflowRepository.OptionRow::extraPrice).reduce(BigDecimal.ZERO,BigDecimal::add);
            BigDecimal unitPrice=dish.price().add(extraPrice);
            priced.add(new PricedItem(dish,quantity,unitPrice,selectedOptions));
            subtotal=subtotal.add(unitPrice.multiply(BigDecimal.valueOf(quantity)));
        }
        double distance=distance(store.lat(),store.lng(),input.customerLat()==null?null:input.customerLat().doubleValue(),input.customerLng()==null?null:input.customerLng().doubleValue());
        BigDecimal fee=baseDeliveryFee.add(distance<=3?BigDecimal.ZERO:BigDecimal.valueOf(Math.max(1,(long)Math.ceil(distance-3))*10_000));
        BigDecimal serviceFee=repository.resolveServiceFee(input.restaurantId());
        BigDecimal discount=BigDecimal.ZERO; OrderWorkflowRepository.VoucherRow voucher=null;
        String cleanVoucherCode = input.voucherCode() == null ? "" : input.voucherCode().trim();
        boolean hasVoucherId = input.appliedPromotionId() != null && input.appliedPromotionId() > 0;
        boolean hasVoucherCode = !cleanVoucherCode.isEmpty() && !"NONE".equalsIgnoreCase(cleanVoucherCode);
        if(hasVoucherId || hasVoucherCode) {
            voucher = hasVoucherId
                    ? repository.findVoucher(input.appliedPromotionId(), input.restaurantId(), lockForUpdate)
                    : repository.findVoucherByCode(cleanVoucherCode, input.restaurantId(), lockForUpdate);
            if(voucher==null) throw error(HttpStatus.UNPROCESSABLE_ENTITY,"Voucher không còn hiệu lực cho cửa hàng này");
            if(subtotal.compareTo(voucher.minimum())<0) throw error(HttpStatus.UNPROCESSABLE_ENTITY,"Đơn hàng chưa đạt giá trị tối thiểu của voucher");
            if(voucher.limit()!=null&&voucher.used()>=voucher.limit()) throw error(HttpStatus.UNPROCESSABLE_ENTITY,"Voucher đã hết lượt sử dụng");
            discount=switch(voucher.type()) {
                case "percentage" -> subtotal.multiply(voucher.value()).divide(BigDecimal.valueOf(100),2,java.math.RoundingMode.HALF_UP);
                case "fixed" -> voucher.value(); case "free_shipping" -> fee;
                default -> throw error(HttpStatus.UNPROCESSABLE_ENTITY,"Loại voucher không hợp lệ");
            };
            if("percentage".equals(voucher.type())&&voucher.maxDiscount()!=null) discount=discount.min(voucher.maxDiscount());
            discount=discount.min(subtotal.add(fee));
        }
        BigDecimal total=subtotal.add(fee).add(serviceFee).subtract(discount).max(BigDecimal.ZERO);
        return new PricedOrder(userId, store.ownerUserId(), priced, dishes, qtyByDish, voucher, subtotal, fee, serviceFee, discount, total);
    }

    @Transactional
    public void changeStatus(FirebasePrincipal principal,long id,StatusRequest input) {
        long userId=requireUserId(principal);
        String status=input==null||input.status()==null?"":input.status().toLowerCase(Locale.ROOT);
        if(!List.of("pending_payment","pending","accepted","processing","shipping","completed","cancelled").contains(status)) throw error(HttpStatus.UNPROCESSABLE_ENTITY,"Trạng thái đơn không hợp lệ");
        var order=repository.lockOrder(id); if(order==null) throw error(HttpStatus.NOT_FOUND,"Không tìm thấy đơn");
        // Khớp state machine PHP (pending -> processing -> accepted -> shipping -> completed)
        if(!validTransition(order.status(),status)) throw error(HttpStatus.CONFLICT,"Không thể chuyển trạng thái đơn từ "+order.status()+" sang "+status);
        boolean roleAllowed=switch(principal.databaseRole()) {
            case "customer" -> order.customerId()==userId&&"cancelled".equals(status)
                    &&List.of("pending_payment","pending").contains(order.status());
            case "seller" -> repository.ownsStore(order.storeId(),userId)
                    &&(("pending".equals(order.status())&&List.of("processing","cancelled").contains(status))
                    ||("processing".equals(order.status())&&List.of("accepted","cancelled").contains(status)));
            case "driver" -> repository.assignedDriver(id,userId)&&List.of("shipping","completed").contains(status);
            case "admin" -> true; default -> false;
        };
        if(!roleAllowed) throw error(HttpStatus.FORBIDDEN,"Không có quyền cập nhật đơn này");
        repository.updateOrderStatus(id,status,input.cancelReason()); repository.updateDeliveryStatus(id,status);
        if("cancelled".equals(status) && !"completed".equals(order.status()) && !"cancelled".equals(order.status())) {
            repository.restoreVoucherOnce(id);
            if(List.of("pending_payment","pending","processing").contains(order.status())) {
                repository.restoreTrackedStock(id);
            }
        }
        repository.insertStatusLog(id,status,input.note(),userId);
        if(order.customerId()!=userId) {
            String title="Cập nhật đơn hàng";
            String body="Đơn hàng của bạn: "+status.replace('_',' ');
            repository.notifyCustomer(order.customerId(),id,status);
            events.publishEvent(new FcmNotificationEvent(List.of(order.customerId()),"order_status",title,body,id));
        }
    }

    private static boolean validTransition(String from,String to){
        return switch(from){
            case "pending_payment" -> List.of("pending","cancelled").contains(to);
            case "pending" -> List.of("processing","cancelled").contains(to);
            case "processing" -> List.of("accepted","cancelled").contains(to);
            case "accepted" -> List.of("shipping","cancelled").contains(to);
            case "shipping" -> List.of("completed","cancelled").contains(to);
            case "completed","cancelled" -> false;
            default -> false;
        };
    }

    @Transactional
    public DriverView driver(FirebasePrincipal principal) {
        long userId=requireRole(principal,"driver"); repository.ensureDriver(userId);
        var d=repository.driver(userId);
        return new DriverView(Long.toString(d.id()),principal.firebaseUid(),d.model(),d.type(),"available".equals(d.status()),d.status(),d.trips());
    }
    @Transactional
    public void updateDriver(FirebasePrincipal principal, Boolean available,String vehicleName,String vehicleType) {
        long userId=requireRole(principal,"driver"); repository.ensureDriver(userId);
        var old=repository.driver(userId); String status=available==null?old.status():(available?"available":"offline");
        repository.updateDriver(userId,status,vehicleName,vehicleType);
    }
    @Transactional
    public void accept(FirebasePrincipal principal,long orderId) {
        long userId=requireRole(principal,"driver");
        long driverId=repository.lockDriver(userId);
        if(driverId==0) throw error(HttpStatus.CONFLICT,"Hãy bật trạng thái sẵn sàng trước khi nhận đơn");
        if(!repository.lockAssignableOrder(orderId)) throw error(HttpStatus.CONFLICT,"Đơn vừa được nhận hoặc không còn khả dụng");
        if(repository.assign(driverId,orderId)==0) throw error(HttpStatus.CONFLICT,"Đơn vừa được nhận hoặc không còn khả dụng");
        repository.markDriverBusy(driverId);
    }

    private static long requireUserId(FirebasePrincipal p){if(p==null||p.userId()==null)throw error(HttpStatus.NOT_FOUND,"Không tìm thấy hồ sơ tài khoản");return p.userId();}
    private static long requireRole(FirebasePrincipal p,String role){long id=requireUserId(p);if(!role.equals(p.databaseRole()))throw error(HttpStatus.FORBIDDEN,"Không có quyền thực hiện thao tác");return id;}
    private static ApiException error(HttpStatus s,String message){return new ApiException(s,message);}
    private static String value(String s){return s==null?"":s;}
    private static String first(String a,String b){return a==null||a.isBlank()?value(b):a;}
    private static double distance(Double a,Double b,Double c,Double d){if(a==null||b==null||c==null||d==null||Math.abs(a)<.0001&&Math.abs(b)<.0001||Math.abs(c)<.0001&&Math.abs(d)<.0001||a< -90||a>90||c< -90||c>90||b< -180||b>180||d< -180||d>180)return 0;double p1=Math.toRadians(a),p2=Math.toRadians(c),dp=Math.toRadians(c-a),dl=Math.toRadians(d-b);double h=Math.sin(dp/2)*Math.sin(dp/2)+Math.cos(p1)*Math.cos(p2)*Math.sin(dl/2)*Math.sin(dl/2);return Math.max(.1,Math.round(6371*2*Math.atan2(Math.sqrt(h),Math.sqrt(1-h))*10)/10d);}
    private List<OrderWorkflowRepository.OptionRow> resolveOptions(
            java.util.Map<Long, OrderWorkflowRepository.OptionRow> available, List<Long> rawOptionIds){
        if(rawOptionIds==null||rawOptionIds.isEmpty()) return List.of();
        List<OrderWorkflowRepository.OptionRow> resolved=new ArrayList<>();
        java.util.Set<Long> seen=new java.util.HashSet<>();
        java.util.Map<Long,Integer> countsByGroup=new java.util.HashMap<>();
        for(Long optionId:rawOptionIds){
            if(optionId==null||optionId<=0||!seen.add(optionId)) continue;
            var opt=available.get(optionId);
            if(opt==null) throw error(HttpStatus.UNPROCESSABLE_ENTITY,"Tùy chọn món không hợp lệ");
            int count=countsByGroup.merge(opt.groupId(),1,Integer::sum);
            if(opt.maxSelect()>0&&count>opt.maxSelect()) throw error(HttpStatus.UNPROCESSABLE_ENTITY,"Số lượng tùy chọn vượt quá giới hạn");
            resolved.add(opt);
        }
        return resolved;
    }

    private record PricedItem(OrderWorkflowRepository.DishRow dish,int quantity,BigDecimal unitPrice,List<OrderWorkflowRepository.OptionRow> options){}
    private record PricedOrder(long userId,Long ownerUserId,List<PricedItem> items,java.util.Map<Long,OrderWorkflowRepository.DishRow> dishes,
            java.util.Map<Long,Integer> qtyByDish,OrderWorkflowRepository.VoucherRow voucher,
            BigDecimal subtotal,BigDecimal shippingFee,BigDecimal serviceFee,BigDecimal discountAmount,BigDecimal totalPrice){}
    public record CreateResponse(String id,OrderSummary data){}
}
