# Chức năng phòng chờ và giữ chỗ

Ứng dụng Spring Boot, package `io.github.vuhv48.flashsale`. Phần này là **BRD 05**: khách vào phòng chờ, được cấp lượt, giữ vé. Thanh toán thuộc BRD 06, tài liệu này không có API thanh toán.

Mọi API dưới đây cần `Authorization: Bearer {{accessToken}}`. Thiếu token trả `401`. Thiếu quyền trả `403 FORBIDDEN`.

Swagger UI: [http://localhost:8088/swagger-ui.html](http://localhost:8088/swagger-ui.html).

Các lệnh dùng biến Postman `base_url` = `http://localhost:8088`. Trong Postman chọn **Import → Raw text**, dán cả khối `curl`, rồi bấm Import. Không dán vào ô URL.

Khách (`CUSTOMER`) có `ENTER_WAITING_ROOM`, `HOLD_TICKET`, `CANCEL_HOLD`. Ban tổ chức xem hàng của mình bằng `READ_WAITING_ROOM` và mở lại vé bằng `PAUSE_SALE`. Admin xem mọi hàng bằng `READ_WAITING_ROOM`, đổi tốc độ bằng `ADJUST_ENTRY_RATE`.

## API

| Việc | Method | Đường dẫn | Quyền |
| --- | --- | --- | --- |
| Xác minh CAPTCHA | `POST` | `/api/events/{eventId}/queue/captcha` | `ENTER_WAITING_ROOM` |
| Vào hàng chờ | `POST` | `/api/events/{eventId}/queue` | `ENTER_WAITING_ROOM` |
| Gia hạn hiện diện | `POST` | `/api/events/{eventId}/queue/heartbeat` | `ENTER_WAITING_ROOM` |
| Xem vị trí | `GET` | `/api/events/{eventId}/queue` | `ENTER_WAITING_ROOM` |
| Rời hàng | `DELETE` | `/api/events/{eventId}/queue` | `ENTER_WAITING_ROOM` |
| Giữ vé | `POST` | `/api/events/{eventId}/reservations` | `HOLD_TICKET` |
| Giữ chỗ của tôi | `GET` | `/api/me/reservations` | `HOLD_TICKET` |
| Chi tiết giữ chỗ | `GET` | `/api/me/reservations/{id}` | `HOLD_TICKET` |
| Hủy giữ chỗ | `POST` | `/api/me/reservations/{id}/cancel` | `CANCEL_HOLD` |
| Hàng của ban tổ chức | `GET` | `/api/organizer/events/{eventId}/queue` | `READ_WAITING_ROOM` |
| Mở lại loại vé | `POST` | `/api/organizer/events/{eventId}/ticket-types/{ticketTypeId}/resume-sale` | `PAUSE_SALE` |
| Hàng cho admin | `GET` | `/api/admin/events/{eventId}/queue` | `READ_WAITING_ROOM` |
| Đổi tốc độ cấp lượt | `PUT` | `/api/admin/events/{eventId}/admission-rate` | `ADJUST_ENTRY_RATE` |
| Admin mở lại loại vé | `POST` | `/api/admin/events/{eventId}/ticket-types/{ticketTypeId}/resume-sale` | `PAUSE_SALE` |

Hàng chờ nằm trên Redis, không có bảng PostgreSQL. Giữ chỗ ghi `reservations` và cộng `ticket_types.held_quantity`.

| Khóa Redis | Nội dung | Sống |
| --- | --- | --- |
| `queue:event:{eventId}` | Sorted Set. Thành viên là `userId`, điểm là thời điểm vào | Đến khi rời hàng, được cấp lượt, hoặc hết vé |
| `queue_presence:{eventId}:{userId}` | Còn đứng trong hàng | 120 giây, heartbeat làm mới |
| `admission:{eventId}:{userId}` | Đã đến lượt, dùng một lần | 300 giây, xóa khi giữ chỗ thành công |
| `captcha_ok:{eventId}:{userId}` | Đã xác minh CAPTCHA | 300 giây |
| `flash-sale:inventory:{ticketTypeId}` | Số vé còn, dùng để trừ nhanh lúc giữ chỗ | Đến khi ghi lại từ PostgreSQL |

Phòng chờ chỉ mở khi sự kiện `APPROVED`, `ON_SALE` hoặc `PAUSED`, đã tới `waitingRoomOpensAt`, chưa qua `saleEndsAt`, và còn vé. `EV-000002` mở phòng chờ lúc 22/11/2026 19:30. Trước giờ đó API vào hàng trả `409 QUEUE_CLOSED`, thông báo `Phòng chờ chưa mở.`

## Khách

### Xác minh CAPTCHA

`POST /api/events/{eventId}/queue/captcha` — trả `200`.

Body là token do nhà cung cấp cấp, không phải token do server tự sinh. Server gọi `CAPTCHA_VERIFY_URL` (mặc định reCAPTCHA) với `CAPTCHA_SECRET`. Chưa cấu hình secret thì trả `400 CAPTCHA_INVALID`, thông báo `Chưa cấu hình nhà cung cấp CAPTCHA.`

```bash
curl --location '{{base_url}}/api/events/{{eventId}}/queue/captcha' \
--header 'Authorization: Bearer {{accessToken}}' \
--header 'Content-Type: application/json' \
--data '{
  "captchaToken": "token-tu-nha-cung-cap"
}'
```

Thành công trả `expiresAt`. Redis có khóa `captcha_ok:{eventId}:{userId}` trong 5 phút.

### Vào hàng chờ

`POST /api/events/{eventId}/queue` — trả `200`. Không có body.

Cần khóa `captcha_ok` còn hạn. Đã đứng trong hàng thì giữ vị trí cũ, không cần CAPTCHA lại. Sự kiện `PAUSED` không nhận người mới.

```bash
curl --location '{{base_url}}/api/events/{{eventId}}/queue' \
--header 'Authorization: Bearer {{accessToken}}'
```

Lần vào đầu tiên tạo khóa `queue:event:{eventId}` nếu chưa có, và thêm một thành viên. Người này có thêm khóa `queue_presence` sống 120 giây.

Trả `state`, `position`, `ahead`, `etaSeconds`, `admissionExpiresAt`, `message`.

| `state` | Nghĩa |
| --- | --- |
| `WAITING` | Đang trong hàng. `position` bắt đầu từ 1. `ahead` là số người phía trước |
| `ADMITTED` | Đến lượt. `admissionExpiresAt` là hết hạn lượt vào |
| `NOT_JOINED` | Chưa vào hàng |
| `SOLD_OUT` | Hết vé |

`400 CAPTCHA_INVALID` khi chưa xác minh. `409 TICKET_LIMIT` khi đã mua đủ số vé của sự kiện. `409 HOLD_EXISTS` khi đang giữ chỗ.

### Gia hạn hiện diện

`POST /api/events/{eventId}/queue/heartbeat` — trả `200`. Không có body.

Gọi trước khi hết 120 giây kể từ lần vào hàng hoặc lần heartbeat trước. Hết hạn thì job cấp lượt bỏ người này khỏi hàng.

```bash
curl --location '{{base_url}}/api/events/{{eventId}}/queue/heartbeat' \
--header 'Authorization: Bearer {{accessToken}}'
```

`GET` vị trí không gia hạn khóa này.

### Xem vị trí

`GET /api/events/{eventId}/queue` — trả `200`.

```bash
curl --location '{{base_url}}/api/events/{{eventId}}/queue' \
--header 'Authorization: Bearer {{accessToken}}'
```

`etaSeconds` gồm thời gian còn lại tới giờ mở bán, cộng số người phía trước chia cho `admissionRate` của sự kiện.

### Rời hàng

`DELETE /api/events/{eventId}/queue` — trả `200`, body rỗng.

Xóa thành viên khỏi Sorted Set, xóa hiện diện và lượt vào của người này.

```bash
curl --location --request DELETE '{{base_url}}/api/events/{{eventId}}/queue' \
--header 'Authorization: Bearer {{accessToken}}'
```

### Giữ vé

`POST /api/events/{eventId}/reservations` — trả `201`. Cần sự kiện `ON_SALE` và khóa `admission` còn hạn. Giữ thành công thì xóa khóa lượt vào.

`quantity` từ 1 đến 10, và không vượt `maxTicketsPerUser` của sự kiện (mặc định 4, tính cả vé đang giữ và vé đã xác nhận).

```bash
curl --location '{{base_url}}/api/events/{{eventId}}/reservations' \
--header 'Authorization: Bearer {{accessToken}}' \
--header 'Content-Type: application/json' \
--data '{
  "ticketTypeId": "{{ticketTypeId}}",
  "quantity": 1
}'
```

Trả `id`, `eventId`, `ticketTypeId`, `ticketName`, `quantity`, `unitPrice`, `status` (`HELD`), `expiresAt`, `secondsLeft`, `extended`, `message`. Copy `id` vào biến Postman `reservationId`.

Hết hạn giữ chỗ lấy từ `holdMinutes` của sự kiện, mặc định 10 phút. `409 ADMISSION_REQUIRED` khi chưa đến lượt hoặc lượt đã hết. `409 NOT_ENOUGH_TICKETS` khi loại vé không đủ số lượng. `409 HOLD_EXISTS` khi đang có một giữ chỗ của sự kiện này.

### Giữ chỗ của tôi

`GET /api/me/reservations` — trả `200`. Chỉ các giữ chỗ `HELD`.

```bash
curl --location '{{base_url}}/api/me/reservations' \
--header 'Authorization: Bearer {{accessToken}}'
```

### Chi tiết giữ chỗ

`GET /api/me/reservations/{id}` — trả `200`. `secondsLeft` là số giây còn lại. Giữ chỗ của người khác trả `404 RESERVATION_NOT_FOUND`.

```bash
curl --location '{{base_url}}/api/me/reservations/{{reservationId}}' \
--header 'Authorization: Bearer {{accessToken}}'
```

### Hủy giữ chỗ

`POST /api/me/reservations/{id}/cancel` — trả `200`. Vé được trả về kho ngay. `status` thành `CANCELLED`.

```bash
curl --location '{{base_url}}/api/me/reservations/{{reservationId}}/cancel' \
--header 'Authorization: Bearer {{accessToken}}'
```

Hết giờ mà chưa hủy thì job tự chuyển `EXPIRED` và trả vé. Nếu đã có đơn `PENDING_PAYMENT` thì được gia hạn một lần thêm 5 phút. BRD 06 mới tạo đơn đó.

## Ban tổ chức và admin

### Số người trong hàng

`GET /api/organizer/events/{eventId}/queue` — sự kiện của chính mình. Sự kiện của người khác trả `404 EVENT_NOT_FOUND`.

`GET /api/admin/events/{eventId}/queue` — mọi sự kiện công khai.

```bash
curl --location '{{base_url}}/api/organizer/events/{{eventId}}/queue' \
--header 'Authorization: Bearer {{accessToken}}'
```

```bash
curl --location '{{base_url}}/api/admin/events/{{eventId}}/queue' \
--header 'Authorization: Bearer {{accessToken}}'
```

Trả `waiting`, `admitted`, `heldQuantity`, `soldQuantity`, `admissionRate`. `waiting` là số thành viên trong Sorted Set. `admitted` là số khóa lượt vào còn hạn.

### Đổi tốc độ cấp lượt

`PUT /api/admin/events/{eventId}/admission-rate` — trả `200`. Chỉ khi sự kiện `APPROVED` hoặc `ON_SALE`. `admissionRate` từ 1 đến 5000, là số người được cấp lượt mỗi giây. Job mỗi giây lấy từng người đứng đầu hàng. Người mất hiện diện thì bị đưa ra khỏi hàng. Người còn hiện diện nhận khóa `admission` 5 phút.

```bash
curl --location --request PUT '{{base_url}}/api/admin/events/{{eventId}}/admission-rate' \
--header 'Authorization: Bearer {{accessToken}}' \
--header 'Content-Type: application/json' \
--data '{
  "admissionRate": 200
}'
```

### Mở lại loại vé bị đối soát tạm dừng

Mỗi phút hệ thống so số vé trên Redis với PostgreSQL. Lệch thì ghi lại số của PostgreSQL, đặt `salePaused` của loại vé và tạo cảnh báo. Hai API sau bỏ tạm dừng và ghi lại số vé còn lên Redis.

```bash
curl --location '{{base_url}}/api/organizer/events/{{eventId}}/ticket-types/{{ticketTypeId}}/resume-sale' \
--header 'Authorization: Bearer {{accessToken}}'
```

```bash
curl --location '{{base_url}}/api/admin/events/{{eventId}}/ticket-types/{{ticketTypeId}}/resume-sale' \
--header 'Authorization: Bearer {{accessToken}}'
```

Cả hai trả cùng dạng thống kê hàng chờ.
