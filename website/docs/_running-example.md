---
title: Câu chuyện xuyên suốt
description: Nhân vật và các chặng dùng chung cho mọi trang để người đọc theo dõi một mạch. Tệp này bị loại khỏi build (tên bắt đầu bằng "_").
---

<!--
Dành cho người viết. Dùng đúng tên nhân vật và thứ tự chặng dưới đây; không thêm nhân vật mới.
Số liệu trong câu chuyện là ví dụ minh hoạ. Giá trị thật lấy từ bộ luật của chương trình, code và cấu hình.
-->

## Bối cảnh

Chương trình **Giọng ca của năm** có ba thí sinh: **Mai**, **Nam**, **Oanh**. Mỗi người bình chọn có 10 vote miễn phí mỗi ngày (ngày tính theo múi giờ `Asia/Ho_Chi_Minh`) và có thể mua gói 20 vote để vote thêm. Chương trình có thời gian mở và đóng cố định.

## Nhân vật

| Nhân vật | Vai trò | Dùng để minh hoạ |
|---|---|---|
| **An** | Người bình chọn có tài khoản | Hầu hết các luồng: vote, bấm lại, mua gói, vote bằng credit, hoàn tiền |
| **Bình** | Khách (chưa đăng ký) | Vote miễn phí khi chương trình cho phép khách; bị chặn khi vote trả phí |
| **Chi** | Quản trị viên chương trình | Tạo chương trình, thí sinh, bộ luật, gói vote; sửa đồng thời với quản trị viên khác |
| **Dũng** | Người vận hành | Huỷ phiếu gian lận, hoàn credit, xử lý sự cố |
| **Cổng thanh toán** | Hệ thống bên ngoài | Báo kết quả thanh toán, hoàn tiền, khiếu nại ngân hàng |

## Các chặng

Thứ tự chặng cũng là thứ tự các nhóm trang trong mục lục: người đọc gặp mỗi vấn đề đúng lúc nó nảy sinh.

| Chặng | Điều xảy ra | Case | Trang mở bằng cảnh này |
|---|---|---|---|
| 1. Chuẩn bị | Chi tạo chương trình, thêm Mai, Nam, Oanh, đặt bộ luật và lên lịch. Hai quản trị viên sửa cùng lúc; chương trình thay đổi nhưng nơi nhận vote chưa kịp biết | C6, C7, C9 | Campaign |
| 2. Đăng nhập | An đăng nhập; Bình vào bằng định danh khách; một người tạo hàng loạt tài khoản giả | C8, C19, C20 | Identity |
| 3. Vote đầu tiên | An vote cho Mai và thấy "thành công". An mất mạng, bấm hai lần; ứng dụng gửi lại nhưng đổi sang Nam | C1, C2, C5 | Nhận vote, Idempotency, Vote acceptance |
| 4. Hạn mức | An dùng hết 10 vote; một công cụ gửi 40 yêu cầu cùng lúc; hạn mức theo ngày và theo thí sinh áp dụng cùng nhau | C3, C4 | Quota |
| 5. Mua vote | An mua gói 20 vote; cổng thanh toán báo trùng, trễ hoặc sai thứ tự | C13 | Payment |
| 6. Vote bằng credit | An vote bằng credit: credit được giữ chỗ, vote được ghi, credit bị trừ hẳn; một lần giữ chỗ không ai xác nhận | C10, C11, C12 | Credit, Paid vote saga |
| 7. Bảng xếp hạng | Phiếu của An lên bảng xếp hạng trực tiếp; dữ liệu cache bị mất | C16 | Ranking |
| 8. Đóng và chốt | An bấm vote đúng lúc chương trình đóng; kết quả cuối cùng được chốt | C6, C17 | Finalization |
| 9. Sau công bố | Dũng huỷ phiếu gian lận sau khi đã công bố; An xin hoàn credit chưa dùng; ngân hàng khiếu nại một giao dịch | C18, C14, C15 | Finalization, Credit, Payment |

## Cách dùng trong một trang

- Mở trang bằng một đến ba câu đặt nhân vật vào đúng tình huống, rồi chuyển sang bài toán tổng quát.
- Khi minh hoạ cơ chế bằng số liệu, dùng nhân vật và số liệu ở đây (An, Mai, 10 vote mỗi ngày, gói 20 vote). Ghi rõ đó là ví dụ.
- Không kể cả chặng trong một trang; mỗi trang chỉ nhắc chặng của nó và liên kết chặng liền trước, liền sau khi cần.
