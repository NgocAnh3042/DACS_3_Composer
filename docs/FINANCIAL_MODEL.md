# Mô hình Tài chính & Quản trị Đối soát FoodHub

Tài liệu này quy định các công thức bất biến, quy tắc ghi nhận kế toán quản trị, phiên bản chính sách phí và phân quyền đối soát của nền tảng FoodHub.

## 1. Phân biệt rõ Quy mô giao dịch, Doanh thu phí và Dòng tiền

Hệ thống **tuyệt đối không** gọi tổng tiền khách trả (`orders.total_amount` / `Order.totalPrice`) là doanh thu của FoodHub và **không** gọi lãi đóng góp là lợi nhuận ròng:

1. **Tổng giá trị món bán qua sàn (`itemsGrossVnd`)**: tổng giá niêm yết món ăn và tùy chọn cộng thêm trước giảm giá của các đơn hoàn tất.
2. **Tổng giá trị đơn hoàn tất (`completedOrderValueVnd`)**: tổng số tiền khách phải thanh toán trên các đơn hoàn tất, bao gồm tiền thu hộ nhà hàng và thù lao giao hàng của shipper.
3. **Thu nhập phí ròng của FoodHub (`netPlatformFeeRevenueVnd`)**:
   $$\text{netPlatformFeeRevenue} = \text{merchantCommission} + \text{customerServiceFee} + \text{deliverySpread} - \text{feeReversals}$$
   Trong đó:
   $$\text{deliverySpread} = \text{shippingFeeGross} - \text{driverPayable}$$
   Dashboard hiển thị tách riêng `shippingFeeGross`, `driverPayable` và `deliverySpread`; **chỉ cộng `deliverySpread`** vào thu nhập phí của FoodHub để không bao giờ cộng trùng phí giao hàng.
4. **Chi phí biến đổi (`variableCosts`)**:
   - `platformPromoCostVnd`: giá trị khuyến mãi do FoodHub tài trợ (`vouchers.funding_source = 'platform'`). Giảm giá do nhà hàng tự tài trợ (`funding_source = 'merchant'`) chỉ làm giảm cơ sở tính hoa hồng của quán, không ghi nhận thành chi phí của FoodHub.
   - `knownPaymentProcessingCostVnd`: chi phí cổng thanh toán trực tuyến đã đối soát (`payment_cost_status = 'known'`). Đơn PayOS chưa đối soát sao kê cổng được đánh dấu `unknown` (không tự động gán `0đ`).
   - `driverIncentiveCostVnd`: khoản thưởng/hỗ trợ thêm cho tài xế từ ngân sách sàn.
   - `platformRefundCostVnd`: chi phí bồi hoàn cho khách do FoodHub chịu.
5. **Lãi đóng góp (`Contribution Margin`)**:
   $$\text{provisionalContributionMargin} = \text{netPlatformFeeRevenue} - (\text{platformPromoCost} + \text{driverIncentiveCost} + \text{platformRefundCost} + \text{otherVariableCost})$$
   $$\text{finalContributionMargin} = \begin{cases} \text{provisionalContributionMargin} - \text{knownPaymentProcessingCost}, & \text{nếu mọi đơn trong kỳ đều có } \text{payment\_cost\_status} = \text{'known'} \\ \text{null (chờ đối soát phí cổng)}, & \text{nếu còn đơn trực tuyến ở trạng thái } \text{'unknown'} \end{cases}$$
   *Lưu ý*: Lãi đóng góp chưa trừ chi phí cố định (lương nhân sự, hạ tầng máy chủ, marketing thương hiệu, thuế thu nhập doanh nghiệp) nên **không gọi là lợi nhuận ròng**.
6. **Công nợ đối tác & Dòng tiền thực tế**:
   - Đơn COD hoàn tất tạo **khoản phải thu COD từ shipper** (`driverUnremittedCodReceivableVnd`), chưa phải tiền mặt trong tài khoản ngân hàng của FoodHub cho tới khi shipper nộp COD (`cod_remittance` / `cash_collected_cod_remit`).
   - Ghi nhận chi trả đối soát cho nhà hàng (`cash_paid_merchant`) hoặc cho shipper (`cash_paid_driver`) làm giảm công nợ phải trả và tăng tiền thực chi, **không làm giảm thu nhập phí đã ghi nhận của FoodHub**.

## 2. Phương trình cân bằng trên từng đơn hàng

Mọi báo giá (`POST /orders/quote`, báo giá AI) và bản ghi `order_financial_snapshots` đều lưu bằng số nguyên VND (`BIGINT`), tỷ lệ phần trăm lưu theo basis points (`10000 bps = 100%`, làm tròn `HALF_UP_VND`) và kiểm chứng bắt buộc `balance_check_delta_vnd = 0`:

$$\text{commissionBase} = \max(0,\ \text{itemsGross} - \text{merchantFundedItemDiscount})$$

$$\text{merchantCommission} = \text{roundBps}(\text{commissionBase},\ \text{commissionRateBps})$$

$$\text{merchantPayable} = \text{commissionBase} - \text{merchantCommission} - \text{merchantShippingOrOtherDeduction}$$

$$\text{driverPayable} = \text{roundBps}(\text{shippingFeeGross},\ \text{driverPayoutRateBps})$$

$$\text{customerPayable} = \text{itemsGross} - \text{merchantDiscount} + \text{shippingFeeGross} + \text{customerServiceFee} + \text{exclusiveTax} - \text{platformFundedDiscount}$$

Kiểm chứng cân đối bắt buộc trước khi lưu snapshot:
$$\text{customerPayable} \equiv \text{merchantPayable} + \text{driverPayable} + \text{merchantCommission} + \text{customerServiceFee} + \text{deliverySpread} + \text{exclusiveTax} - \text{platformFundedDiscount}$$

## 3. Chính sách phí có phiên bản & Thỏa thuận riêng theo quán

- Bảng `fee_policy_versions` khởi tạo sẵn hai phiên bản:
  1. `BASELINE_NO_FEE` (`0%` hoa hồng, `0đ` phí dịch vụ, `85%` chi trả shipper): trạng thái `active` mặc định để **không tự bật thu phí trên production khi chưa có phê duyệt của Admin**.
  2. `FH_STD_2026_V1` (`10%` hoa hồng = `1000 bps`, `2.000đ` phí dịch vụ khách hàng, `85%` chi trả shipper = `8500 bps`): trạng thái `pending_approval`, sẵn sàng để Admin phê duyệt qua `POST /admin/fee-policies/{id}/activate`.
- Bảng `store_commission_agreements` quản lý mức hoa hồng riêng cho từng cửa hàng:
  - Thỏa thuận ở trạng thái `pending_confirmation` **tuyệt đối không** khấu trừ tiền của quán.
  - Chỉ khi có đủ xác nhận (`status = 'active'`) mới áp dụng cho các đơn phát sinh trong khoảng hiệu lực.
- **Tính bất biến lịch sử**: Chính sách đã gắn vào đơn (`is_locked = 1`) không được sửa đè hoặc bật lại sau khi `superseded`. Chính sách mới chỉ áp dụng cho đơn đặt từ thời điểm hiệu lực trở đi; không bao giờ tính lại ngược vào các đơn cũ.

## 4. Vòng đời ghi nhận tài chính theo trạng thái đơn

| Sự kiện nghiệp vụ | Trạng thái snapshot & sổ cái |
| --- | --- |
| Khách xem giỏ hàng / hội thoại AI | Gọi `POST /orders/quote` (hoặc `AiOrderDraftService::buildAndPersistQuote`) lấy `serviceFeeVnd`, `discountVnd`, `totalVnd` và `feePolicyCode` trực tiếp từ server. |
| Tạo đơn (`pending_payment` hoặc `pending`) | Chốt bất biến `order_financial_snapshots` ở trạng thái `quoted_obligation`. Nếu chính sách hoặc giá món vừa đổi so với lúc báo giá -> từ chối `409 PRICE_CHANGED` / `quote_superseded` để khách xác nhận lại. Chưa ghi nhận thu phí hoàn tất. |
| Webhook PayOS thanh toán thành công | Ghi nhận 1 lần duy nhất bút toán dòng tiền `cash_collected_online` (chống lặp bằng `event_key` và `payment_webhook_events`). |
| Đơn chuyển sang `completed` | Chuyển snapshot sang `recognized_completed` (`recognized_at` theo múi giờ `+07:00`), ghi nhận 1 lần duy nhất thu phí nền tảng (`merchant_commission_rev`, `customer_service_fee_rev`, `delivery_spread_rev`), công nợ phải trả quán (`order_receivable`) và thù lao/thu hộ shipper (`delivery_earning`, `cod_collected`). |
| Hủy đơn trước khi hoàn tất (`cancelled`) | Chuyển snapshot sang `voided_cancelled`; không ghi nhận hoa hồng, công nợ quán hay thù lao shipper. |
| Hoàn tiền có bằng chứng (`refunded`) | Hỗ trợ hoàn toàn phần hoặc một phần (không vượt số tiền đã thu), ghi nhận `cash_paid_refund`, đảo thu phí (`fee_reversal`), khấu trừ quán (`refund_chargeback`) hoặc chi phí bồi hoàn sàn chịu (`platform_refund_cost`) theo phạm vi lỗi. |
| Đơn lịch sử trước nâng cấp | Báo cáo tách biệt với trạng thái `legacy_unallocated` (đếm số đơn và tổng giá trị riêng), không giả lập `0đ` hoa hồng. |

## 5. Đối soát đối tác & Chống ghi nhận trùng

- **Đối soát nhà hàng (`merchant_settlement_periods`, `merchant_payouts`)**:
  - Khi Admin chốt kỳ (`POST /admin/merchant-settlements`), kỳ mang trạng thái `closed_pending_payout` (**không bao giờ** tự đánh dấu `paid` khi chưa chuyển tiền).
  - Khi Admin ghi nhận lệnh chi (`POST /admin/merchant-settlements/{id}/payouts`), bắt buộc có `idempotencyKey` (`UNIQUE`) + `payload_hash` + `referenceCode` + khóa dòng `SELECT ... FOR UPDATE`. Hỗ trợ chi một phần (`partially_paid`), chi đủ (`paid`), chặn chi vượt số dư (`409 PAYOUT_EXCEEDS_REMAINING`) và đảo giao dịch chi nhầm (`reversal_of_payout_id` `UNIQUE`) mà không xóa lịch sử.
- **Đối soát shipper (`POST /drivers/reconcile`)**:
  - Khóa dòng `drivers` (`FOR UPDATE`) + `UNIQUE(idempotency_key)` + `payload_hash` + `UNIQUE(reversal_of_entry_id)`.
  - Chặn nộp COD hoặc chi trả thù lao vượt số dư công nợ hiện tại (`409 OVERPAYMENT_BLOCKED`).

## 6. Định hướng mở rộng giai đoạn sau (chưa tính vào thu nhập hiện tại)

Các nguồn thu tương lai như **Quảng cáo gian hàng tài trợ (CPC/CPM)** và **Gói hội viên miễn phí giao hàng (FoodHub Pass)** chỉ được ghi nhận là hướng phát triển giai đoạn sau; tuyệt đối không đưa số liệu giả định hoặc khoản mục chưa triển khai vào báo cáo tài chính hiện hành.
